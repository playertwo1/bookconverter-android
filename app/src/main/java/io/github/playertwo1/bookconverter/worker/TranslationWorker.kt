package io.github.playertwo1.bookconverter.worker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import io.github.playertwo1.bookconverter.core.provider.BatchItemResult
import io.github.playertwo1.bookconverter.core.provider.BatchJobState
import io.github.playertwo1.bookconverter.core.provider.BatchProviderClient
import io.github.playertwo1.bookconverter.core.provider.BatchRequestItem
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.batchProviderClient
import io.github.playertwo1.bookconverter.core.translate.BookContext
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_PRICING_CURRENCY
import io.github.playertwo1.bookconverter.core.translate.Effort
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.IndexedSourceChunk
import io.github.playertwo1.bookconverter.core.translate.JobOutcome
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.core.translate.MonetaryBudget
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationPromptAssembler
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import io.github.playertwo1.bookconverter.core.translate.clampSlidingWindowParagraphs
import io.github.playertwo1.bookconverter.core.translate.collectPrecedingParagraphsFromReverseChunks
import io.github.playertwo1.bookconverter.core.translate.computePrecedingContextsById
import io.github.playertwo1.bookconverter.core.translate.extractParagraphsFromEncodedSource
import io.github.playertwo1.bookconverter.core.translate.formatMoney
import io.github.playertwo1.bookconverter.core.translate.formatPrecedingContext
import io.github.playertwo1.bookconverter.core.translate.normalizeCurrencyCode
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.BatchApplySummary
import io.github.playertwo1.bookconverter.data.BatchChunkCompletion
import io.github.playertwo1.bookconverter.data.BatchChunkFailure
import io.github.playertwo1.bookconverter.data.BatchChunkMeta
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.ProviderTuning
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationDao
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.TranslationJobContextLoader
import io.github.playertwo1.bookconverter.data.tuning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import io.github.playertwo1.bookconverter.core.translate.JobStatus as CoreJobStatus

enum class RunResult { DONE, BUSY, WAIT_NETWORK, WAIT_BATCH }

internal enum class BatchRunResult {
    DONE,
    RETRY,
    WAIT_NETWORK,
}

/**
 * Runs the translation queue from the persisted checkpoints. Hosted by [TranslationService] (normal path) or
 * [TranslationWorker] (recovery path); the process-wide lock keeps a single executor between them.
 */
class TranslationRunner(private val applicationContext: Context) {

    private val notificationManager =
        applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** True once this run has saved at least one block. */
    @Volatile
    var progressed = false
        private set

    suspend fun run(): RunResult = runExclusive()

    internal suspend fun runExclusive(onLockAcquired: (suspend () -> Unit)? = null): RunResult = runWithLock(onLockAcquired = onLockAcquired) {
        // Keeps the CPU awake with the screen off. The timeout is renewed per block, so a hung run cannot hold it.
        val wakeLock = (applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bookconverter:translation")
            .apply { setReferenceCounted(false) }
        var currentJobId: Long? = null
        try {
            runQueue(wakeLock) { currentJobId = it }
        } catch (ce: CancellationException) {
            // Stopped by the system: show the job as waiting instead of RUNNING without an executor.
            withContext(NonCancellable) {
                currentJobId?.let {
                    AppDatabase.get(applicationContext).translations()
                        .updateStatusIfRunning(it, JobStatus.QUEUED, INTERRUPTED_REASON, System.currentTimeMillis())
                }
            }
            throw ce
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private suspend fun runQueue(wakeLock: PowerManager.WakeLock, onJob: (Long) -> Unit): RunResult {
        val db = AppDatabase.get(applicationContext)
        val dao = db.translations()

        createNotificationChannel()

        val providerSettings = ProviderSettings(applicationContext)
        val engine = TranslationEngine()
        var keepNotificationOnExit = false
        var lastDeferredBatchNotification: Notification? = null
        var notificationOverwrittenAfterDeferredBatch = false

        try {
            val result = runQueuePass(
                nextRunnableJob = { excludedIds -> dao.nextRunnableJobExcluding(excludedIds) },
                loadFreshJob = { jobId -> dao.jobById(jobId) },
                onJobSelected = { job ->
                    wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
                    onJob(job.id)
                },
                runBatchJob = { freshJob ->
                    val book = db.books().byId(freshJob.bookId)
                    val bookTitle = book?.title ?: "Livro"
                    runBatchJob(
                        job = freshJob,
                        settings = providerSettings,
                        dao = dao,
                        bookTitle = bookTitle,
                        db = db,
                        onDeferredNotification = { notif ->
                            lastDeferredBatchNotification = notif
                            notificationOverwrittenAfterDeferredBatch = false
                        },
                        onNonDeferredNotification = {
                            notificationOverwrittenAfterDeferredBatch = true
                        },
                    )
                },
                runSyncJob = { job ->
                    val book = db.books().byId(job.bookId)
                    val bookTitle = book?.title ?: "Livro"

                    // Update notification for current job
                    val currentNotif = buildNotification(bookTitle, job.blockDone, job.blockTotal, job.id)
                    notificationManager.notify(NOTIFICATION_ID, currentNotif)
                    notificationOverwrittenAfterDeferredBatch = true

                    val provider = try {
                        Provider.valueOf(job.provider)
                    } catch (e: IllegalArgumentException) {
                        null
                    }

                    val client: ProviderClient? = if (provider != null) {
                        clientForTests?.invoke(provider) ?: try {
                            providerSettings.client(provider)
                        } catch (e: Exception) {
                            null
                        }
                    } else {
                        null
                    }

                    if (client == null) {
                        val now = System.currentTimeMillis()
                        val errorMsg = if (provider == null) {
                            "Provedor desconhecido: ${job.provider}"
                        } else {
                            "Credencial ausente ou expirada para ${provider.name}. Configure em Ajustes."
                        }
                        dao.updateJobStatus(job.id, JobStatus.FAILED, errorMsg, now)
                        return@runQueuePass null
                    }

                    val runTime = System.currentTimeMillis()
                    dao.updateJobStatus(job.id, JobStatus.RUNNING, null, runTime)

                    val jobContext = TranslationJobContextLoader.load(
                        job = job,
                        db = db,
                        preloadedBook = book,
                    )
                    val cacheContext = jobContext.toCacheContext()
                    val activePrecedingContexts = ConcurrentHashMap<Long, String>()

                    val store = object : TranslationStore {
                        override suspend fun reconcileInProgress(jobId: Long) {
                            dao.reconcileInProgressAndSyncJob(jobId, System.currentTimeMillis())
                        }

                        override suspend fun nextPendingChunk(jobId: Long): StoredChunk? {
                            val chunk = dao.nextPendingChunk(jobId) ?: return null
                            val precedingContext = if (job.useSlidingWindowContext) {
                                resolvePrecedingContextForChunk(
                                    dao = dao,
                                    jobId = job.id,
                                    chunkIndex = chunk.chunkIndex,
                                    spineIndex = chunk.spineIndex,
                                    paragraphLimit = job.slidingWindowParagraphLimit,
                                )
                            } else {
                                null
                            }
                            if (precedingContext != null) {
                                activePrecedingContexts[chunk.id] = precedingContext
                            } else {
                                activePrecedingContexts.remove(chunk.id)
                            }
                            return StoredChunk(
                                id = chunk.id,
                                chunkIndex = chunk.chunkIndex,
                                blockCount = chunk.blockCount,
                                sourceText = chunk.sourceText,
                                attemptCount = chunk.attemptCount,
                                precedingContext = precedingContext,
                            )
                        }

                        override suspend fun markChunkInProgress(chunkId: Long) {
                            dao.markChunkInProgress(chunkId, System.currentTimeMillis())
                        }

                        override suspend fun resetChunkToPending(chunkId: Long) {
                            activePrecedingContexts.remove(chunkId)
                            dao.resetChunkToPending(chunkId, System.currentTimeMillis())
                        }

                        override suspend fun markChunkCompleted(
                            jobId: Long,
                            chunkId: Long,
                            translatedText: String,
                            inputTokens: Long,
                            outputTokens: Long,
                        ) {
                            val precedingContext = activePrecedingContexts.remove(chunkId)
                            dao.markChunkCompletedAndSyncJob(
                                jobId = jobId,
                                chunkId = chunkId,
                                translatedText = translatedText,
                                inputTokens = inputTokens,
                                outputTokens = outputTokens,
                                updatedAt = System.currentTimeMillis(),
                                cacheContext = cacheContext,
                                precedingContext = precedingContext,
                            )
                        }

                        override suspend fun markChunkCompletedAndProgress(
                            jobId: Long,
                            chunkId: Long,
                            translatedText: String,
                            inputTokens: Long,
                            outputTokens: Long,
                        ): JobProgress {
                            val precedingContext = activePrecedingContexts.remove(chunkId)
                            val currentJob = dao.markChunkCompletedAndGetJob(
                                jobId = jobId,
                                chunkId = chunkId,
                                translatedText = translatedText,
                                inputTokens = inputTokens,
                                outputTokens = outputTokens,
                                updatedAt = System.currentTimeMillis(),
                                cacheContext = cacheContext,
                                precedingContext = precedingContext,
                            )
                            return if (currentJob != null) {
                                JobProgress(
                                    done = currentJob.blockDone,
                                    total = currentJob.blockTotal,
                                    tokensUsed = currentJob.inputTokens + currentJob.outputTokens,
                                    inputTokens = currentJob.inputTokens,
                                    outputTokens = currentJob.outputTokens,
                                )
                            } else {
                                JobProgress(0, 0, 0)
                            }
                        }

                        override suspend fun markChunkFailed(
                            chunkId: Long,
                            attemptCount: Int,
                            errorMessage: String,
                        ) {
                            activePrecedingContexts.remove(chunkId)
                            dao.markChunkFailed(
                                chunkId = chunkId,
                                attemptCount = attemptCount,
                                errorMessage = errorMessage,
                                updatedAt = System.currentTimeMillis(),
                            )
                        }

                        override suspend fun failedChunkCount(jobId: Long): Int = dao.countChunksByStatus(jobId, ChunkStatus.FAILED)

                        override suspend fun currentProgress(jobId: Long): JobProgress {
                            val currentJob = dao.jobById(jobId)
                            return if (currentJob != null) {
                                JobProgress(
                                    done = currentJob.blockDone,
                                    total = currentJob.blockTotal,
                                    tokensUsed = currentJob.inputTokens + currentJob.outputTokens,
                                    inputTokens = currentJob.inputTokens,
                                    outputTokens = currentJob.outputTokens,
                                )
                            } else {
                                JobProgress(0, 0, 0)
                            }
                        }

                        override suspend fun stopSignal(jobId: Long): CoreJobStatus? {
                            val currentJob = dao.jobById(jobId) ?: return null
                            return when (currentJob.status) {
                                JobStatus.PAUSED -> CoreJobStatus.PAUSED
                                JobStatus.CANCELLED -> CoreJobStatus.CANCELLED
                                else -> null
                            }
                        }

                        override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) {
                            dao.updateJobEffort(jobId, newEffort, System.currentTimeMillis())
                            if (provider != null && job.effort != null) {
                                providerSettings.rejectEffort(provider, job.modelId, job.effort)
                            }
                        }
                    }

                    val progressMutex = Mutex()
                    var maxDoneNotified = job.blockDone
                    val executionTuning = resolveSyncExecutionTuning(provider?.let(providerSettings::tuning))
                    val monetaryBudget = TranslationWorker.resolveMonetaryBudget(job)

                    val outcome = try {
                        engine.runJob(
                            jobId = job.id,
                            client = client,
                            model = job.modelId,
                            effort = job.effort,
                            tokenBudget = job.tokenBudget,
                            sampling = io.github.playertwo1.bookconverter.core.provider.SamplingConfig(
                                temperature = job.temperature,
                                topP = job.topP,
                            ),
                            store = store,
                            glossary = jobContext.glossary,
                            styleNotes = jobContext.styleNotes,
                            characters = jobContext.characters,
                            examplePairs = jobContext.examplePairs,
                            onProgress = { progress ->
                                progressMutex.withLock {
                                    progressed = true
                                    wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
                                    if (progress.done >= maxDoneNotified) {
                                        maxDoneNotified = progress.done
                                        val notif = buildNotification(bookTitle, progress.done, progress.total, job.id)
                                        notificationManager.notify(NOTIFICATION_ID, notif)
                                        notificationOverwrittenAfterDeferredBatch = true
                                    }
                                }
                            },
                            bookContext = jobContext.bookContext,
                            maxConcurrency = executionTuning.maxConcurrency,
                            requestIntervalMs = executionTuning.requestIntervalMs,
                            customInstructions = jobContext.customInstructions,
                            monetaryBudget = monetaryBudget,
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        JobOutcome.Failed(e.message ?: "Erro inesperado na tradução")
                    }

                    val outcomeTime = System.currentTimeMillis()
                    when (outcome) {
                        is JobOutcome.Completed -> {
                            dao.updateJobStatus(job.id, JobStatus.COMPLETED, null, outcomeTime)
                            maybeAutoUploadToDrive(job.id, db)
                            null
                        }
                        is JobOutcome.Paused -> {
                            dao.updateJobStatus(job.id, JobStatus.PAUSED, null, outcomeTime)
                            null
                        }
                        is JobOutcome.Cancelled -> {
                            dao.updateJobStatus(job.id, JobStatus.CANCELLED, null, outcomeTime)
                            null
                        }
                        // Conditional: a pause or cancel tapped during the request must not be overwritten.
                        is JobOutcome.WaitingNetwork -> {
                            dao.updateStatusIfRunning(job.id, JobStatus.WAITING_NETWORK, outcome.message, outcomeTime)
                            RunResult.WAIT_NETWORK
                        }
                        is JobOutcome.WaitingRateLimit -> {
                            dao.updateStatusIfRunning(job.id, JobStatus.WAITING_RATE_LIMIT, outcome.message, outcomeTime)
                            RunResult.WAIT_NETWORK
                        }
                        is JobOutcome.PausedBudget -> {
                            val costBudget = outcome.costBudget
                            val costUsed = outcome.costUsed
                            val budgetMessage = if (costBudget != null && costUsed != null) {
                                val currency = outcome.currency ?: DEFAULT_PRICING_CURRENCY
                                "Teto de gasto atingido (${formatMoney(costUsed, currency)} / ${formatMoney(costBudget, currency)})"
                            } else {
                                "Teto de tokens atingido (${outcome.tokensUsed} / ${outcome.budget})"
                            }
                            dao.updateJobStatus(
                                job.id,
                                JobStatus.PAUSED_BUDGET,
                                budgetMessage,
                                outcomeTime,
                            )
                            null
                        }
                        is JobOutcome.Failed -> {
                            dao.updateJobStatus(job.id, JobStatus.FAILED, outcome.message, outcomeTime)
                            null
                        }
                    }
                },
                onBeforeWaitBatchExit = {
                    val deferredNotif = lastDeferredBatchNotification
                    if (notificationOverwrittenAfterDeferredBatch && deferredNotif != null) {
                        notificationManager.notify(NOTIFICATION_ID, deferredNotif)
                    }
                },
            )
            keepNotificationOnExit = result == RunResult.WAIT_NETWORK || result == RunResult.WAIT_BATCH
            return result
        } finally {
            if (!keepNotificationOnExit) {
                notificationManager.cancel(NOTIFICATION_ID)
            }
        }
    }

    private suspend fun runBatchJob(
        job: TranslationJob,
        settings: ProviderSettings,
        dao: TranslationDao,
        bookTitle: String = "Livro",
        db: AppDatabase = AppDatabase.get(applicationContext),
        onDeferredNotification: (Notification) -> Unit = {},
        onNonDeferredNotification: () -> Unit = {},
    ): BatchRunResult {
        val now = System.currentTimeMillis()
        if (TranslationWorker.batchCeilingBlocks(job)) {
            // Stop before any provider call; "Continuar sem teto" in Activity clears the ceiling.
            dao.updateJobStatus(job.id, JobStatus.PAUSED_BUDGET, TranslationWorker.BATCH_CEILING_REASON, now)
            return BatchRunResult.DONE
        }
        val provider = try {
            Provider.valueOf(job.provider)
        } catch (e: IllegalArgumentException) {
            null
        }

        if (provider == null) {
            dao.updateJobStatus(job.id, JobStatus.FAILED, "Provedor desconhecido: ${job.provider}", now)
            return BatchRunResult.DONE
        }

        if (provider == Provider.CHATGPT) {
            dao.updateJobStatus(
                job.id,
                JobStatus.FAILED,
                "O plano ChatGPT não suporta modo Batch. Use OpenAI com API Key.",
                now,
            )
            return BatchRunResult.DONE
        }

        if (provider == Provider.OPENROUTER) {
            dao.updateJobStatus(
                job.id,
                JobStatus.FAILED,
                "OpenRouter / Genérico não suporta modo Batch.",
                now,
            )
            return BatchRunResult.DONE
        }

        if (provider == Provider.LOCAL) {
            dao.updateJobStatus(
                job.id,
                JobStatus.FAILED,
                "Local / Ollama não suporta modo Batch.",
                now,
            )
            return BatchRunResult.DONE
        }

        val apiKey = settings.key(provider)
        if (apiKey.isNullOrBlank()) {
            dao.updateJobStatus(
                job.id,
                JobStatus.FAILED,
                "Credencial ausente ou expirada para ${provider.name}. Configure em Ajustes.",
                now,
            )
            return BatchRunResult.DONE
        }

        val baseUrl = settings.baseUrl(provider)
        val batchClient: BatchProviderClient = try {
            batchProviderClient(provider, apiKey, baseUrl)
        } catch (pe: ProviderError) {
            return handleBatchProviderError(job.id, dao, pe)
        } catch (e: Exception) {
            dao.updateJobStatus(job.id, JobStatus.FAILED, e.message ?: "Erro ao inicializar cliente Batch", now)
            return BatchRunResult.DONE
        }

        val jobContext = TranslationJobContextLoader.load(
            job = job,
            db = db,
        )
        val cacheContext = jobContext.toCacheContext()
        val promptAssembler = jobContext.createPromptAssembler()

        var cachedBatchChunkMeta: Map<Long, BatchChunkMeta>? = null
        var committedAnyCompleted = false
        return try {
            executeBatchJobStep(
                job = job,
                batchClient = batchClient,
                pendingChunksPage = { afterChunkIndex, limit ->
                    dao.pendingChunksPage(job.id, afterChunkIndex, limit)
                },
                failedChunkCount = { dao.countChunksByStatus(job.id, ChunkStatus.FAILED) },
                totalChunkCount = { dao.countChunksForJob(job.id) },
                buildRequestItem = createLazyBatchRequestItemBuilder(
                    promptAssembler = promptAssembler,
                    enabled = job.useSlidingWindowContext,
                    paragraphLimit = job.slidingWindowParagraphLimit,
                    seedPrecedingParagraphs = { chunkIndex, spineIndex, limit ->
                        runBlocking {
                            resolvePrecedingParagraphsForChunk(
                                dao = dao,
                                jobId = job.id,
                                chunkIndex = chunkIndex,
                                spineIndex = spineIndex,
                                paragraphLimit = limit,
                            )
                        }
                    },
                ),
                batchChunkMeta = {
                    dao.batchChunkMetaForJob(job.id).associateBy { it.id }.also { cachedBatchChunkMeta = it }
                },
                applyBatchResults = { completed, failed, commitTime ->
                    val windowPrecedingContexts = if (job.useSlidingWindowContext && completed.isNotEmpty()) {
                        resolvePrecedingContextsForBatchCompletions(
                            dao = dao,
                            job = job,
                            completed = completed,
                            chunksById = cachedBatchChunkMeta.orEmpty(),
                        )
                    } else {
                        emptyMap()
                    }
                    dao.applyBatchResultsWindowAndSyncJob(
                        jobId = job.id,
                        completed = completed,
                        failed = failed,
                        updatedAt = commitTime,
                        cacheContext = cacheContext,
                        pruneCacheOnCommit = false,
                        precedingContextByChunkId = windowPrecedingContexts,
                    )
                    if (completed.isNotEmpty()) {
                        committedAnyCompleted = true
                    }
                },
                loadBatchSummary = { dao.batchApplySummary(job.id) },
                updateJobStatus = { status, reason, timestamp ->
                    dao.updateJobStatus(job.id, status, reason, timestamp)
                },
                updateJobBatchId = { batchId, status, timestamp ->
                    dao.updateJobBatchId(job.id, batchId, status, timestamp)
                },
                clearJobBatchIdAndUpdateStatus = { status, reason, timestamp ->
                    dao.clearJobBatchIdAndUpdateStatus(job.id, status, reason, timestamp)
                },
                onBatchSubmitted = { itemCount ->
                    val notif = buildNotification(bookTitle, "Lote Batch enviado ($itemCount blocos)", 0, itemCount, job.id, ongoing = false)
                    notificationManager.notify(NOTIFICATION_ID, notif)
                    onDeferredNotification(notif)
                },
                onBatchProgress = { doneCount, totalCount ->
                    val notifText = "Lote Batch em processamento ($doneCount/$totalCount)"
                    val notif = buildNotification(bookTitle, notifText, doneCount, totalCount, job.id, ongoing = false)
                    notificationManager.notify(NOTIFICATION_ID, notif)
                    onDeferredNotification(notif)
                },
                onBatchCompleted = { totalChunks ->
                    val doneNotif = buildNotification(bookTitle, totalChunks, totalChunks, job.id, ongoing = false)
                    notificationManager.notify(NOTIFICATION_ID, doneNotif)
                    onNonDeferredNotification()
                },
                onAutoUpload = {
                    maybeAutoUploadToDrive(job.id, db)
                },
            )
        } finally {
            if (committedAnyCompleted) {
                withContext(NonCancellable) {
                    dao.pruneCache(now = System.currentTimeMillis())
                }
            }
        }
    }

    private suspend fun handleBatchProviderError(
        jobId: Long,
        dao: TranslationDao,
        error: ProviderError,
        now: Long = System.currentTimeMillis(),
    ): BatchRunResult = Companion.handleBatchProviderError(
        error = error,
        updateJobStatus = { status, reason, timestamp ->
            dao.updateJobStatus(jobId, status, reason, timestamp)
        },
        now = now,
    )

    fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Tradução de Livros",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Progresso de tradução de livros em segundo plano"
        }
        notificationManager.createNotificationChannel(channel)
    }

    fun buildNotification(
        bookTitle: String,
        statusText: String,
        done: Int,
        total: Int,
        jobId: Long,
        ongoing: Boolean = true,
    ): Notification {
        val safeTotal = total.coerceAtLeast(0)
        val safeDone = done.coerceIn(0, if (safeTotal > 0) safeTotal else 0)
        val indeterminate = safeTotal == 0

        val pauseIntent = Intent(applicationContext, PauseActionReceiver::class.java).apply {
            putExtra(PauseActionReceiver.EXTRA_JOB_ID, jobId)
        }
        val pausePendingIntent = PendingIntent.getBroadcast(
            applicationContext,
            jobId.toInt(),
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(bookTitle)
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setProgress(safeTotal, safeDone, indeterminate)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .apply { if (jobId > 0L) addAction(android.R.drawable.ic_media_pause, "Pausar", pausePendingIntent) }
            .build()
    }

    private fun buildNotification(
        bookTitle: String,
        done: Int,
        total: Int,
        jobId: Long,
        ongoing: Boolean = true,
    ): Notification {
        val safeTotal = total.coerceAtLeast(0)
        val safeDone = done.coerceIn(0, if (safeTotal > 0) safeTotal else 0)
        val percent = if (safeTotal > 0) (safeDone * 100) / safeTotal else 0
        val contentText = "$safeDone / $safeTotal blocos · $percent%"
        return buildNotification(bookTitle, contentText, safeDone, safeTotal, jobId, ongoing)
    }

    fun createForegroundInfo(
        bookTitle: String,
        done: Int,
        total: Int,
        jobId: Long,
    ): ForegroundInfo {
        createNotificationChannel()
        val notification = buildNotification(bookTitle, done, total, jobId)
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun maybeAutoUploadToDrive(jobId: Long, db: AppDatabase) {
        try {
            DriveUploadCoordinator(applicationContext, db).enqueueUploadForCompletedJob(jobId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao enfileirar auto-upload para o Google Drive: ${e.message}")
        }
    }

    companion object {
        const val CHANNEL_ID = "translation_jobs"
        const val NOTIFICATION_ID = 4001
        private const val TAG = "TranslationRunner"
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L
        private const val INTERRUPTED_REASON = "Interrompida pelo sistema. Retoma do último bloco salvo."
        internal const val DEFAULT_BATCH_PAGE_SIZE = 32
        internal const val DEFAULT_BATCH_COMMIT_WINDOW = 32
        internal const val DEFAULT_PRECEDING_WINDOW_PAGE_SIZE = 8
        internal val lock = Mutex()

        internal suspend fun awaitIdle() {
            lock.withLock { }
        }

        /**
         * Acquires [lock] exclusively for maintenance operations (such as backup restore) that
         * close and replace [AppDatabase]. Waits for any active run to finish and blocks new runs
         * until [block] completes.
         */
        internal suspend fun <T> withMaintenanceLock(block: suspend () -> T): T = lock.withLock {
            block()
        }

        internal suspend fun runWithLock(
            onLockAcquired: (suspend () -> Unit)? = null,
            block: suspend () -> RunResult,
        ): RunResult {
            if (!lock.tryLock()) return RunResult.BUSY
            try {
                onLockAcquired?.invoke()
                return block()
            } finally {
                lock.unlock()
            }
        }

        internal fun resolveSyncExecutionTuning(tuning: ProviderTuning?): ProviderTuning = (tuning ?: ProviderTuning()).clamped()

        internal suspend fun resolvePrecedingParagraphsForChunk(
            dao: TranslationDao,
            jobId: Long,
            chunkIndex: Int,
            spineIndex: Int,
            paragraphLimit: Int,
            pageSize: Int = DEFAULT_PRECEDING_WINDOW_PAGE_SIZE,
        ): List<String> {
            if (spineIndex < 0 || chunkIndex <= 0) return emptyList()
            val limit = clampSlidingWindowParagraphs(paragraphLimit)
            var collectedReversed: List<String> = emptyList()
            var beforeIndex = chunkIndex
            while (beforeIndex > 0) {
                val rows = dao.precedingChunkSourceWindowRows(jobId, beforeIndex, pageSize)
                if (rows.isEmpty()) break
                val step = collectPrecedingParagraphsFromReverseChunks(
                    targetSpineIndex = spineIndex,
                    reversePrecedingChunks = rows.map { row ->
                        IndexedSourceChunk(
                            id = row.id,
                            chunkIndex = row.chunkIndex,
                            spineIndex = row.spineIndex,
                            sourceText = row.sourceText,
                        )
                    },
                    paragraphLimit = limit,
                    alreadyCollectedReversed = collectedReversed,
                )
                collectedReversed = step.paragraphsReversed
                if (step.complete || rows.size < pageSize) break
                val nextBefore = rows.last().chunkIndex
                if (nextBefore >= beforeIndex) break
                beforeIndex = nextBefore
            }
            return collectedReversed.asReversed()
        }

        internal suspend fun resolvePrecedingContextForChunk(
            dao: TranslationDao,
            jobId: Long,
            chunkIndex: Int,
            spineIndex: Int,
            paragraphLimit: Int,
        ): String? = formatPrecedingContext(
            resolvePrecedingParagraphsForChunk(
                dao = dao,
                jobId = jobId,
                chunkIndex = chunkIndex,
                spineIndex = spineIndex,
                paragraphLimit = paragraphLimit,
            ),
        )

        internal suspend fun resolvePrecedingContextsForBatchCompletions(
            dao: TranslationDao,
            job: TranslationJob,
            completed: List<BatchChunkCompletion>,
            chunksById: Map<Long, BatchChunkMeta>,
        ): Map<Long, String?> {
            if (!job.useSlidingWindowContext || completed.isEmpty()) return emptyMap()
            val result = HashMap<Long, String?>(completed.size)
            for (item in completed) {
                val meta = chunksById[item.chunkId] ?: continue
                result[item.chunkId] = resolvePrecedingContextForChunk(
                    dao = dao,
                    jobId = job.id,
                    chunkIndex = meta.chunkIndex,
                    spineIndex = meta.spineIndex,
                    paragraphLimit = job.slidingWindowParagraphLimit,
                )
            }
            return result
        }

        internal fun createLazyBatchRequestItemBuilder(
            promptAssembler: TranslationPromptAssembler,
            enabled: Boolean,
            paragraphLimit: Int,
            seedPrecedingParagraphs: (chunkIndex: Int, spineIndex: Int, limit: Int) -> List<String>,
        ): (TranslationChunk) -> BatchRequestItem {
            val limit = clampSlidingWindowParagraphs(paragraphLimit)
            val rollingParagraphs = ArrayDeque<String>()
            var lastChunkIndex: Int? = null
            var lastSpineIndex: Int? = null
            return { chunk ->
                val precedingContext = if (!enabled || chunk.spineIndex < 0) {
                    rollingParagraphs.clear()
                    lastChunkIndex = null
                    lastSpineIndex = null
                    null
                } else {
                    val isContiguous = lastChunkIndex != null &&
                        chunk.chunkIndex == lastChunkIndex!! + 1 &&
                        lastSpineIndex == chunk.spineIndex
                    if (!isContiguous) {
                        rollingParagraphs.clear()
                        rollingParagraphs.addAll(seedPrecedingParagraphs(chunk.chunkIndex, chunk.spineIndex, limit))
                    }
                    val ctx = formatPrecedingContext(rollingParagraphs.toList())
                    for (paragraph in extractParagraphsFromEncodedSource(chunk.sourceText)) {
                        rollingParagraphs.addLast(paragraph)
                        while (rollingParagraphs.size > limit) {
                            rollingParagraphs.removeFirst()
                        }
                    }
                    lastChunkIndex = chunk.chunkIndex
                    lastSpineIndex = chunk.spineIndex
                    ctx
                }
                BatchRequestItem(
                    customId = chunk.id.toString(),
                    systemPrompt = promptAssembler.systemPromptFor(
                        sourceText = chunk.sourceText,
                        precedingContext = precedingContext,
                    ),
                    userText = chunk.sourceText,
                )
            }
        }

        internal suspend fun loadPrecedingContextsForJob(
            dao: TranslationDao,
            job: TranslationJob,
        ): Map<Long, String?> {
            if (!job.useSlidingWindowContext) return emptyMap()
            val rows = dao.chunkSourceWindowRowsForJob(job.id)
            return computePrecedingContextsById(
                chunks = rows.map { row ->
                    IndexedSourceChunk(
                        id = row.id,
                        chunkIndex = row.chunkIndex,
                        spineIndex = row.spineIndex,
                        sourceText = row.sourceText,
                    )
                },
                enabled = true,
                paragraphLimit = job.slidingWindowParagraphLimit,
            )
        }

        internal fun createBatchRequestItemBuilder(
            promptAssembler: TranslationPromptAssembler,
            precedingContextByChunkId: Map<Long, String?> = emptyMap(),
        ): (TranslationChunk) -> BatchRequestItem = { chunk ->
            BatchRequestItem(
                customId = chunk.id.toString(),
                systemPrompt = promptAssembler.systemPromptFor(
                    sourceText = chunk.sourceText,
                    precedingContext = precedingContextByChunkId[chunk.id],
                ),
                userText = chunk.sourceText,
            )
        }

        internal fun createBatchRequestItemBuilder(
            glossary: List<GlossaryTerm>,
            characters: List<GlossaryTerm>,
            examplePairs: List<GlossaryTerm>,
            styleNotes: String?,
            bookContext: BookContext?,
            customInstructions: String? = null,
            precedingContextByChunkId: Map<Long, String?> = emptyMap(),
        ): (TranslationChunk) -> BatchRequestItem = createBatchRequestItemBuilder(
            promptAssembler = TranslationPromptAssembler(
                glossary = glossary,
                characters = characters,
                examplePairs = examplePairs,
                styleNotes = styleNotes,
                bookContext = bookContext,
                customInstructions = customInstructions,
            ),
            precedingContextByChunkId = precedingContextByChunkId,
        )

        internal fun buildBatchRequestItems(
            pending: List<TranslationChunk>,
            glossary: List<GlossaryTerm>,
            characters: List<GlossaryTerm>,
            examplePairs: List<GlossaryTerm>,
            styleNotes: String?,
            bookContext: BookContext?,
            customInstructions: String? = null,
            precedingContextByChunkId: Map<Long, String?> = emptyMap(),
        ): List<BatchRequestItem> {
            val buildItem = createBatchRequestItemBuilder(
                glossary = glossary,
                characters = characters,
                examplePairs = examplePairs,
                styleNotes = styleNotes,
                bookContext = bookContext,
                customInstructions = customInstructions,
                precedingContextByChunkId = precedingContextByChunkId,
            )
            return pending.map(buildItem)
        }

        internal suspend fun runQueuePass(
            nextRunnableJob: suspend (excludedIds: Set<Long>) -> TranslationJob?,
            loadFreshJob: suspend (Long) -> TranslationJob?,
            onJobSelected: suspend (TranslationJob) -> Unit = {},
            runBatchJob: suspend (TranslationJob) -> BatchRunResult,
            runSyncJob: suspend (TranslationJob) -> RunResult?,
            onBeforeWaitBatchExit: () -> Unit = {},
        ): RunResult {
            val deferredBatchJobIds = LinkedHashSet<Long>()
            while (true) {
                currentCoroutineContext().ensureActive()

                val job = nextRunnableJob(deferredBatchJobIds) ?: break
                onJobSelected(job)

                val freshJob = loadFreshJob(job.id) ?: continue
                if (freshJob.status == JobStatus.PAUSED || freshJob.status == JobStatus.CANCELLED) {
                    continue
                }

                if (freshJob.executionMode == "BATCH") {
                    when (runBatchJob(freshJob)) {
                        BatchRunResult.DONE -> continue
                        BatchRunResult.RETRY -> {
                            deferredBatchJobIds.add(freshJob.id)
                            continue
                        }
                        BatchRunResult.WAIT_NETWORK -> return RunResult.WAIT_NETWORK
                    }
                }

                val syncExit = runSyncJob(freshJob)
                if (syncExit != null) {
                    return syncExit
                }
            }
            return if (deferredBatchJobIds.isNotEmpty()) {
                onBeforeWaitBatchExit()
                RunResult.WAIT_BATCH
            } else {
                RunResult.DONE
            }
        }

        internal suspend fun handleBatchProviderError(
            error: ProviderError,
            updateJobStatus: suspend (String, String?, Long) -> Unit,
            now: Long = System.currentTimeMillis(),
        ): BatchRunResult = when (error.kind) {
            ErrorKind.NETWORK -> {
                updateJobStatus(JobStatus.WAITING_NETWORK, error.userMessage, now)
                BatchRunResult.WAIT_NETWORK
            }
            ErrorKind.RATE_LIMIT -> {
                updateJobStatus(JobStatus.WAITING_RATE_LIMIT, error.userMessage, now)
                BatchRunResult.WAIT_NETWORK
            }
            ErrorKind.INVALID_KEY -> {
                updateJobStatus(JobStatus.FAILED, error.userMessage, now)
                BatchRunResult.DONE
            }
            else -> {
                updateJobStatus(JobStatus.FAILED, error.userMessage, now)
                BatchRunResult.DONE
            }
        }

        internal suspend fun drainBatchResults(
            batchId: String,
            batchClient: BatchProviderClient,
            chunksById: Map<Long, BatchChunkMeta>,
            commitTime: Long,
            commitWindowSize: Int,
            applyBatchResults: suspend (List<BatchChunkCompletion>, List<BatchChunkFailure>, Long) -> Unit,
            pruneCache: suspend (Long) -> Unit = {},
            nowProvider: () -> Long = { System.currentTimeMillis() },
        ): Boolean {
            val accumulator = BatchResultWindowAccumulator(
                chunksById = chunksById,
                updatedAt = commitTime,
                windowSize = commitWindowSize,
            )
            var committedAnyCompleted = false
            try {
                batchClient.fetchResults(batchId) { item ->
                    val window = accumulator.accept(item)
                    if (window != null) {
                        applyBatchResults(window.completed, window.failed, commitTime)
                        if (window.completed.isNotEmpty()) {
                            committedAnyCompleted = true
                        }
                    }
                }
                val remaining = accumulator.drainRemaining()
                if (remaining != null) {
                    applyBatchResults(remaining.completed, remaining.failed, commitTime)
                    if (remaining.completed.isNotEmpty()) {
                        committedAnyCompleted = true
                    }
                }
            } finally {
                if (committedAnyCompleted) {
                    withContext(NonCancellable) {
                        pruneCache(nowProvider())
                    }
                }
            }
            return committedAnyCompleted
        }

        internal suspend fun executeBatchJobStep(
            job: TranslationJob,
            batchClient: BatchProviderClient,
            pendingChunksPage: suspend (afterChunkIndex: Int, limit: Int) -> List<TranslationChunk>,
            failedChunkCount: suspend () -> Int,
            totalChunkCount: suspend () -> Int,
            buildRequestItem: (TranslationChunk) -> BatchRequestItem,
            batchChunkMeta: suspend () -> Map<Long, BatchChunkMeta>,
            applyBatchResults: suspend (List<BatchChunkCompletion>, List<BatchChunkFailure>, Long) -> Unit,
            loadBatchSummary: suspend () -> BatchApplySummary,
            updateJobStatus: suspend (String, String?, Long) -> Unit,
            updateJobBatchId: suspend (String?, String, Long) -> Unit,
            clearJobBatchIdAndUpdateStatus: suspend (String, String?, Long) -> Unit,
            onBatchSubmitted: (Int) -> Unit = {},
            onBatchProgress: (Int, Int) -> Unit = { _, _ -> },
            onBatchCompleted: suspend (Int) -> Unit = {},
            onAutoUpload: suspend () -> Unit = {},
            nowProvider: () -> Long = { System.currentTimeMillis() },
            pageSize: Int = DEFAULT_BATCH_PAGE_SIZE,
            commitWindowSize: Int = DEFAULT_BATCH_COMMIT_WINDOW,
        ): BatchRunResult {
            require(pageSize > 0) { "pageSize must be positive" }
            require(commitWindowSize > 0) { "commitWindowSize must be positive" }

            if (job.remoteBatchId == null) {
                val firstPage = pendingChunksPage(Int.MIN_VALUE, pageSize)
                if (firstPage.isEmpty()) {
                    val failedCount = failedChunkCount()
                    if (failedCount > 0) {
                        val total = totalChunkCount()
                        val reason = "Lote Batch incompleto: $failedCount de $total blocos com falha."
                        updateJobStatus(JobStatus.FAILED, reason, nowProvider())
                    } else {
                        updateJobStatus(JobStatus.COMPLETED, null, nowProvider())
                        onAutoUpload()
                    }
                    return BatchRunResult.DONE
                }

                val submittedCount = AtomicInteger(0)
                var cachedFirstPage: List<TranslationChunk>? = firstPage
                val itemsSequence = Sequence {
                    submittedCount.set(0)
                    val initialPage = cachedFirstPage?.also { cachedFirstPage = null }
                        ?: runBlocking { pendingChunksPage(Int.MIN_VALUE, pageSize) }
                    pagedBatchItemIterator(
                        initialPage = initialPage,
                        pageSize = pageSize,
                        fetchNextPage = { afterChunkIndex, limit ->
                            runBlocking { pendingChunksPage(afterChunkIndex, limit) }
                        },
                        buildRequestItem = buildRequestItem,
                        onItemProduced = { submittedCount.incrementAndGet() },
                    )
                }

                try {
                    withContext(NonCancellable) {
                        val batchId = batchClient.submitBatch(
                            model = job.modelId,
                            effort = job.effort,
                            items = itemsSequence,
                            sampling = io.github.playertwo1.bookconverter.core.provider.SamplingConfig(
                                temperature = job.temperature,
                                topP = job.topP,
                            ),
                        )
                        updateJobBatchId(batchId, JobStatus.WAITING_BATCH, nowProvider())
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (pe: ProviderError) {
                    return handleBatchProviderError(pe, updateJobStatus, nowProvider())
                } catch (e: Exception) {
                    updateJobStatus(JobStatus.FAILED, e.message ?: "Erro ao submeter lote Batch", nowProvider())
                    return BatchRunResult.DONE
                }

                onBatchSubmitted(submittedCount.get())
                return BatchRunResult.RETRY
            } else {
                val batchId = job.remoteBatchId
                val status = try {
                    batchClient.pollBatch(batchId)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (pe: ProviderError) {
                    return handleBatchProviderError(pe, updateJobStatus, nowProvider())
                } catch (e: Exception) {
                    updateJobStatus(JobStatus.FAILED, e.message ?: "Erro ao consultar status do lote Batch", nowProvider())
                    return BatchRunResult.DONE
                }

                when (status.state) {
                    BatchJobState.SUBMITTED,
                    BatchJobState.IN_PROGRESS,
                    -> {
                        if (job.status != JobStatus.WAITING_BATCH) {
                            updateJobStatus(JobStatus.WAITING_BATCH, null, nowProvider())
                        }
                        onBatchProgress(status.doneCount, status.totalCount)
                        return BatchRunResult.RETRY
                    }

                    BatchJobState.COMPLETED -> {
                        val chunksById = batchChunkMeta()
                        val commitTime = nowProvider()

                        try {
                            drainBatchResults(
                                batchId = batchId,
                                batchClient = batchClient,
                                chunksById = chunksById,
                                commitTime = commitTime,
                                commitWindowSize = commitWindowSize,
                                applyBatchResults = applyBatchResults,
                                nowProvider = nowProvider,
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (pe: ProviderError) {
                            return handleBatchProviderError(pe, updateJobStatus, nowProvider())
                        } catch (e: Exception) {
                            updateJobStatus(JobStatus.FAILED, e.message ?: "Erro ao obter resultados do lote Batch", nowProvider())
                            return BatchRunResult.DONE
                        }

                        val summary = loadBatchSummary()
                        val finishTime = nowProvider()

                        if (summary.pendingChunks == 0 && summary.failedChunks == 0) {
                            updateJobStatus(JobStatus.COMPLETED, null, finishTime)
                            onBatchCompleted(summary.totalChunks)
                            onAutoUpload()
                        } else {
                            val failedCount = summary.failedChunks + summary.pendingChunks
                            val reason = "Lote Batch finalizado com falhas: $failedCount de ${summary.totalChunks} blocos não traduzidos."
                            clearJobBatchIdAndUpdateStatus(JobStatus.FAILED, reason, finishTime)
                        }
                        return BatchRunResult.DONE
                    }

                    BatchJobState.FAILED,
                    BatchJobState.EXPIRED,
                    BatchJobState.CANCELLED,
                    -> {
                        val finishTime = nowProvider()
                        val errorMsg = status.errorMessage
                            ?: when (status.state) {
                                BatchJobState.EXPIRED -> "Lote Batch expirado pelo provedor (janela de 24h excedida)."
                                BatchJobState.CANCELLED -> "Lote Batch cancelado."
                                else -> "Lote Batch falhou no provedor."
                            }
                        clearJobBatchIdAndUpdateStatus(JobStatus.FAILED, errorMsg, finishTime)
                        return BatchRunResult.DONE
                    }
                }
            }
        }

        private fun pagedBatchItemIterator(
            initialPage: List<TranslationChunk>,
            pageSize: Int,
            fetchNextPage: (afterChunkIndex: Int, limit: Int) -> List<TranslationChunk>,
            buildRequestItem: (TranslationChunk) -> BatchRequestItem,
            onItemProduced: () -> Unit,
        ): Iterator<BatchRequestItem> = object : Iterator<BatchRequestItem> {
            private var currentPage: List<TranslationChunk> = initialPage
            private var pageCursor: Int = 0
            private var exhausted: Boolean = initialPage.isEmpty()

            override fun hasNext(): Boolean {
                if (exhausted) return false
                if (pageCursor < currentPage.size) return true
                if (currentPage.size < pageSize) {
                    exhausted = true
                    return false
                }
                val lastChunkIndex = currentPage.last().chunkIndex
                val nextPage = fetchNextPage(lastChunkIndex, pageSize)
                if (nextPage.isEmpty()) {
                    exhausted = true
                    return false
                }
                currentPage = nextPage
                pageCursor = 0
                return true
            }

            override fun next(): BatchRequestItem {
                if (!hasNext()) throw NoSuchElementException()
                val chunk = currentPage[pageCursor++]
                onItemProduced()
                return buildRequestItem(chunk)
            }
        }

        /** Fake translator for instrumented tests; always null in the app. */
        @Volatile
        var clientForTests: ((Provider) -> ProviderClient)? = null

        internal data class PreparedBatchUpdates(
            val completed: List<BatchChunkCompletion>,
            val failed: List<BatchChunkFailure>,
        )

        /**
         * Incrementally validates incoming [BatchItemResult] entries and flushes bounded windows
         * to keep heap usage constant during large batch ingestion.
         *
         * Preserves deterministic duplicate `customId` precedence both within and across windows:
         * - Chunks already marked COMPLETED prior to or earlier in this batch are never overwritten.
         * - Duplicate valid completions keep the first valid completion.
         * - A valid completion followed by a failure preserves the completion.
         * - A failure followed by a valid completion supersedes the earlier failure (even across windows).
         */
        internal class BatchResultWindowAccumulator(
            private val chunksById: Map<Long, BatchChunkMeta>,
            private val updatedAt: Long,
            private val windowSize: Int = DEFAULT_BATCH_COMMIT_WINDOW,
        ) {
            init {
                require(windowSize > 0) { "windowSize must be positive" }
            }

            private val completedChunkIds = HashSet<Long>()
            private val completedById = LinkedHashMap<Long, BatchChunkCompletion>()
            private val failedById = LinkedHashMap<Long, BatchChunkFailure>()

            fun accept(item: BatchItemResult): PreparedBatchUpdates? {
                val chunkId = item.customId.toLongOrNull() ?: return null
                val chunk = chunksById[chunkId] ?: return null
                if (chunk.status == ChunkStatus.COMPLETED || completedChunkIds.contains(chunkId)) {
                    return null
                }

                val text = item.text
                if (item.errorMessage != null || text.isNullOrBlank()) {
                    val err = item.errorMessage ?: "Resposta vazia do lote Batch"
                    failedById[chunkId] = BatchChunkFailure(
                        chunkId = chunk.id,
                        attemptCount = chunk.attemptCount + 1,
                        errorMessage = err,
                        updatedAt = updatedAt,
                    )
                } else {
                    try {
                        Prompt.decode(text, chunk.blockCount)
                        failedById.remove(chunkId)
                        completedChunkIds.add(chunkId)
                        completedById[chunkId] = BatchChunkCompletion(
                            chunkId = chunk.id,
                            translatedText = text,
                            inputTokens = item.inputTokens,
                            outputTokens = item.outputTokens,
                            updatedAt = updatedAt,
                        )
                    } catch (e: Exception) {
                        val err = e.message ?: "Resposta fora do formato esperado"
                        failedById[chunkId] = BatchChunkFailure(
                            chunkId = chunk.id,
                            attemptCount = chunk.attemptCount + 1,
                            errorMessage = err,
                            updatedAt = updatedAt,
                        )
                    }
                }

                return if (completedById.size + failedById.size >= windowSize) {
                    drainWindow()
                } else {
                    null
                }
            }

            fun drainRemaining(): PreparedBatchUpdates? {
                if (completedById.isEmpty() && failedById.isEmpty()) return null
                return drainWindow()
            }

            private fun drainWindow(): PreparedBatchUpdates {
                val batch = PreparedBatchUpdates(
                    completed = completedById.values.toList(),
                    failed = failedById.values.toList(),
                )
                completedById.clear()
                failedById.clear()
                return batch
            }
        }

        /**
         * Decodes and validates all batch response items in memory before opening a SQLite transaction.
         * Skips chunks already marked COMPLETED prior to or earlier in this batch; if duplicate customId
         * entries appear where an earlier item failed and a later item succeeded, the valid completion wins.
         */
        internal fun prepareBatchChunkUpdates(
            results: List<BatchItemResult>,
            chunksById: Map<Long, BatchChunkMeta>,
            updatedAt: Long,
        ): PreparedBatchUpdates {
            val accumulator = BatchResultWindowAccumulator(
                chunksById = chunksById,
                updatedAt = updatedAt,
                windowSize = Int.MAX_VALUE,
            )
            for (item in results) {
                accumulator.accept(item)
            }
            return accumulator.drainRemaining() ?: PreparedBatchUpdates(emptyList(), emptyList())
        }
    }
}

/** Recovery path: resumes the queue after process death, network loss or between Batch polls. */
class TranslationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (QueueManager.isQuiesced()) return Result.success()
        val db = AppDatabase.get(applicationContext)
        if (db.translations().nextRunnableJob() == null) return Result.success()
        val runner = TranslationRunner(applicationContext)
        val result = runner.runExclusive(onLockAcquired = {
            val job = db.translations().nextRunnableJob() ?: return@runExclusive
            try {
                val title = db.books().byId(job.bookId)?.title ?: "Livro"
                setForeground(runner.createForegroundInfo(title, job.blockDone, job.blockTotal, job.id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Refused in background: keep going as a regular job; checkpoints cover the job time limit.
                Log.w("TranslationWorker", "Foreground not available: ${e.javaClass.simpleName}")
            }
        })
        return resultFor(result)
    }

    companion object {
        const val BATCH_CEILING_REASON =
            "O modo econômico (Batch) não aplica teto de tokens. Continue sem teto ou cancele e crie de novo no modo normal para manter o teto."

        internal fun resultFor(runResult: RunResult): Result = when (runResult) {
            RunResult.DONE, RunResult.BUSY -> Result.success()
            RunResult.WAIT_NETWORK, RunResult.WAIT_BATCH -> Result.retry()
        }

        /** A new Batch (no remote id yet) with a positive ceiling would send the whole book unchecked. */
        fun batchCeilingBlocks(job: TranslationJob): Boolean = job.remoteBatchId == null && ((job.tokenBudget ?: 0L) > 0L || (job.costBudget ?: 0.0) > 0.0)

        internal fun resolveMonetaryBudget(job: TranslationJob): MonetaryBudget? {
            val maxCost = job.costBudget?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val inputRate = job.inputPricePerMillion ?: return null
            val outputRate = job.outputPricePerMillion ?: return null
            val pricing = ModelPricing.createOrNull(inputRate, outputRate) ?: return null
            val currency = normalizeCurrencyCode(job.pricingCurrency) ?: DEFAULT_PRICING_CURRENCY
            return MonetaryBudget(maxCost = maxCost, pricing = pricing, currency = currency)
        }
    }
}
