package io.github.playertwo1.bookconverter.worker

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.BookDeleteResult
import io.github.playertwo1.bookconverter.data.BookDeleter
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.TranslationDao
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object QueueManager {
    const val UNIQUE_WORK_NAME = "translation_queue"

    private const val TAG = "QueueManager"
    private val quiesceDepth = AtomicInteger(0)

    internal fun isQuiesced(): Boolean = quiesceDepth.get() > 0

    /**
     * Quiesces background translation executors (WorkManager + [TranslationService]), suppresses
     * new enqueues/handoffs, and holds [TranslationRunner.withMaintenanceLock] for the duration of
     * [block]. Always releases the lock and restores scheduling in `finally`.
     */
    suspend fun <T> withQuiescedWorkers(
        context: Context,
        block: suspend () -> T,
    ): T {
        val app = context.applicationContext
        return withQuiescedWorkers(
            cancelWork = { cancelWork(app) },
            stopService = { app.stopService(Intent(app, TranslationService::class.java)) },
            withMaintenanceLock = { inner -> TranslationRunner.withMaintenanceLock(inner) },
            block = block,
        )
    }

    internal suspend fun <T> withQuiescedWorkers(
        cancelWork: () -> Unit,
        stopService: () -> Unit,
        withMaintenanceLock: suspend (suspend () -> T) -> T,
        block: suspend () -> T,
    ): T {
        quiesceDepth.incrementAndGet()
        try {
            cancelWork()
            stopService()
            return withMaintenanceLock {
                block()
            }
        } finally {
            quiesceDepth.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        }
    }

    /**
     * Starts [TranslationService] (allowed while the app is visible). Only falls back to scheduling
     * [TranslationWorker] immediately if the foreground service cannot be started.
     */
    fun enqueue(context: Context) {
        if (isQuiesced()) return
        val app = context.applicationContext
        enqueueWith(
            startService = { app.startForegroundService(Intent(app, TranslationService::class.java)) },
            scheduleFallback = { e ->
                Log.w(TAG, "Foreground service not started: ${e.javaClass.simpleName}")
                scheduleWork(app, 0L, ExistingWorkPolicy.KEEP)
            },
        )
    }

    internal fun enqueueWith(
        startService: () -> Unit,
        scheduleFallback: (RuntimeException) -> Unit,
    ) {
        if (isQuiesced()) return
        try {
            startService()
        } catch (e: RuntimeException) {
            scheduleFallback(e)
        }
    }

    fun scheduleWork(context: Context, delaySeconds: Long, policy: ExistingWorkPolicy) {
        if (isQuiesced()) return
        val request = buildWorkRequest(delaySeconds)
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(UNIQUE_WORK_NAME, policy, request)
    }

    internal fun buildWorkRequest(delaySeconds: Long): OneTimeWorkRequest = OneTimeWorkRequestBuilder<TranslationWorker>()
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build(),
        )
        .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
        .build()

    fun cancelWork(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    /** Called when the app is opened: picks up any job left without an executor. */
    suspend fun resumeIfPending(context: Context) {
        if (isQuiesced()) return
        if (AppDatabase.get(context).translations().nextRunnableJob() != null) enqueue(context)
    }

    suspend fun pauseJob(context: Context, jobId: Long) {
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        dao.updateJobStatus(jobId, JobStatus.PAUSED, null, now)
        cancelWorkIfIdle(context, dao)
    }

    suspend fun resumeJob(
        context: Context,
        jobId: Long,
        clearBudget: Boolean = false,
        retryFailed: Boolean = false,
    ) {
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        resumeJobWith(
            resumeInStore = { dao.resumeJob(jobId, clearBudget, now, retryFailed = retryFailed) },
            enqueue = { enqueue(context) },
        )
    }

    suspend fun resumeJobWithBudget(
        context: Context,
        jobId: Long,
        newBudget: Long,
        retryFailed: Boolean = false,
    ) {
        require(newBudget > 0L) { "O novo teto de tokens deve ser maior que zero." }
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        resumeJobWith(
            resumeInStore = { dao.resumeJobWithBudget(jobId, newBudget, now, retryFailed = retryFailed) },
            enqueue = { enqueue(context) },
        )
    }

    suspend fun resumeJobWithMoneyBudget(
        context: Context,
        jobId: Long,
        newMoneyBudget: Double,
        retryFailed: Boolean = false,
    ) {
        require(newMoneyBudget.isFinite() && newMoneyBudget > 0.0) { "O novo teto de custo deve ser maior que zero." }
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        resumeJobWith(
            resumeInStore = { dao.resumeJobWithMoneyBudget(jobId, newMoneyBudget, now, retryFailed = retryFailed) },
            enqueue = { enqueue(context) },
        )
    }

    internal suspend fun resumeJobWith(
        resumeInStore: suspend () -> Unit,
        enqueue: () -> Unit,
    ) {
        resumeInStore()
        enqueue()
    }

    suspend fun cancelJob(context: Context, jobId: Long) {
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        dao.updateJobStatus(jobId, JobStatus.CANCELLED, null, now)
        cancelWorkIfIdle(context, dao)
    }

    suspend fun deleteJob(context: Context, jobId: Long) {
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        dao.updateJobStatus(jobId, JobStatus.CANCELLED, null, now)
        dao.deleteJob(jobId)
        cancelWorkIfIdle(context, dao)
    }

    suspend fun deleteBook(context: Context, bookId: Long): BookDeleteResult = BookDeleter.deleteBook(context, bookId)

    private suspend fun cancelWorkIfIdle(context: Context, dao: TranslationDao) {
        cancelWorkIfIdle(
            hasRunnableJob = { dao.nextRunnableJob() != null },
            cancelWork = { cancelWork(context) },
        )
    }

    internal suspend fun cancelWorkIfIdle(
        hasRunnableJob: suspend () -> Boolean,
        cancelWork: () -> Unit,
    ) {
        if (!hasRunnableJob()) {
            cancelWork()
        }
    }
}
