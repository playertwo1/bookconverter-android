package io.github.playertwo1.bookconverter.worker

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.JobStatus
import java.util.concurrent.TimeUnit

object QueueManager {
    const val UNIQUE_WORK_NAME = "translation_queue"

    private const val TAG = "QueueManager"
    private const val RECOVERY_DELAY_SECONDS = 60L

    /**
     * Starts [TranslationService] (allowed while the app is visible) and leaves a WorkManager request behind
     * to resume the queue if the process dies. If the service cannot start, WorkManager runs it now.
     */
    fun enqueue(context: Context) {
        val app = context.applicationContext
        val started = try {
            app.startForegroundService(Intent(app, TranslationService::class.java))
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Foreground service not started: ${e.javaClass.simpleName}")
            false
        }
        scheduleWork(app, if (started) RECOVERY_DELAY_SECONDS else 0L, ExistingWorkPolicy.KEEP)
    }

    fun scheduleWork(context: Context, delaySeconds: Long, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<TranslationWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30L, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(UNIQUE_WORK_NAME, policy, request)
    }

    /** Called when the app is opened: picks up any job left without an executor. */
    suspend fun resumeIfPending(context: Context) {
        if (AppDatabase.get(context).translations().nextRunnableJob() != null) enqueue(context)
    }

    suspend fun pauseJob(context: Context, jobId: Long) {
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        dao.updateJobStatus(jobId, JobStatus.PAUSED, null, now)
    }

    suspend fun resumeJob(context: Context, jobId: Long, clearBudget: Boolean = false) {
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        if (clearBudget) {
            dao.updateJobBudget(jobId, null, now)
        }
        dao.updateJobStatus(jobId, JobStatus.QUEUED, null, now)
        enqueue(context)
    }

    suspend fun cancelJob(context: Context, jobId: Long) {
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        dao.updateJobStatus(jobId, JobStatus.CANCELLED, null, now)
    }

    suspend fun deleteJob(context: Context, jobId: Long) {
        val dao = AppDatabase.get(context).translations()
        val now = System.currentTimeMillis()
        dao.updateJobStatus(jobId, JobStatus.CANCELLED, null, now)
        dao.deleteJob(jobId)
    }
}
