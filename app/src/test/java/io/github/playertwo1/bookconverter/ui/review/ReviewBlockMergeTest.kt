package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.data.mergePreservingEditedBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewBlockMergeTest {

    @Test
    fun partialEditOnPendingMultiBlockChunkLeavesSiblingsBlank() {
        val merged = mergeEditedBlock(
            existingTranslatedText = null,
            blockCount = 3,
            blockInChunkIndex = 1,
            newBlockText = "  Segundo bloco traduzido  ",
        )

        assertNotNull(merged)
        assertFalse(merged!!.allBlocksTranslated)
        assertNotNull(merged.encodedText)

        val decoded = EpubExporter.decodeChunkBlocks(merged.encodedText, 3)
        assertEquals(listOf("", "Segundo bloco traduzido", ""), decoded)
    }

    @Test
    fun editingFinalRemainingBlockCompletesChunk() {
        val afterFirst = mergeEditedBlock(
            existingTranslatedText = null,
            blockCount = 3,
            blockInChunkIndex = 0,
            newBlockText = "Primeiro",
        )!!
        assertFalse(afterFirst.allBlocksTranslated)

        val afterSecond = mergeEditedBlock(
            existingTranslatedText = afterFirst.encodedText,
            blockCount = 3,
            blockInChunkIndex = 2,
            newBlockText = "Terceiro",
        )!!
        assertFalse(afterSecond.allBlocksTranslated)
        assertEquals(
            listOf("Primeiro", "", "Terceiro"),
            EpubExporter.decodeChunkBlocks(afterSecond.encodedText, 3),
        )

        val afterFinal = mergeEditedBlock(
            existingTranslatedText = afterSecond.encodedText,
            blockCount = 3,
            blockInChunkIndex = 1,
            newBlockText = "Segundo",
        )!!
        assertTrue(afterFinal.allBlocksTranslated)
        assertEquals(
            listOf("Primeiro", "Segundo", "Terceiro"),
            EpubExporter.decodeChunkBlocks(afterFinal.encodedText, 3),
        )
    }

    @Test
    fun clearingBlockToBlankMarksChunkIncompleteAndNullsWhenAllBlank() {
        val full = EpubExporter.encodeEditedBlocks(listOf("Um", "Dois"))

        val afterClearOne = mergeEditedBlock(
            existingTranslatedText = full,
            blockCount = 2,
            blockInChunkIndex = 0,
            newBlockText = "   ",
        )!!
        assertFalse(afterClearOne.allBlocksTranslated)
        assertEquals(
            listOf("", "Dois"),
            EpubExporter.decodeChunkBlocks(afterClearOne.encodedText, 2),
        )

        val afterClearLast = mergeEditedBlock(
            existingTranslatedText = afterClearOne.encodedText,
            blockCount = 2,
            blockInChunkIndex = 1,
            newBlockText = "",
        )!!
        assertFalse(afterClearLast.allBlocksTranslated)
        assertNull(afterClearLast.encodedText)
    }

    @Test
    fun singleBlockChunkHandlesEditAndClear() {
        val edited = mergeEditedBlock(
            existingTranslatedText = null,
            blockCount = 1,
            blockInChunkIndex = 0,
            newBlockText = "  Bloco único  ",
        )!!
        assertTrue(edited.allBlocksTranslated)
        assertEquals(listOf("Bloco único"), EpubExporter.decodeChunkBlocks(edited.encodedText, 1))

        val cleared = mergeEditedBlock(
            existingTranslatedText = edited.encodedText,
            blockCount = 1,
            blockInChunkIndex = 0,
            newBlockText = "   ",
        )!!
        assertFalse(cleared.allBlocksTranslated)
        assertNull(cleared.encodedText)
    }

    @Test
    fun outOfBoundsIndexReturnsNull() {
        assertNull(
            mergeEditedBlock(
                existingTranslatedText = null,
                blockCount = 2,
                blockInChunkIndex = -1,
                newBlockText = "Texto",
            ),
        )
        assertNull(
            mergeEditedBlock(
                existingTranslatedText = null,
                blockCount = 2,
                blockInChunkIndex = 2,
                newBlockText = "Texto",
            ),
        )
    }

    @Test
    fun mergePreservingEditedBlocksKeepsUserEditsAndFillsBlankSlots() {
        val partial = EpubExporter.encodeEditedBlocks(listOf("Edição manual 1", "", "Edição manual 3"))
        val incoming = EpubExporter.encodeEditedBlocks(listOf("IA 1", "IA 2", "IA 3"))

        val merged = mergePreservingEditedBlocks(
            existingTranslatedText = partial,
            incomingTranslatedText = incoming,
            blockCount = 3,
        )

        assertEquals(
            listOf("Edição manual 1", "IA 2", "Edição manual 3"),
            EpubExporter.decodeChunkBlocks(merged, 3),
        )
    }

    @Test
    fun mergePreservingEditedBlocksReturnsIncomingWhenExistingIsNullOrBlank() {
        val incoming = EpubExporter.encodeEditedBlocks(listOf("IA 1", "IA 2"))

        assertEquals(incoming, mergePreservingEditedBlocks(null, incoming, 2))
        assertEquals(incoming, mergePreservingEditedBlocks("   ", incoming, 2))
        assertEquals(
            incoming,
            mergePreservingEditedBlocks(EpubExporter.encodeEditedBlocks(listOf("", "  ")), incoming, 2),
        )
    }
}
