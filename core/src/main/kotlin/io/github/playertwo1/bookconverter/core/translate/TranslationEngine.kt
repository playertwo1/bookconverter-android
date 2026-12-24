package io.github.playertwo1.bookconverter.core.translate

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

enum class JobStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    WAITING_NETWORK,
    WAITING_RATE_LIMIT,
    PAUSED_BUDGET,
    COMPLETED,
    FAILED,
    CANCELLED,
}

enum class ChunkStatus {
    PENDING,
    IN_PROGRESS,
    COMPLETED,
    FAILED,
}

data class StoredChunk(
    val id: Long,
    val chunkIndex: Int,
    val blockCount: Int,
    val sourceText: String,
    val attemptCount: Int,
)

data class JobProgress(
    val done: Int,
    val total: Int,
    val tokensUsed: Long,
)

typealias Effort = String

sealed interface JobOutcome {
    data object Completed : JobOutcome
    data object Paused : JobOutcome
    data object Cancelled : JobOutcome
    data class WaitingNetwork(val message: String) : JobOutcome
    data class WaitingRateLimit(val retryAfterMs: Long, val message: String) : JobOutcome
    data class PausedBudget(val tokensUsed: Long, val budget: Long) : JobOutcome
    data class Failed(val message: String) : JobOutcome
}

interface TranslationStore {
    suspend fun reconcileInProgress(jobId: Long)
    suspend fun nextPendingChunk(jobId: Long): StoredChunk?
    suspend fun markChunkInProgress(chunkId: Long)
    suspend fun resetChunkToPending(chunkId: Long)
    suspend fun markChunkCompleted(jobId: Long, chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long)
    suspend fun markChunkCompletedAndProgress(
        jobId: Long,
        chunkId: Long,
        translatedText: String,
        inputTokens: Long,
        outputTokens: Long,
    ): JobProgress {
        markChunkCompleted(jobId, chunkId, translatedText, inputTokens, outputTokens)
        return currentProgress(jobId)
    }
    suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String)
    suspend fun failedChunkCount(jobId: Long): Int = 0
    suspend fun currentProgress(jobId: Long): JobProgress
    suspend fun stopSignal(jobId: Long): JobStatus?
    suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?)
}

class TranslationEngine(
    private val delayFn: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        const val DEFAULT_MAX_CONCURRENCY = 4
        private val RATE_LIMIT_DELAYS_MS = listOf(1000L, 2000L, 4000L)
        private val SERVER_RETRY_DELAYS_MS = listOf(500L, 1000L)
        private const val MAX_BAD_OUTPUT_RETRIES = 2
    }

    private sealed interface WorkerEvent {
        val chunkId: Long

        data class Completed(
            override val chunkId: Long,
            val tokensUsed: Long,
            val progress: JobProgress?,
        ) : WorkerEvent

        data class Terminal(
            override val chunkId: Long,
            val outcome: JobOutcome,
        ) : WorkerEvent

        data class Cancelled(
            override val chunkId: Long,
            val cause: CancellationException,
        ) : WorkerEvent
    }

    private class SharedRateLimitGate(
        private val delayFn: suspend (Long) -> Unit,
    ) {
        private val mutex = Mutex()
        private var consecutiveRateLimits = 0
        private var epoch = 0L
        private var cooldownJob: Deferred<Boolean>? = null

        suspend fun currentEpoch(): Long = mutex.withLock { epoch }

        suspend fun awaitIfCoolingDown() {
            val active = mutex.withLock { cooldownJob }
            active?.await()
        }

        suspend fun onRateLimit(scope: CoroutineScope, observedEpoch: Long): Boolean {
            val deferred: Deferred<Boolean> = mutex.withLock {
                val existing = cooldownJob
                if (existing != null) {
                    return@withLock existing
                }
                if (observedEpoch < epoch) {
                    return@withLock CompletableDeferred(true)
                }
                if (consecutiveRateLimits >= RATE_LIMIT_DELAYS_MS.size) {
                    return@withLock CompletableDeferred(false)
                }
                val delayMs = RATE_LIMIT_DELAYS_MS[consecutiveRateLimits]
                consecutiveRateLimits++
                val job = scope.async {
                    try {
                        delayFn(delayMs)
                        true
                    } finally {
                        withContext(NonCancellable) {
                            mutex.withLock {
                                epoch++
                                cooldownJob = null
                            }
                        }
                    }
                }
                cooldownJob = job
                job
            }
            return deferred.await()
        }

        suspend fun onSuccess() {
            mutex.withLock {
                consecutiveRateLimits = 0
            }
        }

        suspend fun cancelCooldown() {
            val active = mutex.withLock { cooldownJob }
            active?.cancel()
        }
    }

    suspend fun runJob(
        jobId: Long,
        client: ProviderClient,
        model: String,
        effort: Effort? = null,
        tokenBudget: Long? = null,
        store: TranslationStore,
        systemPrompt: String = Prompt.SYSTEM,
        glossary: List<GlossaryTerm> = emptyList(),
        styleNotes: String? = null,
        characters: List<GlossaryTerm> = emptyList(),
        examplePairs: List<GlossaryTerm> = emptyList(),
        onProgress: suspend (JobProgress) -> Unit = {},
        bookContext: BookContext? = null,
        maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
        customInstructions: String? = null,
    ): JobOutcome = coroutineScope {
        val concurrency = maxConcurrency.coerceAtLeast(1)
        val storeMutex = Mutex()
        val progressMutex = Mutex()
        val rateLimitGate = SharedRateLimitGate(delayFn)
        val stopping = AtomicBoolean(false)
        val glossaryIndex = if (glossary.isNotEmpty()) {
            Glossary.buildIndex(glossary)
        } else {
            null
        }
        val characterIndex = if (characters.isNotEmpty()) {
            Glossary.buildIndex(characters)
        } else {
            null
        }
        val examplePairIndex = if (examplePairs.isNotEmpty()) {
            SeriesRag.buildIndex(examplePairs)
        } else {
            null
        }

        // AC08: Reconcile chunks stranded IN_PROGRESS from previous crashed/killed runs
        storeMutex.withLock {
            store.reconcileInProgress(jobId)
        }

        var currentEffort: Effort? = effort
        var effortVerified = (effort == null)
        var completedChunksCount = 0
        var observedMaxChunkTokens = 0L
        var lastReportedDone = -1

        val activeJobs = mutableMapOf<Long, Job>()
        val inFlightChunks = mutableSetOf<Long>()
        val inFlightReservations = mutableMapOf<Long, Long>()
        val completions = Channel<WorkerEvent>(Channel.UNLIMITED)

        // Dedicated child scope for shared rate-limit cooldown jobs so graceful stop can cancel them
        // without cancelling the coordinator coroutine itself.
        val cooldownScope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))

        var terminalOutcome: JobOutcome? = null

        suspend fun reportProgress(progress: JobProgress) {
            progressMutex.withLock {
                if (progress.done >= lastReportedDone) {
                    lastReportedDone = progress.done
                    onProgress(progress)
                }
            }
        }

        fun requestStop(outcome: JobOutcome) {
            if (terminalOutcome == null) {
                terminalOutcome = outcome
            } else if (outcome == JobOutcome.Paused || outcome == JobOutcome.Cancelled) {
                terminalOutcome = outcome
            }
            stopping.set(true)
        }

        suspend fun handleEvent(event: WorkerEvent) {
            activeJobs.remove(event.chunkId)
            inFlightReservations.remove(event.chunkId)
            when (event) {
                is WorkerEvent.Completed -> {
                    completedChunksCount++
                    if (event.tokensUsed > observedMaxChunkTokens) {
                        observedMaxChunkTokens = event.tokensUsed
                    }
                    effortVerified = true
                    if (event.progress != null && !stopping.get()) {
                        reportProgress(event.progress)
                    }
                }
                is WorkerEvent.Terminal -> {
                    requestStop(event.outcome)
                }
                is WorkerEvent.Cancelled -> {
                    if (!stopping.get()) {
                        throw event.cause
                    }
                }
            }
        }

        suspend fun drainCompletedEvents() {
            while (true) {
                val next = completions.tryReceive().getOrNull() ?: break
                handleEvent(next)
            }
        }

        fun launchWorker(chunk: StoredChunk): Job = launch(workerDispatcher) {
            var badOutputRetries = 0
            var serverRetries = 0
            var attemptsThisRun = 0
            var chunkFinalized = false

            suspend fun resetChunkNonCancellable() {
                if (chunkFinalized) return
                chunkFinalized = true
                withContext(NonCancellable) {
                    storeMutex.withLock {
                        store.resetChunkToPending(chunk.id)
                        inFlightChunks.remove(chunk.id)
                    }
                }
            }

            suspend fun failChunkNonCancellable(message: String) {
                chunkFinalized = true
                withContext(NonCancellable) {
                    storeMutex.withLock {
                        store.markChunkFailed(chunk.id, chunk.attemptCount + attemptsThisRun, message)
                        inFlightChunks.remove(chunk.id)
                    }
                }
                completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.Failed(message)))
            }

            suspend fun cancelIfStopping(): Boolean {
                if (!stopping.get()) return false
                resetChunkNonCancellable()
                completions.trySend(WorkerEvent.Cancelled(chunk.id, CancellationException("Job stopping")))
                return true
            }

            try {
                val matchedGlossary = glossaryIndex?.matchTerms(chunk.sourceText).orEmpty()
                val matchedCharacters = characterIndex?.matchTerms(chunk.sourceText).orEmpty()
                val rankedPairs = examplePairIndex?.rankRelevantPairs(chunk.sourceText, topK = 5).orEmpty()
                val promptToSend = Prompt.systemPrompt(
                    glossary = matchedGlossary,
                    styleNotes = styleNotes,
                    basePrompt = systemPrompt,
                    characters = matchedCharacters,
                    examplePairs = rankedPairs,
                    bookContext = bookContext,
                    customInstructions = customInstructions,
                )
                chunkLoop@ while (true) {
                    currentCoroutineContext().ensureActive()

                    if (cancelIfStopping()) return@launch

                    val signal = storeMutex.withLock { store.stopSignal(jobId) }
                    when (signal) {
                        JobStatus.PAUSED -> {
                            resetChunkNonCancellable()
                            completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.Paused))
                            return@launch
                        }
                        JobStatus.CANCELLED -> {
                            resetChunkNonCancellable()
                            completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.Cancelled))
                            return@launch
                        }
                        else -> Unit
                    }

                    attemptsThisRun++
                    val attemptEffort = storeMutex.withLock { currentEffort }
                    val attemptEpoch = rateLimitGate.currentEpoch()

                    val translation = try {
                        try {
                            client.translate(
                                model = model,
                                system = promptToSend,
                                text = chunk.sourceText,
                                effort = attemptEffort,
                            )
                        } catch (e: ProviderError) {
                            throw e
                        } catch (e: java.io.IOException) {
                            throw ProviderError(null, "Falha de rede: ${e.message}", ErrorKind.NETWORK)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            throw ProviderError(null, e.message ?: "Erro inesperado", ErrorKind.OTHER)
                        }
                    } catch (e: ProviderError) {
                        if (cancelIfStopping()) return@launch
                        when (e.kind) {
                            ErrorKind.EFFORT_REJECTED -> {
                                if (attemptEffort != null) {
                                    storeMutex.withLock {
                                        if (currentEffort != null) {
                                            currentEffort = null
                                            store.onEffortDowngraded(jobId, null)
                                        }
                                        effortVerified = true
                                    }
                                    continue@chunkLoop
                                } else {
                                    resetChunkNonCancellable()
                                    completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.Failed(e.userMessage)))
                                    return@launch
                                }
                            }
                            ErrorKind.BAD_OUTPUT -> {
                                if (badOutputRetries < MAX_BAD_OUTPUT_RETRIES) {
                                    badOutputRetries++
                                    continue@chunkLoop
                                } else {
                                    failChunkNonCancellable(e.userMessage)
                                    return@launch
                                }
                            }
                            ErrorKind.SERVER -> {
                                if (serverRetries < SERVER_RETRY_DELAYS_MS.size) {
                                    val backoff = SERVER_RETRY_DELAYS_MS[serverRetries]
                                    serverRetries++
                                    delayFn(backoff)
                                    continue@chunkLoop
                                } else {
                                    failChunkNonCancellable(e.userMessage)
                                    return@launch
                                }
                            }
                            ErrorKind.RATE_LIMIT -> {
                                val shouldRetry = rateLimitGate.onRateLimit(cooldownScope, attemptEpoch)
                                if (shouldRetry) {
                                    continue@chunkLoop
                                } else {
                                    resetChunkNonCancellable()
                                    completions.trySend(
                                        WorkerEvent.Terminal(
                                            chunk.id,
                                            JobOutcome.WaitingRateLimit(retryAfterMs = RATE_LIMIT_DELAYS_MS.last(), message = e.userMessage),
                                        ),
                                    )
                                    return@launch
                                }
                            }
                            ErrorKind.NETWORK -> {
                                resetChunkNonCancellable()
                                completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.WaitingNetwork(e.userMessage)))
                                return@launch
                            }
                            ErrorKind.INVALID_KEY,
                            ErrorKind.SIGNED_OUT,
                            ErrorKind.PLAN_UNAVAILABLE,
                            ErrorKind.MODEL_UNAVAILABLE,
                            ErrorKind.REFUSED,
                            ErrorKind.OTHER,
                            -> {
                                resetChunkNonCancellable()
                                completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.Failed(e.userMessage)))
                                return@launch
                            }
                        }
                    }

                    // Validate and decode output according to Prompt format
                    try {
                        Prompt.decode(translation.text, chunk.blockCount)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: ProviderError) {
                        if (cancelIfStopping()) return@launch
                        if (e.kind == ErrorKind.BAD_OUTPUT && badOutputRetries < MAX_BAD_OUTPUT_RETRIES) {
                            badOutputRetries++
                            continue@chunkLoop
                        } else {
                            failChunkNonCancellable(e.userMessage)
                            return@launch
                        }
                    } catch (e: Exception) {
                        if (cancelIfStopping()) return@launch
                        val msg = "A resposta da IA veio fora do formato esperado: ${e.message}"
                        if (badOutputRetries < MAX_BAD_OUTPUT_RETRIES) {
                            badOutputRetries++
                            continue@chunkLoop
                        } else {
                            failChunkNonCancellable(msg)
                            return@launch
                        }
                    }

                    // Chunk succeeded
                    val inTokens = translation.inputTokens ?: 0L
                    val outTokens = translation.outputTokens ?: 0L
                    // The provider call is blocking: a stop requested meanwhile must not discard a result already paid for.
                    chunkFinalized = true
                    val parentActive = isActive
                    withContext(NonCancellable) {
                        storeMutex.withLock {
                            val updatedProgress = store.markChunkCompletedAndProgress(
                                jobId,
                                chunk.id,
                                translation.text,
                                inTokens,
                                outTokens,
                            )
                            inFlightChunks.remove(chunk.id)
                            val progress = if (parentActive && !stopping.get()) updatedProgress else null
                            completions.trySend(WorkerEvent.Completed(chunk.id, inTokens + outTokens, progress))
                        }
                    }
                    rateLimitGate.onSuccess()
                    break@chunkLoop
                }
            } catch (ce: CancellationException) {
                if (!chunkFinalized) {
                    resetChunkNonCancellable()
                    completions.trySend(WorkerEvent.Cancelled(chunk.id, ce))
                }
                throw ce
            }
        }

        try {
            while (terminalOutcome == null) {
                currentCoroutineContext().ensureActive()
                drainCompletedEvents()
                if (terminalOutcome != null) break

                when (storeMutex.withLock { store.stopSignal(jobId) }) {
                    JobStatus.PAUSED -> {
                        requestStop(JobOutcome.Paused)
                        break
                    }
                    JobStatus.CANCELLED -> {
                        requestStop(JobOutcome.Cancelled)
                        break
                    }
                    else -> Unit
                }

                // Pause new dispatches while a shared rate-limit cooldown is active.
                rateLimitGate.awaitIfCoolingDown()
                drainCompletedEvents()
                if (terminalOutcome != null) break

                // Compute allowed concurrency considering effort probe and token budget safety margin.
                var allowedConcurrency = concurrency
                if (!effortVerified) {
                    allowedConcurrency = 1
                }

                if (tokenBudget != null) {
                    val progress = storeMutex.withLock { store.currentProgress(jobId) }
                    if (progress.tokensUsed >= tokenBudget) {
                        requestStop(JobOutcome.PausedBudget(tokensUsed = progress.tokensUsed, budget = tokenBudget))
                        break
                    }
                    if (completedChunksCount == 0) {
                        // Calibrate real per-chunk token usage on the first chunk before fanning out.
                        allowedConcurrency = 1
                    } else {
                        val safetyMargin = observedMaxChunkTokens.coerceAtLeast(1L)
                        val reserved = inFlightReservations.values.sum()
                        val remaining = tokenBudget - (progress.tokensUsed + reserved)
                        if (remaining <= safetyMargin) {
                            // Throttle to serial near the ceiling so budget enforcement matches serial boundaries.
                            allowedConcurrency = 1
                        }
                    }
                }

                var dispatched = false
                if (activeJobs.size < allowedConcurrency) {
                    val chunk = storeMutex.withLock {
                        val next = store.nextPendingChunk(jobId) ?: return@withLock null
                        store.markChunkInProgress(next.id)
                        inFlightChunks.add(next.id)
                        next
                    }
                    if (chunk != null) {
                        if (tokenBudget != null) {
                            val reservation = maxOf(observedMaxChunkTokens, estimateTokensFromText(chunk.sourceText))
                            inFlightReservations[chunk.id] = reservation
                        }
                        activeJobs[chunk.id] = launchWorker(chunk)
                        dispatched = true
                    }
                }

                if (!dispatched) {
                    if (activeJobs.isEmpty()) {
                        val failedCount = storeMutex.withLock { store.failedChunkCount(jobId) }
                        if (failedCount > 0) {
                            return@coroutineScope JobOutcome.Failed(
                                "Tradução incompleta: $failedCount bloco(s) com falha restante(s).",
                            )
                        }
                        // No pending chunks left and no active workers -> job completed!
                        return@coroutineScope JobOutcome.Completed
                    }
                    val event = completions.receive()
                    handleEvent(event)
                }
            }

            // Graceful shutdown: stop new dispatches, cancel sleeping/waiting workers,
            // and wait for all in-flight workers to persist completed translations or reset to PENDING.
            stopping.set(true)
            rateLimitGate.cancelCooldown()
            val remainingJobs = activeJobs.values.toList()
            for (job in remainingJobs) {
                job.cancel()
            }
            for (job in remainingJobs) {
                job.join()
            }

            // If pausing due to budget, re-read final tokensUsed after in-flight completions persisted.
            val finalOutcome = when (val outcome = terminalOutcome) {
                is JobOutcome.PausedBudget -> {
                    val finalProgress = storeMutex.withLock { store.currentProgress(jobId) }
                    JobOutcome.PausedBudget(tokensUsed = finalProgress.tokensUsed, budget = outcome.budget)
                }
                null -> {
                    val failedCount = storeMutex.withLock { store.failedChunkCount(jobId) }
                    if (failedCount > 0) {
                        JobOutcome.Failed("Tradução incompleta: $failedCount bloco(s) com falha restante(s).")
                    } else {
                        JobOutcome.Completed
                    }
                }
                else -> outcome
            }

            // Respect PAUSED/CANCELLED stop signal if triggered while draining workers.
            val finalSignal = storeMutex.withLock { store.stopSignal(jobId) }
            return@coroutineScope when (finalSignal) {
                JobStatus.PAUSED -> JobOutcome.Paused
                JobStatus.CANCELLED -> JobOutcome.Cancelled
                else -> finalOutcome
            }
        } finally {
            stopping.set(true)
            cooldownScope.coroutineContext[Job]?.cancel()
            // Guarantee zero chunks remain IN_PROGRESS even under abrupt cancellation.
            withContext(NonCancellable) {
                val remaining = activeJobs.values.toList()
                for (job in remaining) {
                    job.cancel()
                }
                for (job in remaining) {
                    job.join()
                }
                storeMutex.withLock {
                    val stranded = inFlightChunks.toList()
                    for (chunkId in stranded) {
                        store.resetChunkToPending(chunkId)
                        inFlightChunks.remove(chunkId)
                    }
                }
            }
            completions.close()
        }
    }

    private fun estimateTokensFromText(sourceText: String): Long {
        // Conservative rough estimate (~2 chars per token accounting for input + output)
        return (sourceText.length / 2).toLong().coerceAtLeast(1L)
    }
}
