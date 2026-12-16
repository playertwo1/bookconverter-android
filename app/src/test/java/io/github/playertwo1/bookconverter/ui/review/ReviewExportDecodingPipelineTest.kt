package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ReviewExportDecodingPipelineTest {

    private fun sampleChunk(
        id: Long,
        chunkIndex: Int,
        sourceText: String,
        translatedText: String? = null,
        status: String = if (translatedText == null) ChunkStatus.PENDING else ChunkStatus.COMPLETED,
    ) = TranslationChunk(
        id = id,
        jobId = 1L,
        chunkIndex = chunkIndex,
        spineIndex = 0,
        startBlockIndex = chunkIndex * 2,
        endBlockIndex = chunkIndex * 2 + 1,
        blockCount = 2,
        sourceText = sourceText,
        translatedText = translatedText,
        status = status,
        updatedAt = 100L,
    )

    @Test
    fun observeDecodedReviewChunks_decodesOffMainThreadOnDefaultDispatcher() = runBlocking {
        val mainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-main-thread")
        }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        try {
            val chunksFlow = MutableSharedFlow<List<TranslationChunk>>(replay = 1)
            val cache = ConcurrentHashMap<Long, CachedSourceBlocks>()
            val decodeThreadNames = Collections.synchronizedList(mutableListOf<String>())

            val chunk = sampleChunk(
                id = 10L,
                chunkIndex = 0,
                sourceText = "⟦1⟧\nHello world\n\n⟦2⟧\nSecond block",
                translatedText = "⟦1⟧\nOlá mundo\n\n⟦2⟧\nSegundo bloco",
            )
            chunksFlow.emit(listOf(chunk))

            val snapshot = withContext(mainDispatcher) {
                val collectorThread = Thread.currentThread()
                assertTrue(
                    "Expected collector on test-main-thread, was: ${collectorThread.name}",
                    collectorThread.name.startsWith("test-main-thread"),
                )

                withTimeout(5_000) {
                    observeDecodedReviewChunks(
                        chunksFlow = chunksFlow,
                        sourceBlocksCache = cache,
                        decodeDispatcher = Dispatchers.Default,
                        decodeBlocks = { text, count ->
                            assertFalse(
                                "decodeChunkBlocks ran on collector main thread: ${Thread.currentThread().name}",
                                Thread.currentThread() === collectorThread,
                            )
                            decodeThreadNames.add(Thread.currentThread().name)
                            EpubExporter.decodeChunkBlocks(text, count)
                        },
                        loadJobAndBook = { null to null },
                    ).first()
                }
            }

            assertFalse(snapshot.isLoading)
            assertEquals(2, snapshot.totalBlocksCount)
            assertEquals(2, snapshot.translatedBlocksCount)
            assertEquals("Hello world", snapshot.blocks[0].originalText)
            assertEquals("Olá mundo", snapshot.blocks[0].translatedText)
            assertEquals("Second block", snapshot.blocks[1].originalText)
            assertEquals("Segundo bloco", snapshot.blocks[1].translatedText)
            assertTrue("Expected decodeChunkBlocks calls to be recorded", decodeThreadNames.isNotEmpty())
            assertTrue(
                "Expected zero decodeChunkBlocks calls on main thread, saw: $decodeThreadNames",
                decodeThreadNames.none { it.startsWith("test-main-thread") },
            )
        } finally {
            mainDispatcher.close()
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun observeDecodedReviewChunks_skipsDuplicateRoomEmissions() = runBlocking {
        val chunksFlow = MutableSharedFlow<List<TranslationChunk>>(extraBufferCapacity = 8)
        val cache = ConcurrentHashMap<Long, CachedSourceBlocks>()
        val decodeCalls = AtomicInteger(0)
        val emittedSnapshots = Collections.synchronizedList(mutableListOf<DecodedChunksSnapshot>())

        val chunk = sampleChunk(
            id = 1L,
            chunkIndex = 0,
            sourceText = "⟦1⟧\nAlpha\n\n⟦2⟧\nBeta",
            translatedText = "⟦1⟧\nAlfa\n\n⟦2⟧\nBeta PT",
        )

        val collectorJob = launch(Dispatchers.Default) {
            observeDecodedReviewChunks(
                chunksFlow = chunksFlow,
                sourceBlocksCache = cache,
                decodeDispatcher = Dispatchers.Default,
                decodeBlocks = { text, count ->
                    decodeCalls.incrementAndGet()
                    EpubExporter.decodeChunkBlocks(text, count)
                },
                loadJobAndBook = { null to null },
            ).collect { emittedSnapshots.add(it) }
        }

        try {
            delay(50)
            // Emit the exact same chunk list three times.
            chunksFlow.emit(listOf(chunk))
            chunksFlow.emit(listOf(chunk.copy()))
            chunksFlow.emit(listOf(chunk.copy()))

            withTimeout(5_000) {
                while (emittedSnapshots.isEmpty()) delay(10)
            }
            delay(100)

            assertEquals(1, emittedSnapshots.size)
            // Only 2 decode calls total (1 for sourceText, 1 for translatedText) from the single non-duplicate emission.
            assertEquals(2, decodeCalls.get())
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun observeDecodedReviewChunks_cachesImmutableSourceBlocksPerChunkId() = runBlocking {
        val chunksFlow = MutableSharedFlow<List<TranslationChunk>>(extraBufferCapacity = 8)
        val cache = ConcurrentHashMap<Long, CachedSourceBlocks>()
        val sourceDecodeCount = AtomicInteger(0)
        val translatedDecodeCount = AtomicInteger(0)
        val emittedSnapshots = Collections.synchronizedList(mutableListOf<DecodedChunksSnapshot>())

        val source1 = "⟦1⟧\nChapter one\n\n⟦2⟧\nParagraph two"
        val source2 = "⟦1⟧\nChapter two\n\n⟦2⟧\nParagraph four"

        val chunk1Pending = sampleChunk(id = 100L, chunkIndex = 0, sourceText = source1, translatedText = null)
        val chunk2Pending = sampleChunk(id = 200L, chunkIndex = 1, sourceText = source2, translatedText = null)
        val chunk1Done = chunk1Pending.copy(
            translatedText = "⟦1⟧\nCapítulo um\n\n⟦2⟧\nParágrafo dois",
            status = ChunkStatus.COMPLETED,
            updatedAt = 200L,
        )
        val chunk2Done = chunk2Pending.copy(
            translatedText = "⟦1⟧\nCapítulo dois\n\n⟦2⟧\nParágrafo quatro",
            status = ChunkStatus.COMPLETED,
            updatedAt = 300L,
        )

        val collectorJob = launch(Dispatchers.Default) {
            observeDecodedReviewChunks(
                chunksFlow = chunksFlow,
                sourceBlocksCache = cache,
                decodeDispatcher = Dispatchers.Default,
                decodeBlocks = { text, count ->
                    if (text == source1 || text == source2) {
                        sourceDecodeCount.incrementAndGet()
                    } else if (text != null) {
                        translatedDecodeCount.incrementAndGet()
                    }
                    EpubExporter.decodeChunkBlocks(text, count)
                },
                loadJobAndBook = { null to null },
            ).collect { emittedSnapshots.add(it) }
        }

        try {
            delay(50)
            chunksFlow.emit(listOf(chunk1Pending, chunk2Pending))
            withTimeout(5_000) {
                while (emittedSnapshots.size < 1) delay(10)
            }
            assertEquals(2, sourceDecodeCount.get())
            assertEquals(0, emittedSnapshots.last().translatedBlocksCount)

            chunksFlow.emit(listOf(chunk1Done, chunk2Pending))
            withTimeout(5_000) {
                while (emittedSnapshots.size < 2) delay(10)
            }
            // Source blocks for chunks 100 and 200 must NOT be re-decoded.
            assertEquals(2, sourceDecodeCount.get())
            assertEquals(2, emittedSnapshots.last().translatedBlocksCount)

            chunksFlow.emit(listOf(chunk1Done, chunk2Done))
            withTimeout(5_000) {
                while (emittedSnapshots.size < 3) delay(10)
            }
            assertEquals(2, sourceDecodeCount.get())
            assertEquals(4, emittedSnapshots.last().translatedBlocksCount)
            assertTrue(translatedDecodeCount.get() >= 3)
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun whileSubscribed_stopsUpstreamRoomCollectionWhenUiLeavesForeground() = runBlocking {
        val upstreamActive = AtomicBoolean(false)
        val chunksFlow = MutableSharedFlow<List<TranslationChunk>>(replay = 1)
        chunksFlow.emit(emptyList())

        val trackedChunksFlow = chunksFlow
            .onStart { upstreamActive.set(true) }
            .onCompletion { upstreamActive.set(false) }

        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = observeDecodedReviewChunks(
                chunksFlow = trackedChunksFlow,
                sourceBlocksCache = ConcurrentHashMap(),
                decodeDispatcher = Dispatchers.Default,
                loadJobAndBook = { null to null },
            ).stateIn(
                scope = vmScope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 50L),
                initialValue = DecodedChunksSnapshot(),
            )

            assertFalse(upstreamActive.get())

            val subscriber = launch(Dispatchers.Default) {
                state.collect { }
            }
            withTimeout(5_000) {
                while (!upstreamActive.get()) delay(10)
            }
            assertTrue(upstreamActive.get())

            subscriber.cancel()
            withTimeout(5_000) {
                while (upstreamActive.get()) delay(10)
            }
            assertFalse(upstreamActive.get())
        } finally {
            vmScope.cancel()
        }
    }
}
