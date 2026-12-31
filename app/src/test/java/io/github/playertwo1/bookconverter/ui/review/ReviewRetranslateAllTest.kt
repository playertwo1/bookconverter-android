package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.TranslationJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewRetranslateAllTest {

    @Test
    fun retranslateAllAndDialogCopyHelpersProduceClearPortugueseCopy() {
        assertEquals("Retraduzir tudo (12)", retranslateAllButtonLabel(12))

        assertEquals("Retraduzir tudo (1 bloco)?", batchRetranslateDialogTitle(1, isRetranslateAll = true))
        assertEquals("Retraduzir tudo (8 blocos)?", batchRetranslateDialogTitle(8, isRetranslateAll = true))
        assertEquals("Retraduzir 1 bloco?", batchRetranslateDialogTitle(1, isRetranslateAll = false))
        assertEquals("Retraduzir 4 blocos?", batchRetranslateDialogTitle(4, isRetranslateAll = false))

        assertEquals(
            "Todos os blocos do livro (8)",
            batchRetranslateDialogScope(
                isRetranslateAll = true,
                totalBlocksCount = 8,
                filter = ReviewFilter.PENDENTES,
                selectedChapterTitle = "Prólogo",
                searchQuery = "espada",
            ),
        )
        assertEquals(
            "Apenas pendentes · Capítulo: Prólogo · Busca: \"espada\"",
            batchRetranslateDialogScope(
                isRetranslateAll = false,
                totalBlocksCount = 8,
                filter = ReviewFilter.PENDENTES,
                selectedChapterTitle = "Prólogo",
                searchQuery = "espada",
            ),
        )

        assertEquals(
            "O bloco do livro (já traduzido) será retraduzido. Ele é salvo automaticamente e você pode cancelar a qualquer momento.",
            batchRetranslateDialogBody(targetCount = 1, isRetranslateAll = true, translatedBlocksCount = 1),
        )
        assertEquals(
            "O bloco do livro será retraduzido. Ele é salvo automaticamente e você pode cancelar a qualquer momento.",
            batchRetranslateDialogBody(targetCount = 1, isRetranslateAll = true, translatedBlocksCount = 0),
        )
        assertEquals(
            "Todos os 8 blocos do livro — incluindo 5 já traduzido(s) — serão retraduzidos em sequência. Cada bloco concluído é salvo automaticamente e você pode cancelar a qualquer momento.",
            batchRetranslateDialogBody(targetCount = 8, isRetranslateAll = true, translatedBlocksCount = 5),
        )
        assertEquals(
            "Todos os 8 blocos do livro serão retraduzidos em sequência. Cada bloco concluído é salvo automaticamente e você pode cancelar a qualquer momento.",
            batchRetranslateDialogBody(targetCount = 8, isRetranslateAll = true, translatedBlocksCount = 0),
        )
        assertEquals(
            "O bloco selecionado será retraduzido. Ele é salvo automaticamente e você pode cancelar a qualquer momento.",
            batchRetranslateDialogBody(targetCount = 1, isRetranslateAll = false, translatedBlocksCount = 1),
        )
        assertEquals(
            "Os 3 blocos serão retraduzidos em sequência. Cada bloco concluído é salvo automaticamente e você pode cancelar a qualquer momento.",
            batchRetranslateDialogBody(targetCount = 3, isRetranslateAll = false, translatedBlocksCount = 2),
        )

        assertEquals("Retraduzir tudo", batchRetranslateConfirmLabel(isRetranslateAll = true))
        assertEquals("Retraduzir", batchRetranslateConfirmLabel(isRetranslateAll = false))
    }

    @Test
    fun uiStateTracksBackgroundTranslationAndPendingSearchDebounce() {
        fun jobWithStatus(status: String) = TranslationJob(
            id = 1L,
            bookId = 1L,
            status = status,
            provider = "OPENAI",
            modelId = "gpt-4o-mini",
            blockTotal = 5,
            createdAt = 1L,
            updatedAt = 2L,
        )

        assertTrue(ReviewExportUiState(job = jobWithStatus(JobStatus.RUNNING)).isBackgroundTranslationActive)
        assertTrue(ReviewExportUiState(job = jobWithStatus(JobStatus.QUEUED)).isBackgroundTranslationActive)
        assertTrue(ReviewExportUiState(job = jobWithStatus(JobStatus.WAITING_BATCH)).isBackgroundTranslationActive)
        assertFalse(ReviewExportUiState(job = jobWithStatus(JobStatus.COMPLETED)).isBackgroundTranslationActive)
        assertFalse(ReviewExportUiState(job = jobWithStatus(JobStatus.PAUSED)).isBackgroundTranslationActive)
        assertFalse(ReviewExportUiState(job = jobWithStatus(JobStatus.FAILED)).isBackgroundTranslationActive)
        assertFalse(ReviewExportUiState(job = null).isBackgroundTranslationActive)

        val pendingSearch = ReviewExportUiState(searchQuery = "espada", appliedSearchQuery = "esp")
        assertTrue(pendingSearch.isSearchFilterPending)
        assertEquals("esp", pendingSearch.effectiveSearchQuery)

        val syncedSearch = ReviewExportUiState(searchQuery = "espada", appliedSearchQuery = "espada")
        assertFalse(syncedSearch.isSearchFilterPending)
        assertEquals("espada", syncedSearch.effectiveSearchQuery)

        val directUiState = ReviewExportUiState(searchQuery = "espada")
        assertFalse(directUiState.isSearchFilterPending)
        assertEquals("espada", directUiState.effectiveSearchQuery)
    }
}
