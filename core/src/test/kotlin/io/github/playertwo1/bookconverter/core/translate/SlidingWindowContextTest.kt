package io.github.playertwo1.bookconverter.core.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlidingWindowContextTest {

    private fun block(spineIndex: Int, blockIndex: Int, html: String) = Block(
        spineIndex = spineIndex,
        index = blockIndex,
        html = html,
        text = html.replace(Regex("<[^>]+>"), ""),
    )

    @Test
    fun computePrecedingContextsResetsAcrossSpineBoundariesAndSkipsMetadata() {
        val chunks = listOf(
            Chunk(blocks = listOf(block(-1, 0, "Table of Contents"))),
            Chunk(blocks = listOf(block(0, 0, "Chapter 1 para 1."), block(0, 1, "Chapter 1 para 2."))),
            Chunk(blocks = listOf(block(0, 2, "Chapter 1 para 3."), block(0, 3, "Chapter 1 para 4."))),
            Chunk(blocks = listOf(block(1, 0, "Chapter 2 para 1."))),
            Chunk(blocks = listOf(block(1, 1, "Chapter 2 para 2."))),
        )

        val contexts = computePrecedingContextsForChunks(chunks, enabled = true, paragraphLimit = 3)
        assertNull("Metadata/TOC chunk must not receive context", contexts[0])
        assertNull("First chunk of chapter 0 must not receive context", contexts[1])
        assertEquals("Chapter 1 para 1.\n\nChapter 1 para 2.", contexts[2])
        assertNull("First chunk of chapter 1 must reset across spine boundary", contexts[3])
        assertEquals("Chapter 2 para 1.", contexts[4])
    }

    @Test
    fun computePrecedingContextsReturnsAllNullWhenDisabled() {
        val chunks = listOf(
            Chunk(blocks = listOf(block(0, 0, "Para 1."))),
            Chunk(blocks = listOf(block(0, 1, "Para 2."))),
        )
        val contexts = computePrecedingContextsForChunks(chunks, enabled = false, paragraphLimit = 3)
        assertEquals(listOf<String?>(null, null), contexts)
    }

    @Test
    fun paragraphLimitIsClampedAndMaxCharCapPreservesTrailingProse() {
        assertEquals(MIN_SLIDING_WINDOW_PARAGRAPHS, clampSlidingWindowParagraphs(0))
        assertEquals(MAX_SLIDING_WINDOW_PARAGRAPHS, clampSlidingWindowParagraphs(99))

        val longBlocks = (1..8).map { idx ->
            block(0, idx - 1, "Paragraph $idx " + "word ".repeat(60) + "TAIL_MARKER_$idx")
        }
        val chunks = listOf(
            Chunk(blocks = longBlocks),
            Chunk(blocks = listOf(block(0, 8, "Target paragraph."))),
        )
        val contexts = computePrecedingContextsForChunks(
            chunks = chunks,
            enabled = true,
            paragraphLimit = 6,
            maxChars = MAX_SLIDING_WINDOW_CHARS,
        )
        val bounded = contexts[1]
        assertNotNull(bounded)
        assertTrue("Context must be capped at $MAX_SLIDING_WINDOW_CHARS chars", bounded!!.length <= MAX_SLIDING_WINDOW_CHARS)
        assertTrue("Most recent paragraph tail must be preserved", bounded.contains("TAIL_MARKER_8"))
    }

    @Test
    fun computePrecedingContextsByIdStripsMarkersAndHtmlAndSortsByChunkIndex() {
        val chunks = listOf(
            IndexedSourceChunk(id = 20L, chunkIndex = 1, spineIndex = 0, sourceText = "⟦1⟧\nNext para"),
            IndexedSourceChunk(id = 10L, chunkIndex = 0, spineIndex = 0, sourceText = "⟦1⟧\n<i>Hello</i> &amp; world\n\n⟦2⟧\nSecond <b>line</b>"),
            IndexedSourceChunk(id = 30L, chunkIndex = 2, spineIndex = 1, sourceText = "⟦1⟧\nNew chapter"),
        )

        val map = computePrecedingContextsById(chunks, enabled = true, paragraphLimit = 2)
        assertNull(map[10L])
        val ctxFor20 = map[20L]
        assertNotNull(ctxFor20)
        assertFalse("Markers must never leak into preceding context", ctxFor20!!.contains("⟦"))
        assertFalse("HTML tags must be stripped from preceding context", ctxFor20.contains("<i>"))
        assertEquals("Hello & world\n\nSecond line", ctxFor20)
        assertNull("New spineIndex must reset context", map[30L])
    }

    @Test
    fun systemPromptIncludesReadOnlyDelimitedBlockOnlyWhenNonBlank() {
        val withoutContext = Prompt.systemPrompt(precedingContext = "   ")
        assertEquals(Prompt.SYSTEM, withoutContext)

        val withContext = Prompt.systemPrompt(precedingContext = "⟦1⟧ Previous <i>sentence</i>.")
        assertTrue(withContext.contains("<contexto_anterior>"))
        assertTrue(withContext.contains("</contexto_anterior>"))
        assertTrue(withContext.contains("NÃO traduza"))
        assertTrue(withContext.contains("Previous sentence."))
        assertFalse("Segment markers must be stripped from preceding context", withContext.contains("⟦1⟧\nPrevious"))
    }

    @Test
    fun previewForwardsPrecedingContextAndEstimateAccountsForContextOverhead() {
        var capturedSystemPrompt: String? = null
        val client = object : ProviderClient {
            override fun listModels(): List<String> = emptyList()
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                capturedSystemPrompt = system
                return Translation(
                    text = "⟦1⟧\nTexto traduzido",
                    model = model,
                    inputTokens = 500L,
                    outputTokens = 200L,
                )
            }
        }
        val sample = Chunk(blocks = listOf(block(0, 1, "Current paragraph text.")))
        val result = preview(
            client = client,
            model = "gpt-test",
            effort = null,
            sample = sample,
            precedingContext = "Previous paragraph for continuity.",
        )

        assertNotNull(capturedSystemPrompt)
        assertTrue(capturedSystemPrompt!!.contains("<contexto_anterior>"))
        assertTrue(capturedSystemPrompt!!.contains("Previous paragraph for continuity."))

        val chunks = listOf(
            Chunk(blocks = listOf(block(0, 0, "Short."))),
            sample,
            Chunk(blocks = listOf(block(0, 2, "Another short."))),
        )
        val estNoContext = estimate(result, chunks, averagePrecedingContextChars = 0)
        val estWithContext = estimate(result, chunks, averagePrecedingContextChars = 800)
        assertNotNull(estNoContext)
        assertNotNull(estWithContext)
        assertTrue(
            "Estimate with preceding context overhead should account for fixed prompt chars",
            estWithContext!!.inputTokens >= estNoContext!!.inputTokens,
        )
    }

    @Test
    fun computePrecedingContextFromReverseChunksMatchesFullMapAcrossBoundariesAndEmptyChunks() {
        val chunks = listOf(
            IndexedSourceChunk(id = 1L, chunkIndex = 0, spineIndex = -1, sourceText = "⟦1⟧\nTitle"),
            IndexedSourceChunk(id = 2L, chunkIndex = 1, spineIndex = 0, sourceText = "⟦1⟧\nChap 1 P1\n\n⟦2⟧\nChap 1 P2"),
            IndexedSourceChunk(id = 3L, chunkIndex = 2, spineIndex = 0, sourceText = "⟦1⟧\n<br/>  "),
            IndexedSourceChunk(id = 4L, chunkIndex = 3, spineIndex = 0, sourceText = "⟦1⟧\nChap 1 P3"),
            IndexedSourceChunk(id = 5L, chunkIndex = 4, spineIndex = 0, sourceText = "⟦1⟧\nChap 1 P4"),
            IndexedSourceChunk(id = 6L, chunkIndex = 5, spineIndex = 1, sourceText = "⟦1⟧\nChap 2 P1"),
            IndexedSourceChunk(id = 7L, chunkIndex = 6, spineIndex = 1, sourceText = "⟦1⟧\nChap 2 P2"),
        )

        val expectedById = computePrecedingContextsById(chunks, enabled = true, paragraphLimit = 3)
        for (i in chunks.indices) {
            val target = chunks[i]
            val reversePreceding = chunks.subList(0, i).asReversed()
            val actual = computePrecedingContextFromReverseChunks(
                targetSpineIndex = target.spineIndex,
                reversePrecedingChunks = reversePreceding,
                paragraphLimit = 3,
            )
            assertEquals("Mismatch for chunk ${target.id}", expectedById[target.id], actual)
        }
    }
}
