package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.TocEntry
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.PreviewResult
import io.github.playertwo1.bookconverter.core.translate.estimate
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.ChunkStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterSelectionTest {

    private fun chunkFor(spineIndex: Int, blockIndex: Int, text: String): Chunk =
        Chunk(
            listOf(
                Block(
                    spineIndex = spineIndex,
                    index = blockIndex,
                    html = "<p>$text</p>",
                    text = text,
                ),
            ),
        )

    private fun sampleBook() = Book(
        id = 11L,
        title = "Sample Novel",
        author = "Author",
        language = "en",
        format = "EPUB",
        sha256 = "abc123",
        privatePath = "/tmp/sample.epub",
        sourceName = "sample.epub",
        sizeBytes = 4096L,
        importedAt = 100L,
    )

    @Test
    fun buildTranslationChaptersMapsFlatNestedAndMissingTocEntriesAndOmitsEmptySpineDocs() {
        val spine = listOf(
            "OEBPS/text/cover.xhtml",          // spineIndex 0: empty (no chunks) -> omitted
            "OEBPS/text/copyright.xhtml",      // spineIndex 1: no TOC entry -> fallback label
            "OEBPS/text/part1.xhtml",          // spineIndex 2: matched by parent TOC entry (fragmentless preferred)
            "OEBPS/text/chapter_01.xhtml",     // spineIndex 3: matched by nested TOC child
            "OEBPS/text/back_matter.xhtml",    // spineIndex 4: no TOC entry -> fallback label
        )
        val toc = listOf(
            TocEntry(
                title = "Part I: Sub-section",
                path = "OEBPS/text/part1.xhtml",
                fragment = "sec-1",
            ),
            TocEntry(
                title = "Part I",
                path = "OEBPS/text/part1.xhtml",
                fragment = null,
                children = listOf(
                    TocEntry(
                        title = "Chapter 1: The Beginning",
                        path = "OEBPS/text/chapter_01.xhtml",
                    ),
                ),
            ),
        )
        val chunks = listOf(
            chunkFor(spineIndex = 1, blockIndex = 0, text = "Copyright 2026."),
            chunkFor(spineIndex = 2, blockIndex = 0, text = "Part One introduction."),
            chunkFor(spineIndex = 3, blockIndex = 0, text = "It was a bright cold day in April."),
            chunkFor(spineIndex = 3, blockIndex = 1, text = "The clocks were striking thirteen."),
            chunkFor(spineIndex = 4, blockIndex = 0, text = "Acknowledgments and glossary."),
        )

        val chapters = buildTranslationChapters(spine = spine, toc = toc, chunks = chunks)

        assertEquals(listOf(1, 2, 3, 4), chapters.map { it.spineIndex })
        assertEquals("Seção 2 · copyright", chapters[0].title)
        assertEquals(1, chapters[0].chunkCount)
        assertEquals(chunks[0].htmlChars, chapters[0].charCount)

        assertEquals("Part I", chapters[1].title)
        assertEquals(1, chapters[1].chunkCount)

        assertEquals("Chapter 1: The Beginning", chapters[2].title)
        assertEquals(2, chapters[2].chunkCount)
        assertEquals(chunks[2].htmlChars + chunks[3].htmlChars, chapters[2].charCount)

        assertEquals("Seção 5 · back matter", chapters[3].title)
        assertEquals(1, chapters[3].chunkCount)
    }

    @Test
    fun resolveChapterRangeHandlesNormalSwappedAndClampedBounds() {
        val chapters = listOf(
            TranslationChapter(spineIndex = 1, title = "Ch 1", chunkCount = 1, charCount = 100),
            TranslationChapter(spineIndex = 3, title = "Ch 2", chunkCount = 2, charCount = 200),
            TranslationChapter(spineIndex = 4, title = "Ch 3", chunkCount = 1, charCount = 150),
            TranslationChapter(spineIndex = 7, title = "Ch 4", chunkCount = 3, charCount = 300),
        )

        assertEquals(setOf(3, 4), resolveChapterRange(chapters, 2, 3))
        assertEquals(setOf(3, 4), resolveChapterRange(chapters, 3, 2))
        assertEquals(setOf(1, 3, 4, 7), resolveChapterRange(chapters, 0, 99))
        assertEquals(emptySet<Int>(), resolveChapterRange(emptyList(), 1, 2))
    }

    @Test
    fun stateFiltersChunksCharsSampleAndActionsBySelectedSpineIndices() {
        val ch0 = chunkFor(spineIndex = 0, blockIndex = 0, text = "Front matter copyright page.")
        val ch1 = chunkFor(spineIndex = 1, blockIndex = 0, text = "Chapter one prose with enough text for sampling.")
        val ch2 = chunkFor(spineIndex = 2, blockIndex = 0, text = "Chapter two prose continues the narrative.")
        val allChunks = listOf(ch0, ch1, ch2)
        val chapters = buildTranslationChapters(
            spine = listOf("front.xhtml", "c1.xhtml", "c2.xhtml"),
            toc = listOf(
                TocEntry("Front Matter", "front.xhtml"),
                TocEntry("Chapter 1", "c1.xhtml"),
                TocEntry("Chapter 2", "c2.xhtml"),
            ),
            chunks = allChunks,
        )

        val fullState = NewTranslationState(
            book = sampleBook(),
            chunks = allChunks,
            chapters = chapters,
            selectedSpineIndices = setOf(0, 1, 2),
            provider = Provider.OPENAI,
            model = "gpt-5",
        )
        assertTrue(fullState.allChaptersSelected)
        assertFalse(fullState.isPartialSelection)
        assertEquals(3, fullState.selectedChapterCount)
        assertEquals(allChunks, fullState.selectedChunks)
        assertEquals(allChunks.sumOf { it.htmlChars }, fullState.bookChars)
        assertTrue(fullState.canPreview)
        assertTrue(fullState.canStart)

        val subsetState = fullState.copy(selectedSpineIndices = setOf(1))
        assertFalse(subsetState.allChaptersSelected)
        assertTrue(subsetState.isPartialSelection)
        assertEquals(1, subsetState.selectedChapterCount)
        assertEquals(listOf(ch1), subsetState.selectedChunks)
        assertEquals(ch1.htmlChars, subsetState.bookChars)
        assertEquals(ch1, subsetState.sample)
        assertTrue(subsetState.canPreview)
        assertTrue(subsetState.canStart)

        val emptyState = fullState.copy(selectedSpineIndices = emptySet())
        assertFalse(emptyState.allChaptersSelected)
        assertFalse(emptyState.isPartialSelection)
        assertEquals(0, emptyState.selectedChapterCount)
        assertTrue(emptyState.selectedChunks.isEmpty())
        assertEquals(0, emptyState.bookChars)
        assertNull(emptyState.sample)
        assertFalse(emptyState.canPreview)
        assertFalse(emptyState.canStart)
    }

    @Test
    fun withRecalculatedPreviewScalesEstimateImmediatelyWithoutNewApiCall() {
        val ch0 = chunkFor(spineIndex = 0, blockIndex = 0, text = "A".repeat(400))
        val ch1 = chunkFor(spineIndex = 1, blockIndex = 0, text = "B".repeat(600))
        val ch2 = chunkFor(spineIndex = 2, blockIndex = 0, text = "C".repeat(1000))
        val allChunks = listOf(ch0, ch1, ch2)
        val chapters = buildTranslationChapters(
            spine = listOf("c0.xhtml", "c1.xhtml", "c2.xhtml"),
            toc = emptyList(),
            chunks = allChunks,
        )
        val previewResult = PreviewResult(
            sample = ch1,
            translated = listOf("Traduzido"),
            model = "gpt-5",
            effortApplied = "medium",
            effortRejected = false,
            inputTokens = 800L,
            outputTokens = 500L,
        )
        val fullEstimate = estimate(previewResult, allChunks)
        assertNotNull(fullEstimate)

        val initial = NewTranslationState(
            book = sampleBook(),
            chunks = allChunks,
            chapters = chapters,
            selectedSpineIndices = setOf(0, 1, 2),
            provider = Provider.OPENAI,
            model = "gpt-5",
            preview = PreviewState.Done(previewResult, fullEstimate),
            budget = "1500",
        )
        assertTrue("Full book high estimate should exceed 1500 budget", initial.overBudget)

        // Deselect chapter 2 -> estimate drops immediately to match [ch0, ch1]
        val reduced = initial.copy(selectedSpineIndices = setOf(0, 1)).withRecalculatedPreview()
        val reducedDone = reduced.preview as PreviewState.Done
        assertEquals(estimate(previewResult, listOf(ch0, ch1)), reducedDone.estimate)
        assertTrue(reducedDone.estimate!!.total < fullEstimate!!.total)
        assertEquals(2, reducedDone.estimate!!.calls)

        // Clear all chapters -> estimate becomes null, previewResult is preserved
        val cleared = reduced.copy(selectedSpineIndices = emptySet()).withRecalculatedPreview()
        val clearedDone = cleared.preview as PreviewState.Done
        assertNull(clearedDone.estimate)
        assertFalse(cleared.overBudget)

        // Re-select chapter 0 only -> estimate recalculates from preserved previewResult
        val restored = cleared.copy(selectedSpineIndices = setOf(0)).withRecalculatedPreview()
        val restoredDone = restored.preview as PreviewState.Done
        assertEquals(estimate(previewResult, listOf(ch0)), restoredDone.estimate)
        assertEquals(1, restoredDone.estimate!!.calls)
    }

    @Test
    fun buildTranslationChunkEntitiesPreservesReadingOrderAndSequentialChunkIndices() {
        val ch0 = chunkFor(spineIndex = 0, blockIndex = 0, text = "Front matter")
        val ch1a = chunkFor(spineIndex = 1, blockIndex = 0, text = "Chapter 1 part A")
        val ch1b = chunkFor(spineIndex = 1, blockIndex = 1, text = "Chapter 1 part B")
        val ch2 = chunkFor(spineIndex = 2, blockIndex = 0, text = "Chapter 2")
        val ch3 = chunkFor(spineIndex = 3, blockIndex = 0, text = "Appendix")
        val allChunks = listOf(ch0, ch1a, ch1b, ch2, ch3)

        val state = NewTranslationState(
            chunks = allChunks,
            selectedSpineIndices = setOf(3, 1), // Intentionally unordered set
        )
        val selected = state.selectedChunks
        val entities = buildTranslationChunkEntities(selected, now = 12345L)

        assertEquals(3, entities.size)
        assertEquals(listOf(0, 1, 2), entities.map { it.chunkIndex })
        assertEquals(listOf(1, 1, 3), entities.map { it.spineIndex })
        assertEquals(listOf(0, 1, 0), entities.map { it.startBlockIndex })
        assertTrue(entities.all { it.status == ChunkStatus.PENDING && it.updatedAt == 12345L })
    }

    @Test
    fun bookLoadRunnerPopulatesChaptersAndDefaultsAllTranslatableSpineIndicesToSelected() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = MutableStateFlow(NewTranslationState())
        val book = sampleBook()
        val ch1 = chunkFor(spineIndex = 1, blockIndex = 0, text = "Chapter 1 text.")
        val ch2 = chunkFor(spineIndex = 2, blockIndex = 0, text = "Chapter 2 text.")
        val chunks = listOf(ch1, ch2)
        val chapters = buildTranslationChapters(
            spine = listOf("cover.xhtml", "ch1.xhtml", "ch2.xhtml"),
            toc = listOf(
                TocEntry("Capítulo 1", "ch1.xhtml"),
                TocEntry("Capítulo 2", "ch2.xhtml"),
            ),
            chunks = chunks,
        )

        try {
            val runner = BookLoadRunner(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                loadContentAction = {
                    LoadedBookContent(book = book, chunks = chunks, chapters = chapters)
                },
            )
            runner.loadBook()
            val deadline = System.currentTimeMillis() + 3_000L
            while (state.value.chunks == null && System.currentTimeMillis() < deadline) {
                delay(15L)
            }

            assertEquals(chapters, state.value.chapters)
            assertEquals(setOf(1, 2), state.value.selectedSpineIndices)
            assertTrue(state.value.allChaptersSelected)
            assertEquals(2, state.value.selectedChunks.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun queuedChunksIncludesMetadataAndTocAheadOfSelectedChaptersWithoutPollutingChapterList() {
        val metaChunk = chunkFor(spineIndex = Epub.METADATA_SPINE_INDEX, blockIndex = 0, text = "Book Title")
        val tocChunk = chunkFor(spineIndex = Epub.TOC_SPINE_INDEX, blockIndex = 0, text = "Chapter 1")
        val ch0 = chunkFor(spineIndex = 0, blockIndex = 0, text = "Body paragraph 1.")
        val ch1 = chunkFor(spineIndex = 1, blockIndex = 0, text = "Body paragraph 2.")

        // Defensively passing sentinel chunks into buildTranslationChapters must ignore them.
        val chapters = buildTranslationChapters(
            spine = listOf("c0.xhtml", "c1.xhtml"),
            toc = listOf(TocEntry("Chapter 1", "c0.xhtml"), TocEntry("Chapter 2", "c1.xhtml")),
            chunks = listOf(metaChunk, tocChunk, ch0, ch1),
        )
        assertEquals(listOf(0, 1), chapters.map { it.spineIndex })

        val state = NewTranslationState(
            book = sampleBook(),
            chunks = listOf(ch0, ch1),
            metadataAndTocChunks = listOf(metaChunk, tocChunk),
            chapters = chapters,
            selectedSpineIndices = setOf(1),
            provider = Provider.OPENAI,
            model = "gpt-5",
        )
        assertEquals(listOf(ch1), state.selectedChunks)
        assertEquals(listOf(metaChunk, tocChunk, ch1), state.queuedChunks)

        val entities = buildTranslationChunkEntities(state.queuedChunks, now = 999L)
        assertEquals(listOf(0, 1, 2), entities.map { it.chunkIndex })
        assertEquals(listOf(Epub.METADATA_SPINE_INDEX, Epub.TOC_SPINE_INDEX, 1), entities.map { it.spineIndex })

        // When zero chapters are selected, queuedChunks is empty too.
        val emptyState = state.copy(selectedSpineIndices = emptySet())
        assertTrue(emptyState.queuedChunks.isEmpty())
    }
}
