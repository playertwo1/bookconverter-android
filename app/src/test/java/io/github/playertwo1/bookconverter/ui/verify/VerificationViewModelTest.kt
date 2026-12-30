package io.github.playertwo1.bookconverter.ui.verify

import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.Verification
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.core.metadata.PendingMetadataReview
import io.github.playertwo1.bookconverter.core.metadata.PendingReviewDiff
import io.github.playertwo1.bookconverter.core.metadata.serializePendingReview
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookDeleteResult
import io.github.playertwo1.bookconverter.data.EnrichmentOutcome
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.TranslationJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class VerificationViewModelTest {

    private fun sampleJob(
        id: Long,
        status: String,
        blockDone: Int = 0,
        blockTotal: Int = 100,
        updatedAt: Long = 1_000L,
    ) = TranslationJob(
        id = id,
        bookId = 1L,
        status = status,
        provider = Provider.OPENAI.name,
        modelId = "gpt-4o",
        blockTotal = blockTotal,
        blockDone = blockDone,
        createdAt = updatedAt - 100L,
        updatedAt = updatedAt,
    )

    private fun sampleBook() = Book(
        id = 1L,
        title = "Moby Dick",
        author = "Herman Melville",
        language = "en",
        format = "EPUB",
        sha256 = "abc123",
        privatePath = "/tmp/moby.epub",
        sourceName = "moby.epub",
        sizeBytes = 1024L,
        importedAt = 100L,
    )

    private fun sampleVerification() = Verification(
        version = "3.0",
        spineDocs = 10,
        tocEntries = 10,
        tocBroken = 0,
        blocks = 200,
        chars = 50_000L,
        coverage = 0.99,
        obfuscatedFonts = false,
    )

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    @Test
    fun retryResetsToLoadingAndTransitionsToReadyAfterInitialFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val attempts = AtomicInteger(0)
        val retryGate = CompletableDeferred<Unit>()
        val book = sampleBook()
        val verification = sampleVerification()

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                verifyAction = {
                    val attempt = attempts.incrementAndGet()
                    if (attempt == 1) {
                        throw EpubException("Arquivo EPUB corrompido")
                    }
                    retryGate.await()
                    VerifyState.Ready(book = book, v = verification, series = null)
                },
            )

            runner.verify()
            waitUntil { runner.state.value is VerifyState.Failed }
            val failed = runner.state.value as VerifyState.Failed
            assertEquals("Arquivo EPUB corrompido", failed.message)

            runner.retry()
            assertEquals(VerifyState.Loading, runner.state.value)

            retryGate.complete(Unit)
            waitUntil { runner.state.value is VerifyState.Ready }
            val ready = runner.state.value as VerifyState.Ready
            assertEquals(book, ready.book)
            assertEquals(verification, ready.v)
            assertEquals(2, attempts.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retrySurfacesUnexpectedExceptionMessage() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                verifyAction = {
                    throw IllegalStateException("Disco indisponível")
                },
            )

            runner.retry()
            waitUntil { runner.state.value is VerifyState.Failed }
            val failed = runner.state.value as VerifyState.Failed
            assertEquals("Falha na verificação: Disco indisponível", failed.message)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun jobsEmittedBeforeAndAfterVerifyPropagateIntoReadyState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val book = sampleBook()
        val verification = sampleVerification()
        val initialJob = sampleJob(id = 10L, status = JobStatus.COMPLETED, blockDone = 100, blockTotal = 100, updatedAt = 1_000L)
        val jobsFlow = MutableStateFlow(listOf(initialJob))
        val verifyGate = CompletableDeferred<Unit>()

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                jobsFlow = jobsFlow,
                verifyAction = {
                    verifyGate.await()
                    VerifyState.Ready(book = book, v = verification, series = null)
                },
            )

            assertEquals(listOf(initialJob), runner.jobs.value)
            runner.verify()
            assertEquals(VerifyState.Loading, runner.state.value)

            verifyGate.complete(Unit)
            waitUntil { runner.state.value is VerifyState.Ready }
            val readyInitial = runner.state.value as VerifyState.Ready
            assertEquals(listOf(initialJob), readyInitial.jobs)

            val activeJob = sampleJob(id = 20L, status = JobStatus.RUNNING, blockDone = 15, blockTotal = 100, updatedAt = 2_000L)
            jobsFlow.value = listOf(activeJob, initialJob)
            waitUntil { (runner.state.value as? VerifyState.Ready)?.jobs == listOf(activeJob, initialJob) }
            assertEquals(listOf(activeJob, initialJob), runner.jobs.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bookChangedWhileVerifyingIsNotReplacedByTheStaleCopy() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val stale = sampleBook()
        val bookFlow = MutableStateFlow<Book?>(stale)
        val verifyGate = CompletableDeferred<Unit>()
        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                bookFlow = bookFlow,
                verifyAction = {
                    verifyGate.await()
                    VerifyState.Ready(book = stale, v = sampleVerification(), series = null)
                },
            )
            runner.verify()
            bookFlow.value = stale.copy(title = "Título novo")
            verifyGate.complete(Unit)

            waitUntil { runner.state.value is VerifyState.Ready }
            assertEquals("Título novo", (runner.state.value as VerifyState.Ready).book.title)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun statusPillFollowsTheSamePrecedenceAsTheLibrary() {
        fun job(id: Long, status: String) = sampleJob(id = id, status = status, blockDone = 1, blockTotal = 10, updatedAt = 100L - id)
        val done = job(3L, JobStatus.COMPLETED)

        assertEquals(1L, jobForStatusPill(listOf(job(1L, JobStatus.WAITING_NETWORK), done))?.id)
        assertEquals(3L, jobForStatusPill(listOf(job(1L, JobStatus.PAUSED_BUDGET), done))?.id)
        assertEquals(2L, jobForStatusPill(listOf(job(1L, JobStatus.FAILED), job(2L, JobStatus.PAUSED_BUDGET)))?.id)
        assertEquals(null, jobForStatusPill(emptyList()))
    }

    @Test
    fun jobsEmittedDuringFailureArePreservedAfterRetrySucceeds() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val book = sampleBook()
        val verification = sampleVerification()
        val attempts = AtomicInteger(0)
        val jobsFlow = MutableStateFlow<List<TranslationJob>>(emptyList())

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                jobsFlow = jobsFlow,
                verifyAction = {
                    if (attempts.incrementAndGet() == 1) {
                        throw EpubException("Erro temporário")
                    }
                    VerifyState.Ready(book = book, v = verification, series = null)
                },
            )

            runner.verify()
            waitUntil { runner.state.value is VerifyState.Failed }

            val queuedJob = sampleJob(id = 30L, status = JobStatus.QUEUED, blockDone = 0, blockTotal = 50, updatedAt = 3_000L)
            jobsFlow.value = listOf(queuedJob)
            assertTrue(runner.state.value is VerifyState.Failed)
            assertEquals(listOf(queuedJob), runner.jobs.value)

            runner.retry()
            waitUntil { runner.state.value is VerifyState.Ready }
            val ready = runner.state.value as VerifyState.Ready
            assertEquals(listOf(queuedJob), ready.jobs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun deleteBookSuccessInvokesCallbackAndClearsDeletingFlag() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gate = CompletableDeferred<BookDeleteResult>()
        val deletedMessages = mutableListOf<String>()
        var finishedCalls = 0

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                verifyAction = { VerifyState.Ready(sampleBook(), sampleVerification(), null) },
                deleteAction = { gate.await() },
            )

            runner.deleteBook(
                onDeleted = { deletedMessages += it },
                onFinished = { finishedCalls++ },
            )
            assertTrue(runner.deleting.value)
            assertNull(runner.deleteError.value)

            gate.complete(BookDeleteResult.Deleted(1L, "Moby Dick", 1024L, true))
            assertFalse(runner.deleting.value)
            assertNull(runner.deleteError.value)
            assertEquals(1, finishedCalls)
            assertEquals(1, deletedMessages.size)
            assertTrue(deletedMessages.single().contains("Moby Dick"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun deleteBookFailureSetsDeleteErrorWithoutInvokingOnDeleted() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var deletedCalled = false
        var finishedCalls = 0

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                verifyAction = { VerifyState.Ready(sampleBook(), sampleVerification(), null) },
                deleteAction = { throw IllegalStateException("Permissão negada") },
            )

            runner.deleteBook(
                onDeleted = { deletedCalled = true },
                onFinished = { finishedCalls++ },
            )
            assertFalse(runner.deleting.value)
            assertFalse(deletedCalled)
            assertEquals(1, finishedCalls)
            assertEquals("Falha ao excluir livro: Permissão negada", runner.deleteError.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun readyStateParsesActivePendingReviewAndIgnoresDismissedOrStaleReview() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val activeReview = PendingMetadataReview(
            revision = 1,
            reason = "ISBN não confirmado",
            sources = listOf(MetadataSource.OPEN_LIBRARY),
            diffs = listOf(PendingReviewDiff(MetadataField.PUBLISHER, null, "Arqueiro", MetadataSource.OPEN_LIBRARY)),
        )
        val initialBook = sampleBook().copy(
            enrichmentStatus = EnrichmentStatus.NEEDS_REVIEW.storageValue,
            pendingReviewJson = serializePendingReview(activeReview),
            metadataRevision = 1,
        )
        val bookFlow = MutableStateFlow<Book?>(initialBook)

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                bookFlow = bookFlow,
                verifyAction = { VerifyState.Ready(book = initialBook, v = sampleVerification()) },
            )
            runner.verify()
            val ready = runner.state.value as VerifyState.Ready
            assertEquals(EnrichmentStatus.NEEDS_REVIEW, ready.enrichmentStatus)
            assertEquals("ISBN não confirmado", ready.pendingReview?.reason)
            assertEquals(1, ready.pendingReview?.diffs?.size)

            bookFlow.value = initialBook.copy(
                pendingReviewJson = serializePendingReview(activeReview.copy(dismissed = true)),
                enrichmentStatus = EnrichmentStatus.LOCAL_ONLY.storageValue,
            )
            val afterDismiss = runner.state.value as VerifyState.Ready
            assertEquals(EnrichmentStatus.LOCAL_ONLY, afterDismiss.enrichmentStatus)
            assertNull(afterDismiss.pendingReview)

            bookFlow.value = initialBook.copy(
                metadataRevision = 2,
                pendingReviewJson = serializePendingReview(activeReview),
            )
            val afterStale = runner.state.value as VerifyState.Ready
            assertNull(afterStale.pendingReview)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun applyDismissAndRetryUpdateBusyStateAndReadyBook() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val review = PendingMetadataReview(
            revision = 1,
            reason = "Divergência",
            sources = listOf(MetadataSource.OPEN_LIBRARY),
            diffs = listOf(PendingReviewDiff(MetadataField.PUBLISHER, null, "Arqueiro", MetadataSource.OPEN_LIBRARY)),
        )
        val initialBook = sampleBook().copy(
            enrichmentStatus = EnrichmentStatus.NEEDS_REVIEW.storageValue,
            pendingReviewJson = serializePendingReview(review),
        )
        val applyGate = CompletableDeferred<Book?>()
        var capturedFields: Set<MetadataField>? = null

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                verifyAction = { VerifyState.Ready(book = initialBook, v = sampleVerification()) },
                applyPendingReviewAction = { fields ->
                    capturedFields = fields
                    applyGate.await()
                },
                dismissPendingReviewAction = {
                    initialBook.copy(
                        enrichmentStatus = EnrichmentStatus.LOCAL_ONLY.storageValue,
                        pendingReviewJson = null,
                    )
                },
                retryEnrichmentAction = {
                    EnrichmentOutcome.Failed(
                        book = initialBook.copy(enrichmentStatus = EnrichmentStatus.FAILED.storageValue),
                        message = "Sem conexão",
                    )
                },
            )
            runner.verify()

            runner.applyPendingReview(setOf(MetadataField.PUBLISHER))
            assertTrue(runner.enrichmentBusy.value)
            assertEquals(setOf(MetadataField.PUBLISHER), capturedFields)

            applyGate.complete(
                initialBook.copy(
                    publisher = "Arqueiro",
                    enrichmentStatus = EnrichmentStatus.ENRICHED.storageValue,
                    pendingReviewJson = null,
                    metadataRevision = 2,
                ),
            )
            assertFalse(runner.enrichmentBusy.value)
            val appliedReady = runner.state.value as VerifyState.Ready
            assertEquals("Arqueiro", appliedReady.book.publisher)
            assertEquals(EnrichmentStatus.ENRICHED, appliedReady.enrichmentStatus)
            assertNull(appliedReady.pendingReview)

            runner.retryEnrichment()
            assertFalse(runner.enrichmentBusy.value)
            assertEquals("Sem conexão", runner.enrichmentError.value)
            assertEquals(EnrichmentStatus.FAILED, (runner.state.value as VerifyState.Ready).enrichmentStatus)

            runner.dismissPendingReview()
            assertFalse(runner.enrichmentBusy.value)
            assertNull(runner.enrichmentError.value)
            assertEquals(EnrichmentStatus.LOCAL_ONLY, (runner.state.value as VerifyState.Ready).enrichmentStatus)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun linkBookToSeriesUpdatesReadyStateWithLinkedSeries() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val book = sampleBook()
        val targetSeries = Series(
            id = 42L,
            name = "Os Relatos da Guerra das Tempestades",
            author = "Brandon Sanderson",
            styleNotes = "",
            glossaryVersion = 1,
            createdAt = 100L,
            updatedAt = 100L,
        )
        var linkedSeriesId: Long? = null

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
                verifyAction = { VerifyState.Ready(book = book, v = sampleVerification(), series = null) },
                linkToSeriesAction = { seriesId ->
                    linkedSeriesId = seriesId
                    targetSeries
                },
            )

            runner.verify()
            waitUntil { runner.state.value is VerifyState.Ready }
            assertNull((runner.state.value as VerifyState.Ready).series)

            runner.linkBookToSeries(42L)
            val updated = runner.state.value as VerifyState.Ready
            assertEquals(42L, linkedSeriesId)
            assertEquals(42L, updated.book.seriesId)
            assertEquals(targetSeries, updated.series)
        } finally {
            scope.cancel()
        }
    }
}
