package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ReviewChunkBlockMapperTest {

    private fun legacyMap(chunks: List<TranslationChunk>): ReviewBlocksSnapshot {
        val blockItems = mutableListOf<ReviewBlockItem>()
        var globalIdx = 1
        var translatedCount = 0

        for (chunk in chunks) {
            val sourceBlocks = EpubExporter.decodeChunkBlocks(chunk.sourceText, chunk.blockCount)
            val translatedBlocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, chunk.blockCount)
            val count = maxOf(1, chunk.blockCount)

            for (blockIndex in 0 until count) {
                val original = sourceBlocks?.getOrNull(blockIndex) ?: chunk.sourceText
                val translated = translatedBlocks?.getOrNull(blockIndex)
                val isBlockTranslated = !translated.isNullOrBlank()
                if (isBlockTranslated) {
                    translatedCount++
                }

                val blockStatus = if (isBlockTranslated) {
                    ChunkStatus.COMPLETED
                } else {
                    chunk.status
                }

                blockItems.add(
                    ReviewBlockItem(
                        chunkId = chunk.id,
                        chunkIndex = chunk.chunkIndex,
                        spineIndex = chunk.spineIndex,
                        blockInChunkIndex = blockIndex,
                        globalIndex = globalIdx++,
                        originalText = original,
                        translatedText = translated,
                        status = blockStatus,
                    ),
                )
            }
        }

        return ReviewBlocksSnapshot(
            blocks = blockItems,
            totalBlocksCount = blockItems.size,
            translatedBlocksCount = translatedCount,
        )
    }

    private fun chunk(
        id: Long,
        chunkIndex: Int,
        blockCount: Int,
        sourceText: String,
        translatedText: String? = null,
        status: String = ChunkStatus.PENDING,
        spineIndex: Int = 0,
    ): TranslationChunk = TranslationChunk(
        id = id,
        jobId = 1L,
        chunkIndex = chunkIndex,
        spineIndex = spineIndex,
        startBlockIndex = chunkIndex * maxOf(1, blockCount),
        endBlockIndex = chunkIndex * maxOf(1, blockCount) + maxOf(1, blockCount) - 1,
        blockCount = blockCount,
        sourceText = sourceText,
        translatedText = translatedText,
        status = status,
        updatedAt = 1_000L,
    )

    private fun encodeBlocks(vararg texts: String): String = EpubExporter.encodeEditedBlocks(texts.toList())

    @Test
    fun matchesLegacyLoopAcrossEdgeCases() {
        val mapper = ReviewChunkBlockMapper()
        val chunks = listOf(
            // Multi-block fully translated chunk
            chunk(
                id = 1L,
                chunkIndex = 0,
                blockCount = 3,
                sourceText = encodeBlocks("Orig 1", "Orig 2", "Orig 3"),
                translatedText = encodeBlocks("Trad 1", "Trad 2", "Trad 3"),
                status = ChunkStatus.COMPLETED,
            ),
            // Multi-block with one blank translated block -> keeps chunk.status for blank block
            chunk(
                id = 2L,
                chunkIndex = 1,
                blockCount = 2,
                sourceText = encodeBlocks("Orig 4", "Orig 5"),
                translatedText = encodeBlocks("Trad 4", "   "),
                status = ChunkStatus.IN_PROGRESS,
            ),
            // Single-block without ⟦1⟧ markers
            chunk(
                id = 3L,
                chunkIndex = 2,
                blockCount = 1,
                sourceText = "  Plain single source  ",
                translatedText = "  Plain single translation  ",
                status = ChunkStatus.PENDING,
            ),
            // Malformed translatedText returning null from decodeChunkBlocks
            chunk(
                id = 4L,
                chunkIndex = 3,
                blockCount = 2,
                sourceText = encodeBlocks("Orig 7", "Orig 8"),
                translatedText = "⟦1⟧\nOnly one marker",
                status = ChunkStatus.FAILED,
            ),
            // blockCount <= 0 clamped to 1 and falls back to chunk.sourceText
            chunk(
                id = 5L,
                chunkIndex = 4,
                blockCount = 0,
                sourceText = "Fallback raw source",
                translatedText = "Should be ignored because blockCount <= 0",
                status = ChunkStatus.PENDING,
            ),
            // Blank translatedText
            chunk(
                id = 6L,
                chunkIndex = 5,
                blockCount = 1,
                sourceText = encodeBlocks("Orig 10"),
                translatedText = "   ",
                status = ChunkStatus.FAILED,
            ),
        )

        val actual = mapper.map(chunks)
        val expected = legacyMap(chunks)

        assertEquals(expected, actual)
        assertEquals(10, actual.totalBlocksCount)
        assertEquals(5, actual.translatedBlocksCount)
        assertEquals((1..10).toList(), actual.blocks.map { it.globalIndex })
    }

    @Test
    fun handlesChunkRemovalReorderingAndCachePruning() {
        val decodeCalls = AtomicInteger(0)
        val mapper = ReviewChunkBlockMapper { text, blockCount ->
            decodeCalls.incrementAndGet()
            EpubExporter.decodeChunkBlocks(text, blockCount)
        }

        val c1 = chunk(1L, 0, 2, encodeBlocks("A1", "A2"), encodeBlocks("T1", "T2"), ChunkStatus.COMPLETED)
        val c2 = chunk(2L, 1, 2, encodeBlocks("B1", "B2"), null, ChunkStatus.PENDING)
        val c3 = chunk(3L, 2, 1, encodeBlocks("C1"), encodeBlocks("TC1"), ChunkStatus.COMPLETED)

        // Initial emission: 3 chunks * 2 decode calls = 6
        val first = mapper.map(listOf(c1, c2, c3))
        assertEquals(legacyMap(listOf(c1, c2, c3)), first)
        assertEquals(6, decodeCalls.get())

        // Remove c1 -> c2 and c3 shift globalIndex, but their decoded blocks are cached (0 decode calls)
        decodeCalls.set(0)
        val afterRemoval = mapper.map(listOf(c2, c3))
        assertEquals(legacyMap(listOf(c2, c3)), afterRemoval)
        assertEquals(listOf(1, 2, 3), afterRemoval.blocks.map { it.globalIndex })
        assertEquals(0, decodeCalls.get())

        // Reorder c3 before c2 -> still 0 decode calls because source & translated texts are unchanged
        decodeCalls.set(0)
        val afterReorder = mapper.map(listOf(c3, c2))
        assertEquals(legacyMap(listOf(c3, c2)), afterReorder)
        assertEquals(listOf(3L, 2L, 2L), afterReorder.blocks.map { it.chunkId })
        assertEquals(listOf(1, 2, 3), afterReorder.blocks.map { it.globalIndex })
        assertEquals(0, decodeCalls.get())

        // Re-adding removed c1 must decode it again (proving c1 was pruned when absent)
        decodeCalls.set(0)
        val afterReAdd = mapper.map(listOf(c1, c3, c2))
        assertEquals(legacyMap(listOf(c1, c3, c2)), afterReAdd)
        assertEquals(2, decodeCalls.get())

        // Empty emission clears cache
        val empty = mapper.map(emptyList())
        assertEquals(ReviewBlocksSnapshot(emptyList(), 0, 0), empty)
        decodeCalls.set(0)
        mapper.map(listOf(c1))
        assertEquals(2, decodeCalls.get())
    }

    @Test
    fun singleChunkUpdateSkipsDecodingUnchangedChunks() {
        val decodeCalls = AtomicInteger(0)
        val mapper = ReviewChunkBlockMapper { text, blockCount ->
            decodeCalls.incrementAndGet()
            EpubExporter.decodeChunkBlocks(text, blockCount)
        }

        val initialChunks = (0 until 20).map { idx ->
            chunk(
                id = idx + 1L,
                chunkIndex = idx,
                blockCount = 4,
                sourceText = encodeBlocks("S$idx-1", "S$idx-2", "S$idx-3", "S$idx-4"),
                translatedText = null,
                status = ChunkStatus.PENDING,
            )
        }

        val firstSnapshot = mapper.map(initialChunks)
        assertEquals(legacyMap(initialChunks), firstSnapshot)
        assertEquals(40, decodeCalls.get())

        // Re-emitting identical list must trigger zero decode calls
        decodeCalls.set(0)
        val secondSnapshot = mapper.map(initialChunks)
        assertEquals(firstSnapshot, secondSnapshot)
        assertEquals(0, decodeCalls.get())

        // Updating translatedText and status on a single chunk must trigger exactly 1 decode call
        // (sourceText for that chunk is unchanged, and all other 19 chunks are unchanged)
        decodeCalls.set(0)
        val updatedChunks = initialChunks.toMutableList()
        updatedChunks[7] = updatedChunks[7].copy(
            translatedText = encodeBlocks("T7-1", "T7-2", "T7-3", "T7-4"),
            status = ChunkStatus.COMPLETED,
        )

        val thirdSnapshot = mapper.map(updatedChunks)
        assertEquals(legacyMap(updatedChunks), thirdSnapshot)
        assertEquals(1, decodeCalls.get())
        assertEquals(4, thirdSnapshot.translatedBlocksCount)
    }

    @Test
    fun propagatesSpineIndexAndInvalidatesSliceCacheOnSpineChange() {
        val decodeCalls = AtomicInteger(0)
        val mapper = ReviewChunkBlockMapper { text, blockCount ->
            decodeCalls.incrementAndGet()
            EpubExporter.decodeChunkBlocks(text, blockCount)
        }

        val c1 = chunk(
            id = 1L,
            chunkIndex = 0,
            blockCount = 2,
            sourceText = encodeBlocks("Ch1 P1", "Ch1 P2"),
            translatedText = encodeBlocks("Cap1 P1", "Cap1 P2"),
            status = ChunkStatus.COMPLETED,
            spineIndex = 0,
        )
        val c2 = chunk(
            id = 2L,
            chunkIndex = 1,
            blockCount = 2,
            sourceText = encodeBlocks("Ch2 P1", "Ch2 P2"),
            translatedText = encodeBlocks("Cap2 P1", "Cap2 P2"),
            status = ChunkStatus.COMPLETED,
            spineIndex = 3,
        )

        val first = mapper.map(listOf(c1, c2))
        assertEquals(listOf(0, 0, 3, 3), first.blocks.map { it.spineIndex })
        assertEquals(legacyMap(listOf(c1, c2)), first)
        assertEquals(4, decodeCalls.get())

        // Changing spineIndex must invalidate SliceCacheKey and update ReviewBlockItem.spineIndex
        // without re-decoding unchanged sourceText/translatedText.
        decodeCalls.set(0)
        val updatedC2 = c2.copy(spineIndex = 5)
        val second = mapper.map(listOf(c1, updatedC2))
        assertEquals(listOf(0, 0, 5, 5), second.blocks.map { it.spineIndex })
        assertEquals(legacyMap(listOf(c1, updatedC2)), second)
        assertEquals(0, decodeCalls.get())
    }

    @Test
    fun cancellationHookStopsMappingPromptly() {
        val mapper = ReviewChunkBlockMapper()
        val chunks = (0 until 10).map { idx ->
            chunk(
                id = idx + 1L,
                chunkIndex = idx,
                blockCount = 2,
                sourceText = encodeBlocks("S$idx-1", "S$idx-2"),
            )
        }

        var processed = 0
        var caughtCancellation = false
        try {
            mapper.map(chunks) {
                processed++
                if (processed == 4) {
                    throw CancellationException("Cancelled in test")
                }
            }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }

        assertTrue(caughtCancellation)
        assertEquals(4, processed)
    }

    @Test
    fun flowOnDispatchersDefaultRunsOffCallingThreadAndConflatesBurst() = runBlocking {
        val callerThreadName = Thread.currentThread().name
        val mapperThreads = mutableListOf<String>()
        val mapper = ReviewChunkBlockMapper()

        val sourceChunks = (0 until 10).map { idx ->
            chunk(
                id = idx + 1L,
                chunkIndex = idx,
                blockCount = 2,
                sourceText = encodeBlocks("S$idx-1", "S$idx-2"),
            )
        }

        // Verify flowOn(Dispatchers.Default) executes mapping off the calling thread
        val singleResult = flow {
            emit(sourceChunks)
        }
            .conflate()
            .map { chunks ->
                mapperThreads.add(Thread.currentThread().name)
                val context = currentCoroutineContext()
                mapper.map(chunks) { context.ensureActive() }
            }
            .flowOn(Dispatchers.Default)
            .toList()

        assertEquals(1, singleResult.size)
        assertEquals(20, singleResult.first().totalBlocksCount)
        assertNotEquals(callerThreadName, mapperThreads.single())

        // Verify conflate converges to final emission under burst updates
        val updates = MutableSharedFlow<List<TranslationChunk>>(extraBufferCapacity = 64)
        val collected = mutableListOf<ReviewBlocksSnapshot>()
        val burstMapper = ReviewChunkBlockMapper()

        val collectorJob = launch {
            updates
                .conflate()
                .map { chunks ->
                    val context = currentCoroutineContext()
                    burstMapper.map(chunks) { context.ensureActive() }
                }
                .flowOn(Dispatchers.Default)
                .take(1)
                .collect { collected.add(it) }
        }

        // Wait briefly for collector subscription then emit final state
        while (updates.subscriptionCount.value == 0) {
            kotlinx.coroutines.yield()
        }
        val finalChunks = sourceChunks.mapIndexed { idx, c ->
            c.copy(
                translatedText = encodeBlocks("T$idx-1", "T$idx-2"),
                status = ChunkStatus.COMPLETED,
            )
        }
        updates.emit(finalChunks)
        collectorJob.join()

        assertEquals(1, collected.size)
        assertEquals(20, collected.single().translatedBlocksCount)
    }

    @Test
    fun benchmarkIncrementalCacheVsLegacyFullDecode() {
        val chunkCount = 300
        val blocksPerChunk = 8
        val sequentialUpdates = 50

        val baseChunks = (0 until chunkCount).map { idx ->
            val sourceBlocks = (1..blocksPerChunk).map { b ->
                "Paragraph $b of chapter chunk $idx with representative literary text for decoding."
            }.toTypedArray()
            chunk(
                id = idx + 1L,
                chunkIndex = idx,
                blockCount = blocksPerChunk,
                sourceText = encodeBlocks(*sourceBlocks),
                translatedText = null,
                status = ChunkStatus.PENDING,
            )
        }

        // Build 50 sequential single-chunk update emissions
        val emissions = mutableListOf<List<TranslationChunk>>()
        var current = baseChunks
        emissions.add(current)
        for (updateIdx in 0 until sequentialUpdates) {
            val translatedBlocks = (1..blocksPerChunk).map { b ->
                "Parágrafo $b do bloco $updateIdx traduzido para português com texto representativo."
            }.toTypedArray()
            current = current.toMutableList().apply {
                this[updateIdx] = this[updateIdx].copy(
                    translatedText = encodeBlocks(*translatedBlocks),
                    status = ChunkStatus.COMPLETED,
                )
            }
            emissions.add(current)
        }

        // Warmup JVM
        val warmupMapper = ReviewChunkBlockMapper()
        warmupMapper.map(emissions.first())
        legacyMap(emissions.first())

        // Measure legacy full-book decode on every emission
        val legacyDecodeCalls = AtomicInteger(0)
        val legacyStartNs = System.nanoTime()
        var legacyLast: ReviewBlocksSnapshot? = null
        for (emission in emissions) {
            val blockItems = ArrayList<ReviewBlockItem>(chunkCount * blocksPerChunk)
            var globalIdx = 1
            var translatedCount = 0
            for (c in emission) {
                legacyDecodeCalls.incrementAndGet()
                val sourceBlocks = EpubExporter.decodeChunkBlocks(c.sourceText, c.blockCount)
                legacyDecodeCalls.incrementAndGet()
                val translatedBlocks = EpubExporter.decodeChunkBlocks(c.translatedText, c.blockCount)
                val count = maxOf(1, c.blockCount)
                for (blockIndex in 0 until count) {
                    val original = sourceBlocks?.getOrNull(blockIndex) ?: c.sourceText
                    val translated = translatedBlocks?.getOrNull(blockIndex)
                    val isBlockTranslated = !translated.isNullOrBlank()
                    if (isBlockTranslated) translatedCount++
                    blockItems.add(
                        ReviewBlockItem(
                            chunkId = c.id,
                            chunkIndex = c.chunkIndex,
                            spineIndex = c.spineIndex,
                            blockInChunkIndex = blockIndex,
                            globalIndex = globalIdx++,
                            originalText = original,
                            translatedText = translated,
                            status = if (isBlockTranslated) ChunkStatus.COMPLETED else c.status,
                        ),
                    )
                }
            }
            legacyLast = ReviewBlocksSnapshot(blockItems, blockItems.size, translatedCount)
        }
        val legacyElapsedMs = (System.nanoTime() - legacyStartNs) / 1_000_000.0

        // Measure incremental cached mapper
        val cachedDecodeCalls = AtomicInteger(0)
        val cachedMapper = ReviewChunkBlockMapper { text, blockCount ->
            cachedDecodeCalls.incrementAndGet()
            EpubExporter.decodeChunkBlocks(text, blockCount)
        }
        val cachedStartNs = System.nanoTime()
        var cachedLast: ReviewBlocksSnapshot? = null
        for (emission in emissions) {
            cachedLast = cachedMapper.map(emission)
        }
        val cachedElapsedMs = (System.nanoTime() - cachedStartNs) / 1_000_000.0

        println(
            "ReviewChunkBlockMapper benchmark ($chunkCount chunks x $blocksPerChunk blocks, $sequentialUpdates updates): " +
                "legacy=${"%.2f".format(legacyElapsedMs)}ms (${legacyDecodeCalls.get()} decodes) vs " +
                "cached=${"%.2f".format(cachedElapsedMs)}ms (${cachedDecodeCalls.get()} decodes)",
        )

        assertEquals(legacyLast, cachedLast)
        assertEquals(chunkCount * 2 * (sequentialUpdates + 1), legacyDecodeCalls.get())
        assertEquals(chunkCount * 2 + sequentialUpdates, cachedDecodeCalls.get())
        assertTrue(
            "Expected cached mapper (${cachedElapsedMs}ms) to be faster than legacy (${legacyElapsedMs}ms)",
            cachedElapsedMs < legacyElapsedMs,
        )
    }

    @Test
    fun propagatesFailedChunkErrorMessageAndInvalidatesSliceCacheOnChange() {
        val mapper = ReviewChunkBlockMapper()
        val failedChunk = chunk(
            id = 42L,
            chunkIndex = 0,
            blockCount = 2,
            sourceText = encodeBlocks("Orig A", "Orig B"),
            translatedText = null,
            status = ChunkStatus.FAILED,
        ).copy(errorMessage = "Recusado pela política")

        val first = mapper.map(listOf(failedChunk))
        assertEquals(listOf("Recusado pela política", "Recusado pela política"), first.blocks.map { it.errorMessage })

        // Updating only errorMessage must invalidate SliceCacheKey and emit the updated message
        val updatedError = mapper.map(listOf(failedChunk.copy(errorMessage = "Erro 500 após 3 tentativas")))
        assertEquals(listOf("Erro 500 após 3 tentativas", "Erro 500 após 3 tentativas"), updatedError.blocks.map { it.errorMessage })

        // Partially translated chunk clears errorMessage on translated block while keeping it on pending block
        val partiallyTranslated = mapper.map(
            listOf(
                failedChunk.copy(
                    translatedText = encodeBlocks("Trad A", ""),
                    errorMessage = "Bloco 2 falhou",
                ),
            ),
        )
        assertEquals(listOf(null, "Bloco 2 falhou"), partiallyTranslated.blocks.map { it.errorMessage })
    }
}
