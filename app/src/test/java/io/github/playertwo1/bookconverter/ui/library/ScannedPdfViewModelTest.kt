package io.github.playertwo1.bookconverter.ui.library

import android.graphics.Bitmap
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.data.ChatGptPdfImageTranscriber
import io.github.playertwo1.bookconverter.data.EditablePdfReport
import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import io.github.playertwo1.bookconverter.data.PdfAgentConsent
import io.github.playertwo1.bookconverter.data.PdfAgentId
import io.github.playertwo1.bookconverter.data.PdfAgentRegistry
import io.github.playertwo1.bookconverter.data.PdfImageTranscriber
import io.github.playertwo1.bookconverter.data.PdfPageDescriptor
import io.github.playertwo1.bookconverter.data.PdfPageRenderBackend
import io.github.playertwo1.bookconverter.data.PdfPageTranscript
import io.github.playertwo1.bookconverter.data.PdfPageTranscriptionOutcome
import io.github.playertwo1.bookconverter.data.PdfTranscriptBlock
import io.github.playertwo1.bookconverter.data.PdfTranscriptionWorkflow
import io.github.playertwo1.bookconverter.data.SavedScannedPage
import io.github.playertwo1.bookconverter.data.ScannedPageStatus
import io.github.playertwo1.bookconverter.data.ScannedPdfRepository
import io.github.playertwo1.bookconverter.data.ScannedPdfSession
import io.github.playertwo1.bookconverter.data.ScannedPdfSessionStore
import io.github.playertwo1.bookconverter.data.SerializedRenderSession
import io.github.playertwo1.bookconverter.data.StagedScannedPdf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.measureTimeMillis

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
                debounceMs = 250L,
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
            awaitCondition { saveCount.get() >= 1 }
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
                debounceMs = 300L,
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

            delay(400L)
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

            // Coalescing collapses rapid back-to-back immediate saves to 1..3 writes while persisting all pages
            assertTrue("Expected 1..3 coalesced writes, got ${saveCount.get()}", saveCount.get() in 1..3)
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
            controller.flushPendingOnCleared().join()
            assertEquals(beforeClear, store.load(docHash))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun flushPendingOnClearedDrainsQueuedImmediateSaveAfterScopeCancel() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("clear-queued-save"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "a1b2c3d4e5f6"
        val saveCount = AtomicInteger(0)
        val inFlightStarted = CountDownLatch(1)
        val allowInFlightToFinish = CountDownLatch(1)
        val blockNextSave = AtomicBoolean(true)

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 5_000L,
                saveAction = { session ->
                    if (blockNextSave.compareAndSet(true, false)) {
                        inFlightStarted.countDown()
                        allowInFlightToFinish.await(5, TimeUnit.SECONDS)
                    }
                    saveCount.incrementAndGet()
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            // Hold the worker on the first save so the second saveImmediate stays queued
            controller.saveImmediate(sampleSession(docHash = docHash, title = "Primeiro"))
            assertTrue(inFlightStarted.await(5, TimeUnit.SECONDS))

            val latest = sampleSession(docHash = docHash, title = "Salvo imediato na fila", pageText = "Conteúdo final")
            controller.saveImmediate(latest)

            // Simulate Android cancelling viewModelScope before calling onCleared()
            scope.cancel()
            allowInFlightToFinish.countDown()
            controller.flushPendingOnCleared().join()

            // Repeated call must remain a safe no-op
            controller.flushPendingOnCleared().join()

            assertEquals(2, saveCount.get())
            assertEquals(latest, store.load(docHash))
        } finally {
            allowInFlightToFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun flushPendingOnClearedDrainsQueuedDeleteAndSkipsStaleSaveAfterScopeCancel() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("clear-queued-delete"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "a1b2c3d4e5f6"
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())

        try {
            val initial = sampleSession(docHash = docHash, title = "Existente")
            store.save(initial)
            assertNotNull(store.load(docHash))

            // Cancel scope before enqueuing so operations remain buffered in the queue
            scope.cancel()
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 5_000L,
                saveAction = { session ->
                    events += "save:${session.title}"
                    store.save(session)
                },
                deleteAction = { hash ->
                    events += "delete:$hash"
                    store.delete(hash)
                },
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            controller.saveImmediate(sampleSession(docHash = docHash, title = "Obsoleto"))
            controller.cancelPendingAndDelete(
                docHash = docHash,
                beforeDelete = { events += "before" },
                afterDelete = { events += "after" },
            )

            controller.flushPendingOnCleared().join()

            assertNull(store.load(docHash))
            assertEquals(listOf("before", "delete:$docHash", "after"), events)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun flushPendingOnClearedWaitsForInFlightSaveBeforeRunningQueuedDelete() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("clear-inflight-save-then-delete"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "a1b2c3d4e5f6"
        val inFlightStarted = CountDownLatch(1)
        val allowInFlightToFinish = CountDownLatch(1)
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 5_000L,
                saveAction = { session ->
                    order += "save-start"
                    inFlightStarted.countDown()
                    allowInFlightToFinish.await(5, TimeUnit.SECONDS)
                    store.save(session)
                    order += "save-end"
                },
                deleteAction = { hash ->
                    order += "delete"
                    store.delete(hash)
                },
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            controller.saveImmediate(sampleSession(docHash = docHash, title = "Em andamento"))
            assertTrue(inFlightStarted.await(5, TimeUnit.SECONDS))

            controller.cancelPendingAndDelete(docHash = docHash)
            scope.cancel()

            // flushPendingOnCleared must return immediately without blocking the caller
            val teardownJob = controller.flushPendingOnCleared(
                afterFlush = { order += "after-flush" },
            )
            assertFalse("flushPendingOnCleared must not block while in-flight save holds ioLock", teardownJob.isCompleted)

            // Background teardown must wait on ioLock while the in-flight save is still running
            delay(150L)
            assertFalse(teardownJob.isCompleted)
            assertEquals(listOf("save-start"), order.toList())

            allowInFlightToFinish.countDown()
            teardownJob.join()

            assertNull(store.load(docHash))
            assertEquals(listOf("save-start", "save-end", "delete", "after-flush"), order.toList())
        } finally {
            allowInFlightToFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun flushPendingOnClearedCatchesIoExceptionWithoutCrashing() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("clear-io-error"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "a1b2c3d4e5f6"
        val afterFlushRan = AtomicBoolean(false)

        try {
            scope.cancel()
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 5_000L,
                saveAction = { throw IOException("Disco cheio") },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("onSaveError should not be called on clear", it) },
            )

            controller.saveImmediate(sampleSession(docHash = docHash, title = "Falha"))
            controller.flushPendingOnCleared(afterFlush = { afterFlushRan.set(true) }).join()

            assertTrue("afterFlush cleanup must still run after a save IOException during clear", afterFlushRan.get())
            assertNull(store.load(docHash))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun burstSaveImmediateCallsCoalesceSupersededSnapshotsAndPersistAllPages() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("burst-coalesce"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "a1b2c3d4e5f6"
        val totalPages = 50
        val saveCount = AtomicInteger(0)
        val inFlightStarted = CountDownLatch(1)
        val allowInFlightToFinish = CountDownLatch(1)
        val blockFirst = AtomicBoolean(true)

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 5_000L,
                saveAction = { session ->
                    if (blockFirst.compareAndSet(true, false)) {
                        inFlightStarted.countDown()
                        allowInFlightToFinish.await(5, TimeUnit.SECONDS)
                    }
                    saveCount.incrementAndGet()
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            fun sessionWithCompletedPages(count: Int) = ScannedPdfSession(
                docHash = docHash,
                displayName = "livro.pdf",
                title = "Burst",
                pageCount = totalPages,
                selectedPages = (1..totalPages).toList(),
                pages = (1..totalPages).map { n ->
                    SavedScannedPage(
                        pageNumber = n,
                        stableId = "p$n",
                        status = if (n <= count) ScannedPageStatus.TRANSCRIBED else ScannedPageStatus.PENDING,
                        text = if (n <= count) "Texto da página $n" else "",
                    )
                },
            )

            // Hold worker on page 1 so pages 2..50 arrive as a burst
            controller.saveImmediate(sessionWithCompletedPages(1))
            assertTrue(inFlightStarted.await(5, TimeUnit.SECONDS))

            for (completed in 2..totalPages) {
                controller.saveImmediate(sessionWithCompletedPages(completed))
            }

            allowInFlightToFinish.countDown()
            controller.flushPendingSave()

            assertEquals(2, saveCount.get())
            val loaded = store.load(docHash)
            assertNotNull(loaded)
            assertEquals(totalPages, loaded!!.pages.size)
            for (n in 1..totalPages) {
                assertEquals(ScannedPageStatus.TRANSCRIBED, loaded.pages[n - 1].status)
                assertEquals("Texto da página $n", loaded.pages[n - 1].text)
            }
        } finally {
            allowInFlightToFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun flushPendingOnClearedReturnsWithoutBlockingAndRunsCleanupOnIoDispatcher() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("async-teardown"))
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-persistence-io")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        val docHash = "a1b2c3d4e5f6"
        val inFlightStarted = CountDownLatch(1)
        val allowInFlightToFinish = CountDownLatch(1)
        val blockFirst = AtomicBoolean(true)
        val saveThreads = java.util.Collections.synchronizedList(mutableListOf<Pair<Thread, String>>())
        val afterFlushThread = AtomicReference<Pair<Thread, String>?>(null)
        val stagedDeleted = AtomicBoolean(false)

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = ioDispatcher,
                debounceMs = 5_000L,
                saveAction = { session ->
                    saveThreads += Thread.currentThread() to Thread.currentThread().name
                    if (blockFirst.compareAndSet(true, false)) {
                        inFlightStarted.countDown()
                        allowInFlightToFinish.await(5, TimeUnit.SECONDS)
                    }
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            // Start an in-flight save and queue both a superseded save and a pending debounced save
            controller.saveImmediate(sampleSession(docHash = docHash, title = "Em andamento"))
            assertTrue(inFlightStarted.await(5, TimeUnit.SECONDS))

            controller.saveImmediate(sampleSession(docHash = docHash, title = "Superseded"))
            val finalSnapshot = sampleSession(docHash = docHash, title = "Final ao sair", pageText = "Preservado")
            controller.scheduleDebouncedSave { finalSnapshot }
            scope.cancel()

            val callerThread = Thread.currentThread()
            val startNanos = System.nanoTime()
            val teardownJob = controller.flushPendingOnCleared(
                afterFlush = {
                    afterFlushThread.set(Thread.currentThread() to Thread.currentThread().name)
                    stagedDeleted.set(true)
                },
            )
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

            assertFalse("Teardown must still be waiting for in-flight save", teardownJob.isCompleted)
            assertFalse("Staged cleanup must wait for flush to finish", stagedDeleted.get())
            assertTrue("flushPendingOnCleared must return without blocking caller (took ${elapsedMs}ms)", elapsedMs < 500L)

            allowInFlightToFinish.countDown()
            teardownJob.join()

            assertTrue(stagedDeleted.get())
            assertEquals(finalSnapshot, store.load(docHash))
            // Only the initial in-flight save + 1 coalesced teardown save should have executed
            assertEquals(2, saveThreads.size)
            assertTrue(
                "Expected saves on test-persistence-io off caller thread, got $saveThreads",
                saveThreads.all { (thread, name) -> thread !== callerThread && name.startsWith("test-persistence-io") },
            )
            val afterThread = afterFlushThread.get()
            assertNotNull(afterThread)
            assertTrue(
                "Expected afterFlush on test-persistence-io off caller thread, got $afterThread",
                afterThread!!.first !== callerThread && afterThread.second.startsWith("test-persistence-io"),
            )
        } finally {
            allowInFlightToFinish.countDown()
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun debouncedTranscriptionFlushPreservesCompletedPagesOnEarlyStop() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("early-stop-flush"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "earlystop1234"
        val saveCount = AtomicInteger(0)

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 5_000L,
                saveAction = { session ->
                    saveCount.incrementAndGet()
                    store.save(session)
                },
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            val uiState = MutableStateFlow(
                ScannedPdfUiState(
                    displayName = "livro.pdf",
                    title = "Parcial",
                    pageCount = 10,
                    selectedModel = "gpt-5",
                    step = ScannedPdfStep.TRANSCRIBING,
                    progressTotal = 10,
                    pages = (1..10).map { ScannedPageUi(it, "p$it", selected = true) },
                ),
            )
            val completed = AtomicInteger(0)
            val applied = java.util.Collections.synchronizedSet(mutableSetOf<Int>())

            val buildSession = {
                val cur = uiState.value
                ScannedPdfSession(
                    docHash = docHash,
                    displayName = cur.displayName,
                    title = cur.title,
                    pageCount = cur.pageCount,
                    selectedPages = cur.pages.filter { it.selected }.map { it.pageNumber },
                    selectedModel = cur.selectedModel,
                    pages = cur.pages.map {
                        SavedScannedPage(it.pageNumber, it.stableId, it.status, it.text, it.unreadableMarker.ifBlank { null })
                    },
                )
            }

            // Transcribe 5 pages with debounced checkpoints, then stop early before debounce fires
            for (pageNum in 1..5) {
                recordTranscribedPage(
                    uiState = uiState,
                    transcript = PdfPageTranscript(
                        pageId = "p$pageNum",
                        pageNumber = pageNum,
                        blocks = listOf(PdfTranscriptBlock("p$pageNum-b0", 0, "Conteúdo $pageNum")),
                    ),
                    totalTargets = 10,
                    completed = completed,
                    appliedPageNumbers = applied,
                    onPersist = { controller.scheduleDebouncedSave(buildSession) },
                )
            }

            // Simulate catch (CancellationException / ProviderError / Exception) flushing immediately
            controller.flushPendingSaveAsync()
            controller.flushPendingSave()

            assertEquals(1, saveCount.get())
            val loaded = store.load(docHash)
            assertNotNull(loaded)
            for (pageNum in 1..5) {
                assertEquals(ScannedPageStatus.TRANSCRIBED, loaded!!.pages[pageNum - 1].status)
                assertEquals("Conteúdo $pageNum", loaded.pages[pageNum - 1].text)
            }
            for (pageNum in 6..10) {
                assertEquals(ScannedPageStatus.PENDING, loaded!!.pages[pageNum - 1].status)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun hundredPageTranscriptionReducesWriteCountAndSerializedBytesByOrderOfMagnitude() = runBlocking {
        val totalPages = 100
        val pageBody = "Parágrafo transcrito com fidelidade do livro digitalizado. ".repeat(50) // ~3 KB per page
        val baselineDir = tempFolder.newFolder("amp-baseline")
        val optimizedDir = tempFolder.newFolder("amp-optimized")
        val baselineStore = ScannedPdfSessionStore(baselineDir)
        val optimizedStore = ScannedPdfSessionStore(optimizedDir)
        val docHash = "abcdef1234567890"
        val baselineFile = File(baselineDir, "$docHash.json")
        val optimizedFile = File(optimizedDir, "$docHash.json")

        // Measure uncoalesced per-page immediate writes (prior behavior: 1 full rewrite per page)
        var baselineWrites = 0
        var baselineBytes = 0L
        var baselinePages = (1..totalPages).map { ScannedPageUi(it, "p$it", selected = true) }
        for (pageNum in 1..totalPages) {
            baselinePages = applyTranscriptsToPages(
                baselinePages,
                listOf(
                    PdfPageTranscript(
                        pageId = "p$pageNum",
                        pageNumber = pageNum,
                        blocks = listOf(PdfTranscriptBlock("p$pageNum-b0", 0, "P$pageNum: $pageBody")),
                    ),
                ),
            )
            baselineStore.save(
                ScannedPdfSession(
                    docHash = docHash,
                    displayName = "livro.pdf",
                    title = "Livro 100 Páginas",
                    pageCount = totalPages,
                    selectedPages = (1..totalPages).toList(),
                    selectedModel = "gpt-5",
                    pages = baselinePages.map {
                        SavedScannedPage(it.pageNumber, it.stableId, it.status, it.text, it.unreadableMarker.ifBlank { null })
                    },
                ),
            )
            baselineWrites++
            baselineBytes += baselineFile.length()
        }

        // Measure debounced + coalesced transcription checkpoints with 4 concurrent workers
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val optimizedWrites = AtomicInteger(0)
        val optimizedBytes = AtomicLong(0L)
        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = SessionPersistenceController.DEFAULT_SAVE_DEBOUNCE_MS,
                saveAction = { session ->
                    optimizedStore.save(session)
                    optimizedWrites.incrementAndGet()
                    optimizedBytes.addAndGet(optimizedFile.length())
                },
                deleteAction = optimizedStore::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            val uiState = MutableStateFlow(
                ScannedPdfUiState(
                    displayName = "livro.pdf",
                    title = "Livro 100 Páginas",
                    pageCount = totalPages,
                    selectedModel = "gpt-5",
                    step = ScannedPdfStep.TRANSCRIBING,
                    progressTotal = totalPages,
                    pages = (1..totalPages).map { ScannedPageUi(it, "p$it", selected = true) },
                ),
            )
            val completed = AtomicInteger(0)
            val applied = java.util.Collections.synchronizedSet(mutableSetOf<Int>())

            val buildSession = {
                val cur = uiState.value
                ScannedPdfSession(
                    docHash = docHash,
                    displayName = cur.displayName,
                    title = cur.title,
                    pageCount = cur.pageCount,
                    selectedPages = cur.pages.filter { it.selected }.map { it.pageNumber },
                    selectedModel = cur.selectedModel,
                    pages = cur.pages.map {
                        SavedScannedPage(it.pageNumber, it.stableId, it.status, it.text, it.unreadableMarker.ifBlank { null })
                    },
                )
            }

            val semaphore = Semaphore(4)
            coroutineScope {
                val jobs = (1..totalPages).map { pageNum ->
                    async(Dispatchers.Default) {
                        semaphore.withPermit {
                            delay(2L)
                            recordTranscribedPage(
                                uiState = uiState,
                                transcript = PdfPageTranscript(
                                    pageId = "p$pageNum",
                                    pageNumber = pageNum,
                                    blocks = listOf(PdfTranscriptBlock("p$pageNum-b0", 0, "P$pageNum: $pageBody")),
                                ),
                                totalTargets = totalPages,
                                completed = completed,
                                appliedPageNumbers = applied,
                                onPersist = { controller.scheduleDebouncedSave(buildSession) },
                            )
                        }
                    }
                }
                jobs.forEach { it.await() }
            }

            // Final post-batch immediate persist
            controller.saveImmediate(buildSession())
            controller.flushPendingSave()

            val actualWrites = optimizedWrites.get()
            val actualBytes = optimizedBytes.get()
            assertEquals(totalPages, baselineWrites)
            assertTrue(
                "Expected >=10x fewer writes (baseline=$baselineWrites, optimized=$actualWrites)",
                actualWrites in 1..(baselineWrites / 10),
            )
            assertTrue(
                "Expected >=10x fewer serialized bytes (baseline=$baselineBytes, optimized=$actualBytes)",
                actualBytes in 1L..(baselineBytes / 10L),
            )

            val loaded = optimizedStore.load(docHash)
            assertNotNull(loaded)
            assertEquals(totalPages, loaded!!.pages.size)
            for (pageNum in 1..totalPages) {
                val page = loaded.pages[pageNum - 1]
                assertEquals(ScannedPageStatus.TRANSCRIBED, page.status)
                assertEquals("P$pageNum: $pageBody", page.text)
            }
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
    fun cleanupScannedPdfExportsDirDeletesOnlyScannedPdfFilesAndPreservesSiblingWorkflows() {
        val cacheDir = tempFolder.newFolder("cache")
        val exportsRoot = ExportCacheDirs.root(cacheDir).apply { mkdirs() }
        val scannedPdfDir = ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }
        val pdfConversionDir = ExportCacheDirs.pdfConversion(cacheDir).apply { mkdirs() }
        val reviewDir = ExportCacheDirs.review(cacheDir).apply { mkdirs() }
        val quickTranslateDir = ExportCacheDirs.quickTranslate(cacheDir).apply { mkdirs() }
        val driveUploadsDir = ExportCacheDirs.driveUploads(cacheDir).apply { mkdirs() }

        val scannedPdfShare = File(scannedPdfDir, "livro_editavel.pdf").apply { writeText("scanned-pdf") }
        val scannedPdfTemp = File(scannedPdfDir, "editable-123.pdf").apply { writeText("temp-pdf") }

        val pdfConversionFile = File(pdfConversionDir, "converted-uuid.epub").apply { writeText("converted-epub") }
        val reviewShareFile = File(reviewDir, "livro-pt-BR.epub").apply { writeText("review-epub") }
        val reviewTempFile = File(reviewDir, "tmp_export_1.epub").apply { writeText("review-temp") }
        val quickTranslateFile = File(quickTranslateDir, "tmp_drive_1.pdf").apply { writeText("quick-pdf") }
        val driveUploadFile = File(driveUploadsDir, "tmp_drive_42_1.epub").apply { writeText("drive-epub") }
        val rootLevelFile = File(exportsRoot, "legacy.tmp").apply { writeText("root-file") }

        cleanupScannedPdfExportsDir(scannedPdfDir)

        assertFalse(scannedPdfShare.exists())
        assertFalse(scannedPdfTemp.exists())
        assertTrue(scannedPdfDir.isDirectory)

        assertTrue(pdfConversionFile.exists())
        assertEquals("converted-epub", pdfConversionFile.readText())
        assertTrue(reviewShareFile.exists())
        assertEquals("review-epub", reviewShareFile.readText())
        assertTrue(reviewTempFile.exists())
        assertEquals("review-temp", reviewTempFile.readText())
        assertTrue(quickTranslateFile.exists())
        assertEquals("quick-pdf", quickTranslateFile.readText())
        assertTrue(driveUploadFile.exists())
        assertEquals("drive-epub", driveUploadFile.readText())
        assertTrue(rootLevelFile.exists())
        assertEquals("root-file", rootLevelFile.readText())
    }

    @Test
    fun cleanupScannedPdfExportsDirIsSafeNoOpWhenDirectoryDoesNotExist() {
        val cacheDir = tempFolder.newFolder("missing-cache")
        val missingDir = ExportCacheDirs.scannedPdf(cacheDir)
        assertFalse(missingDir.exists())

        cleanupScannedPdfExportsDir(missingDir)

        assertFalse(missingDir.exists())
    }

    @Test
    fun discardCleanupPreservesActiveFilesInAllOtherExportSubdirectories() = runBlocking {
        val cacheDir = tempFolder.newFolder("discard-isolation-cache")
        val store = ScannedPdfSessionStore(tempFolder.newFolder("discard-isolation-sessions"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "a1b2c3d4e5f6"

        val scannedPdfDir = ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }
        val pdfConversionFile = File(ExportCacheDirs.pdfConversion(cacheDir).apply { mkdirs() }, "converted-1.epub")
            .apply { writeText("pending-conversion") }
        val reviewFile = File(ExportCacheDirs.review(cacheDir).apply { mkdirs() }, "livro-pt-BR.epub")
            .apply { writeText("review-export") }
        val quickTranslateFile = File(ExportCacheDirs.quickTranslate(cacheDir).apply { mkdirs() }, "tmp_drive_1.pdf")
            .apply { writeText("quick-translate-upload") }
        val driveUploadFile = File(ExportCacheDirs.driveUploads(cacheDir).apply { mkdirs() }, "tmp_drive_9_1.epub")
            .apply { writeText("background-drive-upload") }
        val scannedPdfFile = File(scannedPdfDir, "rascunho.pdf").apply { writeText("scanned-share") }

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 50L,
                saveAction = store::save,
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            controller.saveImmediate(sampleSession(docHash = docHash))
            controller.flushPendingSave()
            assertNotNull(store.load(docHash))

            controller.cancelPendingAndDelete(
                docHash = docHash,
                afterDelete = { cleanupScannedPdfExportsDir(scannedPdfDir) },
            )
            controller.flushPendingSave()

            assertNull(store.load(docHash))
            assertFalse(scannedPdfFile.exists())
            assertTrue(pdfConversionFile.exists())
            assertTrue(reviewFile.exists())
            assertTrue(quickTranslateFile.exists())
            assertTrue(driveUploadFile.exists())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun concurrentOnPageTranscribedUpdatesProgressMonotonicallyAndPersistsAllPages() = runBlocking {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("concurrent-progress"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val docHash = "concurrent123456"
        val totalPages = 8

        try {
            val controller = SessionPersistenceController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 80L,
                saveAction = store::save,
                deleteAction = store::delete,
                onSaveError = { throw AssertionError("Unexpected save error", it) },
            )

            val initialPages = (1..totalPages).map { n ->
                ScannedPageUi(pageNumber = n, stableId = "p$n", selected = true)
            }
            val uiState = MutableStateFlow(
                ScannedPdfUiState(
                    displayName = "livro.pdf",
                    title = "Livro Concorrente",
                    pageCount = totalPages,
                    selectedModel = "gpt-5",
                    step = ScannedPdfStep.TRANSCRIBING,
                    progressCurrent = 0,
                    progressTotal = totalPages,
                    pages = initialPages,
                ),
            )

            val completed = AtomicInteger(0)
            val appliedPageNumbers = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
            val observedProgress = java.util.Collections.synchronizedList(mutableListOf<Int>())
            val observerLock = Any()

            val persistCurrent: () -> Unit = {
                controller.saveImmediate {
                    val cur = uiState.value
                    ScannedPdfSession(
                        docHash = docHash,
                        displayName = cur.displayName,
                        title = cur.title,
                        pageCount = cur.pageCount,
                        selectedPages = cur.pages.filter { it.selected }.map { it.pageNumber },
                        selectedModel = cur.selectedModel,
                        pages = cur.pages.map {
                            SavedScannedPage(it.pageNumber, it.stableId, it.status, it.text, it.unreadableMarker.ifBlank { null })
                        },
                    )
                }
            }

            coroutineScope {
                val workers = (totalPages downTo 1).map { pageNum ->
                    async(Dispatchers.Default) {
                        delay(((pageNum % 4) * 10L))
                        val transcript = PdfPageTranscript(
                            pageId = "p$pageNum",
                            pageNumber = pageNum,
                            blocks = listOf(PdfTranscriptBlock("p$pageNum-b0", 0, "Texto da página $pageNum")),
                        )
                        recordTranscribedPage(
                            uiState = uiState,
                            transcript = transcript,
                            totalTargets = totalPages,
                            completed = completed,
                            appliedPageNumbers = appliedPageNumbers,
                            onPersist = persistCurrent,
                        )
                        synchronized(observerLock) {
                            observedProgress += uiState.value.progressCurrent
                        }
                    }
                }
                workers.forEach { it.await() }
            }

            controller.flushPendingSave()

            assertEquals(totalPages, completed.get())
            assertEquals((1..totalPages).toSet(), appliedPageNumbers)
            assertEquals(totalPages, uiState.value.progressCurrent)
            // Verify progress never decreased across observations
            for (i in 1 until observedProgress.size) {
                assertTrue(
                    "progressCurrent must not decrease: $observedProgress",
                    observedProgress[i] >= observedProgress[i - 1],
                )
            }

            val loaded = store.load(docHash)
            assertNotNull(loaded)
            assertEquals(totalPages, loaded!!.pages.size)
            for (pageNum in 1..totalPages) {
                val saved = loaded.pages.first { it.pageNumber == pageNum }
                assertEquals(ScannedPageStatus.TRANSCRIBED, saved.status)
                assertEquals("Texto da página $pageNum", saved.text)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun modelFetchProviderErrorTransitionsToFailedAndRetryRecoversToReady() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val uiState = MutableStateFlow(ScannedPdfUiState())
        val shouldFail = AtomicBoolean(true)
        val providerError = ProviderError(503, "Service unavailable", ErrorKind.SERVER)

        try {
            val controller = ScannedPdfModelsController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                uiState = uiState,
                isConnected = { true },
                accountLabel = { "user@example.com" },
                lastSavedModel = { "gpt-4.1" },
                fetchModels = {
                    if (shouldFail.get()) {
                        throw providerError
                    }
                    listOf("gpt-5", "gpt-4.1")
                },
            )

            controller.refresh(forceReload = false)
            awaitCondition { uiState.value.modelsState is ScannedPdfModelsState.Failed }

            assertTrue(uiState.value.codexConnected)
            assertEquals("user@example.com", uiState.value.codexAccount)
            assertEquals(ScannedPdfModelsState.Failed(providerError.userMessage), uiState.value.modelsState)

            // Retry recovers to Ready and picks saved model
            shouldFail.set(false)
            controller.refresh(forceReload = true)
            awaitCondition { uiState.value.modelsState is ScannedPdfModelsState.Ready }

            assertEquals(ScannedPdfModelsState.Ready(listOf("gpt-5", "gpt-4.1")), uiState.value.modelsState)
            assertEquals("gpt-4.1", uiState.value.selectedModel)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun modelFetchGenericExceptionTransitionsToFailed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val uiState = MutableStateFlow(ScannedPdfUiState())

        try {
            val controller = ScannedPdfModelsController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                uiState = uiState,
                isConnected = { true },
                accountLabel = { "conta conectada" },
                lastSavedModel = { null },
                fetchModels = { throw IOException("timeout") },
            )

            controller.refresh(forceReload = false)
            awaitCondition { uiState.value.modelsState is ScannedPdfModelsState.Failed }

            val failed = uiState.value.modelsState as ScannedPdfModelsState.Failed
            assertTrue(failed.message.contains("Falha ao listar modelos"))
            assertTrue(failed.message.contains("timeout"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun modelFetchEmptyCatalogProducesEmptyReadyStateWithNoSelectedModel() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val uiState = MutableStateFlow(ScannedPdfUiState())

        try {
            val controller = ScannedPdfModelsController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                uiState = uiState,
                isConnected = { true },
                accountLabel = { "conta conectada" },
                lastSavedModel = { "gpt-5" },
                fetchModels = { emptyList() },
            )

            controller.refresh(forceReload = false)
            awaitCondition { uiState.value.modelsState is ScannedPdfModelsState.Ready }

            assertEquals(ScannedPdfModelsState.Ready(emptyList()), uiState.value.modelsState)
            assertNull(uiState.value.selectedModel)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun disconnectCancelsInFlightModelFetchClearsStaleModelsAndResetsToDisconnected() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val uiState = MutableStateFlow(ScannedPdfUiState())
        val connected = AtomicBoolean(true)
        val blockNextFetch = AtomicBoolean(false)
        val inFlightStarted = CountDownLatch(1)
        val allowInFlightToFinish = CountDownLatch(1)

        try {
            val controller = ScannedPdfModelsController(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                uiState = uiState,
                isConnected = { connected.get() },
                accountLabel = { if (connected.get()) "user@example.com" else null },
                lastSavedModel = { "gpt-5" },
                fetchModels = {
                    if (blockNextFetch.compareAndSet(true, false)) {
                        inFlightStarted.countDown()
                        allowInFlightToFinish.await(5, TimeUnit.SECONDS)
                    }
                    listOf("gpt-5", "gpt-4.1")
                },
            )

            // Initial connected fetch succeeds
            controller.refresh(forceReload = false)
            awaitCondition { uiState.value.modelsState is ScannedPdfModelsState.Ready }
            assertEquals(ScannedPdfModelsState.Ready(listOf("gpt-5", "gpt-4.1")), uiState.value.modelsState)
            assertEquals("gpt-5", uiState.value.selectedModel)

            // Start a slow reload, then disconnect while it is in flight
            blockNextFetch.set(true)
            controller.refresh(forceReload = true)
            assertTrue(inFlightStarted.await(5, TimeUnit.SECONDS))
            assertEquals(ScannedPdfModelsState.Loading, uiState.value.modelsState)

            connected.set(false)
            controller.refresh(forceReload = false)
            awaitCondition { uiState.value.modelsState == ScannedPdfModelsState.Disconnected }

            assertFalse(uiState.value.codexConnected)
            assertNull(uiState.value.codexAccount)
            assertEquals(ScannedPdfModelsState.Disconnected, uiState.value.modelsState)
            assertNull(uiState.value.selectedModel)

            // Unblock the cancelled in-flight fetch and confirm it cannot clobber Disconnected
            allowInFlightToFinish.countDown()
            delay(100L)

            assertFalse(uiState.value.codexConnected)
            assertEquals(ScannedPdfModelsState.Disconnected, uiState.value.modelsState)
            assertNull(uiState.value.selectedModel)
        } finally {
            allowInFlightToFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun modelsControllerRefreshRunsProviderChecksAndFetchOnIoDispatcher() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-scanned-pdf-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val uiState = MutableStateFlow(ScannedPdfUiState())
        val connected = AtomicBoolean(true)
        val recordedThreads = CopyOnWriteArrayList<Pair<String, String>>()

        try {
            val controller = ScannedPdfModelsController(
                scope = scope,
                ioDispatcher = ioDispatcher,
                uiState = uiState,
                isConnected = {
                    recordedThreads += "isConnected" to Thread.currentThread().name
                    connected.get()
                },
                accountLabel = {
                    recordedThreads += "accountLabel" to Thread.currentThread().name
                    "user@example.com"
                },
                lastSavedModel = {
                    recordedThreads += "lastSavedModel" to Thread.currentThread().name
                    "gpt-5"
                },
                fetchModels = {
                    recordedThreads += "fetchModels" to Thread.currentThread().name
                    listOf("gpt-5", "gpt-4.1")
                },
            )

            // Initial load runs all provider checks + fetchModels on IO executor
            controller.refresh(forceReload = false)
            awaitCondition { uiState.value.modelsState is ScannedPdfModelsState.Ready }
            assertEquals("user@example.com", uiState.value.codexAccount)
            assertEquals("gpt-5", uiState.value.selectedModel)

            // Cached refresh (without forceReload) still runs provider checks on IO executor
            val countBeforeCachedRefresh = recordedThreads.size
            controller.refresh(forceReload = false)
            awaitCondition { recordedThreads.size >= countBeforeCachedRefresh + 3 }

            // Disconnected refresh runs isConnected on IO executor and resets state
            connected.set(false)
            controller.refresh(forceReload = false)
            awaitCondition { uiState.value.modelsState == ScannedPdfModelsState.Disconnected }
            assertFalse(uiState.value.codexConnected)
            assertNull(uiState.value.codexAccount)

            val expectedOps = setOf("isConnected", "accountLabel", "lastSavedModel", "fetchModels")
            assertEquals(expectedOps, recordedThreads.map { it.first }.toSet())
            val offIo = recordedThreads.filter { (_, thread) -> !thread.startsWith("test-scanned-pdf-io") }
            assertTrue("All provider/model calls must run on IO executor, but saw: $offIo", offIo.isEmpty())
        } finally {
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun modelsControllerStaleIoProviderSnapshotCannotOverwriteNewerRefresh() = runBlocking {
        val ioExecutor = Executors.newFixedThreadPool(2) { r -> Thread(r, "test-scanned-pdf-race-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val uiState = MutableStateFlow(ScannedPdfUiState())
        val firstSnapshotStarted = CountDownLatch(1)
        val releaseFirstSnapshot = CountDownLatch(1)
        val callIndex = AtomicInteger(0)

        try {
            val controller = ScannedPdfModelsController(
                scope = scope,
                ioDispatcher = ioDispatcher,
                uiState = uiState,
                isConnected = {
                    val idx = callIndex.incrementAndGet()
                    if (idx == 1) {
                        firstSnapshotStarted.countDown()
                        releaseFirstSnapshot.await(5, TimeUnit.SECONDS)
                        true
                    } else {
                        false
                    }
                },
                accountLabel = { "stale@example.com" },
                lastSavedModel = { "gpt-5" },
                fetchModels = { listOf("gpt-5") },
            )

            controller.refresh(forceReload = false)
            assertTrue(firstSnapshotStarted.await(5, TimeUnit.SECONDS))

            // Newer refresh sees disconnected
            controller.refresh(forceReload = false)
            awaitCondition { uiState.value.modelsState == ScannedPdfModelsState.Disconnected }

            // Release the stale connected snapshot and verify it cannot overwrite Disconnected
            releaseFirstSnapshot.countDown()
            delay(100L)

            assertFalse(uiState.value.codexConnected)
            assertNull(uiState.value.codexAccount)
            assertEquals(ScannedPdfModelsState.Disconnected, uiState.value.modelsState)
        } finally {
            releaseFirstSnapshot.countDown()
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun overlappingImportCancelsPriorJobsAndSerializesBeforeStagingReplacement() = runBlocking {
        val workDir = tempFolder.newFolder("import-overlap")
        val activeGeneration = AtomicLong(0L)
        val currentHash = AtomicReference<String?>(null)
        val committedHashes = CopyOnWriteArrayList<String>()
        val events = CopyOnWriteArrayList<String>()

        val firstStageStarted = CountDownLatch(1)
        val releaseFirstStage = CountDownLatch(1)
        val processingStarted = CountDownLatch(1)
        val bitmapStarted = CountDownLatch(1)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val processingJob = scope.launch {
                processingStarted.countDown()
                try {
                    delay(10_000L)
                } finally {
                    events += "processing-ended"
                }
            }
            val bitmapJob = scope.launch {
                bitmapStarted.countDown()
                try {
                    delay(10_000L)
                } finally {
                    events += "bitmap-ended"
                }
            }
            assertTrue(processingStarted.await(5, TimeUnit.SECONDS))
            assertTrue(bitmapStarted.await(5, TimeUnit.SECONDS))

            val gen1 = activeGeneration.incrementAndGet()
            val firstImportJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                performScannedPdfImport(
                    generation = gen1,
                    activeGeneration = activeGeneration,
                    previousImportJob = null,
                    previousProcessingJob = null,
                    previousBitmapJob = null,
                    flushPendingSave = {},
                    stageAndInspect = {
                        firstStageStarted.countDown()
                        releaseFirstStage.await(5, TimeUnit.SECONDS)
                        val f = File(workDir, "docA.pdf").apply { writeText("pdf-a") }
                        StagedScannedPdf("docA", "a.pdf", 2, 5L, f)
                    },
                    loadOrCreateSession = { sampleSession(docHash = it.docHash, title = "Doc A") },
                    currentDocHash = { currentHash.get() },
                    cleanupStaged = { hash ->
                        if (hash != null) File(workDir, "$hash.pdf").delete()
                    },
                    onCommit = { staged, _ ->
                        currentHash.set(staged.docHash)
                        committedHashes += staged.docHash
                    },
                    onFailure = { throw AssertionError("First import should not report failure on cancellation", it) },
                )
            }
            assertTrue(firstStageStarted.await(5, TimeUnit.SECONDS))

            // Start overlapping second import while first import, processing, and bitmap are active
            val gen2 = activeGeneration.incrementAndGet()
            firstImportJob.cancel()
            processingJob.cancel()
            bitmapJob.cancel()

            val secondImportJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                performScannedPdfImport(
                    generation = gen2,
                    activeGeneration = activeGeneration,
                    previousImportJob = firstImportJob,
                    previousProcessingJob = processingJob,
                    previousBitmapJob = bitmapJob,
                    flushPendingSave = { events += "second-flush" },
                    stageAndInspect = {
                        events += "second-stage"
                        val f = File(workDir, "docB.pdf").apply { writeText("pdf-b") }
                        StagedScannedPdf("docB", "b.pdf", 2, 5L, f)
                    },
                    loadOrCreateSession = { sampleSession(docHash = it.docHash, title = "Doc B") },
                    currentDocHash = { currentHash.get() },
                    cleanupStaged = { hash ->
                        if (hash != null) File(workDir, "$hash.pdf").delete()
                    },
                    onCommit = { staged, _ ->
                        currentHash.set(staged.docHash)
                        committedHashes += staged.docHash
                    },
                    onFailure = { throw AssertionError("Second import should succeed", it) },
                )
            }

            // Release the first import so it unwinds and cleans up its orphaned docA.pdf
            releaseFirstStage.countDown()
            secondImportJob.join()

            assertEquals(listOf("docB"), committedHashes)
            assertEquals("docB", currentHash.get())
            assertFalse("Cancelled first import's orphan docA.pdf must be deleted", File(workDir, "docA.pdf").exists())
            assertTrue("Latest import's docB.pdf must remain", File(workDir, "docB.pdf").exists())

            val stageIndex = events.indexOf("second-stage")
            assertTrue("processingJob must finish before second import stages", events.indexOf("processing-ended") in 0 until stageIndex)
            assertTrue("bitmapJob must finish before second import stages", events.indexOf("bitmap-ended") in 0 until stageIndex)
        } finally {
            releaseFirstStage.countDown()
            scope.cancel()
        }
    }

    @Test
    fun switchingDocumentsDeletesPreviousStagedPdfWhileReimportingSameHashPreservesIt() = runBlocking {
        val workDir = tempFolder.newFolder("import-switch-and-reimport")
        val activeGeneration = AtomicLong(0L)
        val currentHash = AtomicReference<String?>(null)
        val cleanedHashes = CopyOnWriteArrayList<String>()

        val cleanup: (String?) -> Unit = { hash ->
            if (hash != null) {
                cleanedHashes += hash
                File(workDir, "$hash.pdf").delete()
            }
        }

        // 1. Import docA
        val gen1 = activeGeneration.incrementAndGet()
        performScannedPdfImport(
            generation = gen1,
            activeGeneration = activeGeneration,
            previousImportJob = null,
            previousProcessingJob = null,
            previousBitmapJob = null,
            flushPendingSave = {},
            stageAndInspect = {
                val f = File(workDir, "docA.pdf").apply { writeText("pdf-a") }
                StagedScannedPdf("docA", "a.pdf", 2, 5L, f)
            },
            loadOrCreateSession = { sampleSession(docHash = it.docHash, title = "Doc A") },
            currentDocHash = { currentHash.get() },
            cleanupStaged = cleanup,
            onCommit = { staged, _ -> currentHash.set(staged.docHash) },
            onFailure = { throw AssertionError("Unexpected failure", it) },
        )
        assertTrue(File(workDir, "docA.pdf").exists())
        assertTrue(cleanedHashes.isEmpty())

        // 2. Re-import same docA hash: must NOT delete docA.pdf
        val gen2 = activeGeneration.incrementAndGet()
        performScannedPdfImport(
            generation = gen2,
            activeGeneration = activeGeneration,
            previousImportJob = null,
            previousProcessingJob = null,
            previousBitmapJob = null,
            flushPendingSave = {},
            stageAndInspect = {
                val f = File(workDir, "docA.pdf")
                StagedScannedPdf("docA", "a.pdf", 2, 5L, f)
            },
            loadOrCreateSession = { sampleSession(docHash = it.docHash, title = "Doc A") },
            currentDocHash = { currentHash.get() },
            cleanupStaged = cleanup,
            onCommit = { staged, _ -> currentHash.set(staged.docHash) },
            onFailure = { throw AssertionError("Unexpected failure", it) },
        )
        assertTrue("Re-importing same hash must keep docA.pdf", File(workDir, "docA.pdf").exists())
        assertTrue("cleanupStaged must not be called for same hash", cleanedHashes.isEmpty())

        // 3. Switch to docB: must delete docA.pdf and keep docB.pdf
        val gen3 = activeGeneration.incrementAndGet()
        performScannedPdfImport(
            generation = gen3,
            activeGeneration = activeGeneration,
            previousImportJob = null,
            previousProcessingJob = null,
            previousBitmapJob = null,
            flushPendingSave = {},
            stageAndInspect = {
                val f = File(workDir, "docB.pdf").apply { writeText("pdf-b") }
                StagedScannedPdf("docB", "b.pdf", 2, 5L, f)
            },
            loadOrCreateSession = { sampleSession(docHash = it.docHash, title = "Doc B") },
            currentDocHash = { currentHash.get() },
            cleanupStaged = cleanup,
            onCommit = { staged, _ -> currentHash.set(staged.docHash) },
            onFailure = { throw AssertionError("Unexpected failure", it) },
        )
        assertFalse("Previous docA.pdf must be deleted when switching to docB", File(workDir, "docA.pdf").exists())
        assertTrue("New docB.pdf must exist", File(workDir, "docB.pdf").exists())
        assertEquals(listOf("docA"), cleanedHashes)
    }

    @Test
    fun cancelledImportCleansUpOrphanStagedFileInNonCancellableWithoutDeletingActiveSession() = runBlocking {
        val workDir = tempFolder.newFolder("import-orphan-cleanup")
        val activeFile = File(workDir, "docActive.pdf").apply { writeText("active") }
        val activeGeneration = AtomicLong(1L)
        val currentHash = AtomicReference<String?>("docActive")
        val loadStarted = CountDownLatch(1)
        val allowLoadToFinish = CountDownLatch(1)
        val failureCalled = AtomicBoolean(false)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val gen = activeGeneration.incrementAndGet()
            val importJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                performScannedPdfImport(
                    generation = gen,
                    activeGeneration = activeGeneration,
                    previousImportJob = null,
                    previousProcessingJob = null,
                    previousBitmapJob = null,
                    flushPendingSave = {},
                    stageAndInspect = {
                        val f = File(workDir, "docOrphan.pdf").apply { writeText("orphan") }
                        StagedScannedPdf("docOrphan", "orphan.pdf", 2, 6L, f)
                    },
                    loadOrCreateSession = {
                        loadStarted.countDown()
                        allowLoadToFinish.await(5, TimeUnit.SECONDS)
                        sampleSession(docHash = it.docHash, title = "Orphan")
                    },
                    currentDocHash = { currentHash.get() },
                    cleanupStaged = { hash ->
                        if (hash != null) File(workDir, "$hash.pdf").delete()
                    },
                    onCommit = { staged, _ -> currentHash.set(staged.docHash) },
                    onFailure = { failureCalled.set(true) },
                )
            }

            assertTrue(loadStarted.await(5, TimeUnit.SECONDS))
            assertTrue("Orphan file exists before cancellation", File(workDir, "docOrphan.pdf").exists())

            // Cancel while session loading is in flight
            activeGeneration.incrementAndGet()
            importJob.cancel()
            allowLoadToFinish.countDown()
            importJob.join()

            assertFalse("Orphan staged PDF must be deleted on cancellation", File(workDir, "docOrphan.pdf").exists())
            assertTrue("Previously active staged PDF must remain intact", activeFile.exists())
            assertEquals("docActive", currentHash.get())
            assertFalse("Cancelled import must not invoke onFailure", failureCalled.get())
        } finally {
            allowLoadToFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun staleCallbacksAndProcessingCancellationAreRejectedAfterGenerationAdvances() = runBlocking {
        val activeGeneration = AtomicLong(1L)
        val oldGeneration = 1L

        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.TRANSCRIBING,
                isBusy = true,
                statusText = "Validando PDF…",
                pages = listOf(ScannedPageUi(1, "p1", selected = true)),
            ),
        )
        val previewFlow = MutableStateFlow<ScannedPreviewState>(ScannedPreviewState.Idle)
        val flushCalled = AtomicBoolean(false)
        val persistCalled = AtomicBoolean(false)
        val completed = AtomicInteger(0)
        val applied = java.util.Collections.synchronizedSet(mutableSetOf<Int>())

        // Advance generation as if a new importPdf() started
        activeGeneration.incrementAndGet()

        // 1. Cancelled processingJob handler must not overwrite new import status text
        applyProcessingCancellation(
            generation = oldGeneration,
            activeGeneration = activeGeneration,
            uiState = uiState,
            flushPendingSaveAsync = { flushCalled.set(true) },
        )
        assertFalse(flushCalled.get())
        assertEquals("Validando PDF…", uiState.value.statusText)
        assertEquals(ScannedPdfStep.TRANSCRIBING, uiState.value.step)

        // 2. Stale onPageTranscribed callback must be rejected
        recordTranscribedPage(
            uiState = uiState,
            transcript = PdfPageTranscript(
                pageId = "p1",
                pageNumber = 1,
                blocks = listOf(PdfTranscriptBlock("b0", 0, "Texto obsoleto")),
            ),
            totalTargets = 1,
            completed = completed,
            appliedPageNumbers = applied,
            onPersist = { persistCalled.set(true) },
            isActive = { activeGeneration.get() == oldGeneration },
        )
        assertFalse(persistCalled.get())
        assertEquals(0, completed.get())
        assertTrue(applied.isEmpty())
        assertEquals("", uiState.value.pages.first().text)
        assertEquals("Validando PDF…", uiState.value.statusText)

        // 3. Stale bitmap render must be rejected
        loadScannedPreviewState(
            target = previewFlow,
            pageNumber = 1,
            generation = oldGeneration,
            activeGeneration = activeGeneration,
            renderBitmap = { throw AssertionError("Stale generation must not render") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        assertEquals(ScannedPreviewState.Idle, previewFlow.value)

        // 4. Stale import failure must not invoke onFailure and must clean up orphan
        val workDir = tempFolder.newFolder("stale-failure")
        val failureInvoked = AtomicBoolean(false)
        performScannedPdfImport(
            generation = oldGeneration,
            activeGeneration = activeGeneration,
            previousImportJob = null,
            previousProcessingJob = null,
            previousBitmapJob = null,
            flushPendingSave = {},
            stageAndInspect = { throw IOException("Falha obsoleta") },
            loadOrCreateSession = { sampleSession(docHash = it.docHash) },
            currentDocHash = { null },
            cleanupStaged = { hash -> if (hash != null) File(workDir, "$hash.pdf").delete() },
            onCommit = { _, _ -> throw AssertionError("Should not commit") },
            onFailure = { failureInvoked.set(true) },
        )
        assertFalse("Stale import failure must not invoke onFailure", failureInvoked.get())

        // 5. User-initiated cancellation on the current generation still updates state normally
        val currentGen = activeGeneration.get()
        applyProcessingCancellation(
            generation = currentGen,
            activeGeneration = activeGeneration,
            uiState = uiState,
            flushPendingSaveAsync = { flushCalled.set(true) },
        )
        assertTrue(flushCalled.get())
        assertEquals(ScannedPdfStep.CONFIGURE, uiState.value.step)
        assertEquals(
            "Envio cancelado. Páginas já concluídas foram preservadas para retomada.",
            uiState.value.statusText,
        )
    }

    @Test
    fun parsePageRangeInputHandlesValidAndInvalidExpressions() {
        val valid = parsePageRangeInput("1-5, 10, 12-13", pageCount = 20)
        assertTrue(valid is PageRangeParseResult.Valid)
        assertEquals(setOf(1, 2, 3, 4, 5, 10, 12, 13), (valid as PageRangeParseResult.Valid).pages)

        assertTrue(parsePageRangeInput("   ", pageCount = 20) is PageRangeParseResult.Invalid)
        assertTrue(parsePageRangeInput("abc", pageCount = 20) is PageRangeParseResult.Invalid)
        assertTrue(parsePageRangeInput("0-5", pageCount = 20) is PageRangeParseResult.Invalid)
        assertTrue(parsePageRangeInput("1-25", pageCount = 20) is PageRangeParseResult.Invalid)
        assertTrue(parsePageRangeInput("10-5", pageCount = 20) is PageRangeParseResult.Invalid)
        assertTrue(parsePageRangeInput("1,,3", pageCount = 20) is PageRangeParseResult.Invalid)
    }

    @Test
    fun applyPageRangeToStateSelectsParsedPagesAndLeavesSelectionUnchangedOnError() {
        val initial = ScannedPdfUiState(
            step = ScannedPdfStep.CONFIGURE,
            pageCount = 10,
            pages = (1..10).map { ScannedPageUi(pageNumber = it, stableId = "p$it", selected = it <= 2) },
        )

        val validResult = applyPageRangeToState(initial, "1-3, 8")
        assertTrue(validResult.applied)
        assertNull(validResult.state.pageRangeError)
        assertEquals(listOf(1, 2, 3, 8), validResult.state.pages.filter { it.selected }.map { it.pageNumber })

        val invalidResult = applyPageRangeToState(validResult.state, "0-600")
        assertFalse(invalidResult.applied)
        assertNotNull(invalidResult.state.pageRangeError)
        assertEquals(
            listOf(1, 2, 3, 8),
            invalidResult.state.pages.filter { it.selected }.map { it.pageNumber },
        )
    }

    @Test
    fun loadScannedPreviewStateEmitsLoadingThenFailedAndIgnoresStaleGenerations() = runBlocking {
        val previewFlow = MutableStateFlow<ScannedPreviewState>(ScannedPreviewState.Idle)
        val activeGen = AtomicLong(1L)
        val observedStates = CopyOnWriteArrayList<ScannedPreviewState>()

        loadScannedPreviewState(
            target = previewFlow,
            pageNumber = 3,
            generation = 1L,
            activeGeneration = activeGen,
            renderBitmap = {
                observedStates += previewFlow.value
                throw IOException("falha de renderização")
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        assertEquals(listOf(ScannedPreviewState.Loading(3)), observedStates.toList())
        val finalState = previewFlow.value
        assertTrue(finalState is ScannedPreviewState.Failed)
        assertEquals(3, (finalState as ScannedPreviewState.Failed).pageNumber)
        assertTrue(finalState.message.contains("falha de renderização"))

        // Stale generation must not overwrite current preview state
        activeGen.incrementAndGet()
        loadScannedPreviewState(
            target = previewFlow,
            pageNumber = 4,
            generation = 1L,
            activeGeneration = activeGen,
            renderBitmap = { throw IOException("obsoleto") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        assertEquals(finalState, previewFlow.value)
    }

    @Test
    fun formatExportedPdfSummaryReflectsTextLayerVerificationCapability() {
        val out = File(tempFolder.root, "saida.pdf")
        val verifiedReport = EditablePdfReport(out, pages = 3, textBytes = 120L, extractedTextVerified = true)
        val unverifiedReport = EditablePdfReport(out, pages = 3, textBytes = 120L, extractedTextVerified = false)

        val verifiedSave = formatExportedPdfSummary(verifiedReport, isShare = false)
        assertTrue(verifiedSave.contains("verificada"))

        val unverifiedSave = formatExportedPdfSummary(unverifiedReport, isShare = false)
        assertFalse(unverifiedSave.contains("camada de texto verificada"))
        assertTrue(unverifiedSave.contains("Android 15"))

        val unverifiedShare = formatExportedPdfSummary(unverifiedReport, isShare = true)
        assertFalse(unverifiedShare.contains("camada de texto verificada"))
        assertTrue(unverifiedShare.contains("Android 15"))
    }

    @Test
    fun prerequisiteHintHelpersAndNextPendingPageWorkAsExpected() {
        assertNotNull(
            configureSendPrerequisiteHint(
                codexConnected = false,
                hasSelectedReadyModel = false,
                externalConsentChecked = false,
                quotaConsentChecked = false,
                pageCount = 5,
                selectedCount = 2,
                requireSelectedPages = true,
                isBusy = false,
            ),
        )
        assertNull(
            configureSendPrerequisiteHint(
                codexConnected = true,
                hasSelectedReadyModel = true,
                externalConsentChecked = true,
                quotaConsentChecked = true,
                pageCount = 5,
                selectedCount = 2,
                requireSelectedPages = true,
                isBusy = false,
            ),
        )
        assertNotNull(
            configureSendPrerequisiteHint(
                codexConnected = true,
                hasSelectedReadyModel = true,
                externalConsentChecked = true,
                quotaConsentChecked = true,
                pageCount = 5,
                selectedCount = 0,
                requireSelectedPages = true,
                isBusy = false,
            ),
        )

        val pendingPage = ScannedPageUi(1, "p1", status = ScannedPageStatus.PENDING)
        val readyPage = ScannedPageUi(2, "p2", status = ScannedPageStatus.TRANSCRIBED, text = "Olá")
        assertNotNull(reviewApprovePrerequisiteHint(pendingPage, isBusy = false))
        assertNull(reviewApprovePrerequisiteHint(readyPage, isBusy = false))

        assertNotNull(reviewExportPrerequisiteHint(hasAnyContent = false, hasPending = false, partialExportConfirmed = false, isBusy = false))
        assertNotNull(reviewExportPrerequisiteHint(hasAnyContent = true, hasPending = true, partialExportConfirmed = false, isBusy = false))
        assertNull(reviewExportPrerequisiteHint(hasAnyContent = true, hasPending = true, partialExportConfirmed = true, isBusy = false))

        val pages = listOf(
            ScannedPageUi(1, "p1", status = ScannedPageStatus.APPROVED, text = "a"),
            ScannedPageUi(2, "p2", status = ScannedPageStatus.FAILED),
            ScannedPageUi(3, "p3", status = ScannedPageStatus.APPROVED, text = "b"),
            ScannedPageUi(4, "p4", status = ScannedPageStatus.PENDING),
        )
        assertEquals(2, findNextPendingOrFailedPage(pages, currentPage = 1))
        assertEquals(4, findNextPendingOrFailedPage(pages, currentPage = 2))
        assertEquals(2, findNextPendingOrFailedPage(pages, currentPage = 4))
        assertNull(findNextPendingOrFailedPage(listOf(ScannedPageUi(1, "p1", status = ScannedPageStatus.APPROVED, text = "a")), currentPage = 1))
    }

    @Test
    fun recordFailedPageMarksPageFailedAdvancesProgressAndPersists() {
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.TRANSCRIBING,
                progressCurrent = 0,
                progressTotal = 2,
                pages = listOf(
                    ScannedPageUi(1, "p1", selected = true),
                    ScannedPageUi(2, "p2", selected = true),
                ),
            ),
        )
        val completed = AtomicInteger(0)
        val applied = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
        val persistCount = AtomicInteger(0)

        recordFailedPage(
            uiState = uiState,
            pageNumber = 2,
            errorMessage = "JSON inválido na página 2",
            totalTargets = 2,
            completed = completed,
            appliedPageNumbers = applied,
            onPersist = { persistCount.incrementAndGet() },
        )

        assertEquals(1, completed.get())
        assertEquals(1, uiState.value.progressCurrent)
        assertEquals(ScannedTranscriptionPhase.TRANSCRIBING, uiState.value.transcriptionPhase)
        assertEquals(ScannedPageStatus.FAILED, uiState.value.pages[1].status)
        assertEquals("JSON inválido na página 2", uiState.value.pages[1].error)
        assertEquals(1, persistCount.get())
        assertTrue(2 in applied)
    }

    @Test
    fun canStartScannedPdfExportBlocksOverlappingExportsWhenBusyOrJobActive() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val activeJob = scope.launch { delay(10_000L) }
        val completedJob = Job().apply { complete() }
        try {
            assertFalse(canStartScannedPdfExport(ScannedPdfUiState(isBusy = true), exportJob = null))
            assertFalse(canStartScannedPdfExport(ScannedPdfUiState(isBusy = false), exportJob = activeJob))
            assertTrue(canStartScannedPdfExport(ScannedPdfUiState(isBusy = false), exportJob = completedJob))
            assertTrue(canStartScannedPdfExport(ScannedPdfUiState(isBusy = false), exportJob = null))
        } finally {
            activeJob.cancel()
            scope.cancel()
        }
    }

    @Test
    fun cleanupScannedPdfExportsDirRecursivelyDeletesStaleSubdirsWhilePreservingActiveDir() {
        val cacheDir = tempFolder.newFolder("cleanup-subdirs-cache")
        val exportsDir = ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }

        val activeDir = File(exportsDir, "saf-active").apply { mkdirs() }
        val activePdf = File(activeDir, "editable.pdf").apply { writeText("active-pdf") }
        val staleSubdir = File(exportsDir, "share-stale").apply { mkdirs() }
        val staleNested = File(staleSubdir, "livro.pdf").apply { writeText("stale-pdf") }
        val flatLegacy = File(exportsDir, "legacy.pdf").apply { writeText("legacy") }

        cleanupScannedPdfExportsDir(exportsDir, activeDirNames = setOf(activeDir.name))

        assertTrue("Active export subdir must be preserved", activeDir.isDirectory)
        assertTrue("Active export PDF must be preserved", activePdf.exists())
        assertEquals("active-pdf", activePdf.readText())
        assertFalse("Stale nested PDF must be deleted", staleNested.exists())
        assertFalse("Stale subdirectory must be deleted recursively", staleSubdir.exists())
        assertFalse("Legacy flat file must be deleted", flatLegacy.exists())
    }

    @Test
    fun safExportWritesToIsolatedSubdirProtectsDuringConcurrentCleanupAndDeletesOnlyOwnDir() = runBlocking {
        val cacheDir = tempFolder.newFolder("saf-isolation-cache")
        val exportsDir = ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }
        val siblingShareDir = File(exportsDir, "share-existing").apply { mkdirs() }
        val siblingSharePdf = File(siblingShareDir, "existing.pdf").apply { writeText("keep-me") }

        val activeGeneration = AtomicLong(1L)
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.REVIEW,
                isBusy = true,
                title = "Livro Teste",
                pageCount = 2,
            ),
        )
        val activeExportDirs = ConcurrentHashMap.newKeySet<String>()
        val capturedTempPdf = AtomicReference<File?>(null)
        val existedAfterConcurrentCleanup = AtomicBoolean(false)

        performScannedPdfSafExport(
            context = ScannedPdfExportContext(
                generation = 1L,
                activeGeneration = activeGeneration,
                uiState = uiState,
                exportsDir = exportsDir,
                activeExportDirs = activeExportDirs,
                ioDispatcher = Dispatchers.IO,
            ),
            flushPendingSave = {},
            writeAndCopy = { tempPdf ->
                capturedTempPdf.set(tempPdf)
                tempPdf.writeText("saf-content")
                assertEquals(exportsDir, tempPdf.parentFile?.parentFile)
                assertTrue(tempPdf.parentFile!!.name in activeExportDirs)

                // Simulate a concurrent cleanup while SAF export is still reading/copying tempPdf
                cleanupScannedPdfExportsDir(exportsDir, activeDirNames = activeExportDirs.toSet())
                existedAfterConcurrentCleanup.set(tempPdf.exists())
                EditablePdfReport(tempPdf, pages = 2, textBytes = 11L, extractedTextVerified = true)
            },
        )

        val tempPdf = capturedTempPdf.get()
        assertNotNull(tempPdf)
        assertTrue("Active SAF temp PDF must survive concurrent cleanup", existedAfterConcurrentCleanup.get())
        assertFalse("SAF temp subdir must be deleted in finally", tempPdf!!.parentFile!!.exists())
        assertTrue("activeExportDirs must be empty after SAF export finishes", activeExportDirs.isEmpty())
        assertEquals(ScannedPdfStep.EXPORTED, uiState.value.step)
        assertFalse(uiState.value.isBusy)
        assertTrue(uiState.value.canShareOrSave)
        assertNull(uiState.value.errorMessage)
        // Sibling share dir was removed by the explicit cleanup call above, not by SAF's finally
        assertFalse(siblingSharePdf.exists())
    }

    @Test
    fun shareExportIsolatesOutputDirRemovesInactiveStaleDirsAndPreservesActiveExportDir() = runBlocking {
        val cacheDir = tempFolder.newFolder("share-isolation-cache")
        val exportsDir = ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }
        val staleShareDir = File(exportsDir, "share-old").apply { mkdirs() }
        val staleShareFile = File(staleShareDir, "old.pdf").apply { writeText("old") }
        val activeSafDir = File(exportsDir, "saf-in-flight").apply { mkdirs() }
        val activeSafFile = File(activeSafDir, "editable.pdf").apply { writeText("in-flight") }

        val activeGeneration = AtomicLong(2L)
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.REVIEW,
                isBusy = true,
                title = "Livro Compartilhado",
                pageCount = 1,
            ),
        )
        val activeExportDirs = ConcurrentHashMap.newKeySet<String>().apply { add(activeSafDir.name) }
        val deliveredFile = AtomicReference<File?>(null)

        performScannedPdfShareExport(
            context = ScannedPdfExportContext(
                generation = 2L,
                activeGeneration = activeGeneration,
                uiState = uiState,
                exportsDir = exportsDir,
                activeExportDirs = activeExportDirs,
                ioDispatcher = Dispatchers.IO,
            ),
            safeFileName = "Livro_Compartilhado",
            flushPendingSave = {},
            writePdf = { out ->
                out.writeText("share-pdf")
                EditablePdfReport(out, pages = 1, textBytes = 9L, extractedTextVerified = true)
            },
            buildSharePayload = { file -> file },
            onReady = { file -> deliveredFile.set(file) },
        )

        val shared = deliveredFile.get()
        assertNotNull("onReady must be invoked for active generation", shared)
        assertEquals("Livro_Compartilhado.pdf", shared!!.name)
        assertEquals(exportsDir, shared.parentFile?.parentFile)
        assertTrue("Shared PDF must remain on disk for FileProvider consumers", shared.exists())
        assertFalse("Inactive stale share dir must be removed", staleShareDir.exists())
        assertFalse("Inactive stale share file must be removed", staleShareFile.exists())
        assertTrue("Active SAF export dir must remain untouched", activeSafFile.exists())
        assertEquals(setOf(activeSafDir.name), activeExportDirs.toSet())
        assertEquals(ScannedPdfStep.EXPORTED, uiState.value.step)
        assertFalse(uiState.value.isBusy)
        assertNull(uiState.value.errorMessage)
    }

    @Test
    fun discardDuringShareExportCancelsCleanlyCleansSubdirAndNeverInvokesOnReady() = runBlocking {
        val cacheDir = tempFolder.newFolder("discard-during-share-cache")
        val exportsDir = ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }
        val activeGeneration = AtomicLong(1L)
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.REVIEW,
                isBusy = true,
                title = "Sessão Antiga",
                pageCount = 1,
            ),
        )
        val activeExportDirs = ConcurrentHashMap.newKeySet<String>()
        val writeStarted = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val onReadyCalled = AtomicBoolean(false)
        val capturedOutFile = AtomicReference<File?>(null)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val exportJob = scope.launch {
                performScannedPdfShareExport(
                    context = ScannedPdfExportContext(
                        generation = 1L,
                        activeGeneration = activeGeneration,
                        uiState = uiState,
                        exportsDir = exportsDir,
                        activeExportDirs = activeExportDirs,
                        ioDispatcher = Dispatchers.IO,
                    ),
                    safeFileName = "Sessao_Antiga",
                    flushPendingSave = {},
                    writePdf = { out ->
                        capturedOutFile.set(out)
                        out.writeText("partial-share")
                        writeStarted.countDown()
                        releaseWrite.await(5, TimeUnit.SECONDS)
                        EditablePdfReport(out, pages = 1, textBytes = 13L, extractedTextVerified = true)
                    },
                    buildSharePayload = { file -> file },
                    onReady = { onReadyCalled.set(true) },
                )
            }

            assertTrue(writeStarted.await(5, TimeUnit.SECONDS))

            // Simulate discardSession() while export is in-flight
            activeGeneration.incrementAndGet()
            exportJob.cancel()
            uiState.value = ScannedPdfUiState(step = ScannedPdfStep.SELECT_PDF, isBusy = false)
            cleanupScannedPdfExportsDir(exportsDir, activeDirNames = activeExportDirs.toSet())
            assertTrue(
                "Discard cleanup must not delete an in-flight export file before it unwinds",
                capturedOutFile.get()!!.exists(),
            )

            releaseWrite.countDown()
            exportJob.join()

            assertFalse("Cancelled share export must never invoke onReady", onReadyCalled.get())
            assertEquals(ScannedPdfStep.SELECT_PDF, uiState.value.step)
            assertFalse(uiState.value.isBusy)
            assertNull("Cancelled export must not show an error banner", uiState.value.errorMessage)
            assertFalse("Cancelled share subdir must be deleted in finally", capturedOutFile.get()!!.parentFile!!.exists())
            assertTrue(activeExportDirs.isEmpty())
        } finally {
            releaseWrite.countDown()
            scope.cancel()
        }
    }

    @Test
    fun importDuringActiveExportCancelsAndJoinsExportBeforeCommittingNewSession() = runBlocking {
        val workDir = tempFolder.newFolder("import-during-export-work")
        val exportsDir = ExportCacheDirs.scannedPdf(tempFolder.newFolder("import-during-export-cache")).apply { mkdirs() }
        val activeGeneration = AtomicLong(1L)
        val currentHash = AtomicReference<String?>("docOld")
        val uiState = MutableStateFlow(ScannedPdfUiState(step = ScannedPdfStep.REVIEW, isBusy = true, title = "Doc Antigo", pageCount = 1))
        val activeExportDirs = ConcurrentHashMap.newKeySet<String>()
        val events = CopyOnWriteArrayList<String>()
        val exportStarted = CountDownLatch(1)
        val releaseExport = CountDownLatch(1)
        val onReadyCalled = AtomicBoolean(false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        try {
            val exportContext = ScannedPdfExportContext(1L, activeGeneration, uiState, exportsDir, activeExportDirs, Dispatchers.IO)
            val exportJob = scope.launch {
                try {
                    performScannedPdfShareExport(
                        context = exportContext,
                        safeFileName = "Doc_Antigo",
                        flushPendingSave = {},
                        writePdf = { out ->
                            out.writeText("old-export")
                            exportStarted.countDown()
                            releaseExport.await(5, TimeUnit.SECONDS)
                            EditablePdfReport(out, pages = 1, textBytes = 10L, extractedTextVerified = true)
                        },
                        buildSharePayload = { it },
                        onReady = { onReadyCalled.set(true) },
                    )
                } finally {
                    events += "export-ended"
                }
            }
            assertTrue(exportStarted.await(5, TimeUnit.SECONDS))

            val gen2 = activeGeneration.incrementAndGet()
            exportJob.cancel()
            val importJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                performScannedPdfImport(
                    generation = gen2,
                    activeGeneration = activeGeneration,
                    previousJobs = ScannedPdfPreviousJobs(exportJob = exportJob),
                    callbacks = ScannedPdfImportCallbacks(
                        flushPendingSave = {},
                        stageAndInspect = {
                            events += "import-stage"
                            val f = File(workDir, "docNew.pdf").apply { writeText("new-pdf") }
                            StagedScannedPdf("docNew", "new.pdf", 2, 7L, f)
                        },
                        loadOrCreateSession = { sampleSession(docHash = it.docHash, title = "Doc Novo") },
                        currentDocHash = { currentHash.get() },
                        cleanupStaged = { hash -> if (hash != null) File(workDir, "$hash.pdf").delete() },
                        onCommit = { staged, session ->
                            events += "import-commit"
                            currentHash.set(staged.docHash)
                            uiState.value = ScannedPdfUiState(step = ScannedPdfStep.CONFIGURE, isBusy = false, title = session.title, pageCount = session.pageCount)
                        },
                        onFailure = { throw AssertionError("New import should succeed", it) },
                    ),
                )
            }

            releaseExport.countDown()
            importJob.join()

            assertFalse("Stale share export must never invoke onReady", onReadyCalled.get())
            assertEquals("docNew", currentHash.get())
            assertEquals(ScannedPdfStep.CONFIGURE, uiState.value.step)
            assertEquals("Doc Novo", uiState.value.title)
            assertNull(uiState.value.errorMessage)
            assertTrue(activeExportDirs.isEmpty())
            assertTrue("previousExportJob must finish before new import stages (events=$events)", events.indexOf("export-ended") in 0 until events.indexOf("import-stage"))
        } finally {
            releaseExport.countDown()
            scope.cancel()
        }
    }

    @Test
    fun safExportCancelledOrStaleDoesNotOverwriteStateOrShowErrorAndCleansTempDir() = runBlocking {
        val cacheDir = tempFolder.newFolder("saf-cancelled-cache")
        val exportsDir = ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }
        val activeGeneration = AtomicLong(1L)
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.REVIEW,
                isBusy = true,
                title = "Sessão Antiga",
                pageCount = 1,
            ),
        )
        val activeExportDirs = ConcurrentHashMap.newKeySet<String>()
        val writeStarted = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val capturedTempPdf = AtomicReference<File?>(null)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val exportJob = scope.launch {
                performScannedPdfSafExport(
                    context = ScannedPdfExportContext(
                        generation = 1L,
                        activeGeneration = activeGeneration,
                        uiState = uiState,
                        exportsDir = exportsDir,
                        activeExportDirs = activeExportDirs,
                        ioDispatcher = Dispatchers.IO,
                    ),
                    flushPendingSave = {},
                    writeAndCopy = { tempPdf ->
                        capturedTempPdf.set(tempPdf)
                        tempPdf.writeText("saf-in-progress")
                        writeStarted.countDown()
                        releaseWrite.await(5, TimeUnit.SECONDS)
                        throw IOException("falha tardia de sessão obsoleta")
                    },
                )
            }

            assertTrue(writeStarted.await(5, TimeUnit.SECONDS))

            // Advance generation and reset state as if user discarded session
            activeGeneration.incrementAndGet()
            exportJob.cancel()
            uiState.value = ScannedPdfUiState(step = ScannedPdfStep.SELECT_PDF, isBusy = false)

            releaseWrite.countDown()
            exportJob.join()

            assertEquals(ScannedPdfStep.SELECT_PDF, uiState.value.step)
            assertFalse(uiState.value.isBusy)
            assertNull("Stale or cancelled SAF export must not set errorMessage", uiState.value.errorMessage)
            assertFalse("Temp SAF subdir must be cleaned up in finally", capturedTempPdf.get()!!.parentFile!!.exists())
            assertTrue(activeExportDirs.isEmpty())
        } finally {
            releaseWrite.countDown()
            scope.cancel()
        }
    }

    @Test
    fun singlePassStreamingDispatchesAllPagesOnceAndStartsPageNineBeforeSlowPageOneFinishes() = runBlocking {
        val pageCount = 16
        val targets = (1..pageCount).map { ScannedPageUi(pageNumber = it, stableId = "p$it") }
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.TRANSCRIBING,
                externalConsentChecked = true,
                quotaConsentChecked = true,
                progressTotal = pageCount,
                pages = targets,
            ),
        )
        val page9Started = CountDownLatch(1)
        val page9StartedBeforePage1Finished = AtomicBoolean(false)
        val metrics = SimulatedRenderMetrics()
        val dispatchedBatchSizes = CopyOnWriteArrayList<Int>()

        val delegate = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                val pageNum = extractPageNumberFromPrompt(prompt)
                if (pageNum == 1) {
                    page9StartedBeforePage1Finished.set(page9Started.await(5, TimeUnit.SECONDS))
                } else {
                    delay(15L)
                }
                """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
            },
            maxConcurrency = ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY,
        )
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(countingTranscriber(delegate, dispatchedBatchSizes))))

        buildSimulatedRenderSession(pageCount, nativeMs = 15L, metrics = metrics) { page ->
            if (page == 9) page9Started.countDown()
        }.use { session ->
            val outcomes = streamTargetPagesSinglePass(
                targets = targets,
                workflow = workflow,
                uiState = uiState,
                completed = AtomicInteger(0),
                renderedCount = AtomicInteger(0),
                isStillActive = { true },
                renderPageJpeg = { page -> session.renderPageEncoded(page, ScannedPdfRepository.MAX_RENDER_DIMENSION_PX, metrics.encode) },
            )
            assertEquals((1..pageCount).toList(), outcomes.map { it.pageNumber })
            assertTrue(outcomes.all { it is PdfPageTranscriptionOutcome.Success })
        }

        assertEquals("Expected single streaming invocation for all 16 pages", listOf(pageCount), dispatchedBatchSizes)
        assertTrue("Page 9 must start before slow page 1 completes (no 8-page barrier)", page9StartedBeforePage1Finished.get())
        assertEquals("Native PdfRenderer concurrency must stay strictly 1", 1, metrics.maxConcurrentNativeRenders.get())
        assertTrue("JPEG compressions must overlap (>= 2), got ${metrics.maxConcurrentJpeg.get()}", metrics.maxConcurrentJpeg.get() >= 2)
        assertEquals(1, uiState.value.currentBatch)
        assertEquals(1, uiState.value.totalBatches)
    }

    @Test
    fun singlePassStreamingBenchmarkOutperformsChunkedEightPageBarrierWithOuterRenderLock() = runBlocking {
        val pageCount = 16
        val targets = (1..pageCount).map { ScannedPageUi(pageNumber = it, stableId = "p$it") }
        val warmupState = MutableStateFlow(ScannedPdfUiState(externalConsentChecked = true, quotaConsentChecked = true))
        streamTargetPagesSinglePass(
            targets = targets.take(4),
            workflow = buildStragglerWorkflow(),
            uiState = warmupState,
            completed = AtomicInteger(0),
            renderedCount = AtomicInteger(0),
            isStillActive = { true },
            renderPageJpeg = { byteArrayOf(it.toByte()) },
        )

        val baselineMetrics = SimulatedRenderMetrics(jpegMs = 60L)
        val baselineMs = measureTimeMillis {
            val outcomes = runChunkedEightPageBaseline(targets, buildStragglerWorkflow(), baselineMetrics)
            assertEquals((1..pageCount).toList(), outcomes.map { it.pageNumber })
        }

        val singlePassMetrics = SimulatedRenderMetrics(jpegMs = 60L)
        val singlePassMs = measureTimeMillis {
            val uiState = MutableStateFlow(ScannedPdfUiState(externalConsentChecked = true, quotaConsentChecked = true, pages = targets))
            buildSimulatedRenderSession(pageCount, nativeMs = 20L, metrics = singlePassMetrics).use { session ->
                val outcomes = streamTargetPagesSinglePass(
                    targets = targets,
                    workflow = buildStragglerWorkflow(),
                    uiState = uiState,
                    completed = AtomicInteger(0),
                    renderedCount = AtomicInteger(0),
                    isStillActive = { true },
                    renderPageJpeg = { page -> session.renderPageEncoded(page, ScannedPdfRepository.MAX_RENDER_DIMENSION_PX, singlePassMetrics.encode) },
                )
                assertEquals((1..pageCount).toList(), outcomes.map { it.pageNumber })
            }
        }

        val speedup = baselineMs.toDouble() / singlePassMs.coerceAtLeast(1L).toDouble()
        println(
            "16-page straggler benchmark: chunked8+outerLock=${baselineMs}ms (maxJpeg=${baselineMetrics.maxConcurrentJpeg.get()}), " +
                "singlePass=${singlePassMs}ms (maxNative=${singlePassMetrics.maxConcurrentNativeRenders.get()}, " +
                "maxJpeg=${singlePassMetrics.maxConcurrentJpeg.get()}), speedup=${"%.2f".format(speedup)}x",
        )
        assertEquals(1, baselineMetrics.maxConcurrentJpeg.get())
        assertEquals(1, singlePassMetrics.maxConcurrentNativeRenders.get())
        assertTrue("Expected parallel JPEG compression (>= 2), got ${singlePassMetrics.maxConcurrentJpeg.get()}", singlePassMetrics.maxConcurrentJpeg.get() >= 2)
        assertTrue(
            "Expected single-pass streaming to beat chunked 8-page + outer lock (baseline=${baselineMs}ms, singlePass=${singlePassMs}ms, speedup=${"%.2f".format(speedup)}x)",
            speedup >= 1.35,
        )
    }

    @Test
    fun singlePassStreamingPreservesFailureIsolationSignedOutAbortAndCancellationClose() = runBlocking {
        val targets = (1..10).map { ScannedPageUi(pageNumber = it, stableId = "p$it") }
        val uiState = MutableStateFlow(ScannedPdfUiState(externalConsentChecked = true, quotaConsentChecked = true, pages = targets))

        // 1) Per-page failure isolation across >8 pages
        val isolatedTranscriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                val pageNum = extractPageNumberFromPrompt(prompt)
                if (pageNum == 4) "invalid-json" else """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
            },
            maxConcurrency = ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY,
        )
        val isolatedOutcomes = streamTargetPagesSinglePass(
            targets = targets,
            workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(isolatedTranscriber))),
            uiState = uiState,
            completed = AtomicInteger(0),
            renderedCount = AtomicInteger(0),
            isStillActive = { true },
            renderPageJpeg = { byteArrayOf(it.toByte()) },
        )
        assertEquals(10, isolatedOutcomes.size)
        assertTrue(isolatedOutcomes[3] is PdfPageTranscriptionOutcome.Failure)
        assertEquals(9, isolatedOutcomes.count { it is PdfPageTranscriptionOutcome.Success })

        // 2) SIGNED_OUT fast-abort
        val signedOutTranscriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, _, _ -> throw ProviderError(401, "Sessão expirada", ErrorKind.SIGNED_OUT) },
            maxConcurrency = ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY,
        )
        try {
            streamTargetPagesSinglePass(
                targets = targets,
                workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(signedOutTranscriber))),
                uiState = uiState,
                completed = AtomicInteger(0),
                renderedCount = AtomicInteger(0),
                isStillActive = { true },
                renderPageJpeg = { byteArrayOf(it.toByte()) },
            )
            fail("Expected ProviderError(SIGNED_OUT) to abort single-pass run")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.SIGNED_OUT, e.kind)
        }

        // 3) Cancellation closes render session in finally
        val closeCalls = AtomicInteger(0)
        val firstRenderStarted = CountDownLatch(1)
        val metrics = SimulatedRenderMetrics(jpegMs = 10L)
        val session = buildSimulatedRenderSession(10, nativeMs = 10L, metrics = metrics, closeCalls = closeCalls) {
            firstRenderStarted.countDown()
        }
        val slowTranscriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, _, _ ->
                delay(5_000L)
                """{"blocks":[{"order":0,"text":"never"}]}"""
            },
            maxConcurrency = ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY,
        )
        val job = launch(Dispatchers.Default) {
            try {
                streamTargetPagesSinglePass(
                    targets = targets,
                    workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(slowTranscriber))),
                    uiState = uiState,
                    completed = AtomicInteger(0),
                    renderedCount = AtomicInteger(0),
                    isStillActive = { true },
                    renderPageJpeg = { page -> session.renderPageEncoded(page, ScannedPdfRepository.MAX_RENDER_DIMENSION_PX, metrics.encode) },
                )
            } finally {
                session.close()
            }
        }
        assertTrue(firstRenderStarted.await(5, TimeUnit.SECONDS))
        job.cancel()
        job.join()
        assertEquals(1, closeCalls.get())
    }

    private class SimulatedRenderMetrics(
        private val jpegMs: Long = 60L,
    ) {
        val activeNativeRenders = AtomicInteger(0)
        val maxConcurrentNativeRenders = AtomicInteger(0)
        val activeJpeg = AtomicInteger(0)
        val maxConcurrentJpeg = AtomicInteger(0)

        val encode: (Int, Int) -> ByteArray = { _, page ->
            val active = activeJpeg.incrementAndGet()
            maxConcurrentJpeg.accumulateAndGet(active, ::maxOf)
            try {
                Thread.sleep(jpegMs)
                byteArrayOf(page.toByte())
            } finally {
                activeJpeg.decrementAndGet()
            }
        }
    }

    private fun buildStragglerWorkflow(): PdfTranscriptionWorkflow {
        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                val pageNum = extractPageNumberFromPrompt(prompt)
                delay(if (pageNum == 1 || pageNum == 9) 400L else 80L)
                """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
            },
            maxConcurrency = ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY,
        )
        return PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(transcriber)))
    }

    private suspend fun runChunkedEightPageBaseline(
        targets: List<ScannedPageUi>,
        workflow: PdfTranscriptionWorkflow,
        metrics: SimulatedRenderMetrics,
    ): List<PdfPageTranscriptionOutcome> {
        val outerRenderMutex = Mutex()
        val outcomes = ArrayList<PdfPageTranscriptionOutcome>(targets.size)
        buildSimulatedRenderSession(targets.size, nativeMs = 20L, metrics = metrics).use { session ->
            for (batch in targets.chunked(8)) {
                val descriptors = batch.map { PdfPageDescriptor(it.stableId, it.pageNumber) }
                val selectedIds = descriptors.map { it.stableId }.toSet()
                val consent = PdfAgentConsent(PdfAgentId.CODEX, selectedIds, externalProcessingConfirmed = true, quotaUseConfirmed = true)
                outcomes += workflow.transcribeStreaming(descriptors, selectedIds, consent, enforceBatchByteLimit = false) { desc ->
                    outerRenderMutex.withLock {
                        withContext(Dispatchers.IO) {
                            session.renderPageEncoded(desc.pageNumber, ScannedPdfRepository.MAX_RENDER_DIMENSION_PX, metrics.encode)
                        }
                    }
                }
            }
        }
        return outcomes
    }

    private fun buildSimulatedRenderSession(
        pageCount: Int,
        nativeMs: Long,
        metrics: SimulatedRenderMetrics,
        closeCalls: AtomicInteger = AtomicInteger(0),
        onRenderStart: (Int) -> Unit = {},
    ): SerializedRenderSession<Int> {
        val backend = object : PdfPageRenderBackend<Int> {
            override val pageCount: Int = pageCount

            override fun renderPage(pageNumber: Int, maxDimensionPx: Int): Int {
                onRenderStart(pageNumber)
                val active = metrics.activeNativeRenders.incrementAndGet()
                metrics.maxConcurrentNativeRenders.accumulateAndGet(active, ::maxOf)
                try {
                    Thread.sleep(nativeMs)
                    return pageNumber
                } finally {
                    metrics.activeNativeRenders.decrementAndGet()
                }
            }

            override fun close() {
                closeCalls.incrementAndGet()
            }
        }
        return SerializedRenderSession(backend)
    }

    private fun countingTranscriber(
        delegate: PdfImageTranscriber,
        dispatchedBatchSizes: MutableList<Int>,
    ): PdfImageTranscriber = object : PdfImageTranscriber by delegate {
        override suspend fun transcribeLazyPages(
            pages: List<PdfPageDescriptor>,
            renderPage: suspend (PdfPageDescriptor) -> ByteArray,
        ): List<PdfPageTranscriptionOutcome> {
            dispatchedBatchSizes += pages.size
            return delegate.transcribeLazyPages(pages, renderPage)
        }
    }

    private fun extractPageNumberFromPrompt(prompt: String): Int = Regex("""página (\d+)""").find(prompt)?.groupValues?.get(1)?.toInt()
        ?: error("Page number not found in prompt: $prompt")

    @Test
    fun previewSessionHolderReusesSessionAcrossPagesAndReopensOnFileChange() = runBlocking {
        val openCalls = mutableListOf<File>()
        val closedFiles = mutableListOf<File>()
        val renderedPages = mutableListOf<Pair<File, Int>>()

        class FakeSession(val file: File) : Closeable {
            var closed = false
            override fun close() {
                closed = true
                closedFiles += file
            }
        }

        val holder = ScannedPdfPreviewSessionHolder<FakeSession, String>(
            openSession = { file ->
                openCalls += file
                FakeSession(file)
            },
            renderPage = { session, pageNumber ->
                renderedPages += session.file to pageNumber
                "${session.file.name}:$pageNumber"
            },
        )

        val fileA = File(tempFolder.root, "a.pdf")
        val fileB = File(tempFolder.root, "b.pdf")

        assertEquals("a.pdf:1", holder.renderPage(fileA, 1))
        assertEquals("a.pdf:2", holder.renderPage(fileA, 2))
        assertEquals("a.pdf:3", holder.renderPage(fileA, 3))
        assertEquals(listOf(fileA), openCalls)
        assertTrue(closedFiles.isEmpty())

        assertEquals("b.pdf:1", holder.renderPage(fileB, 1))
        assertEquals(listOf(fileA, fileB), openCalls)
        assertEquals(listOf(fileA), closedFiles)

        holder.close()
        assertEquals(listOf(fileA, fileB), closedFiles)
    }

    @Test
    fun previewSessionHolderClearsSessionOnRenderFailureAndCloseIsIdempotent() = runBlocking {
        val openCount = AtomicInteger(0)
        val closeCount = AtomicInteger(0)
        val failNext = AtomicBoolean(true)

        class FakeSession : Closeable {
            override fun close() {
                closeCount.incrementAndGet()
            }
        }

        val holder = ScannedPdfPreviewSessionHolder<FakeSession, Int>(
            openSession = {
                openCount.incrementAndGet()
                FakeSession()
            },
            renderPage = { _, page ->
                if (failNext.compareAndSet(true, false)) {
                    throw IOException("render failed")
                }
                page
            },
        )

        val file = File(tempFolder.root, "broken.pdf")
        try {
            holder.renderPage(file, 1)
            fail("Expected IOException")
        } catch (_: IOException) {
            // Expected
        }
        assertEquals(1, openCount.get())
        assertEquals(1, closeCount.get())

        // Next render reopens a fresh session
        assertEquals(2, holder.renderPage(file, 2))
        assertEquals(2, openCount.get())

        holder.close()
        holder.close()
        assertEquals(2, closeCount.get())
    }

    @Test
    fun loadScannedPreviewStateRecyclesUnpublishedBitmapOnStaleGenerationAndCancellation() = runBlocking {
        val state = MutableStateFlow<ScannedPreviewState>(ScannedPreviewState.Idle)
        val activeGen = AtomicLong(1L)
        val recycled = CopyOnWriteArrayList<Bitmap>()
        val staleBitmap = allocateTestBitmap()

        // Case 1: generation advances while render is in-flight -> bitmap is recycled and not published
        loadScannedPreviewState(
            target = state,
            pageNumber = 1,
            generation = 1L,
            activeGeneration = activeGen,
            renderBitmap = {
                activeGen.set(2L)
                staleBitmap
            },
            recycleBitmap = { recycled += it },
        )
        assertEquals(listOf(staleBitmap), recycled)
        assertEquals(ScannedPreviewState.Loading(1), state.value)

        // Case 2: coroutine cancelled right after render completes -> bitmap is recycled
        recycled.clear()
        val cancelBitmap = allocateTestBitmap()
        val renderedLatch = CountDownLatch(1)
        val releaseRender = CountDownLatch(1)
        val job = launch(Dispatchers.IO) {
            loadScannedPreviewState(
                target = state,
                pageNumber = 2,
                generation = 2L,
                activeGeneration = activeGen,
                renderBitmap = {
                    renderedLatch.countDown()
                    releaseRender.await(5, TimeUnit.SECONDS)
                    cancelBitmap
                },
                recycleBitmap = { recycled += it },
            )
        }
        assertTrue(renderedLatch.await(5, TimeUnit.SECONDS))
        job.cancel()
        releaseRender.countDown()
        job.join()
        assertEquals(listOf(cancelBitmap), recycled)
    }

    @Test
    fun loadScannedPreviewStateDoesNotRecyclePublishedReadyBitmap() = runBlocking {
        val state = MutableStateFlow<ScannedPreviewState>(ScannedPreviewState.Idle)
        val activeGen = AtomicLong(1L)
        val recycled = CopyOnWriteArrayList<Bitmap>()
        val readyBitmap = allocateTestBitmap()

        loadScannedPreviewState(
            target = state,
            pageNumber = 3,
            generation = 1L,
            activeGeneration = activeGen,
            renderBitmap = { readyBitmap },
            recycleBitmap = { recycled += it },
        )

        val ready = state.value as? ScannedPreviewState.Ready
        assertNotNull(ready)
        assertEquals(3, ready!!.pageNumber)
        assertTrue(ready.bitmap === readyBitmap)
        assertTrue(recycled.isEmpty())
    }

    @Test
    fun performScannedPdfImportClosesPreviewSessionBeforeCommit() = runBlocking {
        val events = CopyOnWriteArrayList<String>()
        val activeGen = AtomicLong(1L)
        val stagedFile = File(tempFolder.root, "staged.pdf")
        val staged = StagedScannedPdf(
            docHash = "hash-1",
            displayName = "book.pdf",
            stagedFile = stagedFile,
            byteSize = 1024L,
            pageCount = 2,
        )
        performScannedPdfImport(
            generation = 1L,
            activeGeneration = activeGen,
            previousJobs = ScannedPdfPreviousJobs(),
            callbacks = ScannedPdfImportCallbacks(
                flushPendingSave = {},
                stageAndInspect = { staged },
                loadOrCreateSession = { sampleSession(docHash = "hash-1") },
                currentDocHash = { null },
                cleanupStaged = { events += "cleanup" },
                closePreviewSession = { events += "close-preview" },
                onCommit = { _, _ -> events += "commit" },
                onFailure = { throw AssertionError("Unexpected failure", it) },
            ),
            ioDispatcher = Dispatchers.IO,
        )
        assertEquals(listOf("close-preview", "commit"), events)
    }

    @Test
    fun packageScannedPdfToEpubPackagesTextMarkersAndIncompletePagesIntoVerifiedEpub() {
        val output = File(tempFolder.newFolder("epub-package"), "livro.epub")
        val pages = listOf(
            ScannedPageUi(
                pageNumber = 1,
                stableId = "p1",
                status = ScannedPageStatus.APPROVED,
                text = "Primeiro parágrafo.\n\nSegundo parágrafo.",
            ),
            ScannedPageUi(
                pageNumber = 2,
                stableId = "p2",
                status = ScannedPageStatus.APPROVED,
                text = "",
                unreadableMarker = "trecho manchado",
            ),
            ScannedPageUi(
                pageNumber = 3,
                stableId = "p3",
                status = ScannedPageStatus.PENDING,
                text = "",
                unreadableMarker = "",
            ),
        )

        packageScannedPdfToEpub(
            output = output,
            title = "Livro Escaneado",
            pageCount = 3,
            pages = pages,
        )

        assertTrue(output.isFile)
        Epub.open(output).use { epub ->
            assertEquals("Livro Escaneado", epub.title)
            assertEquals(3, epub.spine.size)
            val verification = epub.verify()
            assertEquals(0, verification.tocBroken)
            assertTrue(verification.blocks > 0)

            val page1Html = String(epub.readEntry("OEBPS/text/page-1.xhtml")!!, Charsets.UTF_8)
            val page2Html = String(epub.readEntry("OEBPS/text/page-2.xhtml")!!, Charsets.UTF_8)
            val page3Html = String(epub.readEntry("OEBPS/text/page-3.xhtml")!!, Charsets.UTF_8)
            assertTrue(page1Html.contains("Primeiro parágrafo."))
            assertTrue(page1Html.contains("Segundo parágrafo."))
            assertTrue(page2Html.contains("[trecho manchado]"))
            assertTrue(page3Html.contains("[Página sem texto extraível]"))
        }
    }

    @Test
    fun packageScannedPdfToEpubFailsWhenNoPageHasTextOrMarker() {
        val output = File(tempFolder.newFolder("epub-empty"), "vazio.epub")
        val pages = listOf(
            ScannedPageUi(pageNumber = 1, stableId = "p1", status = ScannedPageStatus.PENDING),
            ScannedPageUi(pageNumber = 2, stableId = "p2", status = ScannedPageStatus.PENDING),
        )

        try {
            packageScannedPdfToEpub(
                output = output,
                title = "Sem Texto",
                pageCount = 2,
                pages = pages,
            )
            fail("Expected EpubException when no page contains text or unreadableMarker")
        } catch (expected: EpubException) {
            assertFalse(output.exists())
        }
    }

    @Test
    fun performScannedPdfEpubImportSucceedsOpensBookAndDeletesTempDirectory() = runBlocking {
        val exportsDir = tempFolder.newFolder("epub-import-ok")
        val activeExportDirs = ConcurrentHashMap.newKeySet<String>()
        val activeGen = AtomicLong(1L)
        val pages = listOf(
            ScannedPageUi(pageNumber = 1, stableId = "p1", status = ScannedPageStatus.APPROVED, text = "Texto 1"),
        )
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.EXPORTED,
                isBusy = true,
                statusText = "Gerando EPUB…",
                title = "Livro Teste",
                pageCount = 1,
                pages = pages,
            ),
        )
        var capturedTempFile: File? = null
        var importedBookId: Long? = null
        var flushed = false

        performScannedPdfEpubImport(
            context = ScannedPdfExportContext(
                generation = 1L,
                activeGeneration = activeGen,
                uiState = uiState,
                exportsDir = exportsDir,
                activeExportDirs = activeExportDirs,
            ),
            epubFileName = "Livro Teste.epub",
            flushPendingSave = { flushed = true },
            packageAndImport = { tempEpub ->
                capturedTempFile = tempEpub
                packageScannedPdfToEpub(
                    output = tempEpub,
                    title = "Livro Teste",
                    pageCount = 1,
                    pages = pages,
                )
                assertTrue(tempEpub.isFile)
                assertEquals(exportsDir, tempEpub.parentFile?.parentFile)
                assertTrue(tempEpub.parentFile!!.name in activeExportDirs)
                42L
            },
            onImported = { importedBookId = it },
        )

        assertTrue(flushed)
        assertEquals(42L, importedBookId)
        assertFalse(uiState.value.isBusy)
        assertNull(uiState.value.statusText)
        assertNull(uiState.value.errorMessage)
        assertNotNull(capturedTempFile)
        assertFalse("Temp EPUB file must be deleted in finally", capturedTempFile!!.exists())
        assertFalse("Isolated export directory must be deleted in finally", capturedTempFile!!.parentFile!!.exists())
        assertTrue(activeExportDirs.isEmpty())
    }

    @Test
    fun performScannedPdfEpubImportFailureClearsBusyDeletesTempFileAndPreservesSession() = runBlocking {
        val exportsDir = tempFolder.newFolder("epub-import-fail")
        val activeExportDirs = ConcurrentHashMap.newKeySet<String>()
        val activeGen = AtomicLong(1L)
        val pages = listOf(
            ScannedPageUi(pageNumber = 1, stableId = "p1", status = ScannedPageStatus.APPROVED, text = "Texto preservado"),
        )
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.REVIEW,
                isBusy = true,
                statusText = "Gerando EPUB…",
                title = "Livro Teste",
                pageCount = 1,
                pages = pages,
            ),
        )
        var capturedTempFile: File? = null
        var importedCalled = false

        performScannedPdfEpubImport(
            context = ScannedPdfExportContext(
                generation = 1L,
                activeGeneration = activeGen,
                uiState = uiState,
                exportsDir = exportsDir,
                activeExportDirs = activeExportDirs,
            ),
            epubFileName = "Livro Teste.epub",
            flushPendingSave = {},
            packageAndImport = { tempEpub ->
                capturedTempFile = tempEpub
                tempEpub.writeText("partial")
                throw IOException("Falha simulada na importação")
            },
            onImported = { importedCalled = true },
        )

        assertFalse(importedCalled)
        assertFalse(uiState.value.isBusy)
        assertNull(uiState.value.statusText)
        assertEquals("Falha simulada na importação", uiState.value.errorMessage)
        assertEquals(ScannedPdfStep.REVIEW, uiState.value.step)
        assertEquals(pages, uiState.value.pages)
        assertNotNull(capturedTempFile)
        assertFalse("Temp EPUB file must be deleted on failure", capturedTempFile!!.exists())
        assertFalse("Isolated export directory must be deleted on failure", capturedTempFile!!.parentFile!!.exists())
        assertTrue(activeExportDirs.isEmpty())
    }

    @Test
    fun performScannedPdfEpubImportSkipsCallbackWhenGenerationBecomesStaleAndCleansTempDir() = runBlocking {
        val exportsDir = tempFolder.newFolder("epub-import-stale")
        val activeExportDirs = ConcurrentHashMap.newKeySet<String>()
        val activeGen = AtomicLong(1L)
        val uiState = MutableStateFlow(
            ScannedPdfUiState(
                step = ScannedPdfStep.EXPORTED,
                isBusy = true,
                title = "Livro Antigo",
            ),
        )
        var capturedTempFile: File? = null
        var importedCalled = false

        performScannedPdfEpubImport(
            context = ScannedPdfExportContext(
                generation = 1L,
                activeGeneration = activeGen,
                uiState = uiState,
                exportsDir = exportsDir,
                activeExportDirs = activeExportDirs,
            ),
            epubFileName = "Livro Antigo.epub",
            flushPendingSave = {},
            packageAndImport = { tempEpub ->
                capturedTempFile = tempEpub
                tempEpub.writeText("epub")
                activeGen.set(2L)
                99L
            },
            onImported = { importedCalled = true },
        )

        assertFalse(importedCalled)
        assertTrue("Stale import must not mutate newer state", uiState.value.isBusy)
        assertNotNull(capturedTempFile)
        assertFalse(capturedTempFile!!.exists())
        assertFalse(capturedTempFile!!.parentFile!!.exists())
        assertTrue(activeExportDirs.isEmpty())
    }

    private fun allocateTestBitmap(): Bitmap {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(Bitmap::class.java) as Bitmap
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Timed out waiting for condition after ${timeoutMs}ms")
            }
            delay(10L)
        }
    }
}
