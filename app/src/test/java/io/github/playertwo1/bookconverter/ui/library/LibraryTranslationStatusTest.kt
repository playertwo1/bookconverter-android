package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookDeleteResult
import io.github.playertwo1.bookconverter.data.BookTranslationSummary
import io.github.playertwo1.bookconverter.data.JobStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTranslationStatusTest {

    private fun sampleBook(id: Long = 1L) = Book(
        id = id,
        title = "Duna",
        author = "Frank Herbert",
        language = "en",
        format = "EPUB",
        sha256 = "sha-$id",
        privatePath = "/tmp/duna-$id.epub",
        sourceName = "duna.epub",
        sizeBytes = 2048L,
        importedAt = 1_000L,
    )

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
            listOf(summary(jobId = 10L, status = JobStatus.COMPLETED, blockDone = 50, blockTotal = 50)),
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
            ),
        )
        assertEquals(BookTranslationStatus.Translated(10L), statusWithFailed)
        assertTrue(hasCompletedFailed)

        val (statusWithCancelled, hasCompletedCancelled) = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 21L, status = JobStatus.CANCELLED, updatedAt = 3_000L),
                summary(jobId = 10L, status = JobStatus.COMPLETED, updatedAt = 1_000L),
            ),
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
            ),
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
                listOf(summary(jobId = idx.toLong() + 1L, status = jobStatus, blockDone = 1, blockTotal = 4)),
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
            ),
        )
        assertEquals(BookTranslationStatus.Queued(40L), status)
        assertTrue(hasCompleted)
    }

    @Test
    fun pausedAndPausedBudgetResolveWithProgress() {
        val (pausedStatus, hasCompleted1) = resolveBookTranslationStatus(
            listOf(summary(jobId = 50L, status = JobStatus.PAUSED, blockDone = 3, blockTotal = 10)),
        )
        assertEquals(BookTranslationStatus.Paused(50L, 30), pausedStatus)
        assertFalse(hasCompleted1)

        val (budgetStatus, hasCompleted2) = resolveBookTranslationStatus(
            listOf(summary(jobId = 51L, status = JobStatus.PAUSED_BUDGET, blockDone = 7, blockTotal = 10)),
        )
        assertEquals(BookTranslationStatus.Paused(51L, 70), budgetStatus)
        assertFalse(hasCompleted2)
    }

    @Test
    fun onlyFailedOrCancelledResolvesMostRecentTerminalStatusAndActions() {
        val failedResolution = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 60L, status = JobStatus.FAILED, blockDone = 25, blockTotal = 100, updatedAt = 2_000L),
                summary(jobId = 61L, status = JobStatus.CANCELLED, blockDone = 10, blockTotal = 100, updatedAt = 1_000L),
            ),
        )
        assertEquals(BookTranslationStatus.Failed(60L, 25), failedResolution.status)
        assertFalse(failedResolution.hasCompleted)
        assertTrue(failedResolution.activeJobHasProgress)
        val failedItem = LibraryBookItem(
            book = sampleBook(),
            translationStatus = failedResolution.status,
            hasCompletedTranslation = failedResolution.hasCompleted,
            latestCompletedJobId = failedResolution.latestCompletedJobId,
            activeJobHasProgress = failedResolution.activeJobHasProgress,
        )
        assertEquals(BookRowActions(reviewJobId = 60L, showOpenActivity = true), resolveBookRowActions(failedItem))

        val cancelledResolution = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 60L, status = JobStatus.FAILED, blockDone = 0, blockTotal = 100, updatedAt = 1_000L),
                summary(jobId = 61L, status = JobStatus.CANCELLED, blockDone = 0, blockTotal = 100, updatedAt = 3_000L),
            ),
        )
        assertEquals(BookTranslationStatus.Cancelled(61L, 0), cancelledResolution.status)
        assertFalse(cancelledResolution.hasCompleted)
        assertFalse(cancelledResolution.activeJobHasProgress)
        val cancelledItem = LibraryBookItem(
            book = sampleBook(),
            translationStatus = cancelledResolution.status,
            hasCompletedTranslation = cancelledResolution.hasCompleted,
            latestCompletedJobId = cancelledResolution.latestCompletedJobId,
            activeJobHasProgress = cancelledResolution.activeJobHasProgress,
        )
        assertEquals(BookRowActions(reviewJobId = null, showOpenActivity = true), resolveBookRowActions(cancelledItem))
    }

    @Test
    fun filterLibraryBookItemsMatchesTitleAndAuthorCaseInsensitivelyWithinActiveFilter() {
        val dune = LibraryBookItem(
            book = sampleBook(1L).copy(title = "Duna", author = "Frank Herbert"),
            translationStatus = BookTranslationStatus.Translated(10L),
            hasCompletedTranslation = true,
        )
        val foundation = LibraryBookItem(
            book = sampleBook(2L).copy(title = "Fundação", author = "Isaac Asimov"),
            translationStatus = BookTranslationStatus.NotTranslated,
            hasCompletedTranslation = false,
        )
        val noAuthor = LibraryBookItem(
            book = sampleBook(3L).copy(title = "Manual Sem Autor", author = null),
            translationStatus = BookTranslationStatus.NotTranslated,
            hasCompletedTranslation = false,
        )
        val items = listOf(dune, foundation, noAuthor)

        assertEquals(items, filterLibraryBookItems(items, LibraryFilter.ALL, "   "))
        assertEquals(listOf(dune), filterLibraryBookItems(items, LibraryFilter.ALL, "herbert"))
        assertEquals(listOf(foundation), filterLibraryBookItems(items, LibraryFilter.PENDING, "FUNDAÇÃO"))
        assertEquals(emptyList<LibraryBookItem>(), filterLibraryBookItems(items, LibraryFilter.TRANSLATED, "asimov"))
        assertEquals(listOf(noAuthor), filterLibraryBookItems(items, LibraryFilter.PENDING, "manual"))
    }

    @Test
    fun zeroBlockTotalAndOutOfRangeProgressAreSafelyClamped() {
        val (zeroTotal, _) = resolveBookTranslationStatus(
            listOf(summary(jobId = 70L, status = JobStatus.RUNNING, blockDone = 5, blockTotal = 0)),
        )
        assertEquals(BookTranslationStatus.InProgress(70L, 0), zeroTotal)

        val (over100, _) = resolveBookTranslationStatus(
            listOf(summary(jobId = 71L, status = JobStatus.PAUSED, blockDone = 150, blockTotal = 100)),
        )
        assertEquals(BookTranslationStatus.Paused(71L, 100), over100)
    }

    @Test
    fun combinedActiveAndOlderCompletedExposesLatestCompletedJobIdAndActiveProgress() {
        val resolution = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 30L, status = JobStatus.RUNNING, blockDone = 12, blockTotal = 100, updatedAt = 3_000L),
                summary(jobId = 20L, status = JobStatus.COMPLETED, blockDone = 100, blockTotal = 100, updatedAt = 2_000L),
                summary(jobId = 10L, status = JobStatus.COMPLETED, blockDone = 100, blockTotal = 100, updatedAt = 1_000L),
            ),
        )
        assertEquals(BookTranslationStatus.InProgress(30L, 12), resolution.status)
        assertTrue(resolution.hasCompleted)
        assertEquals(20L, resolution.latestCompletedJobId)
        assertTrue(resolution.activeJobHasProgress)

        val item = LibraryBookItem(
            book = sampleBook(),
            translationStatus = resolution.status,
            hasCompletedTranslation = resolution.hasCompleted,
            latestCompletedJobId = resolution.latestCompletedJobId,
            activeJobHasProgress = resolution.activeJobHasProgress,
        )
        assertEquals(BookRowActions(reviewJobId = 20L, showOpenActivity = true), resolveBookRowActions(item))
    }

    @Test
    fun activeZeroProgressWithoutCompletedOnlyExposesActivityAction() {
        val resolution = resolveBookTranslationStatus(
            listOf(summary(jobId = 80L, status = JobStatus.RUNNING, blockDone = 0, blockTotal = 50, updatedAt = 2_000L)),
        )
        assertEquals(BookTranslationStatus.InProgress(80L, 0), resolution.status)
        assertFalse(resolution.hasCompleted)
        assertNull(resolution.latestCompletedJobId)
        assertFalse(resolution.activeJobHasProgress)

        val item = LibraryBookItem(
            book = sampleBook(),
            translationStatus = resolution.status,
            hasCompletedTranslation = resolution.hasCompleted,
            latestCompletedJobId = resolution.latestCompletedJobId,
            activeJobHasProgress = resolution.activeJobHasProgress,
        )
        assertEquals(BookRowActions(reviewJobId = null, showOpenActivity = true), resolveBookRowActions(item))
    }

    @Test
    fun activeOrPausedWithProgressWithoutCompletedExposesBothReviewAndActivity() {
        val activeRes = resolveBookTranslationStatus(
            listOf(summary(jobId = 81L, status = JobStatus.RUNNING, blockDone = 5, blockTotal = 50)),
        )
        assertTrue(activeRes.activeJobHasProgress)
        assertNull(activeRes.latestCompletedJobId)
        val activeItem = LibraryBookItem(
            book = sampleBook(),
            translationStatus = activeRes.status,
            hasCompletedTranslation = activeRes.hasCompleted,
            latestCompletedJobId = activeRes.latestCompletedJobId,
            activeJobHasProgress = activeRes.activeJobHasProgress,
        )
        assertEquals(BookRowActions(reviewJobId = 81L, showOpenActivity = true), resolveBookRowActions(activeItem))

        val pausedRes = resolveBookTranslationStatus(
            listOf(summary(jobId = 82L, status = JobStatus.PAUSED, blockDone = 8, blockTotal = 40)),
        )
        assertTrue(pausedRes.activeJobHasProgress)
        assertNull(pausedRes.latestCompletedJobId)
        val pausedItem = LibraryBookItem(
            book = sampleBook(),
            translationStatus = pausedRes.status,
            hasCompletedTranslation = pausedRes.hasCompleted,
            latestCompletedJobId = pausedRes.latestCompletedJobId,
            activeJobHasProgress = pausedRes.activeJobHasProgress,
        )
        assertEquals(BookRowActions(reviewJobId = 82L, showOpenActivity = true), resolveBookRowActions(pausedItem))
    }

    @Test
    fun queuedWithOlderCompletedExposesCompletedJobIdAndActivity() {
        val resolution = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 90L, status = JobStatus.QUEUED, blockDone = 0, blockTotal = 100, updatedAt = 3_000L),
                summary(jobId = 15L, status = JobStatus.COMPLETED, blockDone = 100, blockTotal = 100, updatedAt = 1_000L),
            ),
        )
        assertEquals(BookTranslationStatus.Queued(90L), resolution.status)
        assertTrue(resolution.hasCompleted)
        assertEquals(15L, resolution.latestCompletedJobId)
        assertFalse(resolution.activeJobHasProgress)

        val item = LibraryBookItem(
            book = sampleBook(),
            translationStatus = resolution.status,
            hasCompletedTranslation = resolution.hasCompleted,
            latestCompletedJobId = resolution.latestCompletedJobId,
            activeJobHasProgress = resolution.activeJobHasProgress,
        )
        assertEquals(BookRowActions(reviewJobId = 15L, showOpenActivity = true), resolveBookRowActions(item))
    }

    @Test
    fun translatedAndNotTranslatedRowActionsMatchExpectedDestinations() {
        val translatedItem = LibraryBookItem(
            book = sampleBook(),
            translationStatus = BookTranslationStatus.Translated(jobId = 10L),
            hasCompletedTranslation = true,
            latestCompletedJobId = 10L,
            activeJobHasProgress = false,
        )
        assertEquals(BookRowActions(reviewJobId = 10L, showOpenActivity = false), resolveBookRowActions(translatedItem))

        val notTranslatedItem = LibraryBookItem(
            book = sampleBook(),
            translationStatus = BookTranslationStatus.NotTranslated,
            hasCompletedTranslation = false,
            latestCompletedJobId = null,
            activeJobHasProgress = false,
        )
        assertEquals(BookRowActions(reviewJobId = null, showOpenActivity = false), resolveBookRowActions(notTranslatedItem))
    }

    @Test
    fun resolutionCountsTotalAndActiveOrQueuedTranslationsAccurately() {
        val resolution = resolveBookTranslationStatus(
            listOf(
                summary(jobId = 1L, status = JobStatus.RUNNING, updatedAt = 5_000L),
                summary(jobId = 2L, status = JobStatus.QUEUED, updatedAt = 4_000L),
                summary(jobId = 3L, status = JobStatus.WAITING_BATCH, updatedAt = 3_000L),
                summary(jobId = 4L, status = JobStatus.PAUSED, updatedAt = 2_000L),
                summary(jobId = 5L, status = JobStatus.COMPLETED, updatedAt = 1_000L),
            ),
        )
        assertEquals(5, resolution.totalTranslations)
        assertEquals(3, resolution.activeOrQueuedTranslations)
    }

    @Test
    fun libraryDeleteControllerTransitionsDeletingStateAndReportsMessages() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val messages = mutableListOf<String>()
        val gate = CompletableDeferred<BookDeleteResult>()
        var finishedCount = 0

        try {
            val controller = LibraryDeleteController(
                scope = scope,
                deleteAction = { gate.await() },
                onMessage = { messages += it },
            )

            controller.deleteBook(42L) { finishedCount++ }
            assertEquals(42L, controller.deletingBookId.value)

            // Concurrent delete request while in flight is ignored
            controller.deleteBook(99L) { finishedCount++ }
            assertEquals(42L, controller.deletingBookId.value)

            gate.complete(BookDeleteResult.Deleted(42L, "Duna", 2L * 1024L * 1024L, true))
            assertNull(controller.deletingBookId.value)
            assertEquals(1, finishedCount)
            assertEquals(1, messages.size)
            assertTrue(messages.single().contains("Duna"))
            assertTrue(messages.single().contains("excluído"))

            // Failure path surfaces Portuguese error message and clears deleting state
            val failController = LibraryDeleteController(
                scope = scope,
                deleteAction = { throw IllegalStateException("Erro de disco") },
                onMessage = { messages += it },
            )
            failController.deleteBook(7L) { finishedCount++ }
            assertNull(failController.deletingBookId.value)
            assertEquals(2, finishedCount)
            assertTrue(messages.last().contains("Falha ao excluir livro: Erro de disco"))
        } finally {
            scope.cancel()
        }
    }
}
