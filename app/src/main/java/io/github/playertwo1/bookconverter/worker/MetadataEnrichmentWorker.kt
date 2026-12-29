package io.github.playertwo1.bookconverter.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.playertwo1.bookconverter.data.EnrichmentOutcome
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator

class MetadataEnrichmentWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val bookId = inputData.getLong(KEY_BOOK_ID, -1L)
        if (bookId <= 0L) return Result.failure()
        val expectedRevision = inputData.getInt(KEY_EXPECTED_REVISION, -1).takeIf { it > 0 }
        val forceManualRetry = inputData.getBoolean(KEY_FORCE_MANUAL_RETRY, false)

        return when (
            MetadataEnrichmentCoordinator.get(applicationContext).enrichBook(
                bookId = bookId,
                expectedRevision = expectedRevision,
                forceManualRetry = forceManualRetry,
            )
        ) {
            is EnrichmentOutcome.Applied,
            is EnrichmentOutcome.NeedsReview,
            is EnrichmentOutcome.NotFound,
            is EnrichmentOutcome.Skipped,
            -> Result.success()
            is EnrichmentOutcome.WaitingNetwork -> Result.retry()
            is EnrichmentOutcome.Failed -> Result.failure()
        }
    }

    companion object {
        const val KEY_BOOK_ID = "book_id"
        const val KEY_EXPECTED_REVISION = "expected_revision"
        const val KEY_FORCE_MANUAL_RETRY = "force_manual_retry"
    }
}
