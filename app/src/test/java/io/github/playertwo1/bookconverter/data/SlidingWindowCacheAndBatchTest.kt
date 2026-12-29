package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.IndexedSourceChunk
import io.github.playertwo1.bookconverter.core.translate.computePrecedingContextsById
import io.github.playertwo1.bookconverter.worker.TranslationRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SlidingWindowCacheAndBatchTest {

    @Test
    fun cacheKeysIsolateEnabledVsDisabledAndDistinctPrecedingContexts() {
        val disabledCtx = TranslationCacheContext(
            bookId = 1L,
            provider = Provider.OPENAI.name,
            modelId = "gpt-4o",
            glossarySnapshot = null,
            styleNotesSnapshot = null,
            customInstructionsSnapshot = null,
            bookContext = null,
            useSlidingWindowContext = false,
            slidingWindowParagraphLimit = 3,
        )
        val enabledCtx = disabledCtx.copy(useSlidingWindowContext = true)
        val enabledLimit5Ctx = disabledCtx.copy(useSlidingWindowContext = true, slidingWindowParagraphLimit = 5)

        val source = "⟦1⟧\nHe opened the door."
        val disabledKey = disabledCtx.buildKeyParts(source, precedingContext = "Earlier context A").cacheKey
        val disabledKeyNoPrev = disabledCtx.buildKeyParts(source, precedingContext = null).cacheKey
        assertEquals("Disabled sliding window ignores precedingContext for backwards-compatible cache keys", disabledKeyNoPrev, disabledKey)

        val enabledKeyA = enabledCtx.buildKeyParts(source, precedingContext = "Earlier context A").cacheKey
        val enabledKeyB = enabledCtx.buildKeyParts(source, precedingContext = "Earlier context B").cacheKey
        val enabledKeyLimit5 = enabledLimit5Ctx.buildKeyParts(source, precedingContext = "Earlier context A").cacheKey

        assertNotEquals("Enabled sliding window must isolate from disabled cache", disabledKey, enabledKeyA)
        assertNotEquals("Different preceding context must produce distinct cache keys", enabledKeyA, enabledKeyB)
        assertNotEquals("Different paragraph limit must produce distinct cache keys", enabledKeyA, enabledKeyLimit5)
    }

    @Test
    fun batchRequestItemsIncludePrecedingContextWithinSameSpineAndResetOnNewChapter() {
        val chunks = listOf(
            TranslationChunk(
                id = 1L,
                jobId = 10L,
                chunkIndex = 0,
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                sourceText = "⟦1⟧\nChapter 1 intro.\n\n⟦2⟧\nShe walked in.",
                updatedAt = 1000L,
            ),
            TranslationChunk(
                id = 2L,
                jobId = 10L,
                chunkIndex = 1,
                spineIndex = 0,
                startBlockIndex = 2,
                endBlockIndex = 2,
                blockCount = 1,
                sourceText = "⟦1⟧\nShe sat down.",
                updatedAt = 1000L,
            ),
            TranslationChunk(
                id = 3L,
                jobId = 10L,
                chunkIndex = 2,
                spineIndex = 1,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "⟦1⟧\nChapter 2 begins.",
                updatedAt = 1000L,
            ),
        )

        val precedingMap = computePrecedingContextsById(
            chunks = chunks.map { IndexedSourceChunk(it.id, it.chunkIndex, it.spineIndex, it.sourceText) },
            enabled = true,
            paragraphLimit = 2,
        )

        val items = TranslationRunner.buildBatchRequestItems(
            pending = chunks,
            glossary = emptyList(),
            characters = emptyList(),
            examplePairs = emptyList(),
            styleNotes = null,
            bookContext = null,
            precedingContextByChunkId = precedingMap,
        )

        assertFalse("First chunk has no preceding context", items[0].systemPrompt.contains("<contexto_anterior>"))
        assertTrue("Second chunk in same chapter includes preceding context", items[1].systemPrompt.contains("<contexto_anterior>"))
        assertTrue(items[1].systemPrompt.contains("She walked in."))
        assertFalse("First chunk of chapter 2 must reset context", items[2].systemPrompt.contains("<contexto_anterior>"))
    }

    @Test
    fun lazyBatchRequestItemBuilderMatchesEagerPrecedingContextWithBoundedReverseQueries() {
        val chunks = listOf(
            TranslationChunk(
                id = 1L,
                jobId = 10L,
                chunkIndex = 0,
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                sourceText = "⟦1⟧\nChapter 1 intro.\n\n⟦2⟧\nShe walked in.",
                updatedAt = 1000L,
            ),
            TranslationChunk(
                id = 2L,
                jobId = 10L,
                chunkIndex = 1,
                spineIndex = 0,
                startBlockIndex = 2,
                endBlockIndex = 2,
                blockCount = 1,
                sourceText = "⟦1⟧\nShe sat down.",
                updatedAt = 1000L,
            ),
            TranslationChunk(
                id = 3L,
                jobId = 10L,
                chunkIndex = 2,
                spineIndex = 1,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "⟦1⟧\nChapter 2 begins.",
                updatedAt = 1000L,
            ),
        )
        val expectedMap = computePrecedingContextsById(
            chunks = chunks.map { IndexedSourceChunk(it.id, it.chunkIndex, it.spineIndex, it.sourceText) },
            enabled = true,
            paragraphLimit = 2,
        )
        val eagerItems = TranslationRunner.buildBatchRequestItems(
            pending = chunks,
            glossary = emptyList(),
            characters = emptyList(),
            examplePairs = emptyList(),
            styleNotes = null,
            bookContext = null,
            precedingContextByChunkId = expectedMap,
        )

        var queryCalls = 0
        val indexedChunks = chunks.map { IndexedSourceChunk(it.id, it.chunkIndex, it.spineIndex, it.sourceText) }
        val lazyBuilder = TranslationRunner.createLazyBatchRequestItemBuilder(
            promptAssembler = io.github.playertwo1.bookconverter.core.translate.TranslationPromptAssembler(
                glossary = emptyList(),
                characters = emptyList(),
                examplePairs = emptyList(),
                styleNotes = null,
                bookContext = null,
            ),
            enabled = true,
            paragraphLimit = 2,
            seedPrecedingParagraphs = { chunkIndex, spineIndex, limit ->
                queryCalls++
                val preceding = indexedChunks
                    .filter { it.chunkIndex < chunkIndex }
                    .sortedByDescending { it.chunkIndex }
                val ctx = io.github.playertwo1.bookconverter.core.translate.computePrecedingContextFromReverseChunks(
                    reversePrecedingChunks = preceding,
                    targetSpineIndex = spineIndex,
                    paragraphLimit = limit,
                )
                ctx?.split("\n\n").orEmpty()
            },
        )
        val lazyItems = chunks.map { lazyBuilder(it) }
        // Contiguous chunk 1 on spine 0 reuses the rolling buffer instead of re-querying.
        assertEquals(2, queryCalls)
        assertEquals(eagerItems.map { it.systemPrompt }, lazyItems.map { it.systemPrompt })
    }
}
