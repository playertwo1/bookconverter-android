package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.TranslationJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewExportRecoveryTest {

    private fun sampleBook() = Book(
        id = 1L,
        title = "Dom Casmurro",
        author = "Machado de Assis",
        language = "en",
        format = "EPUB",
        sha256 = "abc123",
        privatePath = "/tmp/book.epub",
        sourceName = "book.epub",
        sizeBytes = 1024L,
        importedAt = 1L,
    )

    private fun sampleJob() = TranslationJob(
        id = 10L,
        bookId = 1L,
        status = "COMPLETED",
        provider = "OPENAI",
        modelId = "gpt-4o-mini",
        blockTotal = 10,
        createdAt = 1L,
        updatedAt = 2L,
    )

    @Test
    fun isReviewResourceMissingReturnsFalseWhileLoading() {
        assertFalse(isReviewResourceMissing(ReviewExportUiState(isLoading = true, job = null, book = null)))
    }

    @Test
    fun isReviewResourceMissingReturnsTrueWhenLoadedWithNullJobOrNullBook() {
        assertTrue(isReviewResourceMissing(ReviewExportUiState(isLoading = false, job = null, book = null)))
        assertTrue(isReviewResourceMissing(ReviewExportUiState(isLoading = false, job = null, book = sampleBook())))
        assertTrue(isReviewResourceMissing(ReviewExportUiState(isLoading = false, job = sampleJob(), book = null)))
    }

    @Test
    fun isReviewResourceMissingReturnsFalseWhenLoadedWithBothJobAndBook() {
        assertFalse(
            isReviewResourceMissing(
                ReviewExportUiState(isLoading = false, job = sampleJob(), book = sampleBook()),
            ),
        )
    }

    @Test
    fun missingReviewResourceCopyUsesNaturalPortugueseAndBackToLibraryAction() {
        val missingJob = missingReviewResourceCopy(jobMissing = true, bookMissing = true)
        assertEquals("Tradução não encontrada", missingJob.title)
        assertEquals("Voltar à biblioteca", missingJob.actionLabel)
        assertTrue(missingJob.message.contains("biblioteca", ignoreCase = true))

        val missingBook = missingReviewResourceCopy(jobMissing = false, bookMissing = true)
        assertEquals("Livro não encontrado", missingBook.title)
        assertEquals("Voltar à biblioteca", missingBook.actionLabel)
        assertTrue(missingBook.message.contains("biblioteca", ignoreCase = true))
    }
}
