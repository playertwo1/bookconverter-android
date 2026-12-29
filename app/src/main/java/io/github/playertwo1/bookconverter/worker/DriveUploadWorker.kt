package io.github.playertwo1.bookconverter.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.playertwo1.bookconverter.data.DriveProcessOutcome
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import java.util.concurrent.TimeUnit

class DriveUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val outcome = DriveUploadCoordinator(applicationContext).processPendingUploads()
        return when (outcome) {
            DriveProcessOutcome.DONE -> Result.success()
            DriveProcessOutcome.RETRY -> Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "drive_upload_queue"

        /**
         * [newTask] chains after a running worker, whose task snapshot may already be past the new row.
         * Plain reconciliation keeps the existing work, so reopening the app never grows the chain.
         */
        fun enqueue(context: Context, newTask: Boolean) {
            val policy = if (newTask) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
            val request = OneTimeWorkRequestBuilder<DriveUploadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, policy, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}
