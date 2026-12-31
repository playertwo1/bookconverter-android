package io.github.playertwo1.bookconverter.core.translate

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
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
    val precedingContext: String? = null,
)

data class JobProgress(
    val done: Int,
    val total: Int,
    val tokensUsed: Long,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
)

typealias Effort = String

sealed interface JobOutcome {
    data object Completed : JobOutcome
    data object Paused : JobOutcome
    data object Cancelled : JobOutcome
    data class WaitingNetwork(val message: String) : JobOutcome
    data class WaitingRateLimit(val retryAfterMs: Long, val message: String) : JobOutcome
    data class PausedBudget(
        val tokensUsed: Long,
        val budget: Long,
        val costUsed: Double? = null,
        val costBudget: Double? = null,
        val currency: String? = null,
    ) : JobOutcome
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
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val maxConsecutiveChunkFailures: Int = DEFAULT_MAX_CONSECUTIVE_CHUNK_FAILURES,
) {
    companion object {
        const val DEFAULT_MAX_CONCURRENCY = 4
        const val DEFAULT_MAX_CONSECUTIVE_CHUNK_FAILURES = 10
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
            val inputTokens: Long = 0L,
            val outputTokens: Long = 0L,
        ) : WorkerEvent

        data class ChunkFailed(
            override val chunkId: Long,
            val message: String,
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

    private class SharedRequestPacer(
        private val intervalMs: Long,
        private val nowMs: () -> Long,
        private val delayFn: suspend (Long) -> Unit,
    ) {
        private val mutex = Mutex()
        private var nextSlotMs: Long = Long.MIN_VALUE

        suspend fun awaitTurn(shouldStop: () -> Boolean): Boolean {
            if (intervalMs <= 0L) return !shouldStop()
            currentCoroutineContext().ensureActive()
            if (shouldStop()) return false

            val waitMs = mutex.withLock {
                if (shouldStop()) return false
                val now = nowMs()
                val scheduledStart = if (nextSlotMs == Long.MIN_VALUE || now >= nextSlotMs) {
                    now
                } else {
                    nextSlotMs
                }
                nextSlotMs = scheduledStart + intervalMs
                scheduledStart - now
            }

            if (waitMs > 0L) {
                delayFn(waitMs)
            }
            currentCoroutineContext().ensureActive()
            return !shouldStop()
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
        requestIntervalMs: Long = 0L,
        customInstructions: String? = null,
        sampling: SamplingConfig = SamplingConfig(),
        monetaryBudget: MonetaryBudget? = null,
    ): JobOutcome = coroutineScope {
        val promptAssembler = TranslationPromptAssembler(
            glossary = glossary,
            characters = characters,
            examplePairs = examplePairs,
            styleNotes = styleNotes,
            bookContext = bookContext,
            customInstructions = customInstructions,
            basePrompt = systemPrompt,
        )
        JobExecution(
            scope = this,
            config = JobConfig(
                jobId = jobId,
                client = client,
                model = model,
                initialEffort = effort,
                initialSampling = sampling,
                tokenBudget = tokenBudget,
                monetaryBudget = monetaryBudget,
                store = store,
                promptAssembler = promptAssembler,
                onProgress = onProgress,
                concurrency = maxConcurrency.coerceAtLeast(1),
                pacingIntervalMs = requestIntervalMs.coerceAtLeast(0L),
            ),
        ).run()
    }

    private data class JobConfig(
        val jobId: Long,
        val client: ProviderClient,
        val model: String,
        val initialEffort: Effort?,
        val initialSampling: SamplingConfig,
        val tokenBudget: Long?,
        val monetaryBudget: MonetaryBudget?,
        val store: TranslationStore,
        val promptAssembler: TranslationPromptAssembler,
        val onProgress: suspend (JobProgress) -> Unit,
        val concurrency: Int,
        val pacingIntervalMs: Long,
    )

    private enum class AttemptResult {
        CONTINUE,
        DONE,
    }

    private inner class JobExecution(
        private val scope: CoroutineScope,
        private val config: JobConfig,
    ) {
        private val jobId get() = config.jobId
        private val client get() = config.client
        private val model get() = config.model
        private val tokenBudget get() = config.tokenBudget
        private val monetaryBudget get() = config.monetaryBudget
        private val store get() = config.store
        private val promptAssembler get() = config.promptAssembler
        private val onProgress get() = config.onProgress
        private val concurrency get() = config.concurrency
        private val pacingIntervalMs get() = config.pacingIntervalMs

        private val storeMutex = Mutex()
        private val progressMutex = Mutex()
        private val rateLimitGate = SharedRateLimitGate(delayFn)
        private val requestPacer = SharedRequestPacer(pacingIntervalMs, nowMs, delayFn)
        private val stopping = AtomicBoolean(false)

        private var currentEffort: Effort? = config.initialEffort
        private var effortVerified = (config.initialEffort == null)
        private var currentSampling: SamplingConfig = config.initialSampling
        private var samplingVerified = config.initialSampling.isEmpty
        private var completedChunksCount = 0
        private var failedChunksThisRun = 0
        private var consecutiveChunkFailures = 0
        private var observedMaxChunkTokens = 0L
        private var observedMaxChunkCost = 0.0
        private var lastReportedDone = -1

        private val activeJobs = mutableMapOf<Long, Job>()
        private val inFlightChunks = mutableSetOf<Long>()
        private val inFlightReservations = mutableMapOf<Long, Long>()
        private val inFlightCostReservations = mutableMapOf<Long, Double>()
        private val completions = Channel<WorkerEvent>(Channel.UNLIMITED)

        // Dedicated child scope for shared rate-limit cooldown jobs so graceful stop can cancel them
        // without cancelling the coordinator coroutine itself.
        private val cooldownScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        private var terminalOutcome: JobOutcome? = null

        suspend fun run(): JobOutcome {
            // AC08: Reconcile chunks stranded IN_PROGRESS from previous crashed/killed runs
            storeMutex.withLock { store.reconcileInProgress(jobId) }

            try {
                val completedEarly = runDispatchLoop()
                if (completedEarly != null) return completedEarly

                drainActiveWorkers()
                return resolveFinalOutcome()
            } finally {
                cleanupOnExit()
            }
        }

        private suspend fun runDispatchLoop(): JobOutcome? {
            var earlyOutcome: JobOutcome? = null
            while (terminalOutcome == null && earlyOutcome == null) {
                earlyOutcome = runSingleDispatchIteration()
            }
            return earlyOutcome
        }

        private suspend fun runSingleDispatchIteration(): JobOutcome? {
            currentCoroutineContext().ensureActive()
            drainCompletedEvents()
            if (terminalOutcome != null || checkCoordinatorStopSignal()) return null

            // Pause new dispatches while a shared rate-limit cooldown is active.
            rateLimitGate.awaitIfCoolingDown()
            drainCompletedEvents()
            val allowedConcurrency = if (terminalOutcome == null) computeAllowedConcurrency() else null
            return if (allowedConcurrency != null && !tryDispatchNextChunk(allowedConcurrency)) {
                if (activeJobs.isEmpty()) {
                    checkAllDoneOutcome()
                } else {
                    handleEvent(completions.receive())
                    null
                }
            } else {
                null
            }
        }

        private suspend fun checkCoordinatorStopSignal(): Boolean = when (storeMutex.withLock { store.stopSignal(jobId) }) {
            JobStatus.PAUSED -> {
                requestStop(JobOutcome.Paused)
                true
            }
            JobStatus.CANCELLED -> {
                requestStop(JobOutcome.Cancelled)
                true
            }
            else -> false
        }

        private suspend fun computeAllowedConcurrency(): Int? {
            var allowedConcurrency = concurrency
            if (!effortVerified || !samplingVerified) {
                allowedConcurrency = 1
            }
            val budget = tokenBudget
            val moneyBudget = monetaryBudget
            if (budget == null && moneyBudget == null) return allowedConcurrency

            val progress = storeMutex.withLock { store.currentProgress(jobId) }
            if (budget != null && progress.tokensUsed >= budget) {
                requestStop(JobOutcome.PausedBudget(tokensUsed = progress.tokensUsed, budget = budget))
                return null
            }
            if (moneyBudget != null) {
                val currentCost = moneyBudget.costOf(progress.inputTokens, progress.outputTokens)
                if (currentCost >= moneyBudget.maxCost) {
                    requestStop(
                        JobOutcome.PausedBudget(
                            tokensUsed = progress.tokensUsed,
                            budget = budget ?: 0L,
                            costUsed = currentCost,
                            costBudget = moneyBudget.maxCost,
                            currency = moneyBudget.currency,
                        ),
                    )
                    return null
                }
            }
            if (completedChunksCount == 0) {
                // Calibrate real per-chunk usage on the first chunk before fanning out.
                allowedConcurrency = 1
            } else {
                if (budget != null) {
                    val safetyMargin = observedMaxChunkTokens.coerceAtLeast(1L)
                    val reserved = inFlightReservations.values.sum()
                    val remaining = budget - (progress.tokensUsed + reserved)
                    if (remaining <= safetyMargin) {
                        allowedConcurrency = 1
                    }
                }
                if (moneyBudget != null) {
                    val currentCost = moneyBudget.costOf(progress.inputTokens, progress.outputTokens)
                    val safetyMargin = maxOf(observedMaxChunkCost, 1e-9)
                    val reserved = inFlightCostReservations.values.sum()
                    val remaining = moneyBudget.maxCost - (currentCost + reserved)
                    if (remaining <= safetyMargin) {
                        allowedConcurrency = 1
                    }
                }
            }
            return allowedConcurrency
        }

        private suspend fun tryDispatchNextChunk(allowedConcurrency: Int): Boolean {
            if (activeJobs.size >= allowedConcurrency) return false
            val chunk = storeMutex.withLock {
                val next = store.nextPendingChunk(jobId) ?: return@withLock null
                store.markChunkInProgress(next.id)
                inFlightChunks.add(next.id)
                next
            } ?: return false

            if (tokenBudget != null) {
                val reservation = maxOf(observedMaxChunkTokens, estimateTokensFromText(chunk.sourceText))
                inFlightReservations[chunk.id] = reservation
            }
            val moneyBudget = monetaryBudget
            if (moneyBudget != null) {
                val estTokens = estimateTokensFromText(chunk.sourceText)
                val estCost = moneyBudget.costOf(estTokens / 2, estTokens - estTokens / 2)
                inFlightCostReservations[chunk.id] = maxOf(observedMaxChunkCost, estCost)
            }
            activeJobs[chunk.id] = launchWorker(chunk)
            return true
        }

        private suspend fun checkAllDoneOutcome(): JobOutcome {
            val failedCount = maxOf(
                storeMutex.withLock { store.failedChunkCount(jobId) },
                failedChunksThisRun,
            )
            return if (failedCount > 0) {
                JobOutcome.Failed("Tradução incompleta: $failedCount bloco(s) com falha restante(s).")
            } else {
                JobOutcome.Completed
            }
        }

        private suspend fun drainActiveWorkers() {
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
        }

        private suspend fun resolveFinalOutcome(): JobOutcome {
            // If pausing due to budget, re-read final usage after in-flight completions persisted.
            val finalOutcome = when (val outcome = terminalOutcome) {
                is JobOutcome.PausedBudget -> {
                    val finalProgress = storeMutex.withLock { store.currentProgress(jobId) }
                    val finalCost = monetaryBudget?.costOf(finalProgress.inputTokens, finalProgress.outputTokens)
                    outcome.copy(
                        tokensUsed = finalProgress.tokensUsed,
                        costUsed = if (outcome.costBudget != null) finalCost else outcome.costUsed,
                    )
                }
                null -> checkAllDoneOutcome()
                else -> outcome
            }

            // Respect PAUSED/CANCELLED stop signal if triggered while draining workers.
            return when (storeMutex.withLock { store.stopSignal(jobId) }) {
                JobStatus.PAUSED -> JobOutcome.Paused
                JobStatus.CANCELLED -> JobOutcome.Cancelled
                else -> finalOutcome
            }
        }

        private suspend fun cleanupOnExit() {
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

        private suspend fun reportProgress(progress: JobProgress) {
            progressMutex.withLock {
                if (progress.done >= lastReportedDone) {
                    lastReportedDone = progress.done
                    onProgress(progress)
                }
            }
        }

        private fun requestStop(outcome: JobOutcome) {
            if (terminalOutcome == null || outcome == JobOutcome.Paused || outcome == JobOutcome.Cancelled) {
                terminalOutcome = outcome
            }
            stopping.set(true)
        }

        private suspend fun handleEvent(event: WorkerEvent) {
            activeJobs.remove(event.chunkId)
            inFlightReservations.remove(event.chunkId)
            inFlightCostReservations.remove(event.chunkId)
            when (event) {
                is WorkerEvent.Completed -> {
                    completedChunksCount++
                    consecutiveChunkFailures = 0
                    if (event.tokensUsed > observedMaxChunkTokens) {
                        observedMaxChunkTokens = event.tokensUsed
                    }
                    val moneyBudget = monetaryBudget
                    if (moneyBudget != null) {
                        val chunkCost = moneyBudget.costOf(event.inputTokens, event.outputTokens)
                        if (chunkCost > observedMaxChunkCost) {
                            observedMaxChunkCost = chunkCost
                        }
                    }
                    effortVerified = true
                    samplingVerified = true
                    if (event.progress != null && !stopping.get()) {
                        reportProgress(event.progress)
                    }
                }
                is WorkerEvent.ChunkFailed -> {
                    failedChunksThisRun++
                    consecutiveChunkFailures++
                    val circuitBreakerLimit = maxConsecutiveChunkFailures.coerceAtLeast(1)
                    if (consecutiveChunkFailures >= circuitBreakerLimit) {
                        requestStop(
                            JobOutcome.Failed(
                                "Muitos blocos falharam em sequência ($consecutiveChunkFailures): ${event.message}",
                            ),
                        )
                    }
                }
                is WorkerEvent.Terminal -> requestStop(event.outcome)
                is WorkerEvent.Cancelled -> {
                    if (!stopping.get()) throw event.cause
                }
            }
        }

        private suspend fun drainCompletedEvents() {
            while (true) {
                val next = completions.tryReceive().getOrNull() ?: break
                handleEvent(next)
            }
        }

        private fun launchWorker(chunk: StoredChunk): Job = scope.launch(workerDispatcher) {
            ChunkWorker(chunk).run(this)
        }

        private inner class ChunkWorker(
            private val chunk: StoredChunk,
        ) {
            private var badOutputRetries = 0
            private var serverRetries = 0
            private var attemptsThisRun = 0
            private var chunkFinalized = false

            suspend fun run(workerScope: CoroutineScope) {
                try {
                    val promptToSend = promptAssembler.systemPromptFor(
                        sourceText = chunk.sourceText,
                        precedingContext = chunk.precedingContext,
                    )
                    while (runAttempt(workerScope, promptToSend) == AttemptResult.CONTINUE) {
                        // Retry loop driven by runAttempt result.
                    }
                } catch (ce: CancellationException) {
                    if (!chunkFinalized) {
                        resetChunkNonCancellable()
                        completions.trySend(WorkerEvent.Cancelled(chunk.id, ce))
                    }
                    throw ce
                }
            }

            private suspend fun runAttempt(
                workerScope: CoroutineScope,
                promptToSend: String,
            ): AttemptResult {
                currentCoroutineContext().ensureActive()
                if (!prepareForRequest()) return AttemptResult.DONE

                attemptsThisRun++
                val (attemptEffort, attemptSampling) = storeMutex.withLock { currentEffort to currentSampling }
                val attemptEpoch = rateLimitGate.currentEpoch()

                val translation = try {
                    invokeTranslate(promptToSend, chunk.sourceText, attemptEffort, attemptSampling)
                } catch (e: ProviderError) {
                    return handleProviderError(e, attemptEffort, attemptSampling, attemptEpoch)
                }

                val decodeFailure = validateTranslationOutput(translation.text, chunk.blockCount)
                if (decodeFailure != null) {
                    return handleDecodeFailure(decodeFailure)
                }

                // Chunk succeeded: a stop requested meanwhile must not discard a result already paid for.
                chunkFinalized = true
                persistChunkCompletion(chunk.id, translation, workerScope.isActive)
                rateLimitGate.onSuccess()
                return AttemptResult.DONE
            }

            private suspend fun prepareForRequest(): Boolean {
                if (cancelIfStopping() || emitStopSignalIfPresent()) return false
                if (!requestPacer.awaitTurn { stopping.get() }) {
                    resetChunkNonCancellable()
                    completions.trySend(WorkerEvent.Cancelled(chunk.id, CancellationException("Job stopping")))
                    return false
                }
                return !(pacingIntervalMs > 0L && emitStopSignalIfPresent())
            }

            private suspend fun handleDecodeFailure(decodeFailure: DecodeFailure): AttemptResult {
                if (cancelIfStopping()) return AttemptResult.DONE
                if (decodeFailure.retryable && badOutputRetries < MAX_BAD_OUTPUT_RETRIES) {
                    badOutputRetries++
                    return AttemptResult.CONTINUE
                }
                failChunkNonCancellable(decodeFailure.message)
                return AttemptResult.DONE
            }

            private suspend fun handleProviderError(
                error: ProviderError,
                attemptEffort: Effort?,
                attemptSampling: SamplingConfig,
                attemptEpoch: Long,
            ): AttemptResult {
                if (cancelIfStopping()) return AttemptResult.DONE
                return when (error.kind) {
                    ErrorKind.EFFORT_REJECTED -> handleEffortRejected(error, attemptEffort)
                    ErrorKind.SAMPLING_REJECTED -> handleSamplingRejected(error, attemptSampling)
                    ErrorKind.BAD_OUTPUT -> handleBadOutputError(error)
                    ErrorKind.SERVER -> handleServerError(error)
                    ErrorKind.RATE_LIMIT -> handleRateLimitError(error, attemptEpoch)
                    ErrorKind.NETWORK -> {
                        resetChunkNonCancellable()
                        completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.WaitingNetwork(error.userMessage)))
                        AttemptResult.DONE
                    }
                    ErrorKind.REFUSED -> {
                        failChunkNonCancellable(error.userMessage)
                        AttemptResult.DONE
                    }
                    ErrorKind.INVALID_KEY,
                    ErrorKind.SIGNED_OUT,
                    ErrorKind.PLAN_UNAVAILABLE,
                    ErrorKind.MODEL_UNAVAILABLE,
                    ErrorKind.OTHER,
                    -> {
                        resetChunkNonCancellable()
                        completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.Failed(error.userMessage)))
                        AttemptResult.DONE
                    }
                }
            }

            private suspend fun handleEffortRejected(error: ProviderError, attemptEffort: Effort?): AttemptResult {
                if (attemptEffort != null) {
                    downgradeEffort()
                    return AttemptResult.CONTINUE
                }
                resetChunkNonCancellable()
                completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.Failed(error.userMessage)))
                return AttemptResult.DONE
            }

            private suspend fun handleSamplingRejected(
                error: ProviderError,
                attemptSampling: SamplingConfig,
            ): AttemptResult {
                if (!attemptSampling.isEmpty) {
                    dropSampling()
                    return AttemptResult.CONTINUE
                }
                resetChunkNonCancellable()
                completions.trySend(WorkerEvent.Terminal(chunk.id, JobOutcome.Failed(error.userMessage)))
                return AttemptResult.DONE
            }

            private suspend fun handleBadOutputError(error: ProviderError): AttemptResult {
                if (badOutputRetries < MAX_BAD_OUTPUT_RETRIES) {
                    badOutputRetries++
                    return AttemptResult.CONTINUE
                }
                failChunkNonCancellable(error.userMessage)
                return AttemptResult.DONE
            }

            private suspend fun handleServerError(error: ProviderError): AttemptResult {
                if (serverRetries < SERVER_RETRY_DELAYS_MS.size) {
                    val backoff = SERVER_RETRY_DELAYS_MS[serverRetries++]
                    delayFn(backoff)
                    return AttemptResult.CONTINUE
                }
                failChunkNonCancellable(error.userMessage)
                return AttemptResult.DONE
            }

            private suspend fun handleRateLimitError(error: ProviderError, attemptEpoch: Long): AttemptResult {
                if (rateLimitGate.onRateLimit(cooldownScope, attemptEpoch)) {
                    return AttemptResult.CONTINUE
                }
                resetChunkNonCancellable()
                completions.trySend(
                    WorkerEvent.Terminal(
                        chunk.id,
                        JobOutcome.WaitingRateLimit(retryAfterMs = RATE_LIMIT_DELAYS_MS.last(), message = error.userMessage),
                    ),
                )
                return AttemptResult.DONE
            }

            private suspend fun resetChunkNonCancellable() {
                if (chunkFinalized) return
                chunkFinalized = true
                withContext(NonCancellable) {
                    storeMutex.withLock {
                        store.resetChunkToPending(chunk.id)
                        inFlightChunks.remove(chunk.id)
                    }
                }
            }

            private suspend fun failChunkNonCancellable(message: String) {
                chunkFinalized = true
                withContext(NonCancellable) {
                    storeMutex.withLock {
                        store.markChunkFailed(chunk.id, chunk.attemptCount + attemptsThisRun, message)
                        inFlightChunks.remove(chunk.id)
                    }
                }
                completions.trySend(WorkerEvent.ChunkFailed(chunk.id, message))
            }

            private suspend fun cancelIfStopping(): Boolean {
                if (!stopping.get()) return false
                resetChunkNonCancellable()
                completions.trySend(WorkerEvent.Cancelled(chunk.id, CancellationException("Job stopping")))
                return true
            }

            private suspend fun emitStopSignalIfPresent(): Boolean {
                val outcome = when (storeMutex.withLock { store.stopSignal(jobId) }) {
                    JobStatus.PAUSED -> JobOutcome.Paused
                    JobStatus.CANCELLED -> JobOutcome.Cancelled
                    else -> null
                } ?: return false
                resetChunkNonCancellable()
                completions.trySend(WorkerEvent.Terminal(chunk.id, outcome))
                return true
            }
        }

        private fun invokeTranslate(
            promptToSend: String,
            sourceText: String,
            attemptEffort: Effort?,
            attemptSampling: SamplingConfig,
        ) = runCatching {
            client.translate(
                model = model,
                system = promptToSend,
                text = sourceText,
                effort = attemptEffort,
                sampling = attemptSampling,
            )
        }.getOrElse { error ->
            when (error) {
                is CancellationException, is ProviderError -> throw error
                is java.io.IOException -> throw ProviderError(null, "Falha de rede: ${error.message}", ErrorKind.NETWORK).apply {
                    initCause(error)
                }
                else -> throw ProviderError(null, error.message ?: "Erro inesperado", ErrorKind.OTHER).apply {
                    initCause(error)
                }
            }
        }

        private suspend fun downgradeEffort() {
            storeMutex.withLock {
                if (currentEffort != null) {
                    currentEffort = null
                    store.onEffortDowngraded(jobId, null)
                }
                effortVerified = true
            }
        }

        private suspend fun dropSampling() {
            storeMutex.withLock {
                if (!currentSampling.isEmpty) {
                    currentSampling = SamplingConfig()
                }
                samplingVerified = true
            }
        }

        private fun validateTranslationOutput(translatedText: String, blockCount: Int): DecodeFailure? = runCatching {
            Prompt.decode(translatedText, blockCount)
        }.fold(
            onSuccess = { null },
            onFailure = { error ->
                when (error) {
                    is CancellationException -> throw error
                    is ProviderError -> DecodeFailure(error.userMessage, retryable = error.kind == ErrorKind.BAD_OUTPUT)
                    else -> DecodeFailure("A resposta da IA veio fora do formato esperado: ${error.message}", retryable = true)
                }
            },
        )

        private suspend fun persistChunkCompletion(
            chunkId: Long,
            translation: io.github.playertwo1.bookconverter.core.provider.Translation,
            parentActive: Boolean,
        ) {
            val inTokens = translation.inputTokens ?: 0L
            val outTokens = translation.outputTokens ?: 0L
            withContext(NonCancellable) {
                storeMutex.withLock {
                    val updatedProgress = store.markChunkCompletedAndProgress(
                        jobId,
                        chunkId,
                        translation.text,
                        inTokens,
                        outTokens,
                    )
                    inFlightChunks.remove(chunkId)
                    val progress = if (parentActive && !stopping.get()) updatedProgress else null
                    completions.trySend(
                        WorkerEvent.Completed(
                            chunkId = chunkId,
                            tokensUsed = inTokens + outTokens,
                            progress = progress,
                            inputTokens = inTokens,
                            outputTokens = outTokens,
                        ),
                    )
                }
            }
        }
    }

    private data class DecodeFailure(val message: String, val retryable: Boolean)

    private fun estimateTokensFromText(sourceText: String): Long {
        // Conservative rough estimate (~2 chars per token accounting for input + output)
        return (sourceText.length / 2).toLong().coerceAtLeast(1L)
    }
}
