package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.epub.TextReplaceOptions
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewFindReplaceTest {

    private val sampleBlocks = listOf(
        ReviewBlockItem(
            chunkId = 10L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "The Emperor spoke.",
            translatedText = """O <em>Imperador</em> falou com <a href="Imperador.xhtml">calma</a>.""",
            status = ChunkStatus.COMPLETED,
        ),
        ReviewBlockItem(
            chunkId = 10L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 1,
            globalIndex = 2,
            originalText = "The Emperor smiled.",
            translatedText = null, // Pending / untranslated — must never be touched
            status = ChunkStatus.PENDING,
        ),
        ReviewBlockItem(
            chunkId = 11L,
            chunkIndex = 1,
            spineIndex = 1,
            blockInChunkIndex = 0,
            globalIndex = 3,
            originalText = "Hail the Emperor.",
            translatedText = "Salve o Imperador e o imperadorzinho.",
            status = ChunkStatus.COMPLETED,
        ),
    )

    @Test
    fun previewRespectsScopeSkipsUntranslatedAndPreservesHtmlAttributes() {
        val allBook = computeFindReplacePreview(
            blocks = sampleBlocks,
            findQuery = "Imperador",
            replaceText = "Soberano",
            options = TextReplaceOptions(wholeWord = true, matchCase = false),
            scope = FindReplaceScope.ALL_BOOK,
            selectedSpineIndex = 0,
        )

        assertNull(allBook.patternError)
        assertEquals(2, allBook.totalMatches)
        assertEquals(2, allBook.affectedBlockCount)
        assertTrue(allBook.previewItems[0].updatedHtml.contains("""<em>Soberano</em>"""))
        assertTrue(allBook.previewItems[0].updatedHtml.contains("""href="Imperador.xhtml""""))
        assertEquals("Salve o Soberano e o imperadorzinho.", allBook.previewItems[1].afterSnippet)

        val chapterOnly = computeFindReplacePreview(
            blocks = sampleBlocks,
            findQuery = "Imperador",
            replaceText = "Soberano",
            options = TextReplaceOptions(wholeWord = true, matchCase = false),
            scope = FindReplaceScope.CURRENT_CHAPTER,
            selectedSpineIndex = 0,
        )
        assertEquals(1, chapterOnly.totalMatches)
        assertEquals(1, chapterOnly.affectedBlockCount)
        assertEquals(10L, chapterOnly.previewItems.single().chunkId)
    }

    @Test
    fun buildBulkChunkUpdatesEncodesMultiBlockChunksAndCapturesExactUndoSnapshots() {
        val chunk10 = TranslationChunk(
            id = 10L,
            jobId = 1L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 1,
            blockCount = 2,
            sourceText = "⟦1⟧\nThe Emperor spoke.\n\n⟦2⟧\nThe Emperor smiled.",
            translatedText = EpubExporter.encodeEditedBlocks(
                listOf("""O <em>Imperador</em> falou.""", "O Imperador sorriu."),
            ),
            status = ChunkStatus.COMPLETED,
            updatedAt = 100L,
        )
        val blocks = listOf(
            ReviewBlockItem(10L, 0, 0, 0, 1, "The Emperor spoke.", """O <em>Imperador</em> falou.""", ChunkStatus.COMPLETED),
            ReviewBlockItem(10L, 0, 0, 1, 2, "The Emperor smiled.", "O Imperador sorriu.", ChunkStatus.COMPLETED),
        )
        val preview = computeFindReplacePreview(
            blocks = blocks,
            findQuery = "Imperador",
            replaceText = "Soberano",
            options = TextReplaceOptions(),
            scope = FindReplaceScope.ALL_BOOK,
            selectedSpineIndex = null,
        )

        val (updates, snapshots) = buildBulkChunkUpdatesForReplace(
            chunksById = mapOf(10L to chunk10),
            previewItems = preview.previewItems,
        )

        assertEquals(1, updates.size)
        assertEquals(1, snapshots.size)

        val decodedAfter = EpubExporter.decodeChunkBlocks(updates.single().translatedText, 2)
        assertNotNull(decodedAfter)
        assertEquals("""O <em>Soberano</em> falou.""", decodedAfter!![0])
        assertEquals("O Soberano sorriu.", decodedAfter[1])

        // Undo snapshot restores exact prior translatedText and status
        assertEquals(chunk10.translatedText, snapshots.single().previousTranslatedText)
        assertEquals(chunk10.status, snapshots.single().previousStatus)
    }

    @Test
    fun invalidRegexReturnsPatternErrorWithZeroMatches() {
        val preview = computeFindReplacePreview(
            blocks = sampleBlocks,
            findQuery = "(unclosed",
            replaceText = "x",
            options = TextReplaceOptions(useRegex = true),
            scope = FindReplaceScope.ALL_BOOK,
            selectedSpineIndex = null,
        )
        assertNotNull(preview.patternError)
        assertEquals(0, preview.totalMatches)
        assertTrue(preview.previewItems.isEmpty())
    }
}
