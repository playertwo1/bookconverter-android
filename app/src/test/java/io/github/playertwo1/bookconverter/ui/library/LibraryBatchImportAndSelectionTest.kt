package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.core.epub.DrmProtected
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.Verification
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.ImportResult
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

class LibraryBatchImportAndSelectionTest {

    private fun sampleBook(id: Long, title: String = "Livro $id") = Book(
        id = id,
        title = title,
        author = "Autor",
        language = "en",
        format = "EPUB",
        sha256 = "sha-$id",
        privatePath = "/tmp/book-$id.epub",
        sourceName = "book-$id.epub",
        sizeBytes = 1024L,
        importedAt = 1_000L + id,
    )

    private val dummyVerification = Verification(
        version = "3.0",
        spineDocs = 1,
        tocEntries = 1,
        tocBroken = 0,
        blocks = 10,
        chars = 500L,
        coverage = 1.0,
        obfuscatedFonts = false,
    )

    @Test
    fun importMultipleSequentiallyHandlesImportedDuplicatesAndPartialFailuresInOrder() = runBlocking {
        val inputs = listOf(
            "vol1.epub",
            "vol2_dup.epub",
            "vol3_drm.azw3",
            "vol4.epub",
            "vol5_bad.pdf",
            "vol6.epub",
        )
        val processedOrder = mutableListOf<String>()

        val summary = importMultipleSequentially(
            items = inputs,
            displayNameOf = { it },
            importOne = { name ->
                processedOrder += name
                when (name) {
                    "vol1.epub" -> ImportResult(sampleBook(1L, "Vol 1"), alreadyInLibrary = false, dummyVerification, linkedSeriesName = "Saga")
                    "vol2_dup.epub" -> ImportResult(sampleBook(2L, "Vol 2"), alreadyInLibrary = true, dummyVerification)
                    "vol3_drm.azw3" -> throw DrmProtected("Livro protegido por DRM (Amazon Kindle)")
                    "vol4.epub" -> ImportResult(sampleBook(4L, "Vol 4"), alreadyInLibrary = false, dummyVerification, linkedSeriesName = "Saga")
                    "vol5_bad.pdf" -> throw EpubException("PDF não é suportado: o app lê EPUB, MOBI e AZW3")
                    "vol6.epub" -> ImportResult(sampleBook(6L, "Vol 6"), alreadyInLibrary = false, dummyVerification, linkedSeriesName = "Saga")
                    else -> error("unexpected")
                }
            },
        )

        assertEquals(inputs, processedOrder)
        assertEquals(listOf(1L, 4L, 6L), summary.importedBookIds)
        assertEquals(1, summary.duplicates.size)
        assertEquals(2L, summary.duplicates.single().id)
        assertEquals(2, summary.failures.size)
        assertEquals("vol3_drm.azw3", summary.failures[0].displayName)
        assertTrue(summary.failures[0].errorMessage.contains("DRM"))
        assertEquals("vol5_bad.pdf", summary.failures[1].displayName)

        val message = formatBatchImportSummary(summary)
        assertTrue(message.contains("3 livros importados"))
        assertTrue(message.contains("1 já estava na biblioteca"))
        assertTrue(message.contains("2 falhas"))
        assertTrue(message.contains("vol3_drm.azw3"))
        assertTrue(message.contains("vol5_bad.pdf"))
    }

    @Test
    fun formatBatchImportSummaryIncludesSeriesWhenAllCleanlyImportedIntoSingleSeries() {
        val summary = BatchImportSummary(
            importedBooks = listOf(sampleBook(1L), sampleBook(2L)),
            duplicates = emptyList(),
            failures = emptyList(),
            linkedSeriesNames = listOf("Duna", "Duna"),
        )
        val message = formatBatchImportSummary(summary)
        assertEquals("2 livros importados · série “Duna”", message)
    }

    @Test
    fun formatBatchImportSummaryHandlesOnlyDuplicatesOrFailures() {
        val dupOnly = BatchImportSummary(
            importedBooks = emptyList(),
            duplicates = listOf(sampleBook(1L), sampleBook(2L)),
            failures = emptyList(),
        )
        assertEquals("2 já estavam na biblioteca", formatBatchImportSummary(dupOnly))

        val failOnly = BatchImportSummary(
            importedBooks = emptyList(),
            duplicates = emptyList(),
            failures = listOf(
                BatchImportFailure("a.epub", "Erro A"),
                BatchImportFailure("b.epub", "Erro B"),
                BatchImportFailure("c.epub", "Erro C"),
            ),
        )
        val formatted = formatBatchImportSummary(failOnly)
        assertTrue(formatted.contains("3 falhas"))
        assertTrue(formatted.contains("+1"))
    }

    @Test
    fun selectionStateTransitionsSupportLongPressToggleSelectAllDeselectPruneAndExit() {
        val initial = LibrarySelectionState()
        assertFalse(initial.active)
        assertEquals(0, initial.selectedCount)

        // Long-press enters selection mode with that book checked
        val afterLongPress = initial.enter(listOf(10L))
        assertTrue(afterLongPress.active)
        assertEquals(listOf(10L), afterLongPress.selectedBookIds)
        assertTrue(afterLongPress.isSelected(10L))

        // Toggling another book adds it in order; toggling an existing book removes it
        val afterToggleAdd = afterLongPress.toggle(20L)
        assertEquals(listOf(10L, 20L), afterToggleAdd.selectedBookIds)
        val afterToggleRemove = afterToggleAdd.toggle(10L)
        assertEquals(listOf(20L), afterToggleRemove.selectedBookIds)
        assertTrue(afterToggleRemove.active)

        // Select all for active filter adds only missing visible IDs without duplicating
        val afterSelectAll = afterToggleRemove.selectAll(listOf(20L, 30L, 40L))
        assertEquals(listOf(20L, 30L, 40L), afterSelectAll.selectedBookIds)

        // Deselect all for active filter removes only visible IDs, preserving off-filter selection
        val afterDeselectVisible = afterSelectAll.deselectAll(setOf(30L, 40L))
        assertEquals(listOf(20L), afterDeselectVisible.selectedBookIds)

        // Pruning drops deleted books
        val afterPrune = afterSelectAll.prune(setOf(20L, 40L))
        assertEquals(listOf(20L, 40L), afterPrune.selectedBookIds)

        // Exiting clears active flag and selected IDs
        val afterExit = afterPrune.exit()
        assertFalse(afterExit.active)
        assertTrue(afterExit.selectedBookIds.isEmpty())
    }

    @Test
    fun importMultipleSequentiallyReportsPerFileProgressInOrder() = runBlocking {
        val inputs = listOf("book1.epub", "book2.epub", "book3.epub")
        val progressEvents = mutableListOf<BatchImportProgress>()

        importMultipleSequentially(
            items = inputs,
            displayNameOf = { it },
            importOne = { name ->
                val idx = inputs.indexOf(name) + 1L
                ImportResult(sampleBook(idx, name), alreadyInLibrary = false, dummyVerification)
            },
            onFileProgress = { progressEvents += it },
        )

        assertEquals(
            listOf(
                BatchImportProgress(currentIndex = 1, total = 3, currentName = "book1.epub"),
                BatchImportProgress(currentIndex = 2, total = 3, currentName = "book2.epub"),
                BatchImportProgress(currentIndex = 3, total = 3, currentName = "book3.epub"),
            ),
            progressEvents,
        )
    }

    @Test
    fun resolveBatchImportSeverityMapsCleanWarningAndErrorOutcomes() {
        val clean = BatchImportSummary(
            importedBooks = listOf(sampleBook(1L), sampleBook(2L)),
            duplicates = emptyList(),
            failures = emptyList(),
        )
        assertEquals(LibraryBannerSeverity.SUCCESS, resolveBatchImportSeverity(clean))

        val duplicatesOnly = BatchImportSummary(
            importedBooks = emptyList(),
            duplicates = listOf(sampleBook(1L)),
            failures = emptyList(),
        )
        assertEquals(LibraryBannerSeverity.WARNING, resolveBatchImportSeverity(duplicatesOnly))

        val partialFailure = BatchImportSummary(
            importedBooks = listOf(sampleBook(1L)),
            duplicates = emptyList(),
            failures = listOf(BatchImportFailure("bad.epub", "Arquivo corrompido")),
        )
        assertEquals(LibraryBannerSeverity.WARNING, resolveBatchImportSeverity(partialFailure))

        val duplicateAndFailure = BatchImportSummary(
            importedBooks = emptyList(),
            duplicates = listOf(sampleBook(1L)),
            failures = listOf(BatchImportFailure("bad.epub", "Arquivo corrompido")),
        )
        assertEquals(LibraryBannerSeverity.WARNING, resolveBatchImportSeverity(duplicateAndFailure))

        val allFailed = BatchImportSummary(
            importedBooks = emptyList(),
            duplicates = emptyList(),
            failures = listOf(BatchImportFailure("bad.epub", "Arquivo corrompido")),
        )
        assertEquals(LibraryBannerSeverity.ERROR, resolveBatchImportSeverity(allFailed))
    }

    @Test
    fun libraryDeleteControllerRejectsBackToBackDeletesBeforeCoroutineStarts() = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        val deleteStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val deleteGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val invocations = java.util.concurrent.atomic.AtomicInteger(0)
        val messages = mutableListOf<String>()

        try {
            val controller = LibraryDeleteController(
                scope = scope,
                deleteAction = { bookId ->
                    invocations.incrementAndGet()
                    deleteStarted.complete(Unit)
                    deleteGate.await()
                    io.github.playertwo1.bookconverter.data.BookDeleteResult.Deleted(
                        bookId = bookId,
                        bookTitle = "Livro $bookId",
                        sizeBytes = 1024L,
                        fileDeleted = true,
                    )
                },
                onMessage = { messages += it },
            )

            controller.deleteBook(10L)
            // Synchronous second call before coroutine finishes (or even starts) must be ignored.
            controller.deleteBook(20L)
            assertEquals(10L, controller.deletingBookId.value)

            deleteStarted.await()
            deleteGate.complete(Unit)

            val deadline = System.currentTimeMillis() + 3_000L
            while (controller.deletingBookId.value != null && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(10L)
            }

            assertEquals(1, invocations.get())
            assertEquals(null, controller.deletingBookId.value)
            assertEquals(1, messages.size)
        } finally {
            scope.cancel()
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun libraryImportControllerRejectsOverlappingSingleAndMultipleImportsAndResetsOnCompletion() = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        val importStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val importGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val invocations = java.util.concurrent.atomic.AtomicInteger(0)
        val messages = mutableListOf<Pair<String, LibraryBannerSeverity>>()
        val selections = mutableListOf<List<Long>>()

        try {
            val controller = LibraryImportController<String>(
                scope = scope,
                ioDispatcher = dispatcher,
                displayNameOf = { it },
                importOne = { name ->
                    invocations.incrementAndGet()
                    importStarted.complete(Unit)
                    importGate.await()
                    ImportResult(sampleBook(1L, name), alreadyInLibrary = false, dummyVerification)
                },
                onMessage = { text, severity -> messages += text to severity },
                onActivateSelection = { selections += it },
            )

            controller.import("first.epub") {}
            assertTrue("importing must be claimed synchronously", controller.importing.value)
            // Back-to-back single and batch imports must be ignored without mutating state.
            controller.import("second.epub") {}
            controller.importMultiple(listOf("third.epub", "fourth.epub")) {}

            importStarted.await()
            assertEquals(null, controller.importProgress.value)
            importGate.complete(Unit)

            val deadline = System.currentTimeMillis() + 3_000L
            while (controller.importing.value && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(10L)
            }

            assertEquals(1, invocations.get())
            assertFalse(controller.importing.value)
            assertEquals(null, controller.importProgress.value)
            assertEquals(1, messages.size)
            assertTrue(selections.isEmpty())
        } finally {
            scope.cancel()
            dispatcher.close()
            executor.shutdownNow()
        }
    }
}
