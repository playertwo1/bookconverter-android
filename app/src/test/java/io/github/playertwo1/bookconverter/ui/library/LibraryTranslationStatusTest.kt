package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.data.BookTranslationSummary
import io.github.playertwo1.bookconverter.data.JobStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTranslationStatusTest {

    private fun summary(
        jobId: Long,
        status: String,
        blockDone: Int = 0,
        blockTotal: Int = 100,
        updatedAt: Long = 1_000L,
        bookId: Long = 1L,
    ) = BookTranslationSummary(
        jobId = jobId,
        bookId = bookId,
        status = status,
        blockDone = blockDone,
        blockTotal = blockTotal,
        updatedAt = updatedAt,
    )

    @Test
    fun noJobsReturnsNotTranslated() {
        val (status, hasCompleted) = resolveBookTranslationStatus(emptyList())
        assertEquals(BookTranslationStatus.NotTranslated, status)
        assertFalse(hasCompleted)
    }

    @Test
    fun singleCompletedJobReturnsTranslated() {
        val (status, hasCompleted) = resolveBookTranslationStatus(
            listOf(summary(jobId = 10L, status = JobStatus.COMPLETED, blockDone = 50, blockTotal = 50))
        )
        assertEquals(BookTranslationStatus.Translated(10L), status)
        assertTrue(hasCompleted)
    }

    @Test
    fun completedJobPlusNewerFailedOrCancelledStillReturnsTranslated() {
        val (statusWithFailed, hasCompletedFailed) = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 20L, status = JobStatus.FAILED, updatedAt = 2_000L),
                summary(jobId = 10L, status = JobStatus.COMPLETED, updatedAt = 1_000L),
            )
        )
        assertEquals(BookTranslationStatus.Translated(10L), statusWithFailed)
        assertTrue(hasCompletedFailed)

        val (statusWithCancelled, hasCompletedCancelled) = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 21L, status = JobStatus.CANCELLED, updatedAt = 3_000L),
                summary(jobId = 10L, status = JobStatus.COMPLETED, updatedAt = 1_000L),
            )
        )
        assertEquals(BookTranslationStatus.Translated(10L), statusWithCancelled)
        assertTrue(hasCompletedCancelled)
    }

    @Test
    fun activeRunningJobWithOlderCompletedReturnsInProgressAndHasCompletedTrue() {
        val (status, hasCompleted) = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 30L, status = JobStatus.RUNNING, blockDone = 45, blockTotal = 100, updatedAt = 2_000L),
                summary(jobId = 10L, status = JobStatus.COMPLETED, blockDone = 100, blockTotal = 100, updatedAt = 1_000L),
            )
        )
        assertEquals(BookTranslationStatus.InProgress(30L, 45), status)
        assertTrue(hasCompleted)
    }

    @Test
    fun allActiveWaitingStatusesResolveToInProgress() {
        val activeStatuses = listOf(
            JobStatus.RUNNING,
            JobStatus.WAITING_BATCH,
            JobStatus.WAITING_NETWORK,
            JobStatus.WAITING_RATE_LIMIT,
        )
        activeStatuses.forEachIndexed { idx, jobStatus ->
            val (status, hasCompleted) = resolveBookTranslationStatus(
                listOf(summary(jobId = idx.toLong() + 1L, status = jobStatus, blockDone = 1, blockTotal = 4))
            )
            assertEquals(BookTranslationStatus.InProgress(idx.toLong() + 1L, 25), status)
            assertFalse(hasCompleted)
        }
    }

    @Test
    fun queuedJobTakesPrecedenceOverCompletedAndPaused() {
        val (status, hasCompleted) = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 40L, status = JobStatus.QUEUED, updatedAt = 3_000L),
                summary(jobId = 30L, status = JobStatus.COMPLETED, updatedAt = 2_000L),
                summary(jobId = 20L, status = JobStatus.PAUSED, blockDone = 10, blockTotal = 20, updatedAt = 1_000L),
            )
        )
        assertEquals(BookTranslationStatus.Queued(40L), status)
        assertTrue(hasCompleted)
    }

    @Test
    fun pausedAndPausedBudgetResolveWithProgress() {
        val (pausedStatus, hasCompleted1) = resolveBookTranslationStatus(
            listOf(summary(jobId = 50L, status = JobStatus.PAUSED, blockDone = 3, blockTotal = 10))
        )
        assertEquals(BookTranslationStatus.Paused(50L, 30), pausedStatus)
        assertFalse(hasCompleted1)

        val (budgetStatus, hasCompleted2) = resolveBookTranslationStatus(
            listOf(summary(jobId = 51L, status = JobStatus.PAUSED_BUDGET, blockDone = 7, blockTotal = 10))
        )
        assertEquals(BookTranslationStatus.Paused(51L, 70), budgetStatus)
        assertFalse(hasCompleted2)
    }

    @Test
    fun onlyFailedOrCancelledReturnsNotTranslated() {
        val (status, hasCompleted) = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 60L, status = JobStatus.FAILED, updatedAt = 2_000L),
                summary(jobId = 61L, status = JobStatus.CANCELLED, updatedAt = 1_000L),
            )
        )
        assertEquals(BookTranslationStatus.NotTranslated, status)
        assertFalse(hasCompleted)
    }

    @Test
    fun zeroBlockTotalAndOutOfRangeProgressAreSafelyClamped() {
        val (zeroTotal, _) = resolveBookTranslationStatus(
            listOf(summary(jobId = 70L, status = JobStatus.RUNNING, blockDone = 5, blockTotal = 0))
        )
        assertEquals(BookTranslationStatus.InProgress(70L, 0), zeroTotal)

        val (over100, _) = resolveBookTranslationStatus(
            listOf(summary(jobId = 71L, status = JobStatus.PAUSED, blockDone = 150, blockTotal = 100))
        )
        assertEquals(BookTranslationStatus.Paused(71L, 100), over100)
    }
}
