package io.github.playertwo1.bookconverter.ui.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewBlockFeedbackAndEditDraftTest {

    @Test
    fun editDraftForTranslatedBlockCapturesOriginalAndPrefillsTranslation() {
        val item = ReviewBlockItem(
            chunkId = 42L,
            chunkIndex = 1,
            spineIndex = 0,
            blockInChunkIndex = 2,
            globalIndex = 7,
            originalText = "Call me Ishmael.",
            translatedText = "Chame-me de Ismael.",
            status = "COMPLETED",
        )

        val draft = createReviewBlockEditDraft(item)

        assertEquals(42L, draft.chunkId)
        assertEquals(2, draft.blockInChunkIndex)
        assertEquals(7, draft.globalIndex)
        assertEquals("Call me Ishmael.", draft.originalText)
        assertFalse(draft.isUntranslated)
        assertEquals("Chame-me de Ismael.", draft.initialTranslatedText)
    }

    @Test
    fun editDraftForUntranslatedOrBlankBlockMarksUntranslatedAndLeavesFieldEmpty() {
        val nullTranslated = ReviewBlockItem(
            chunkId = 10L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "It was the best of times.",
            translatedText = null,
            status = "PENDING",
        )
        val blankTranslated = nullTranslated.copy(translatedText = "   \n\t  ")

        val draftFromNull = createReviewBlockEditDraft(nullTranslated)
        assertTrue(draftFromNull.isUntranslated)
        assertEquals("It was the best of times.", draftFromNull.originalText)
        assertEquals("", draftFromNull.initialTranslatedText)

        val draftFromBlank = createReviewBlockEditDraft(blankTranslated)
        assertTrue(draftFromBlank.isUntranslated)
        assertEquals("It was the best of times.", draftFromBlank.originalText)
        assertEquals("", draftFromBlank.initialTranslatedText)
    }

    @Test
    fun emitBlockFeedbackPreservesExportBannersAndAssignsUniqueIds() {
        val runner = ReviewExportActionRunner()
        runner.state.value = runner.state.value.copy(
            statusMessage = "EPUB pt-BR exportado com sucesso!",
            errorMessage = "Aviso anterior de exportação",
            retranslatingBlockKey = "5:1",
        )

        val first = runner.emitBlockFeedback(
            message = "Falha ao retraduzir: limite atingido",
            isError = true,
            retryAction = ReviewBlockRetryAction.RetranslateBlock(chunkId = 5L, blockInChunkIndex = 1),
            clearRetranslatingKey = true,
        )

        assertNull(runner.state.value.retranslatingBlockKey)
        assertEquals("EPUB pt-BR exportado com sucesso!", runner.state.value.statusMessage)
        assertEquals("Aviso anterior de exportação", runner.state.value.errorMessage)
        assertEquals(first, runner.state.value.blockFeedback)
        assertTrue(first.isError)
        assertEquals(
            ReviewBlockRetryAction.RetranslateBlock(chunkId = 5L, blockInChunkIndex = 1),
            first.retryAction,
        )

        val second = runner.emitBlockFeedback(
            message = "Falha ao retraduzir: limite atingido",
            isError = true,
            retryAction = ReviewBlockRetryAction.RetranslateBlock(chunkId = 5L, blockInChunkIndex = 1),
        )
        assertNotEquals("Repeated identical errors must receive a distinct ID", first.id, second.id)
        assertEquals(second, runner.state.value.blockFeedback)
    }

    @Test
    fun consumeBlockFeedbackClearsOnlyMatchingId() {
        val runner = ReviewExportActionRunner()
        val first = runner.emitBlockFeedback(
            message = "Bloco atualizado com sucesso!",
            isError = false,
        )
        val second = runner.emitBlockFeedback(
            message = "Erro ao salvar alteração: disco cheio",
            isError = true,
            retryAction = ReviewBlockRetryAction.SaveEditedBlock(
                chunkId = 9L,
                blockInChunkIndex = 0,
                newText = "Texto revisado",
            ),
        )

        // Consuming an older ID must not clear newer feedback.
        runner.consumeBlockFeedback(first.id)
        assertNotNull(runner.state.value.blockFeedback)
        assertEquals(second.id, runner.state.value.blockFeedback?.id)

        // Consuming the active ID clears it so config changes will not replay stale alerts.
        runner.consumeBlockFeedback(second.id)
        assertNull(runner.state.value.blockFeedback)
    }
}
