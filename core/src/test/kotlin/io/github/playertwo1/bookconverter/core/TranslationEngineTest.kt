package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.ChunkTranslationInput
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.RotatingProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.ChunkStatus
import io.github.playertwo1.bookconverter.core.translate.Effort
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.JobOutcome
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.JobStatus
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.system.measureTimeMillis

class TranslationEngineTest {

    private class FakeTranslationStore : TranslationStore {
        data class ChunkRecord(
            val id: Long,
            val chunkIndex: Int,
            val blockCount: Int,
            val sourceText: String,
            var status: ChunkStatus = ChunkStatus.PENDING,
            var attemptCount: Int = 0,
            var translatedText: String? = null,
            var inputTokens: Long = 0,
            var outputTokens: Long = 0,
            var errorMessage: String? = null,
        )

        val chunks = mutableListOf<ChunkRecord>()
        var stopSignal: JobStatus? = null
        var downgradedEffort: Effort? = "UNTOUCHED"
        val completionHistory = mutableListOf<Long>()

        fun addChunk(id: Long, chunkIndex: Int, blockCount: Int = 1, sourceText: String = "⟦1⟧\nSource") {
            chunks.add(ChunkRecord(id, chunkIndex, blockCount, sourceText))
        }

        override suspend fun reconcileInProgress(jobId: Long) {
            for (c in chunks) {
                if (c.status == ChunkStatus.IN_PROGRESS) {
                    c.status = ChunkStatus.PENDING
                }
            }
        }

        override suspend fun nextPendingChunk(jobId: Long): StoredChunk? {
            val next = chunks.filter { it.status == ChunkStatus.PENDING }.minByOrNull { it.chunkIndex } ?: return null
            return StoredChunk(next.id, next.chunkIndex, next.blockCount, next.sourceText, next.attemptCount)
        }

        override suspend fun markChunkInProgress(chunkId: Long) {
            val c = chunks.first { it.id == chunkId }
            c.status = ChunkStatus.IN_PROGRESS
        }

        override suspend fun resetChunkToPending(chunkId: Long) {
            val c = chunks.first { it.id == chunkId }
            c.status = ChunkStatus.PENDING
        }

        override suspend fun markChunkCompleted(
            jobId: Long,
            chunkId: Long,
            translatedText: String,
            inputTokens: Long,
            outputTokens: Long,
        ) {
            val c = chunks.first { it.id == chunkId }
            c.status = ChunkStatus.COMPLETED
            c.translatedText = translatedText
            c.inputTokens = inputTokens
            c.outputTokens = outputTokens
            completionHistory.add(chunkId)
        }

        override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) {
            val c = chunks.first { it.id == chunkId }
            c.status = ChunkStatus.FAILED
            c.attemptCount = attemptCount
            c.errorMessage = errorMessage
        }

        override suspend fun failedChunkCount(jobId: Long): Int = chunks.count { it.status == ChunkStatus.FAILED }

        override suspend fun currentProgress(jobId: Long): JobProgress {
            val done = chunks.count { it.status == ChunkStatus.COMPLETED }
            val total = chunks.size
            val tokens = chunks.filter { it.status == ChunkStatus.COMPLETED }.sumOf { it.inputTokens + it.outputTokens }
            return JobProgress(done, total, tokens)
        }

        override suspend fun stopSignal(jobId: Long): JobStatus? = stopSignal

        override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) {
            downgradedEffort = newEffort
        }
    }

    private fun validReply(blockCount: Int): String = (1..blockCount).joinToString("\n\n") { "⟦$it⟧\nTraduzido $it" }

    private class FakeClient(
        private val handler: (model: String, system: String, text: String, effort: String?) -> Translation = { m, _, _, _ ->
            Translation("⟦1⟧\nTraduzido 1", m, 10L, 20L)
        },
    ) : ProviderClient {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun listModels(): List<String> = listOf("model-test")
        override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
            calls.add(text)
            return handler(model, system, text, effort)
        }
    }

    @Test
    fun fullFlowMaintainsDoneInvariant() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 5) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 2, sourceText = "⟦1⟧\nA\n\n⟦2⟧\nB")
        }

        val client = FakeClient { m, _, _, _ ->
            Translation(validReply(2), m, 100L, 50L)
        }

        val recordedDelays = mutableListOf<Long>()
        val engine = TranslationEngine(delayFn = { recordedDelays.add(it) })

        val progressUpdates = mutableListOf<JobProgress>()
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
            onProgress = { progressUpdates.add(it) },
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(5, store.chunks.count { it.status == ChunkStatus.COMPLETED })
        assertEquals(5, progressUpdates.size)
        assertEquals(JobProgress(done = 5, total = 5, tokensUsed = 750L), store.currentProgress(1L))
        // Invariant: done == count of completed chunks
        assertEquals(store.currentProgress(1L).done, store.chunks.count { it.status == ChunkStatus.COMPLETED })
    }

    @Test
    fun ac07PauseAt73AndResumeTo200WithoutDuplication() = runBlocking {
        val store = FakeTranslationStore()
        val totalChunks = 200
        for (i in 0 until totalChunks) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nParágrafo $i")
        }

        val client = FakeClient { m, _, _, _ ->
            Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
        }

        val engine = TranslationEngine(delayFn = {})

        // Pause after chunk 72 finishes (i.e. 73 chunks completed: 0..72)
        var outcome1: JobOutcome? = null
        outcome1 = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
            onProgress = { p ->
                if (p.done == 73) {
                    store.stopSignal = JobStatus.PAUSED
                }
            },
            maxConcurrency = 1,
        )

        assertEquals(JobOutcome.Paused, outcome1)
        val progress1 = store.currentProgress(1L)
        assertEquals(73, progress1.done)
        assertEquals(73, store.chunks.count { it.status == ChunkStatus.COMPLETED })
        assertEquals(127, store.chunks.count { it.status == ChunkStatus.PENDING })
        assertEquals(0, store.chunks.count { it.status == ChunkStatus.IN_PROGRESS })

        // Resume: clear stop signal and run again
        store.stopSignal = null
        val outcome2 = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
        )

        assertEquals(JobOutcome.Completed, outcome2)
        val progress2 = store.currentProgress(1L)
        assertEquals(200, progress2.done)
        assertEquals(200, store.chunks.count { it.status == ChunkStatus.COMPLETED })
        // Verify 0 duplications: exactly 200 items in completionHistory, all distinct
        assertEquals(200, store.completionHistory.size)
        assertEquals(200, store.completionHistory.toSet().size)
    }

    @Test
    fun ac08SimulatedCrashReconcilesInProgressToPending() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 10) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1)
        }

        // Simulate chunks 0, 1, 2 completed, chunk 3 crashed in IN_PROGRESS, chunks 4..9 pending
        for (i in 0..2) {
            store.chunks[i].status = ChunkStatus.COMPLETED
            store.completionHistory.add(i.toLong())
        }
        store.chunks[3].status = ChunkStatus.IN_PROGRESS

        val client = FakeClient { m, _, _, _ ->
            Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
        }

        val engine = TranslationEngine(delayFn = {})
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(10, store.currentProgress(1L).done)
        // Chunks 0, 1, 2 were already completed; chunk 3 reconciled and completed; 4..9 completed
        assertEquals(10, store.completionHistory.size)
        assertEquals(10, store.completionHistory.toSet().size)
    }

    @Test
    fun ac10NetworkErrorYieldsWaitingNetworkAndPreservesCheckpoint() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 5) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1)
        }

        var networkFail = false
        val client = FakeClient { m, _, _, _ ->
            if (networkFail) throw ProviderError(null, "Conexão perdida", ErrorKind.NETWORK)
            Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
        }

        val engine = TranslationEngine(delayFn = {})

        // Process chunk 0 and 1, then fail with NETWORK on chunk 2
        var processed = 0
        val outcome1 = engine.runJob(
            jobId = 1L,
            client = FakeClient { m, _, text, _ ->
                processed++
                if (processed > 2) throw ProviderError(null, "Sem internet", ErrorKind.NETWORK)
                Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
            },
            model = "model-test",
            store = store,
            maxConcurrency = 1,
        )

        assertTrue(outcome1 is JobOutcome.WaitingNetwork)
        // Checkpoint preserved: chunks 0 and 1 completed, chunk 2 reset to PENDING, chunks 3 and 4 PENDING
        assertEquals(2, store.currentProgress(1L).done)
        assertEquals(ChunkStatus.PENDING, store.chunks[2].status)
        assertEquals(0, store.chunks.count { it.status == ChunkStatus.IN_PROGRESS })

        // Resume when network restored
        val outcome2 = engine.runJob(
            jobId = 1L,
            client = FakeClient { m, _, _, _ -> Translation("⟦1⟧\nTraduzido", m, 10L, 10L) },
            model = "model-test",
            store = store,
        )

        assertEquals(JobOutcome.Completed, outcome2)
        assertEquals(5, store.currentProgress(1L).done)
        assertEquals(5, store.completionHistory.size)
    }

    @Test
    fun ac11RateLimitBackoffAndWaitingRateLimit() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 1)

        val recordedDelays = mutableListOf<Long>()
        val client = FakeClient { _, _, _, _ ->
            throw ProviderError(429, "Rate limit exceeded", ErrorKind.RATE_LIMIT)
        }

        val engine = TranslationEngine(delayFn = { recordedDelays.add(it) })
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
        )

        assertTrue(outcome is JobOutcome.WaitingRateLimit)
        assertEquals(4000L, (outcome as JobOutcome.WaitingRateLimit).retryAfterMs)
        assertEquals(listOf(1000L, 2000L, 4000L), recordedDelays)
        assertEquals(ChunkStatus.PENDING, store.chunks[0].status)
    }

    @Test
    fun ac11TokenBudgetStopsAtOrAboveThreshold() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 5) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1)
        }

        // Each chunk consumes 150 input + 150 output = 300 tokens
        val client = FakeClient { m, _, _, _ ->
            Translation("⟦1⟧\nTraduzido", m, 150L, 150L)
        }

        val engine = TranslationEngine(delayFn = {})
        // Budget 500: chunk 0 -> 300 tokens, chunk 1 -> 600 tokens (exceeds 500)
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            effort = null,
            tokenBudget = 500L,
            store = store,
        )

        assertTrue(outcome is JobOutcome.PausedBudget)
        val paused = outcome as JobOutcome.PausedBudget
        assertEquals(600L, paused.tokensUsed)
        assertEquals(500L, paused.budget)
        assertEquals(2, store.currentProgress(1L).done)
        assertEquals(ChunkStatus.PENDING, store.chunks[2].status)
    }

    @Test
    fun ac06EffortRejectedTriggersDowngradeAndCompletes() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 1)
        store.addChunk(id = 2L, chunkIndex = 1, blockCount = 1)

        val effortsReceived = mutableListOf<String?>()
        val client = FakeClient { m, _, _, effort ->
            effortsReceived.add(effort)
            if (effort != null) {
                throw ProviderError(400, "Unsupported parameter: reasoning.effort", ErrorKind.EFFORT_REJECTED)
            }
            Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
        }

        val engine = TranslationEngine(delayFn = {})
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            effort = "high",
            store = store,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertNull(store.downgradedEffort)
        // Chunk 0 was attempted with "high", failed with EFFORT_REJECTED, then retried with null.
        // Chunk 1 was called directly with null.
        assertEquals(listOf("high", null, null), effortsReceived)
        assertEquals(2, store.currentProgress(1L).done)
    }

    @Test
    fun samplingRejectedDropsSamplingRetriesOnceAndCompletes() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 1)
        store.addChunk(id = 2L, chunkIndex = 1, blockCount = 1)

        val samplingReceived = mutableListOf<SamplingConfig>()
        val client = object : ProviderClient {
            override fun listModels(): List<String> = listOf("o3")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                samplingReceived.add(sampling)
                if (!sampling.isEmpty) {
                    throw ProviderError(400, "Unsupported parameter: 'temperature' is not supported with this model.", ErrorKind.SAMPLING_REJECTED)
                }
                return Translation("⟦1⟧\nTraduzido", model, 10L, 10L)
            }
        }

        val initialSampling = SamplingConfig(temperature = 0.7, topP = 0.9)
        val engine = TranslationEngine(delayFn = {})
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "o3",
            store = store,
            maxConcurrency = 2,
            sampling = initialSampling,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(listOf(initialSampling, SamplingConfig(), SamplingConfig()), samplingReceived)
        assertEquals(2, store.currentProgress(1L).done)
    }

    @Test
    fun samplingRejectedWithEmptySamplingFailsWithoutLooping() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 1)

        var calls = 0
        val client = object : ProviderClient {
            override fun listModels(): List<String> = listOf("o3")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                calls++
                throw ProviderError(400, "Unsupported parameter: temperature", ErrorKind.SAMPLING_REJECTED)
            }
        }

        val engine = TranslationEngine(delayFn = {})
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "o3",
            store = store,
            sampling = SamplingConfig(),
        )

        assertTrue(outcome is JobOutcome.Failed)
        assertEquals(1, calls)
    }

    @Test
    fun badOutputRetriesUpTo2TimesAndSucceedsOnThird() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 2)

        var callCount = 0
        val client = FakeClient { m, _, _, _ ->
            callCount++
            if (callCount < 3) {
                // Missing marker ⟦2⟧ -> bad output
                Translation("⟦1⟧\nApenas um", m, 10L, 10L)
            } else {
                Translation(validReply(2), m, 10L, 10L)
            }
        }

        val engine = TranslationEngine(delayFn = {})
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(3, callCount)
        assertEquals(1, store.currentProgress(1L).done)
    }

    @Test
    fun badOutputExhausts2RetriesAndFails() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 2)

        var callCount = 0
        val client = FakeClient { m, _, _, _ ->
            callCount++
            Translation("sem marcadores", m, 10L, 10L)
        }

        val engine = TranslationEngine(delayFn = {})
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
        )

        assertTrue(outcome is JobOutcome.Failed)
        assertEquals(3, callCount) // initial attempt + 2 retries = 3 attempts
        assertEquals(ChunkStatus.FAILED, store.chunks[0].status)
        assertEquals(3, store.chunks[0].attemptCount)
    }

    @Test
    fun server5xxRetriesWithBackoffAndFailsAfter3Attempts() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 1)

        val recordedDelays = mutableListOf<Long>()
        var attempts = 0
        val client = FakeClient { _, _, _, _ ->
            attempts++
            throw ProviderError(500, "Internal Server Error", ErrorKind.SERVER)
        }

        val engine = TranslationEngine(delayFn = { recordedDelays.add(it) })
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
        )

        assertTrue(outcome is JobOutcome.Failed)
        assertEquals(3, attempts)
        assertEquals(listOf(500L, 1000L), recordedDelays)
        assertEquals(ChunkStatus.FAILED, store.chunks[0].status)
    }

    @Test
    fun cancellationResetsChunkToPending() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 1)

        val engine = TranslationEngine(delayFn = {})

        val job = launch {
            engine.runJob(
                jobId = 1L,
                client = FakeClient { _, _, _, _ ->
                    // Coroutine cancelled during translation
                    throw CancellationException("Worker cancelled")
                },
                model = "model-test",
                store = store,
            )
        }
        job.join()

        assertEquals(ChunkStatus.PENDING, store.chunks[0].status)
    }

    @Test
    fun jvmChaosTest50Pauses20CrashesNetworkAndRateLimitsOn200Chunks() = runBlocking {
        val totalChunks = 200
        val store = FakeTranslationStore()
        for (i in 0 until totalChunks) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChaos chunk $i")
        }

        val random = Random(42)
        val crashCounter = AtomicInteger(20)
        val pauseCounter = AtomicInteger(50)

        val randomLock = Any()
        val delays = Collections.synchronizedList(mutableListOf<Long>())
        val engine = TranslationEngine(delayFn = { delays.add(it) })

        var iterations = 0
        while (store.chunks.any { it.status != ChunkStatus.COMPLETED }) {
            iterations++
            if (iterations > 5000) fail("Loop de caos não convergiu após $iterations iterações")

            // Randomly simulate crash before running
            if (crashCounter.get() > 0 && synchronized(randomLock) { random.nextDouble() } < 0.3) {
                val pending = store.chunks.filter { it.status == ChunkStatus.PENDING }
                if (pending.isNotEmpty()) {
                    val victim = synchronized(randomLock) { pending.random(random) }
                    victim.status = ChunkStatus.IN_PROGRESS // Simulates crash while chunk was leasing
                    crashCounter.decrementAndGet()
                }
            }

            // Configure chaos client
            val client = FakeClient { m, _, _, _ ->
                val roll = synchronized(randomLock) { random.nextDouble() }
                when {
                    roll < 0.05 -> throw ProviderError(null, "Instabilidade de rede temporária", ErrorKind.NETWORK)
                    roll < 0.10 -> throw ProviderError(429, "Too many requests", ErrorKind.RATE_LIMIT)
                    else -> Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
                }
            }

            val outcome = engine.runJob(
                jobId = 1L,
                client = client,
                model = "model-test",
                store = store,
                onProgress = { p ->
                    // Randomly trigger pause
                    if (pauseCounter.get() > 0 && synchronized(randomLock) { random.nextDouble() } < 0.05) {
                        store.stopSignal = JobStatus.PAUSED
                        pauseCounter.decrementAndGet()
                    }
                },
            )

            if (store.stopSignal == JobStatus.PAUSED) {
                store.stopSignal = null // unpause for next loop
            }
        }

        // Verification of invariant and zero duplication
        assertEquals(200, store.chunks.count { it.status == ChunkStatus.COMPLETED })
        assertEquals(0, store.chunks.count { it.status != ChunkStatus.COMPLETED })
        assertEquals(200, store.currentProgress(1L).done)
        assertEquals(200, store.completionHistory.size)
        assertEquals(200, store.completionHistory.toSet().size)
    }

    @Test
    fun benchmark40ChunksConcurrency4IsAtLeast3xFasterThanSerial() = runBlocking {
        val chunkCount = 40
        val mockDelayMs = 100L

        fun makeStore(): FakeTranslationStore = FakeTranslationStore().apply {
            for (i in 0 until chunkCount) {
                addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
            }
        }

        val delayedClient = FakeClient { m, _, _, _ ->
            Thread.sleep(mockDelayMs)
            Translation("⟦1⟧\nTraduzido", m, 50L, 50L)
        }

        val engine = TranslationEngine(delayFn = {})

        val serialStore = makeStore()
        val serialMs = measureTimeMillis {
            val outcome = engine.runJob(
                jobId = 1L,
                client = delayedClient,
                model = "model-test",
                store = serialStore,
                maxConcurrency = 1,
            )
            assertEquals(JobOutcome.Completed, outcome)
        }

        val parallelStore = makeStore()
        val parallelMs = measureTimeMillis {
            val outcome = engine.runJob(
                jobId = 2L,
                client = delayedClient,
                model = "model-test",
                store = parallelStore,
                maxConcurrency = 4,
            )
            assertEquals(JobOutcome.Completed, outcome)
        }

        assertEquals(chunkCount, serialStore.currentProgress(1L).done)
        assertEquals(chunkCount, parallelStore.currentProgress(2L).done)
        val speedup = serialMs.toDouble() / parallelMs.coerceAtLeast(1L).toDouble()
        println("BENCHMARK 40 chunks @ ${mockDelayMs}ms: serial=${serialMs}ms, parallel(4)=${parallelMs}ms, speedup=${"%.2f".format(speedup)}x")
        assertTrue(
            "Expected maxConcurrency=4 to be at least 3x faster than maxConcurrency=1 (serial=${serialMs}ms, parallel=${parallelMs}ms, speedup=${"%.2f".format(speedup)}x)",
            speedup >= 3.0,
        )
    }

    @Test
    fun concurrentDispatchNeverDuplicatesChunksAndMatchesExactTotals() = runBlocking {
        val chunkCount = 40
        val store = FakeTranslationStore()
        for (i in 0 until chunkCount) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 2, sourceText = "⟦1⟧\nChunk $i A\n\n⟦2⟧\nChunk $i B")
        }

        val dispatchCounts = ConcurrentHashMap<String, AtomicInteger>()
        val activeCount = AtomicInteger(0)
        val peakConcurrency = AtomicInteger(0)

        val client = FakeClient { m, _, text, _ ->
            dispatchCounts.computeIfAbsent(text) { AtomicInteger(0) }.incrementAndGet()
            val current = activeCount.incrementAndGet()
            peakConcurrency.accumulateAndGet(current, Math::max)
            try {
                Thread.sleep(15L)
                Translation(validReply(2), m, 120L, 80L)
            } finally {
                activeCount.decrementAndGet()
            }
        }

        val observedDone = mutableListOf<Int>()
        val engine = TranslationEngine(delayFn = {})
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
            onProgress = { p -> observedDone.add(p.done) },
            maxConcurrency = 4,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(chunkCount, store.currentProgress(1L).done)
        assertEquals(chunkCount * 200L, store.currentProgress(1L).tokensUsed)
        assertEquals(chunkCount, store.completionHistory.size)
        assertEquals(chunkCount, store.completionHistory.toSet().size)
        assertEquals(chunkCount, dispatchCounts.size)
        assertTrue("No chunk may be dispatched more than once", dispatchCounts.values.all { it.get() == 1 })
        assertTrue("Expected concurrent execution (>1 active worker)", peakConcurrency.get() in 2..4)
        assertTrue("Progress updates must be monotonically non-decreasing", observedDone == observedDone.sorted())
    }

    @Test
    fun concurrentTokenBudgetStopsAtCeilingWithoutExcessDispatches() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 20) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nParágrafo $i")
        }

        val client = FakeClient { m, _, _, _ ->
            Thread.sleep(20L)
            Translation("⟦1⟧\nTraduzido", m, 150L, 150L) // 300 tokens per chunk
        }

        val engine = TranslationEngine(delayFn = {})
        // Budget 1400: 5 chunks = 1500 tokens (>= 1400), serial stops at 5 chunks (1500 tokens).
        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            tokenBudget = 1400L,
            store = store,
            maxConcurrency = 4,
        )

        assertTrue("Expected PausedBudget, got $outcome", outcome is JobOutcome.PausedBudget)
        val paused = outcome as JobOutcome.PausedBudget
        assertEquals(1500L, paused.tokensUsed)
        assertEquals(1400L, paused.budget)
        assertEquals(5, store.currentProgress(1L).done)
        assertEquals(5, client.calls.size)
        assertEquals(0, store.chunks.count { it.status == ChunkStatus.IN_PROGRESS })
        assertEquals(15, store.chunks.count { it.status == ChunkStatus.PENDING })
    }

    @Test
    fun concurrentRateLimitSharesBackoffWindowsAndLeavesZeroInProgress() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 8) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
        }

        val firstWaveLatch = CountDownLatch(4)
        val recordedDelays = Collections.synchronizedList(mutableListOf<Long>())

        val client = FakeClient { _, _, _, _ ->
            firstWaveLatch.countDown()
            firstWaveLatch.await(2, TimeUnit.SECONDS)
            throw ProviderError(429, "Rate limit exceeded", ErrorKind.RATE_LIMIT)
        }

        val engine = TranslationEngine(delayFn = { ms ->
            recordedDelays.add(ms)
            delay(20L)
        })

        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            model = "model-test",
            store = store,
            maxConcurrency = 4,
        )

        assertTrue("Expected WaitingRateLimit, got $outcome", outcome is JobOutcome.WaitingRateLimit)
        assertEquals(4000L, (outcome as JobOutcome.WaitingRateLimit).retryAfterMs)
        assertEquals(listOf(1000L, 2000L, 4000L), recordedDelays)
        assertEquals(0, store.chunks.count { it.status == ChunkStatus.IN_PROGRESS })
        assertEquals(8, store.chunks.count { it.status == ChunkStatus.PENDING })
    }

    @Test
    fun concurrentPauseAndCancelPersistCompletedInFlightAndResetInterrupted() = runBlocking {
        // Part 1: Pause mid-flight with 4 workers
        val pauseStore = FakeTranslationStore()
        for (i in 0 until 8) {
            pauseStore.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
        }

        val waveStarted = CountDownLatch(4)
        val pauseClient = FakeClient { m, _, text, _ ->
            waveStarted.countDown()
            waveStarted.await(2, TimeUnit.SECONDS)
            when {
                text.endsWith("Chunk 0") -> {
                    // Signals pause while other workers are in flight, then completes normally
                    pauseStore.stopSignal = JobStatus.PAUSED
                    Translation("⟦1⟧\nTraduzido 0", m, 10L, 10L)
                }
                text.endsWith("Chunk 1") -> {
                    // Already in-flight blocking call finishes and must be persisted via NonCancellable
                    Thread.sleep(30L)
                    Translation("⟦1⟧\nTraduzido 1", m, 10L, 10L)
                }
                else -> {
                    // Fails/interrupted after stop signal -> must reset to PENDING
                    Thread.sleep(40L)
                    throw ProviderError(500, "Interrupted server error", ErrorKind.SERVER)
                }
            }
        }

        val engine = TranslationEngine(delayFn = { delay(1000L) })
        val pauseOutcome = engine.runJob(
            jobId = 1L,
            client = pauseClient,
            model = "model-test",
            store = pauseStore,
            maxConcurrency = 4,
        )

        assertEquals(JobOutcome.Paused, pauseOutcome)
        assertEquals(ChunkStatus.COMPLETED, pauseStore.chunks[0].status)
        assertEquals(ChunkStatus.COMPLETED, pauseStore.chunks[1].status)
        assertEquals(ChunkStatus.PENDING, pauseStore.chunks[2].status)
        assertEquals(ChunkStatus.PENDING, pauseStore.chunks[3].status)
        assertEquals(0, pauseStore.chunks.count { it.status == ChunkStatus.IN_PROGRESS })

        // Part 2: Coroutine cancellation while workers are in flight
        val cancelStore = FakeTranslationStore()
        for (i in 0 until 6) {
            cancelStore.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nCancel $i")
        }

        val cancelWave = CountDownLatch(4)
        lateinit var job: kotlinx.coroutines.Job
        val cancelClient = FakeClient { m, _, text, _ ->
            cancelWave.countDown()
            cancelWave.await(2, TimeUnit.SECONDS)
            when {
                text.endsWith("Cancel 0") -> {
                    job.cancel(CancellationException("User cancelled"))
                    // Blocking call still returns -> must persist in NonCancellable
                    Translation("⟦1⟧\nTraduzido 0", m, 10L, 10L)
                }
                else -> {
                    throw CancellationException("Worker interrupted")
                }
            }
        }

        job = launch {
            engine.runJob(
                jobId = 2L,
                client = cancelClient,
                model = "model-test",
                store = cancelStore,
                maxConcurrency = 4,
            )
        }
        job.join()

        assertEquals(ChunkStatus.COMPLETED, cancelStore.chunks[0].status)
        assertEquals(0, cancelStore.chunks.count { it.status == ChunkStatus.IN_PROGRESS })
        assertEquals(5, cancelStore.chunks.count { it.status == ChunkStatus.PENDING })
    }

    @Test
    fun outOfOrderChunkCompletionsProduceIdenticalBlockMapAndValidEpub() = runBlocking {
        val tempDir = Files.createTempDirectory("epub_out_of_order_test").toFile()
        try {
            val originalFile = File(tempDir, "original.epub")
            createSyntheticEpub(originalFile)

            val blocks = Epub.open(originalFile).use { it.blocks() }
            assertTrue("Synthetic EPUB should have multiple blocks", blocks.size >= 6)

            // One chunk per block so chunks span multiple spines and complete out of order
            fun buildStore(): FakeTranslationStore = FakeTranslationStore().apply {
                blocks.forEachIndexed { idx, block ->
                    addChunk(id = idx.toLong() + 1L, chunkIndex = idx, blockCount = 1, sourceText = "⟦1⟧\n${block.html}")
                }
            }

            // Deterministic translator whose latency is inverted (last chunks finish first!)
            val outOfOrderClient = FakeClient { m, _, text, _ ->
                val blockHtml = text.removePrefix("⟦1⟧\n")
                val idx = blocks.indexOfFirst { it.html == blockHtml }.coerceAtLeast(0)
                val invertedDelayMs = ((blocks.size - idx) * 15L).coerceAtLeast(5L)
                Thread.sleep(invertedDelayMs)
                Translation("⟦1⟧\n[PT-BR #$idx] $blockHtml", m, 20L, 25L)
            }

            val engine = TranslationEngine(delayFn = {})

            val serialStore = buildStore()
            assertEquals(
                JobOutcome.Completed,
                engine.runJob(jobId = 1L, client = outOfOrderClient, model = "m", store = serialStore, maxConcurrency = 1),
            )

            val parallelStore = buildStore()
            assertEquals(
                JobOutcome.Completed,
                engine.runJob(jobId = 2L, client = outOfOrderClient, model = "m", store = parallelStore, maxConcurrency = 4),
            )

            // Confirm parallel actually completed out of chunkIndex order
            assertTrue(
                "Expected out-of-order completions in parallel run, got ${parallelStore.completionHistory}",
                parallelStore.completionHistory != serialStore.completionHistory,
            )

            fun toChunkInputs(store: FakeTranslationStore): List<ChunkTranslationInput> = store.chunks.sortedBy { it.chunkIndex }.map { record ->
                val block = blocks[record.chunkIndex]
                ChunkTranslationInput(
                    spineIndex = block.spineIndex,
                    startBlockIndex = block.index,
                    endBlockIndex = block.index,
                    blockCount = 1,
                    translatedText = record.translatedText,
                )
            }

            val serialBlockMap = EpubExporter.buildBlockMapFromChunks(originalFile, toChunkInputs(serialStore))
            val parallelBlockMap = EpubExporter.buildBlockMapFromChunks(originalFile, toChunkInputs(parallelStore))

            assertEquals(serialBlockMap, parallelBlockMap)
            assertEquals(blocks.size, parallelBlockMap.size)

            val exportedEpub = File(tempDir, "exported-pt-br.epub")
            val report = EpubExporter.exportPtBr(originalFile, exportedEpub, parallelBlockMap)
            assertTrue("Exported EPUB must be valid; issues=${report.issues}", report.valid)
            assertEquals(blocks.size, report.translatedBlocks)
            assertEquals(0, report.untranslatedBlocks)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun createSyntheticEpub(file: File) {
        val opf = """
      <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
        <metadata>
          <dc:title xmlns:dc="http://purl.org/dc/elements/1.1/">Concurrent Export Test</dc:title>
          <dc:language xmlns:dc="http://purl.org/dc/elements/1.1/">en</dc:language>
        </metadata>
        <manifest>
          <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
          <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
          <item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/>
          <item id="c3" href="text/c3.xhtml" media-type="application/xhtml+xml"/>
        </manifest>
        <spine toc="ncx">
          <itemref idref="c1"/>
          <itemref idref="c2"/>
          <itemref idref="c3"/>
        </spine>
      </package>
        """.trimIndent()

        val ncx = """
      <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
        <navMap>
          <navPoint id="p1"><navLabel><text>Chapter 1</text></navLabel><content src="text/c1.xhtml"/></navPoint>
          <navPoint id="p2"><navLabel><text>Chapter 2</text></navLabel><content src="text/c2.xhtml"/></navPoint>
          <navPoint id="p3"><navLabel><text>Chapter 3</text></navLabel><content src="text/c3.xhtml"/></navPoint>
        </navMap>
      </ncx>
        """.trimIndent()

        val c1 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C1</title></head><body><h1>Chapter One</h1><p>First paragraph.</p><p>Second paragraph.</p></body></html>"""
        val c2 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C2</title></head><body><h1>Chapter Two</h1><p>Third paragraph.</p></body></html>"""
        val c3 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C3</title></head><body><h1>Chapter Three</h1><p>Fourth paragraph.</p></body></html>"""

        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }

            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/toc.ncx", ncx.toByteArray())
            put("OEBPS/text/c1.xhtml", c1.toByteArray())
            put("OEBPS/text/c2.xhtml", c2.toByteArray())
            put("OEBPS/text/c3.xhtml", c3.toByteArray())
        }
        file.writeBytes(bos.toByteArray())
    }

    @Test
    fun chunkRetriesReuseHoistedPromptWithoutRebuildingInsideChunkLoop() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(
            id = 1L,
            chunkIndex = 0,
            blockCount = 1,
            sourceText = "⟦1⟧\n<p>Aria crossed the North Gate with her cat.</p>",
        )

        val glossary = listOf(
            GlossaryTerm("North Gate", "Portão Norte"),
            GlossaryTerm("cat", "gato"),
            GlossaryTerm("unused", "não usado"),
        )
        val characters = listOf(
            GlossaryTerm("Aria", "Ária"),
            GlossaryTerm("Bram", "Bram"),
        )

        val recordedPrompts = mutableListOf<String>()
        var attempt = 0
        val client = object : ProviderClient {
            override fun listModels(): List<String> = listOf("m")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                recordedPrompts += system
                attempt++
                return when (attempt) {
                    1 -> throw ProviderError(400, "effort unsupported", ErrorKind.EFFORT_REJECTED)
                    2 -> throw ProviderError(null, "bad output", ErrorKind.BAD_OUTPUT)
                    3 -> throw ProviderError(503, "server error", ErrorKind.SERVER)
                    4 -> throw ProviderError(429, "rate limited", ErrorKind.RATE_LIMIT)
                    else -> Translation("⟦1⟧\n<p>Ária cruzou o Portão Norte com seu gato.</p>", model, 20L, 25L)
                }
            }
        }

        val outcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 99L,
            client = client,
            model = "m",
            effort = "high",
            store = store,
            glossary = glossary,
            characters = characters,
            maxConcurrency = 1,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(5, recordedPrompts.size)

        val expectedPrompt = Prompt.systemPrompt(
            glossary = listOf(GlossaryTerm("North Gate", "Portão Norte"), GlossaryTerm("cat", "gato")),
            characters = listOf(GlossaryTerm("Aria", "Ária")),
        )
        for (prompt in recordedPrompts) {
            assertEquals(expectedPrompt, prompt)
            // Referential identity proves promptToSend (and glossary/character matching) was hoisted
            // above chunkLoop@ and never rebuilt on retries.
            assertSame(recordedPrompts.first(), prompt)
        }
    }

    @Test
    fun runJobForwardsCustomInstructionsToEveryChunkPrompt() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(
            id = 1L,
            chunkIndex = 0,
            blockCount = 1,
            sourceText = "⟦1⟧\n<p>First technical paragraph.</p>",
        )
        store.addChunk(
            id = 2L,
            chunkIndex = 1,
            blockCount = 1,
            sourceText = "⟦1⟧\n<p>Second technical paragraph.</p>",
        )
        val recordedPrompts = mutableListOf<String>()
        val client = object : ProviderClient {
            override fun listModels(): List<String> = listOf("m")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                recordedPrompts += system
                return Translation("⟦1⟧\n<p>Parágrafo traduzido.</p>", model, 15L, 20L)
            }
        }

        val customInstructions = "Mantenha termos técnicos de engenharia de software em inglês."
        val outcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 100L,
            client = client,
            model = "m",
            store = store,
            styleNotes = "Tom claro e direto.",
            customInstructions = customInstructions,
            maxConcurrency = 1,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(2, recordedPrompts.size)
        val expectedPrompt = Prompt.systemPrompt(
            styleNotes = "Tom claro e direto.",
            customInstructions = customInstructions,
        )
        for (prompt in recordedPrompts) {
            assertEquals(expectedPrompt, prompt)
        }
    }

    @Test
    fun requestIntervalMsSpacesRequestStartsAcrossConcurrentWorkers() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 5) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
        }

        val startTimesMs = Collections.synchronizedList(mutableListOf<Long>())
        val engine = TranslationEngine(
            nowMs = { System.nanoTime() / 1_000_000L },
        )

        val client = FakeClient { m, _, _, _ ->
            startTimesMs.add(System.nanoTime() / 1_000_000L)
            Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
        }

        val intervalMs = 120L
        val outcome = engine.runJob(
            jobId = 101L,
            client = client,
            model = "m",
            store = store,
            maxConcurrency = 4,
            requestIntervalMs = intervalMs,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(5, store.chunks.count { it.status == ChunkStatus.COMPLETED })
        assertEquals(5, startTimesMs.size)

        val sortedStarts = startTimesMs.sorted()
        val totalSpanMs = sortedStarts.last() - sortedStarts.first()
        assertTrue(
            "Expected 5 requests at ${intervalMs}ms interval to span >= ${(intervalMs * 4) - 40}ms, got ${totalSpanMs}ms ($sortedStarts)",
            totalSpanMs >= (intervalMs * 4) - 40L,
        )
        for (i in 1 until sortedStarts.size) {
            val delta = sortedStarts[i] - sortedStarts[i - 1]
            assertTrue(
                "Expected >= ${intervalMs - 25L}ms between request starts, got $delta in $sortedStarts",
                delta >= intervalMs - 25L,
            )
        }

        // Negative or zero requestIntervalMs must never delay.
        val store2 = FakeTranslationStore()
        store2.addChunk(id = 1L, chunkIndex = 0, blockCount = 1)
        store2.addChunk(id = 2L, chunkIndex = 1, blockCount = 1)
        val zeroDelays = Collections.synchronizedList(mutableListOf<Long>())
        val zeroOutcome = TranslationEngine(delayFn = { zeroDelays.add(it) }).runJob(
            jobId = 102L,
            client = FakeClient(),
            model = "m",
            store = store2,
            maxConcurrency = 2,
            requestIntervalMs = -500L,
        )
        assertEquals(JobOutcome.Completed, zeroOutcome)
        assertTrue("Expected zero delays for non-positive interval, got $zeroDelays", zeroDelays.isEmpty())
    }

    @Test
    fun requestIntervalMsHonorsPausedAndCancelledSignalsCleanly() = runBlocking {
        for (stopStatus in listOf(JobStatus.PAUSED, JobStatus.CANCELLED)) {
            val store = FakeTranslationStore()
            for (i in 0 until 4) {
                store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
            }

            val client = FakeClient { m, _, _, _ ->
                Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
            }

            val engine = TranslationEngine(
                delayFn = { _ ->
                    // Trigger stop signal while worker is waiting on the pacing interval.
                    store.stopSignal = stopStatus
                },
                nowMs = { 0L },
            )

            val outcome = engine.runJob(
                jobId = 103L,
                client = client,
                model = "m",
                store = store,
                maxConcurrency = 1,
                requestIntervalMs = 4_000L,
            )

            val expected = if (stopStatus == JobStatus.PAUSED) JobOutcome.Paused else JobOutcome.Cancelled
            assertEquals(expected, outcome)
            // Chunk 0 completed immediately; chunk 1 stopped after waiting without calling client.translate.
            assertEquals(1, client.calls.size)
            assertEquals(1, store.chunks.count { it.status == ChunkStatus.COMPLETED })
            assertEquals(3, store.chunks.count { it.status == ChunkStatus.PENDING })
            assertEquals(0, store.chunks.count { it.status == ChunkStatus.IN_PROGRESS })
        }
    }

    @Test
    fun requestIntervalMsCancelsCleanlyOnCoroutineCancellation() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 0L, chunkIndex = 0, blockCount = 1)
        store.addChunk(id = 1L, chunkIndex = 1, blockCount = 1)

        val enteredPacingWait = CountDownLatch(1)
        val engine = TranslationEngine(
            delayFn = { _ ->
                enteredPacingWait.countDown()
                delay(60_000L)
            },
            nowMs = { 0L },
        )

        val job = launch(Dispatchers.Default) {
            engine.runJob(
                jobId = 104L,
                client = FakeClient(),
                model = "m",
                store = store,
                maxConcurrency = 1,
                requestIntervalMs = 5_000L,
            )
        }

        assertTrue("Worker never entered pacing wait", enteredPacingWait.await(3, TimeUnit.SECONDS))
        job.cancel()
        job.join()

        assertEquals(1, store.chunks.count { it.status == ChunkStatus.COMPLETED })
        assertEquals(1, store.chunks.count { it.status == ChunkStatus.PENDING })
        assertEquals(0, store.chunks.count { it.status == ChunkStatus.IN_PROGRESS })
    }

    @Test
    fun effortProbeRemainsSerialEvenWithHighMaxConcurrency() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 6) {
            store.addChunk(id = i.toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
        }

        val inFlight = AtomicInteger(0)
        val maxObservedDuringFirstChunk = AtomicInteger(0)
        val firstChunkDone = AtomicInteger(0)

        val client = FakeClient { m, _, _, _ ->
            val active = inFlight.incrementAndGet()
            if (firstChunkDone.get() == 0) {
                maxObservedDuringFirstChunk.updateAndGet { prev -> maxOf(prev, active) }
                Thread.sleep(30L)
                firstChunkDone.incrementAndGet()
            }
            inFlight.decrementAndGet()
            Translation("⟦1⟧\nTraduzido", m, 10L, 10L)
        }

        val outcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 105L,
            client = client,
            model = "m",
            effort = "medium",
            store = store,
            maxConcurrency = 8,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(1, maxObservedDuringFirstChunk.get())
        assertEquals(6, store.chunks.count { it.status == ChunkStatus.COMPLETED })
    }

    @Test
    fun chunkScopedRefusedBadOutputAndServerFailuresSkipIsolatedChunksAndCompleteRest() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 6) {
            store.addChunk(id = (i + 1).toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
        }

        val client = FakeClient { model, _, text, _ ->
            when {
                text.contains("Chunk 1") -> throw ProviderError(400, "Recusado pela política", ErrorKind.REFUSED)
                text.contains("Chunk 2") -> throw ProviderError(null, "Formato inválido", ErrorKind.BAD_OUTPUT)
                text.contains("Chunk 4") -> throw ProviderError(500, "Erro interno", ErrorKind.SERVER)
                else -> Translation("⟦1⟧\nTraduzido", model, 10L, 10L)
            }
        }

        val outcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 106L,
            client = client,
            model = "m",
            store = store,
            maxConcurrency = 2,
        )

        assertTrue("Expected JobOutcome.Failed summarizing failed chunks, got $outcome", outcome is JobOutcome.Failed)
        assertTrue((outcome as JobOutcome.Failed).message.contains("3 bloco(s) com falha"))
        assertEquals(3, store.chunks.count { it.status == ChunkStatus.COMPLETED })
        assertEquals(3, store.chunks.count { it.status == ChunkStatus.FAILED })
        assertEquals(0, store.chunks.count { it.status == ChunkStatus.PENDING })
        assertTrue(store.chunks[1].errorMessage.orEmpty().isNotBlank())
        assertTrue(store.chunks[2].errorMessage.orEmpty().isNotBlank())
        assertTrue(store.chunks[4].errorMessage.orEmpty().isNotBlank())
    }

    @Test
    fun consecutiveChunkFailuresTriggerCircuitBreakerAndSuccessResetsCounter() = runBlocking {
        val store = FakeTranslationStore()
        // Chunks 0, 1 fail (2 consecutive), chunk 2 succeeds (resets counter to 0),
        // chunks 3, 4, 5 fail (hits limit=3), chunk 6 should remain PENDING.
        for (i in 0 until 7) {
            store.addChunk(id = (i + 1).toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
        }

        val client = FakeClient { model, _, text, _ ->
            if (text.contains("Chunk 2")) {
                Translation("⟦1⟧\nOk 2", model, 10L, 10L)
            } else {
                throw ProviderError(400, "Recusado", ErrorKind.REFUSED)
            }
        }

        val outcome = TranslationEngine(delayFn = {}, maxConsecutiveChunkFailures = 3).runJob(
            jobId = 107L,
            client = client,
            model = "m",
            store = store,
            maxConcurrency = 1,
        )

        assertTrue("Expected circuit breaker Failed outcome, got $outcome", outcome is JobOutcome.Failed)
        assertTrue((outcome as JobOutcome.Failed).message.contains("3"))
        assertEquals(ChunkStatus.FAILED, store.chunks[0].status)
        assertEquals(ChunkStatus.FAILED, store.chunks[1].status)
        assertEquals(ChunkStatus.COMPLETED, store.chunks[2].status)
        assertEquals(ChunkStatus.FAILED, store.chunks[3].status)
        assertEquals(ChunkStatus.FAILED, store.chunks[4].status)
        assertEquals(ChunkStatus.FAILED, store.chunks[5].status)
        assertEquals(ChunkStatus.PENDING, store.chunks[6].status)
    }

    @Test
    fun jobLevelAuthErrorStillAbortsImmediatelyAndResetsChunkToPending() = runBlocking {
        val store = FakeTranslationStore()
        for (i in 0 until 3) {
            store.addChunk(id = (i + 1).toLong(), chunkIndex = i, blockCount = 1, sourceText = "⟦1⟧\nChunk $i")
        }

        val authError = ProviderError(401, "Chave inválida", ErrorKind.INVALID_KEY)
        val client = FakeClient { _, _, _, _ ->
            throw authError
        }

        val outcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 108L,
            client = client,
            model = "m",
            store = store,
            maxConcurrency = 1,
        )

        assertEquals(JobOutcome.Failed(authError.userMessage), outcome)
        assertEquals(3, store.chunks.count { it.status == ChunkStatus.PENDING })
        assertEquals(0, store.chunks.count { it.status == ChunkStatus.FAILED })
    }

    @Test
    fun rotatingClientFailsOverOnInvalidKeyAndCompletesJob() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 1, sourceText = "⟦1⟧\nHello")
        store.addChunk(id = 2L, chunkIndex = 1, blockCount = 1, sourceText = "⟦1⟧\nWorld")

        val badCalls = AtomicInteger(0)
        val goodCalls = AtomicInteger(0)
        val client = RotatingProviderClient(
            delegates = listOf(
                FakeClient { _, _, _, _ ->
                    badCalls.incrementAndGet()
                    throw ProviderError(401, "Revoked key", ErrorKind.INVALID_KEY)
                },
                FakeClient { model, _, text, _ ->
                    goodCalls.incrementAndGet()
                    Translation(text.replace("Hello", "Olá").replace("World", "Mundo"), model, 10L, 10L)
                },
            ),
        )

        val outcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 109L,
            client = client,
            model = "m",
            store = store,
            maxConcurrency = 1,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(1, badCalls.get())
        assertEquals(2, goodCalls.get())
        assertEquals(2, store.chunks.count { it.status == ChunkStatus.COMPLETED })
    }

    @Test
    fun rotatingClientFailsOverOnRateLimitWithoutPausingJob() = runBlocking {
        val store = FakeTranslationStore()
        store.addChunk(id = 1L, chunkIndex = 0, blockCount = 1, sourceText = "⟦1⟧\nFirst")
        store.addChunk(id = 2L, chunkIndex = 1, blockCount = 1, sourceText = "⟦1⟧\nSecond")

        val delays = mutableListOf<Long>()
        val client = RotatingProviderClient(
            delegates = listOf(
                FakeClient { _, _, _, _ ->
                    throw ProviderError(429, "Key 1 quota reached", ErrorKind.RATE_LIMIT)
                },
                FakeClient { model, _, text, _ ->
                    Translation(text.replace("First", "Primeiro").replace("Second", "Segundo"), model, 10L, 10L)
                },
            ),
        )

        val outcome = TranslationEngine(delayFn = { delays += it }).runJob(
            jobId = 110L,
            client = client,
            model = "m",
            store = store,
            maxConcurrency = 1,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertTrue("Expected zero rate-limit backoff delays when backup key is healthy, got $delays", delays.isEmpty())
    }

    @Test
    fun rotatingClientReturnsFailedWhenAllKeysAreInvalidAndWaitingRateLimitWhenAllKeysAreRateLimited() = runBlocking {
        val invalidStore = FakeTranslationStore()
        invalidStore.addChunk(id = 1L, chunkIndex = 0, blockCount = 1, sourceText = "⟦1⟧\nSource")
        val allInvalid = RotatingProviderClient(
            delegates = listOf(
                FakeClient { _, _, _, _ -> throw ProviderError(401, "Bad 1", ErrorKind.INVALID_KEY) },
                FakeClient { _, _, _, _ -> throw ProviderError(401, "Bad 2", ErrorKind.INVALID_KEY) },
            ),
        )

        val failedOutcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 111L,
            client = allInvalid,
            model = "m",
            store = invalidStore,
            maxConcurrency = 1,
        )
        assertTrue("Expected JobOutcome.Failed when all keys are invalid, got $failedOutcome", failedOutcome is JobOutcome.Failed)
        assertEquals(ChunkStatus.PENDING, invalidStore.chunks[0].status)

        val rateLimitStore = FakeTranslationStore()
        rateLimitStore.addChunk(id = 1L, chunkIndex = 0, blockCount = 1, sourceText = "⟦1⟧\nSource")
        var now = 1_000L
        val allRateLimited = RotatingProviderClient(
            delegates = listOf(
                FakeClient { _, _, _, _ -> throw ProviderError(429, "Quota 1", ErrorKind.RATE_LIMIT) },
                FakeClient { _, _, _, _ -> throw ProviderError(429, "Quota 2", ErrorKind.RATE_LIMIT) },
            ),
            rateLimitCooldownMs = 300_000L,
            nowMs = { now },
        )

        val waitingOutcome = TranslationEngine(delayFn = { now += 1_000L }).runJob(
            jobId = 112L,
            client = allRateLimited,
            model = "m",
            store = rateLimitStore,
            maxConcurrency = 1,
        )
        assertTrue(
            "Expected JobOutcome.WaitingRateLimit when all keys are rate limited, got $waitingOutcome",
            waitingOutcome is JobOutcome.WaitingRateLimit,
        )
        assertEquals(ChunkStatus.PENDING, rateLimitStore.chunks[0].status)
    }
}
