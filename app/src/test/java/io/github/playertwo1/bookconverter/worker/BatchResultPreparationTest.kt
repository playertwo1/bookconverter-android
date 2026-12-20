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
    fun windowedAccumulatorPreservesDuplicatePrecedenceAcrossWindowBoundaries() {
        val chunksById = mapOf(
            1L to BatchChunkMeta(id = 1L, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0),
            2L to BatchChunkMeta(id = 2L, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0),
            3L to BatchChunkMeta(id = 3L, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0),
            4L to BatchChunkMeta(id = 4L, status = ChunkStatus.COMPLETED, blockCount = 1, attemptCount = 0),
            5L to BatchChunkMeta(id = 5L, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0),
        )
        val accumulator = TranslationRunner.Companion.BatchResultWindowAccumulator(
            chunksById = chunksById,
            updatedAt = 7000L,
            windowSize = 2,
        )

        val flushedWindows = mutableListOf<TranslationRunner.Companion.PreparedBatchUpdates>()
        val stream = listOf(
            // Window 1: chunk 1 succeeds, chunk 2 fails -> flushes window of size 2
            BatchItemResult(customId = "1", text = "⟦1⟧\nPrimeira", inputTokens = 10L, outputTokens = 20L),
            BatchItemResult(customId = "2", text = null, errorMessage = "Transient error"),
            // Window 2:
            // - chunk 1 duplicate valid & error -> must be ignored (already completed in Window 1)
            BatchItemResult(customId = "1", text = "⟦1⟧\nSegunda", inputTokens = 99L, outputTokens = 99L),
            BatchItemResult(customId = "1", text = null, errorMessage = "Late error"),
            // - chunk 4 already COMPLETED in Room -> must be ignored
            BatchItemResult(customId = "4", text = "⟦1⟧\nNao sobrescrever", inputTokens = 99L, outputTokens = 99L),
            // - chunk 2 recovers with valid completion -> supersedes Window 1 failure!
            BatchItemResult(customId = "2", text = "⟦1⟧\nRecuperado", inputTokens = 30L, outputTokens = 40L),
            // - chunk 3 succeeds -> flushes Window 2 (size 2)
            BatchItemResult(customId = "3", text = "⟦1⟧\nTerceiro", inputTokens = 15L, outputTokens = 25L),
            // Window 3 (remainder): chunk 5 fails
            BatchItemResult(customId = "5", text = "sem marcador"),
        )

        for (item in stream) {
            accumulator.accept(item)?.let { flushedWindows.add(it) }
        }
        accumulator.drainRemaining()?.let { flushedWindows.add(it) }

        assertEquals(3, flushedWindows.size)

        // Window 1: chunk 1 completed, chunk 2 failed
        assertEquals(listOf(1L), flushedWindows[0].completed.map { it.chunkId })
        assertEquals("⟦1⟧\nPrimeira", flushedWindows[0].completed[0].translatedText)
        assertEquals(listOf(2L), flushedWindows[0].failed.map { it.chunkId })

        // Window 2: chunk 2 recovered (completed), chunk 3 completed; chunk 1 & 4 untouched
        assertEquals(listOf(2L, 3L), flushedWindows[1].completed.map { it.chunkId })
        assertEquals("⟦1⟧\nRecuperado", flushedWindows[1].completed[0].translatedText)
        assertTrue(flushedWindows[1].failed.isEmpty())

        // Window 3: chunk 5 failed
        assertTrue(flushedWindows[2].completed.isEmpty())
        assertEquals(listOf(5L), flushedWindows[2].failed.map { it.chunkId })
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

    @Test
    fun buildBatchRequestItemsIncludesCustomInstructionsOnEveryChunk() {
        val pending = listOf(
            TranslationChunk(
                id = 201L,
                jobId = 2L,
                chunkIndex = 0,
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "⟦1⟧\nFirst chunk.",
                updatedAt = 1000L,
            ),
            TranslationChunk(
                id = 202L,
                jobId = 2L,
                chunkIndex = 1,
                spineIndex = 0,
                startBlockIndex = 1,
                endBlockIndex = 1,
                blockCount = 1,
                sourceText = "⟦1⟧\nSecond chunk.",
                updatedAt = 1000L,
            ),
        )

        val custom = "Tradução técnica objetiva; preserve termos como API e SDK."
        val items = TranslationRunner.buildBatchRequestItems(
            pending = pending,
            glossary = emptyList(),
            characters = emptyList(),
            examplePairs = emptyList(),
            styleNotes = "Notas da série.",
            bookContext = null,
            customInstructions = custom,
        )

        val expectedPrompt = Prompt.systemPrompt(
            styleNotes = "Notas da série.",
            customInstructions = custom,
        )
        assertEquals(2, items.size)
        items.forEach { item ->
            assertEquals(expectedPrompt, item.systemPrompt)
        }
    }
}
