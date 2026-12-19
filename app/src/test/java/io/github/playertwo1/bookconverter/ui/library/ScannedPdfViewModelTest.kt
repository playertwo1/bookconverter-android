package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import io.github.playertwo1.bookconverter.data.PdfPageTranscript
import io.github.playertwo1.bookconverter.data.PdfTranscriptBlock
import io.github.playertwo1.bookconverter.data.SavedScannedPage
import io.github.playertwo1.bookconverter.data.ScannedPageStatus
import io.github.playertwo1.bookconverter.data.ScannedPdfSession
import io.github.playertwo1.bookconverter.data.ScannedPdfSessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
                val cur = uiState.value
                controller.saveImmediate(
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
                    ),
                )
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
            assertTrue(uiState.value.availableModels.isEmpty())

            // Retry recovers to Ready and picks saved model
            shouldFail.set(false)
            controller.refresh(forceReload = true)
            awaitCondition { uiState.value.modelsState is ScannedPdfModelsState.Ready }

            assertEquals(ScannedPdfModelsState.Ready(listOf("gpt-5", "gpt-4.1")), uiState.value.modelsState)
            assertEquals(listOf("gpt-5", "gpt-4.1"), uiState.value.availableModels)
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
            assertTrue(uiState.value.availableModels.isEmpty())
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
            assertTrue(uiState.value.availableModels.isEmpty())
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
            assertEquals(listOf("gpt-5", "gpt-4.1"), uiState.value.availableModels)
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
            assertTrue(uiState.value.availableModels.isEmpty())
            assertNull(uiState.value.selectedModel)

            // Unblock the cancelled in-flight fetch and confirm it cannot clobber Disconnected
            allowInFlightToFinish.countDown()
            delay(100L)

            assertFalse(uiState.value.codexConnected)
            assertEquals(ScannedPdfModelsState.Disconnected, uiState.value.modelsState)
            assertTrue(uiState.value.availableModels.isEmpty())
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
