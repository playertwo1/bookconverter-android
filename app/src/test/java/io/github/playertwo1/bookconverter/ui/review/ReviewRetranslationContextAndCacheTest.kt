package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.metadata.MetadataNamedItem
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.core.metadata.serializeNamedItems
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.Effort
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.LoadedTranslationJobContext
import io.github.playertwo1.bookconverter.data.MemoryCategory
import io.github.playertwo1.bookconverter.data.MemoryStatus
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.SeriesMemoryEntry
import io.github.playertwo1.bookconverter.data.TranslationCacheContext
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.TranslationJobContextLoader
import io.github.playertwo1.bookconverter.worker.TranslationRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.playertwo1.bookconverter.core.translate.JobStatus as CoreJobStatus

class ReviewRetranslationContextAndCacheTest {

    private data class SavedChunkCall(
        val jobId: Long,
        val chunkId: Long,
        val translatedText: String?,
        val markCompleted: Boolean,
        val cacheContext: TranslationCacheContext?,
    )

    private class RecordingClient(
        private val replyForText: (String) -> String = { "⟦1⟧\nTraduzido" },
    ) : ProviderClient {
        val capturedSystems = mutableListOf<String>()
        val capturedModels = mutableListOf<String>()

        override fun listModels(): List<String> = emptyList()

        override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
            capturedModels += model
            capturedSystems += system
            return Translation(replyForText(text), model, 10, 10)
        }
    }

    private fun sampleJob() = TranslationJob(
        id = 42L,
        bookId = 1L,
        status = JobStatus.COMPLETED,
        provider = Provider.OPENAI.name,
        modelId = "gpt-4o",
        effort = "medium",
        blockTotal = 4,
        blockDone = 4,
        createdAt = 100L,
        updatedAt = 200L,
        seriesId = 10L,
        glossarySnapshot = "Spice → Especiaria\nOrnithopter → Ornitóptero",
        styleNotesSnapshot = "Tom épico e solene.",
        customInstructionsSnapshot = "Preservar itálicos originais.",
    )

    private fun sampleBook() = Book(
        id = 1L,
        title = "Dune",
        author = "Frank Herbert",
        language = "en",
        format = "EPUB",
        sha256 = "sha_dune",
        privatePath = "/tmp/dune.epub",
        sourceName = "dune.epub",
        sizeBytes = 4096L,
        importedAt = 100L,
        summary = "On desert planet Arrakis, houses fight for control of the spice.",
        seriesPosition = "1",
        charactersJson = serializeNamedItems(
            listOf(MetadataNamedItem("Paul Atreides", "Young heir", source = MetadataSource.WIKIDATA)),
        ),
        locationsJson = serializeNamedItems(
            listOf(MetadataNamedItem("Arrakis", "Desert planet", source = MetadataSource.WIKIDATA)),
        ),
    )

    private fun sampleSeries() = Series(
        id = 10L,
        name = "Dune Chronicles",
        author = "Frank Herbert",
        styleNotes = "Tom épico e solene.",
        createdAt = 100L,
        updatedAt = 100L,
    )

    private fun sampleMemory(): List<SeriesMemoryEntry> = listOf(
        SeriesMemoryEntry(
            id = 1L,
            seriesId = 10L,
            category = MemoryCategory.CHARACTER,
            sourceTerm = "Paul Atreides",
            targetTerm = "Paul Atreides",
            notes = "Duque jovem",
            excerpt = "Paul Atreides looked at the horizon.",
            sourceBookTitle = "Dune",
            status = MemoryStatus.APPROVED,
            createdAt = 1L,
            updatedAt = 1L,
        ),
        SeriesMemoryEntry(
            id = 2L,
            seriesId = 10L,
            category = MemoryCategory.CHARACTER,
            sourceTerm = "Duncan Idaho",
            targetTerm = "Duncan Idaho",
            notes = "Mestre de armas",
            excerpt = "Duncan Idaho drew his blade.",
            sourceBookTitle = "Dune",
            status = MemoryStatus.APPROVED,
            createdAt = 1L,
            updatedAt = 1L,
        ),
        SeriesMemoryEntry(10L, 10L, MemoryCategory.PAIR, "bakery sourdough loaf", "pão de fermentação natural", null, "", "Dune", null, MemoryStatus.APPROVED, 1L, 1L),
        SeriesMemoryEntry(11L, 10L, MemoryCategory.PAIR, "velvet opera balcony", "camarote de veludo da ópera", null, "", "Dune", null, MemoryStatus.APPROVED, 1L, 1L),
        SeriesMemoryEntry(12L, 10L, MemoryCategory.PAIR, "copper distillery coil", "serpentina de cobre da destilaria", null, "", "Dune", null, MemoryStatus.APPROVED, 1L, 1L),
        SeriesMemoryEntry(13L, 10L, MemoryCategory.PAIR, "limestone quarry cart", "carroça da pedreira de calcário", null, "", "Dune", null, MemoryStatus.APPROVED, 1L, 1L),
        SeriesMemoryEntry(14L, 10L, MemoryCategory.PAIR, "orchard cider press", "prensa de cidra do pomar", null, "", "Dune", null, MemoryStatus.APPROVED, 1L, 1L),
        SeriesMemoryEntry(15L, 10L, MemoryCategory.PAIR, "desert spice harvester", "colheitadeira de especiaria do deserto", null, "", "Dune", null, MemoryStatus.APPROVED, 1L, 1L),
        SeriesMemoryEntry(16L, 10L, MemoryCategory.PAIR, "brass astrolabe dial", "mostrador do astrolábio de latão", null, "", "Dune", null, MemoryStatus.APPROVED, 1L, 1L),
    )

    private suspend fun loadSampleJobContext(): LoadedTranslationJobContext = TranslationJobContextLoader.load(
        job = sampleJob(),
        loadBook = { sampleBook() },
        loadSeries = { sampleSeries() },
        loadApprovedMemory = { sampleMemory() },
    )

    @Test
    fun syncWorkerBatchWorkerAndReviewRetranslationProduceIdenticalSystemPrompts() = runBlocking {
        val jobContext = loadSampleJobContext()
        val sourceText = "⟦1⟧\nPaul Atreides watched the desert spice harvester."
        val chunk = TranslationChunk(
            id = 100L,
            jobId = jobContext.job.id,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 0,
            blockCount = 1,
            sourceText = sourceText,
            translatedText = "⟦1⟧\nAntigo",
            status = ChunkStatus.COMPLETED,
            updatedAt = 100L,
        )

        // 1. Sync TranslationEngine (used by TranslationWorker sync path)
        val syncClient = RecordingClient()
        var pending: StoredChunk? = StoredChunk(chunk.id, chunk.chunkIndex, chunk.blockCount, chunk.sourceText, 0)
        val engine = TranslationEngine(delayFn = {})
        engine.runJob(
            jobId = jobContext.job.id,
            client = syncClient,
            model = jobContext.job.modelId,
            store = object : TranslationStore {
                override suspend fun reconcileInProgress(jobId: Long) = Unit
                override suspend fun nextPendingChunk(jobId: Long): StoredChunk? = pending.also { pending = null }
                override suspend fun markChunkInProgress(chunkId: Long) = Unit
                override suspend fun resetChunkToPending(chunkId: Long) = Unit
                override suspend fun markChunkCompleted(jobId: Long, chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long) = Unit
                override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) = Unit
                override suspend fun currentProgress(jobId: Long) = JobProgress(1, 1, 20)
                override suspend fun stopSignal(jobId: Long): CoreJobStatus? = null
                override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) = Unit
            },
            glossary = jobContext.glossary,
            styleNotes = jobContext.styleNotes,
            characters = jobContext.characters,
            examplePairs = jobContext.examplePairs,
            bookContext = jobContext.bookContext,
            customInstructions = jobContext.customInstructions,
        )
        val syncPrompt = syncClient.capturedSystems.single()

        // 2. Batch TranslationWorker item builder
        val batchBuilder = TranslationRunner.createBatchRequestItemBuilder(jobContext.createPromptAssembler())
        val batchPrompt = batchBuilder(chunk).systemPrompt

        // 3. Review retranslation
        val reviewClient = RecordingClient()
        val tracker = ChunkRetranslationProvenanceTracker()
        val saves = mutableListOf<SavedChunkCall>()
        val resolved = ResolvedRetranslationContext(
            jobContext = jobContext,
            target = RetranslationTarget(Provider.OPENAI, "gpt-4o"),
            client = reviewClient,
            promptAssembler = jobContext.createPromptAssembler(),
        )
        val ok = executeSingleBlockRetranslation(
            chunkId = chunk.id,
            blockInChunkIndex = 0,
            ctx = resolved,
            provenanceTracker = tracker,
            loadChunk = { chunk },
            rejectedEffortsFor = { _, _ -> emptySet() },
            onRejectEffort = { _, _, _ -> },
            saveEditedChunk = { jobId, id, text, _, markCompleted, cacheContext ->
                saves += SavedChunkCall(jobId, id, text, markCompleted, cacheContext)
            },
        )

        assertTrue(ok)
        val reviewPrompt = reviewClient.capturedSystems.single()

        // Exact prompt parity across all three workflows
        assertEquals(syncPrompt, batchPrompt)
        assertEquals(syncPrompt, reviewPrompt)

        // Verify all context sections are present in the review prompt
        assertTrue(reviewPrompt.contains("Contexto do livro:"))
        assertTrue(reviewPrompt.contains("- Título: Dune"))
        assertTrue(reviewPrompt.contains("- Série: Dune Chronicles (Volume 1)"))
        assertTrue(reviewPrompt.contains("- Spice → Especiaria"))
        assertTrue(reviewPrompt.contains("- Paul Atreides → Paul Atreides (Duque jovem)"))
        assertTrue(reviewPrompt.contains("Exemplos de estilo EN↔PT:"))
        assertTrue(reviewPrompt.contains("desert spice harvester"))
        assertTrue(reviewPrompt.contains("Tom épico e solene."))
        assertTrue(reviewPrompt.contains("Preservar itálicos originais."))

        // Original provider/model writes under original full-context cache fingerprint
        val saved = saves.single()
        assertNotNull(saved.cacheContext)
        assertEquals(
            jobContext.toCacheContext().contextFingerprint,
            saved.cacheContext!!.contextFingerprint,
        )
    }

    @Test
    fun batchRetranslationReusesPrebuiltIndexesAcrossBlocks() = runBlocking {
        val jobContext = loadSampleJobContext()
        val assembler = jobContext.createPromptAssembler()
        val chunks = mutableMapOf(
            200L to TranslationChunk(
                id = 200L,
                jobId = jobContext.job.id,
                chunkIndex = 0,
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                sourceText = "⟦1⟧\nPaul Atreides saw the Spice.\n\n⟦2⟧\nDuncan Idaho flew the Ornithopter.",
                translatedText = "⟦1⟧\nAntigo 1\n\n⟦2⟧\nAntigo 2",
                status = ChunkStatus.COMPLETED,
                updatedAt = 100L,
            ),
        )
        val client = RecordingClient { text ->
            if (text.contains("Paul")) "⟦1⟧\nPaul Atreides viu a Especiaria." else "⟦1⟧\nDuncan Idaho pilotou o Ornitóptero."
        }
        val tracker = ChunkRetranslationProvenanceTracker()
        val resolved = ResolvedRetranslationContext(
            jobContext = jobContext,
            target = RetranslationTarget(Provider.OPENAI, "gpt-4o"),
            client = client,
            promptAssembler = assembler,
        )

        for (blockIdx in 0..1) {
            executeSingleBlockRetranslation(
                chunkId = 200L,
                blockInChunkIndex = blockIdx,
                ctx = resolved,
                provenanceTracker = tracker,
                loadChunk = { chunks[it] },
                rejectedEffortsFor = { _, _ -> emptySet() },
                onRejectEffort = { _, _, _ -> },
                saveEditedChunk = { _, id, text, updatedAt, _, _ ->
                    chunks[id] = chunks.getValue(id).copy(translatedText = text, updatedAt = updatedAt)
                },
            )
        }

        assertEquals(1, assembler.glossaryIndexBuilds)
        assertEquals(1, assembler.characterIndexBuilds)
        assertEquals(1, assembler.examplePairIndexBuilds)
        assertEquals(2, client.capturedSystems.size)
        assertTrue(client.capturedSystems[0].contains("- Paul Atreides → Paul Atreides"))
        assertTrue(client.capturedSystems[1].contains("- Duncan Idaho → Duncan Idaho"))
    }

    @Test
    fun fallbackRetranslationOnSingleBlockChunkWritesToFallbackCacheKey() = runBlocking {
        val jobContext = loadSampleJobContext()
        val chunk = TranslationChunk(
            id = 300L,
            jobId = jobContext.job.id,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 0,
            blockCount = 1,
            sourceText = "⟦1⟧\nPaul Atreides saw the Spice.",
            translatedText = "⟦1⟧\nOriginal",
            status = ChunkStatus.COMPLETED,
            updatedAt = 100L,
        )
        val saves = mutableListOf<SavedChunkCall>()
        val fallbackTarget = RetranslationTarget(Provider.ANTHROPIC, "claude-3-5-sonnet-20241022")
        val resolved = ResolvedRetranslationContext(
            jobContext = jobContext,
            target = fallbackTarget,
            client = RecordingClient { "⟦1⟧\nRetradução Anthropic" },
            promptAssembler = jobContext.createPromptAssembler(),
        )

        val ok = executeSingleBlockRetranslation(
            chunkId = chunk.id,
            blockInChunkIndex = 0,
            ctx = resolved,
            provenanceTracker = ChunkRetranslationProvenanceTracker(),
            loadChunk = { chunk },
            rejectedEffortsFor = { _, _ -> emptySet() },
            onRejectEffort = { _, _, _ -> },
            saveEditedChunk = { jobId, id, text, _, markCompleted, cacheContext ->
                saves += SavedChunkCall(jobId, id, text, markCompleted, cacheContext)
            },
        )

        assertTrue(ok)
        val saved = saves.single()
        assertEquals("⟦1⟧\nRetradução Anthropic", saved.translatedText)
        assertNotNull(saved.cacheContext)
        assertEquals(Provider.ANTHROPIC.name, saved.cacheContext!!.provider)
        assertEquals("claude-3-5-sonnet-20241022", saved.cacheContext.modelId)
        assertEquals(jobContext.bookContext, saved.cacheContext.bookContext)
        assertNotEquals(
            jobContext.toCacheContext().contextFingerprint,
            saved.cacheContext.contextFingerprint,
        )
    }

    @Test
    fun fallbackRetranslationSkipsCacheForMixedMultiBlockChunkAndCachesWhenAllBlocksUseFallback() = runBlocking {
        val jobContext = loadSampleJobContext()
        val chunks = mutableMapOf(
            400L to TranslationChunk(
                id = 400L,
                jobId = jobContext.job.id,
                chunkIndex = 0,
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                sourceText = "⟦1⟧\nBlock one.\n\n⟦2⟧\nBlock two.",
                translatedText = "⟦1⟧\nOriginal 1\n\n⟦2⟧\nOriginal 2",
                status = ChunkStatus.COMPLETED,
                updatedAt = 100L,
            ),
        )
        val saves = mutableListOf<SavedChunkCall>()
        val tracker = ChunkRetranslationProvenanceTracker()
        val fallbackTarget = RetranslationTarget(Provider.ANTHROPIC, "claude-3-5-sonnet-20241022")
        val resolved = ResolvedRetranslationContext(
            jobContext = jobContext,
            target = fallbackTarget,
            client = RecordingClient { text ->
                if (text.contains("one")) "⟦1⟧\nFallback 1" else "⟦1⟧\nFallback 2"
            },
            promptAssembler = jobContext.createPromptAssembler(),
        )

        // Retranslate block 0 only -> chunk mixes fallback (block 0) and original (block 1)
        executeSingleBlockRetranslation(
            chunkId = 400L,
            blockInChunkIndex = 0,
            ctx = resolved,
            provenanceTracker = tracker,
            loadChunk = { chunks[it] },
            rejectedEffortsFor = { _, _ -> emptySet() },
            onRejectEffort = { _, _, _ -> },
            saveEditedChunk = { jobId, id, text, updatedAt, markCompleted, cacheContext ->
                chunks[id] = chunks.getValue(id).copy(translatedText = text, updatedAt = updatedAt)
                saves += SavedChunkCall(jobId, id, text, markCompleted, cacheContext)
            },
        )

        assertEquals(1, saves.size)
        assertEquals("⟦1⟧\nFallback 1\n\n⟦2⟧\nOriginal 2", saves[0].translatedText)
        assertTrue(saves[0].markCompleted)
        assertNull("Mixed multi-block chunk must skip cache upsert", saves[0].cacheContext)

        // Retranslate block 1 with the SAME fallback -> now all blocks use fallback -> upsert fallback cache key
        executeSingleBlockRetranslation(
            chunkId = 400L,
            blockInChunkIndex = 1,
            ctx = resolved,
            provenanceTracker = tracker,
            loadChunk = { chunks[it] },
            rejectedEffortsFor = { _, _ -> emptySet() },
            onRejectEffort = { _, _, _ -> },
            saveEditedChunk = { jobId, id, text, updatedAt, markCompleted, cacheContext ->
                chunks[id] = chunks.getValue(id).copy(translatedText = text, updatedAt = updatedAt)
                saves += SavedChunkCall(jobId, id, text, markCompleted, cacheContext)
            },
        )

        assertEquals(2, saves.size)
        assertEquals("⟦1⟧\nFallback 1\n\n⟦2⟧\nFallback 2", saves[1].translatedText)
        assertNotNull("Uniform fallback multi-block chunk should cache under fallback key", saves[1].cacheContext)
        assertEquals(Provider.ANTHROPIC.name, saves[1].cacheContext!!.provider)
        assertEquals("claude-3-5-sonnet-20241022", saves[1].cacheContext!!.modelId)
        assertNotEquals(
            jobContext.toCacheContext().contextFingerprint,
            saves[1].cacheContext!!.contextFingerprint,
        )
    }

    @Test
    fun provenanceTrackerSkipsCacheWhenDifferentFallbackProvidersMixInSameChunk() = runBlocking {
        val jobContext = loadSampleJobContext()
        val tracker = ChunkRetranslationProvenanceTracker()

        val first = tracker.recordAndResolveCacheContext(
            jobContext = jobContext,
            chunkId = 500L,
            blockCount = 2,
            blockInChunkIndex = 0,
            target = RetranslationTarget(Provider.ANTHROPIC, "claude-3-5-sonnet-20241022"),
        )
        assertNull(first)

        // Second block uses a different fallback provider -> still mixed -> must skip cache
        val second = tracker.recordAndResolveCacheContext(
            jobContext = jobContext,
            chunkId = 500L,
            blockCount = 2,
            blockInChunkIndex = 1,
            target = RetranslationTarget(Provider.GEMINI, "gemini-2.5-pro"),
        )
        assertNull(second)

        // Switching back to original provider on block 1 while block 0 is still Anthropic -> still mixed
        val third = tracker.recordAndResolveCacheContext(
            jobContext = jobContext,
            chunkId = 500L,
            blockCount = 2,
            blockInChunkIndex = 1,
            target = RetranslationTarget(Provider.OPENAI, "gpt-4o"),
        )
        assertNull(third)

        // Overwriting block 0 back to original provider -> now uniform original -> caches under original key
        val fourth = tracker.recordAndResolveCacheContext(
            jobContext = jobContext,
            chunkId = 500L,
            blockCount = 2,
            blockInChunkIndex = 0,
            target = RetranslationTarget(Provider.OPENAI, "gpt-4o"),
        )
        assertNotNull(fourth)
        assertEquals(jobContext.toCacheContext().contextFingerprint, fourth!!.contextFingerprint)
    }

    @Test
    fun singleBlockRetranslationIncludesPrecedingContextInPromptWhenEnabled() = runBlocking {
        val jobContext = loadSampleJobContext()
        val chunk = TranslationChunk(
            id = 600L,
            jobId = jobContext.job.id,
            chunkIndex = 1,
            spineIndex = 0,
            startBlockIndex = 1,
            endBlockIndex = 1,
            blockCount = 1,
            sourceText = "⟦1⟧\nShe opened the door.",
            translatedText = "⟦1⟧\nEla abriu a porta.",
            status = ChunkStatus.COMPLETED,
            updatedAt = 100L,
        )
        val client = RecordingClient { "⟦1⟧\nEla abriu a porta devagar." }
        val resolved = ResolvedRetranslationContext(
            jobContext = jobContext,
            target = RetranslationTarget(Provider.OPENAI, "gpt-4o"),
            client = client,
            promptAssembler = jobContext.createPromptAssembler(),
            precedingContextByChunkId = mapOf(chunk.id to "Earlier she walked down the dark hallway."),
        )

        val ok = executeSingleBlockRetranslation(
            chunkId = chunk.id,
            blockInChunkIndex = 0,
            ctx = resolved,
            provenanceTracker = ChunkRetranslationProvenanceTracker(),
            loadChunk = { chunk },
            rejectedEffortsFor = { _, _ -> emptySet() },
            onRejectEffort = { _, _, _ -> },
            saveEditedChunk = { _, _, _, _, _, _ -> },
        )

        assertTrue(ok)
        val systemPrompt = client.capturedSystems.single()
        assertTrue("Expected <contexto_anterior> in retranslation prompt", systemPrompt.contains("<contexto_anterior>"))
        assertTrue(systemPrompt.contains("Earlier she walked down the dark hallway."))
    }
}
