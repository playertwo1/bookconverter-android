package io.github.playertwo1.bookconverter.data

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.core.metadata.AggregatedSearchResponse
import io.github.playertwo1.bookconverter.core.metadata.BookMetadataAggregator
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.core.metadata.SourceBookCandidate
import io.github.playertwo1.bookconverter.ui.translate.BookMetadataFetchState
import io.github.playertwo1.bookconverter.ui.translate.NewTranslationState
import io.github.playertwo1.bookconverter.ui.translate.NewTranslationViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class NewTranslationMetadataTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test
    fun automaticLookupPreservesMetadataIsbnAndSeriesEditedDuringSearch() = withBook { db, book ->
        val changed = book.copy(isbn = "9780000000026", publisher = "Local publisher", seriesId = 4)
        withPendingLookup(db, book) { vm, finish ->
            assertEquals(1, db.books().updateBook(changed))
            finish.complete(response(book.isbn))
            val state = vm.awaitState { it.metadataFetch is BookMetadataFetchState.Failed }
            assertEquals(changed, state.book)
            assertEquals(changed.seriesId, state.selectedSeriesId)
            assertEquals(changed, db.books().byId(book.id))
        }
    }

    @Test
    fun automaticLookupPreservesConcurrentEnrichmentForSameIsbn() = withBook { db, book ->
        val changed = book.copy(summary = "Already enriched")
        withPendingLookup(db, book) { vm, finish ->
            assertEquals(1, db.books().updateBook(changed))
            finish.complete(response(book.isbn))
            val state = vm.awaitState { it.metadataFetch is BookMetadataFetchState.Ready }
            assertEquals(BookMetadataFetchState.Ready(), state.metadataFetch)
            assertEquals(changed, db.books().byId(book.id))
            assertEquals(changed, state.book)
        }
    }

    @Test
    fun deletionDuringAutomaticLookupClearsReview() = withBook { db, book ->
        withPendingLookup(db, book) { vm, finish ->
            delete(db, book.id)
            finish.complete(response(null))
            assertRemoved(vm.awaitState { it.loadError != null })
            assertNull(db.books().byId(book.id))
        }
    }

    @Test
    fun deletionDuringManualLookupClearsReviewAndPreventsSuccess() = withBook { db, imported ->
        val book = imported.copy(summary = "Already enriched")
        assertEquals(1, db.books().updateBook(book))
        withPendingLookup(db, book, manual = true) { vm, finish ->
            delete(db, book.id)
            finish.complete(response(book.isbn))
            assertRemoved(vm.awaitState { it.loadError != null })
            withContext(Dispatchers.Main) { vm.applyBookMetadata(publisherSelection()) }
            assertRemoved(vm.state.value)
            assertNull(db.books().byId(book.id))
        }
    }

    @Test
    fun manualApplyPreservesEditsMadeAfterResultsAreShown() = withBook { db, imported ->
        val book = imported.copy(summary = "Already enriched")
        assertEquals(1, db.books().updateBook(book))
        withPendingLookup(db, book, manual = true) { vm, finish ->
            finish.complete(response(book.isbn))
            vm.awaitState { it.metadataLookup.candidates.isNotEmpty() }
            val changed = book.copy(publisher = "Local publisher", seriesId = 4)
            assertEquals(1, db.books().updateBook(changed))
            withContext(Dispatchers.Main) { vm.applyBookMetadata(publisherSelection()) }
            val state = vm.awaitState { !it.showMetadataLookup }
            assertEquals(changed, state.book)
            assertEquals(changed, db.books().byId(book.id))
        }
    }

    @Test
    fun manualApplyReportsFailureWhenUpdateAffectsNoRows() = withBook { db, imported ->
        val book = imported.copy(summary = "Already enriched")
        assertEquals(1, db.books().updateBook(book))
        db.withTransaction {
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER ignore_book_update BEFORE UPDATE ON Book BEGIN SELECT RAISE(IGNORE); END",
            )
        }
        withPendingLookup(db, book, manual = true) { vm, finish ->
            finish.complete(response(book.isbn))
            vm.awaitState { it.metadataLookup.candidates.isNotEmpty() }
            withContext(Dispatchers.Main) { vm.applyBookMetadata(publisherSelection()) }
            val state = vm.awaitState { it.metadataFetch is BookMetadataFetchState.Failed }
            assertFalse(state.showMetadataLookup)
            assertTrue(state.metadataLookup.candidates.isEmpty())
            assertEquals(book, db.books().byId(book.id))
        }
    }

    private fun publisherSelection() = BookMetadataReviewSelection(
        values = mapOf(MetadataField.PUBLISHER to "Online publisher"),
        sources = mapOf(MetadataField.PUBLISHER to MetadataSource.HARDCOVER),
        appliedFields = setOf(MetadataField.PUBLISHER),
    )

    private fun assertRemoved(state: NewTranslationState) {
        assertEquals("Livro não encontrado", state.loadError)
        assertNull(state.book)
        assertFalse(state.showMetadataLookup)
        assertTrue(state.metadataLookup.candidates.isEmpty())
        assertEquals(BookMetadataFetchState.Idle, state.metadataFetch)
    }

    private suspend fun delete(db: AppDatabase, id: Long) = db.withTransaction {
        db.openHelper.writableDatabase.execSQL("DELETE FROM Book WHERE id = ?", arrayOf(id))
    }

    private fun response(isbn: String?) = AggregatedSearchResponse(
        candidates = BookMetadataAggregator.mergeCandidates(
            listOf(
                SourceBookCandidate(
                    MetadataSource.HARDCOVER,
                    title = "Test book",
                    isbn = isbn,
                    publisher = "Online publisher",
                ),
            ),
        ),
        sourceResults = emptyList(),
    )

    private suspend fun withPendingLookup(
        db: AppDatabase,
        book: Book,
        manual: Boolean = false,
        exercise: suspend (NewTranslationViewModel, CompletableDeferred<AggregatedSearchResponse>) -> Unit,
    ) {
        val enrichmentSettings = MetadataEnrichmentSettings(app)
        val previousMode = enrichmentSettings.currentMode()
        if (!manual) {
            enrichmentSettings.setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<AggregatedSearchResponse>()
        val vm = NewTranslationViewModel(app, book.id, db) {
            started.complete(Unit)
            finish.await()
        }
        try {
            if (manual) {
                vm.awaitState { it.book != null }
                withContext(Dispatchers.Main) {
                    vm.openMetadataLookup()
                    vm.searchBookMetadata(book.isbn.orEmpty(), book.title, "")
                }
            }
            withTimeout(5_000) { started.await() }
            exercise(vm, finish)
        } finally {
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            if (!manual) {
                enrichmentSettings.setMode(previousMode)
            }
        }
    }

    private suspend fun NewTranslationViewModel.awaitState(predicate: (NewTranslationState) -> Boolean) = withTimeout(5_000) { state.first(predicate) }

    private fun withBook(exercise: suspend (AppDatabase, Book) -> Unit): Unit = runBlocking {
        val epub = File.createTempFile("metadata-test", ".epub", app.cacheDir)
        try {
            val files = mapOf(
                "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""",
                "content.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata/><manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="chapter"/></spine></package>""",
                "chapter.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Test content.</p></body></html>""",
            )
            ZipOutputStream(epub.outputStream()).use { zip ->
                for ((name, content) in files) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.toByteArray())
                    zip.closeEntry()
                }
            }
            val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
            try {
                val book = Book(
                    title = "Test book", author = null, language = null, format = "EPUB", sha256 = "test",
                    privatePath = epub.path, sourceName = epub.name, sizeBytes = epub.length(), importedAt = 1,
                    isbn = "9780000000019",
                )
                exercise(db, book.copy(id = db.books().insert(book)))
            } finally {
                db.close()
            }
        } finally {
            epub.delete()
        }
    }
}
