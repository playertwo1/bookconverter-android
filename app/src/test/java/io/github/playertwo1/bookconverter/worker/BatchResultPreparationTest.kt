package io.github.playertwo1.bookconverter.worker

import io.github.playertwo1.bookconverter.core.provider.BatchItemResult
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.SeriesRag
import io.github.playertwo1.bookconverter.data.BatchChunkMeta
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchResultPreparationTest {

    @Test
    fun decodesValidItemsAndSeparatesFailuresBeforeTransaction() {
        val chunksById = mapOf(
            1L to BatchChunkMeta(id = 1L, status = ChunkStatus.PENDING, blockCount = 2, attemptCount = 0),
            2L to BatchChunkMeta(id = 2L, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 1),
            3L to BatchChunkMeta(id = 3L, status = ChunkStatus.PENDING, blockCount = 2, attemptCount = 0),
            4L to BatchChunkMeta(id = 4L, status = ChunkStatus.COMPLETED, blockCount = 1, attemptCount = 0),
        )
        val results = listOf(
            BatchItemResult(
                customId = "1",
                text = "⟦1⟧\nPrimeiro bloco\n\n⟦2⟧\nSegundo bloco",
                inputTokens = 100L,
                outputTokens = 150L,
            ),
            BatchItemResult(
                customId = "2",
                text = null,
                errorMessage = "Rate limit exceeded",
            ),
            BatchItemResult(
                customId = "3",
                text = "Resposta sem marcadores validos",
                inputTokens = 50L,
                outputTokens = 60L,
            ),
            // Already COMPLETED -> must be skipped
            BatchItemResult(
                customId = "4",
                text = "⟦1⟧\nNao deve sobrescrever",
                inputTokens = 999L,
                outputTokens = 999L,
            ),
            // Unknown and non-numeric customIds -> ignored
            BatchItemResult(customId = "999", text = "⟦1⟧\nOrfao"),
            BatchItemResult(customId = "not-a-long", text = "⟦1⟧\nInvalido"),
        )

        val prepared = TranslationRunner.prepareBatchChunkUpdates(
            results = results,
            chunksById = chunksById,
            updatedAt = 5000L,
        )

        assertEquals(1, prepared.completed.size)
        assertEquals(1L, prepared.completed[0].chunkId)
        assertEquals(100L, prepared.completed[0].inputTokens)
        assertEquals(150L, prepared.completed[0].outputTokens)
        assertEquals(5000L, prepared.completed[0].updatedAt)

        assertEquals(2, prepared.failed.size)
        val failedById = prepared.failed.associateBy { it.chunkId }
        assertEquals(2, failedById[2L]?.attemptCount)
        assertEquals("Rate limit exceeded", failedById[2L]?.errorMessage)
        assertEquals(1, failedById[3L]?.attemptCount)
        assertTrue(failedById[3L]?.errorMessage?.isNotBlank() == true)
    }

    @Test
    fun handlesDuplicateCustomIdsDeterministically() {
        val chunksById = mapOf(
            10L to BatchChunkMeta(id = 10L, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0),
            11L to BatchChunkMeta(id = 11L, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0),
            12L to BatchChunkMeta(id = 12L, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0),
        )
        val results = listOf(
            // Chunk 10: valid then duplicate valid -> first completion wins, no duplicate entry
            BatchItemResult(customId = "10", text = "⟦1⟧\nPrimeira traducao", inputTokens = 40L, outputTokens = 60L),
            BatchItemResult(customId = "10", text = "⟦1⟧\nSegunda traducao", inputTokens = 80L, outputTokens = 120L),
            // Chunk 11: valid then duplicate error -> completion is preserved
            BatchItemResult(customId = "11", text = "⟦1⟧\nTraducao valida", inputTokens = 30L, outputTokens = 50L),
            BatchItemResult(customId = "11", text = null, errorMessage = "Duplicate error"),
            // Chunk 12: error then valid -> valid completion supersedes earlier failure
            BatchItemResult(customId = "12", text = "", errorMessage = null),
            BatchItemResult(customId = "12", text = "⟦1⟧\nRecuperado", inputTokens = 20L, outputTokens = 25L),
        )

        val prepared = TranslationRunner.prepareBatchChunkUpdates(
            results = results,
            chunksById = chunksById,
            updatedAt = 9000L,
        )

        assertEquals(3, prepared.completed.size)
        assertTrue(prepared.failed.isEmpty())

        val completedById = prepared.completed.associateBy { it.chunkId }
        assertEquals("⟦1⟧\nPrimeira traducao", completedById[10L]?.translatedText)
        assertEquals(40L, completedById[10L]?.inputTokens)
        assertEquals("⟦1⟧\nTraducao valida", completedById[11L]?.translatedText)
        assertEquals("⟦1⟧\nRecuperado", completedById[12L]?.translatedText)
        assertEquals(20L, completedById[12L]?.inputTokens)
    }

    @Test
    fun buildBatchRequestItemsReusesIndexesAndMatchesLegacyPrompts() {
        val glossary = listOf(
            GlossaryTerm("North Gate", "Portão Norte"),
            GlossaryTerm("cat", "gato"),
            GlossaryTerm("maçã", "apple"),
            GlossaryTerm("#Capítulo", "Chapter"),
        )
        val characters = listOf(
            GlossaryTerm("Aria", "Ária"),
            GlossaryTerm("Bram", "Bram"),
        )
        val examplePairs = listOf(
            GlossaryTerm("ancient glowing staff", "cajado brilhante ancestral"),
            GlossaryTerm("dragon fire breath", "sopro de fogo do dragão"),
        )
        val pending = listOf(
            TranslationChunk(
                id = 101L,
                jobId = 1L,
                chunkIndex = 0,
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "⟦1⟧\nAria reached the North Gate with a cat in #Capítulo 1.",
                updatedAt = 1000L,
            ),
            TranslationChunk(
                id = 102L,
                jobId = 1L,
                chunkIndex = 1,
                spineIndex = 0,
                startBlockIndex = 1,
                endBlockIndex = 1,
                blockCount = 1,
                sourceText = "⟦1⟧\nBram studied the category of maçã and the ancient glowing staff.",
                updatedAt = 1000L,
            ),
            TranslationChunk(
                id = 103L,
                jobId = 1L,
                chunkIndex = 2,
                spineIndex = 0,
                startBlockIndex = 2,
                endBlockIndex = 2,
                blockCount = 1,
                sourceText = "⟦1⟧\nNo matching glossary or character entries here.",
                updatedAt = 1000L,
            ),
        )

        val items = TranslationRunner.buildBatchRequestItems(
            pending = pending,
            glossary = glossary,
            characters = characters,
            examplePairs = examplePairs,
            styleNotes = "Tom literário.",
            bookContext = null,
        )

        assertEquals(pending.size, items.size)
        for (i in pending.indices) {
            val chunk = pending[i]
            val expectedPrompt = Prompt.systemPrompt(
                glossary = Glossary.matchTerms(chunk.sourceText, glossary),
                styleNotes = "Tom literário.",
                characters = Glossary.matchTerms(chunk.sourceText, characters),
                examplePairs = SeriesRag.rankRelevantPairs(chunk.sourceText, examplePairs, topK = 5),
                bookContext = null,
            )
            assertEquals(chunk.id.toString(), items[i].customId)
            assertEquals(chunk.sourceText, items[i].userText)
            assertEquals(expectedPrompt, items[i].systemPrompt)
        }
    }
}
