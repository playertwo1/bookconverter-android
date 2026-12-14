package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.data.PdfPageTranscript
import io.github.playertwo1.bookconverter.data.PdfTranscriptBlock
import io.github.playertwo1.bookconverter.data.SavedScannedPage
import io.github.playertwo1.bookconverter.data.ScannedPageStatus
import io.github.playertwo1.bookconverter.data.ScannedPdfSession
import io.github.playertwo1.bookconverter.data.ScannedPdfSessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ScannedPdfViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleSession(
        docHash: String = "a1b2c3d4e5f6",
        title: String = "Livro",
        pageText: String = "",
        marker: String? = null,
        previewCompleted: Boolean = false,
    ) = ScannedPdfSession(
        docHash = docHash,
        displayName = "livro.pdf",
        title = title,
        pageCount = 2,
        selectedPages = listOf(1, 2),
        previewCompleted = previewCompleted,
        selectedModel = "gpt-5",
        pages = listOf(
            SavedScannedPage(1, "p1", ScannedPageStatus.TRANSCRIBED, pageText, marker),
            SavedScannedPage(2, "p2", ScannedPageStatus.PENDING),
        ),
    )

    @Test
    fun debouncedTextEditsCoalesceRapidKeystrokesIntoSingleWrite() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("debounce-edits"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val saveCount = AtomicInteger(0)
        val latest = AtomicReference(sampleSession())

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 80L,
                saveAction = { session ->
                    saveCount.incrementAndGet()
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            // Simulate rapid keystrokes across title, text, and unreadable marker
            for (i in 1..10) {
                latest.set(
                    sampleSession(
                        title = "Título $i",
                        pageText = "Texto editado $i",
                        marker = if (i == 10) "[borrado]" else null,
                    ),
                )
                controller.scheduleDebouncedSave { latest.get() }
                delay(10L)
            }

            // Wait for debounce window to fire and drain queue
            delay(200L)
            controller.flushPendingSave()

            assertEquals(1, saveCount.get())
            val loaded = store.load("a1b2c3d4e5f6")
            assertEquals(latest.get(), loaded)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun immediateSaveCancelsPendingDebouncedWrite() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("immediate-cancels-debounce"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val saveCount = AtomicInteger(0)

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 120L,
                saveAction = { session ->
                    saveCount.incrementAndGet()
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            val stale = sampleSession(title = "Rascunho")
            val approved = sampleSession(title = "Aprovado", pageText = "Final")

            controller.scheduleDebouncedSave { stale }
            controller.saveImmediate(approved)

            delay(250L)
            controller.flushPendingSave()

            assertEquals(1, saveCount.get())
            assertEquals(approved, store.load("a1b2c3d4e5f6"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun singlePostBatchPersistenceAppliesMissingTranscriptsWithoutDuplicateWrites() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("batch-writes"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val saveCount = AtomicInteger(0)

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 80L,
                saveAction = { session ->
                    saveCount.incrementAndGet()
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            val initialPages = listOf(
                ScannedPageUi(1, "p1"),
                ScannedPageUi(2, "p2"),
                ScannedPageUi(3, "p3"),
            )
            val transcripts = listOf(
                PdfPageTranscript(
                    pageId = "p1",
                    pageNumber = 1,
                    blocks = listOf(
                        PdfTranscriptBlock("b2", order = 1, text = "Segundo parágrafo"),
                        PdfTranscriptBlock("b1", order = 0, text = "Primeiro parágrafo"),
                    ),
                ),
                PdfPageTranscript(
                    pageId = "p2",
                    pageNumber = 2,
                    blocks = listOf(PdfTranscriptBlock("b3", order = 0, text = "Página 2")),
                    unreadableMarker = "[mancha]",
                ),
                PdfPageTranscript(
                    pageId = "p3",
                    pageNumber = 3,
                    blocks = listOf(PdfTranscriptBlock("b4", order = 0, text = "Página 3")),
                ),
            )

            // Simulate onPageTranscribed firing for pages 1 and 2, while page 3 is only in the returned batch
            val appliedPageNumbers = mutableSetOf<Int>()
            var pages = initialPages
            for (t in transcripts.take(2)) {
                appliedPageNumbers += t.pageNumber
                pages = applyTranscriptsToPages(pages, listOf(t))
                controller.saveImmediate(
                    ScannedPdfSession(
                        docHash = "a1b2c3d4e5f6",
                        displayName = "livro.pdf",
                        title = "Livro",
                        pageCount = 3,
                        selectedPages = listOf(1, 2, 3),
                        pages = pages.map {
                            SavedScannedPage(it.pageNumber, it.stableId, it.status, it.text, it.unreadableMarker.ifBlank { null })
                        },
                    ),
                )
            }

            // Apply only missing transcripts in one batch update and persist once
            val missing = transcripts.filter { it.pageNumber !in appliedPageNumbers }
            pages = applyTranscriptsToPages(pages, missing)
            controller.saveImmediate(
                ScannedPdfSession(
                    docHash = "a1b2c3d4e5f6",
                    displayName = "livro.pdf",
                    title = "Livro",
                    pageCount = 3,
                    selectedPages = listOf(1, 2, 3),
                    previewCompleted = true,
                    pages = pages.map {
                        SavedScannedPage(it.pageNumber, it.stableId, it.status, it.text, it.unreadableMarker.ifBlank { null })
                    },
                ),
            )
            controller.flushPendingSave()

            // 2 per-page callbacks + 1 single post-batch save = 3 writes (not 2*3 + 1 = 7)
            assertEquals(3, saveCount.get())
            val loaded = store.load("a1b2c3d4e5f6")
            assertNotNull(loaded)
            assertTrue(loaded!!.previewCompleted)
            assertEquals("Primeiro parágrafo\n\nSegundo parágrafo", loaded.pages[0].text)
            assertEquals("[mancha]", loaded.pages[1].unreadableMarker)
            assertEquals("Página 3", loaded.pages[2].text)
            assertTrue(loaded.pages.all { it.status == ScannedPageStatus.TRANSCRIBED })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun discardCancelsPendingDebouncedSaveAndRunsAfterInFlightSave() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("discard-ordering"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "a1b2c3d4e5f6"
        val inFlightStarted = CountDownLatch(1)
        val allowInFlightToFinish = CountDownLatch(1)
        val blockNextSave = AtomicBoolean(false)

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 60L,
                saveAction = { session ->
                    if (blockNextSave.compareAndSet(true, false)) {
                        inFlightStarted.countDown()
                        allowInFlightToFinish.await(5, TimeUnit.SECONDS)
                    }
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            // Seed existing session on disk
            controller.saveImmediate(sampleSession(docHash = docHash, title = "Inicial"))
            controller.flushPendingSave()
            assertNotNull(store.load(docHash))

            // Start an in-flight save, also schedule a debounced save, then immediately discard
            blockNextSave.set(true)
            controller.saveImmediate(sampleSession(docHash = docHash, title = "Em andamento"))
            assertTrue(inFlightStarted.await(5, TimeUnit.SECONDS))

            controller.scheduleDebouncedSave { sampleSession(docHash = docHash, title = "Atrasado") }
            controller.cancelPendingAndDelete(docHash = docHash)

            allowInFlightToFinish.countDown()
            delay(180L)
            controller.flushPendingSave()

            // Discarded checkpoint must remain deleted and never be recreated by delayed save
            assertNull(store.load(docHash))
        } finally {
            allowInFlightToFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun flushPendingSaveAndOnClearedPersistDebouncedEditsImmediately() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("flush-lifecycle"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "a1b2c3d4e5f6"

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 5_000L,
                saveAction = store::save,
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            val beforeExport = sampleSession(docHash = docHash, title = "Antes de exportar")
            controller.scheduleDebouncedSave { beforeExport }
            controller.flushPendingSave()
            assertEquals(beforeExport, store.load(docHash))

            // Simulate ViewModel.onCleared(): viewModelScope is cancelled before onCleared() runs
            val beforeClear = sampleSession(docHash = docHash, title = "Antes de sair")
            controller.scheduleDebouncedSave { beforeClear }
            scope.cancel()
            controller.flushPendingOnCleared()
            assertEquals(beforeClear, store.load(docHash))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun diskWriteFailureSurfacesNonDestructiveErrorAndKeepsQueueAlive() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("save-error"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failNext = AtomicBoolean(true)
        val surfacedError = AtomicReference<String?>(null)

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 50L,
                saveAction = { session ->
                    if (failNext.compareAndSet(true, false)) {
                        throw IOException("Disco cheio")
                    }
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { error -> surfacedError.set(formatSessionSaveError(error)) },
            )

            val first = sampleSession(title = "Tentativa 1")
            controller.saveImmediate(first)
            controller.flushPendingSave()

            val errorMsg = surfacedError.get()
            assertNotNull(errorMsg)
            assertTrue(errorMsg!!.contains("Disco cheio"))

            // Subsequent write must still succeed on the same serialized queue
            val second = sampleSession(title = "Tentativa 2")
            controller.saveImmediate(second)
            controller.flushPendingSave()
            assertEquals(second, store.load("a1b2c3d4e5f6"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun previewBitmapReplacementDoesNotRecyclePreviousBitmap() {
        class FakePreviewBitmap(val id: Int) {
            var recycled: Boolean = false
                private set
        }

        val flow = MutableStateFlow<FakePreviewBitmap?>(null)
        val first = FakePreviewBitmap(1)
        val second = FakePreviewBitmap(2)

        replacePreviewBitmap(flow, first)
        assertEquals(first, flow.value)

        // Page switch
        replacePreviewBitmap(flow, second)
        assertEquals(second, flow.value)
        assertFalse("Previous preview bitmap must not be recycled synchronously", first.recycled)

        // Discard / onCleared
        replacePreviewBitmap(flow, null)
        assertNull(flow.value)
        assertFalse("Cleared preview bitmap must not be recycled synchronously", second.recycled)
    }
}
