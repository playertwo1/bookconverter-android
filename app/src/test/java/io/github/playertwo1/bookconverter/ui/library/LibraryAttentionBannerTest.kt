package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.data.Book
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class LibraryAttentionBannerTest {

    private fun sampleItem(
        id: Long,
        status: EnrichmentStatus,
        importedAt: Long = id * 100L,
    ) = LibraryBookItem(
        book = Book(
            id = id,
            title = "Livro $id",
            author = "Autor $id",
            language = "pt",
            format = "EPUB",
            sha256 = "sha-$id",
            privatePath = "/tmp/$id.epub",
            sourceName = "$id.epub",
            sizeBytes = 1024L,
            importedAt = importedAt,
            enrichmentStatus = status.storageValue,
        ),
        translationStatus = BookTranslationStatus.NotTranslated,
        hasCompletedTranslation = false,
        latestCompletedJobId = null,
    )

    @Test
    fun selectEnrichmentAttentionItemsPrioritizesNeedsReviewThenFailedThenWaitingNetwork() {
        val items = listOf(
            sampleItem(1L, EnrichmentStatus.ENRICHED, importedAt = 500L),
            sampleItem(2L, EnrichmentStatus.WAITING_NETWORK, importedAt = 400L),
            sampleItem(3L, EnrichmentStatus.FAILED, importedAt = 300L),
            sampleItem(4L, EnrichmentStatus.NEEDS_REVIEW, importedAt = 100L),
            sampleItem(5L, EnrichmentStatus.LOCAL_ONLY, importedAt = 600L),
            sampleItem(6L, EnrichmentStatus.NEEDS_REVIEW, importedAt = 200L),
            sampleItem(7L, EnrichmentStatus.NOT_FOUND, importedAt = 700L),
        )

        val selected = selectEnrichmentAttentionItems(items)

        assertEquals(listOf(6L, 4L, 3L, 2L), selected.map { it.book.id })
    }

    @Test
    fun enrichmentRetryTrackerTracksInFlightBookIdsAndIgnoresDuplicateTaps() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)

        try {
            val tracker = EnrichmentRetryTracker(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                retryAction = { bookId ->
                    calls.incrementAndGet()
                    if (bookId == 1L) gate1.await() else gate2.await()
                },
            )

            tracker.retry(1L)
            tracker.retry(1L) // duplicate tap while in flight should be ignored
            tracker.retry(2L)

            assertEquals(setOf(1L, 2L), tracker.retryingBookIds.value)
            assertEquals(2, calls.get())

            gate1.complete(Unit)
            assertEquals(setOf(2L), tracker.retryingBookIds.value)

            gate2.complete(Unit)
            assertTrue(tracker.retryingBookIds.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun enrichmentRetryTrackerClearsBookIdWhenActionFails() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val tracker = EnrichmentRetryTracker(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                retryAction = { throw IllegalStateException("Falha de rede") },
            )

            tracker.retry(42L)

            assertFalse(42L in tracker.retryingBookIds.value)
        } finally {
            scope.cancel()
        }
    }
}
