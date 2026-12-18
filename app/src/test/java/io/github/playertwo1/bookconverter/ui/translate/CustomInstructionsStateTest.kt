package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.PreviewResult
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.estimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomInstructionsStateTest {

    private fun sampleChunk(spine: Int = 0, index: Int = 0, text: String = "Hello world."): Chunk =
        Chunk(listOf(Block(spine, index, text, text, Epub.sha256(text))))

    @Test
    fun blankCustomInstructionsNormalizeToNull() {
        assertNull(NewTranslationState(customInstructions = "").normalizedCustomInstructions)
        assertNull(NewTranslationState(customInstructions = "   \n\t  ").normalizedCustomInstructions)
        assertEquals(
            "Use tom técnico.",
            NewTranslationState(customInstructions = "  Use tom técnico.  ").normalizedCustomInstructions,
        )
    }

    @Test
    fun withCustomInstructionsEnforcesCharacterLimitAndClearsStalePreview() {
        val sample = sampleChunk()
        val donePreview = PreviewState.Done(
            result = PreviewResult(
                sample = sample,
                translated = listOf("Olá mundo."),
                model = "gpt-4o",
                effortApplied = null,
                effortRejected = false,
                inputTokens = 1000L,
                outputTokens = 500L,
            ),
            estimate = null,
        )

        val initial = NewTranslationState(
            chunks = listOf(sample),
            preview = donePreview,
        )

        val oversized = "a".repeat(Prompt.MAX_CUSTOM_INSTRUCTIONS_CHARS + 100)
        val updated = initial.withCustomInstructions(oversized)
        assertEquals(Prompt.MAX_CUSTOM_INSTRUCTIONS_CHARS, updated.customInstructions.length)
        assertEquals(PreviewState.Idle, updated.preview)

        // Setting identical text does not disturb an existing preview.
        val unchanged = updated.copy(preview = donePreview).withCustomInstructions(updated.customInstructions)
        assertEquals(donePreview, unchanged.preview)
    }

    @Test
    fun withRecalculatedPreviewIncludesCustomInstructionsInEstimate() {
        val chunk0 = sampleChunk(spine = 0, index = 0, text = "First chapter paragraph with enough text to be the representative sample.")
        val chunk1 = sampleChunk(spine = 1, index = 0, text = "Short second chapter.")
        val chunks = listOf(chunk0, chunk1)
        val previewResult = PreviewResult(
            sample = chunk0,
            translated = listOf("Primeiro parágrafo."),
            model = "gpt-4o",
            effortApplied = null,
            effortRejected = false,
            inputTokens = 1000L,
            outputTokens = 500L,
        )
        val custom = "Mantenha termos técnicos em inglês. " + "x".repeat(800)

        val stateWithoutCustom = NewTranslationState(
            chunks = chunks,
            selectedSpineIndices = setOf(0, 1),
            customInstructions = "",
            preview = PreviewState.Done(previewResult, estimate(previewResult, listOf(chunk0))),
        ).withRecalculatedPreview()

        val stateWithCustom = NewTranslationState(
            chunks = chunks,
            selectedSpineIndices = setOf(0, 1),
            customInstructions = custom,
            preview = PreviewState.Done(previewResult, estimate(previewResult, listOf(chunk0), custom)),
        ).withRecalculatedPreview()

        val estWithout = (stateWithoutCustom.preview as PreviewState.Done).estimate!!
        val estWith = (stateWithCustom.preview as PreviewState.Done).estimate!!
        assertEquals(estimate(previewResult, chunks, custom), estWith)
        assertTrue(estWith.inputTokens > estWithout.inputTokens)
    }
}
