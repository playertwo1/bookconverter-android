package io.github.playertwo1.bookconverter.data

import android.util.Log
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.core.provider.Provider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.system.measureNanoTime

/**
 * Instrumented before-and-after benchmark comparing legacy per-chunk full-job scan persistence
 * against single-transaction batch commit and O(1) delta live progress updates.
 */
@RunWith(AndroidJUnit4::class)
class TranslationPersistenceBenchmarkTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun openDb(name: String): AppDatabase {
        context.deleteDatabase(name)
        return Room.databaseBuilder(context, AppDatabase::class.java, name).build()
    }

    private suspend fun seedJob(db: AppDatabase, chunkCount: Int): Pair<Long, List<TranslationChunk>> {
        val now = System.currentTimeMillis()
        val bookId = db.books().insert(
            Book(
                title = "Benchmark Book ($chunkCount)",
                author = "Author",
                language = "en",
                format = "EPUB",
                sha256 = "bench_${chunkCount}_${System.nanoTime()}",
                privatePath = "/tmp/bench_$chunkCount.epub",
                sourceName = "bench.epub",
                sizeBytes = 4096L,
                importedAt = now,
            ),
        )
        val payload = "A".repeat(1200)
        val chunks = (0 until chunkCount).map { i ->
            TranslationChunk(
                chunkIndex = i,
                spineIndex = 0,
                startBlockIndex = i,
                endBlockIndex = i,
                blockCount = 1,
                sourceText = "⟦1⟧\n$payload $i",
                updatedAt = now,
            )
        }
        val job = TranslationJob(
            bookId = bookId,
            status = JobStatus.RUNNING,
            provider = Provider.OPENAI.name,
            modelId = "gpt-4o",
            blockTotal = chunkCount,
            createdAt = now,
            updatedAt = now,
        )
        val jobId = db.translations().createJobWithChunks(job, chunks)
        return jobId to db.translations().chunksForJob(jobId)
    }

    @Test
    fun benchmark500ChunkBatchIngestionBeforeVsAfter() = runBlocking {
        val dbName = "bench-batch-500.db"
        val db = openDb(dbName)
        try {
            val dao = db.translations()
            val translatedPayload = "⟦1⟧\n" + "B".repeat(1200)

            // Legacy path: 500 separate Room transactions, each running updateChunkCompleted + syncJobProgress + trailing reload
            val (legacyJobId, legacyChunks) = seedJob(db, 500)
            val legacyMs = measureNanoTime {
                for (chunk in legacyChunks) {
                    val now = System.currentTimeMillis()
                    db.withTransaction {
                        dao.updateChunkCompleted(chunk.id, translatedPayload, 120L, 180L, now)
                        dao.syncJobProgress(legacyJobId, now)
                    }
                }
                val reloaded = dao.chunksForJob(legacyJobId)
                assertEquals(500, reloaded.size)
            } / 1_000_000.0

            // New path: single atomic Room transaction with 1 syncJobProgress + lightweight COUNT(*) queries
            val (newJobId, newChunks) = seedJob(db, 500)
            val commitTime = System.currentTimeMillis()
            val completions = newChunks.map { chunk ->
                BatchChunkCompletion(chunk.id, translatedPayload, 120L, 180L, commitTime)
            }
            val newMs = measureNanoTime {
                val summary = dao.applyBatchResultsAndSyncJob(newJobId, completions, emptyList(), commitTime)
                assertEquals(500, summary.totalChunks)
                assertEquals(0, summary.pendingChunks)
                assertEquals(0, summary.failedChunks)
            } / 1_000_000.0

            Log.i(TAG, "500-chunk batch ingestion: legacy=%.2fms, single-tx=%.2fms".format(legacyMs, newMs))
            assertEquals(500, dao.jobById(newJobId)?.blockDone)
            assertTrue("Expected single-tx batch commit ($newMs ms) to beat legacy ($legacyMs ms)", newMs < legacyMs)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun benchmarkWindowed32ChunkBatchCommitBeforeVsAfter() = runBlocking {
        val dbName = "bench-batch-windowed-32.db"
        val db = openDb(dbName)
        try {
            val dao = db.translations()
            val chunkCount = 512
            val windowSize = 32
            val translatedPayload = "⟦1⟧\n" + "W".repeat(1200)

            // Legacy windowed path: per-window transaction with N snapshot SELECTs + syncJobProgress + 3 count queries
            val (legacyJobId, legacyChunks) = seedJob(db, chunkCount)
            val legacyCommitTime = System.currentTimeMillis()
            val legacyWindows = legacyChunks.map { chunk ->
                BatchChunkCompletion(chunk.id, translatedPayload, 120L, 180L, legacyCommitTime)
            }.chunked(windowSize)
            val legacyMs = measureNanoTime {
                var lastSummary: BatchApplySummary? = null
                for (window in legacyWindows) {
                    lastSummary = db.withTransaction {
                        for (item in window) {
                            dao.chunkProgressSnapshot(item.chunkId)
                            dao.updateChunkCompleted(
                                chunkId = item.chunkId,
                                translatedText = item.translatedText,
                                inputTokens = item.inputTokens,
                                outputTokens = item.outputTokens,
                                updatedAt = item.updatedAt,
                            )
                        }
                        dao.syncJobProgress(legacyJobId, legacyCommitTime)
                        BatchApplySummary(
                            totalChunks = dao.countChunksForJob(legacyJobId),
                            pendingChunks = dao.countChunksByStatus(legacyJobId, ChunkStatus.PENDING),
                            failedChunks = dao.countChunksByStatus(legacyJobId, ChunkStatus.FAILED),
                        )
                    }
                }
                assertEquals(chunkCount, lastSummary?.totalChunks)
                assertEquals(0, lastSummary?.pendingChunks)
                assertEquals(0, lastSummary?.failedChunks)
            } / 1_000_000.0

            // Optimized windowed path: batched snapshot read + O(1) delta per 32-chunk window + 1 batchApplySummary
            val (newJobId, newChunks) = seedJob(db, chunkCount)
            val newCommitTime = System.currentTimeMillis()
            val newWindows = newChunks.map { chunk ->
                BatchChunkCompletion(chunk.id, translatedPayload, 120L, 180L, newCommitTime)
            }.chunked(windowSize)
            val newMs = measureNanoTime {
                for (window in newWindows) {
                    dao.applyBatchResultsWindowAndSyncJob(
                        jobId = newJobId,
                        completed = window,
                        failed = emptyList(),
                        updatedAt = newCommitTime,
                    )
                }
                val summary = dao.batchApplySummary(newJobId)
                assertEquals(chunkCount, summary.totalChunks)
                assertEquals(0, summary.pendingChunks)
                assertEquals(0, summary.failedChunks)
            } / 1_000_000.0

            Log.i(
                TAG,
                "512-chunk (32-chunk windows) batch commit: legacy-scan=%.2fms, batched-delta=%.2fms"
                    .format(legacyMs, newMs),
            )
            assertEquals(chunkCount, dao.jobById(newJobId)?.blockDone)
            assertTrue(
                "Expected batched-delta windowed commit ($newMs ms) to beat legacy per-window scan ($legacyMs ms)",
                newMs < legacyMs,
            )
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun benchmarkLiveSequentialCompletionAndScaling100To1000() = runBlocking {
        val dbName = "bench-live-scaling.db"
        val db = openDb(dbName)
        try {
            val dao = db.translations()
            val translatedPayload = "⟦1⟧\n" + "C".repeat(1200)

            // 500-chunk sequential live: legacy full-job scan vs O(1) delta
            val (legacyJobId, legacyChunks) = seedJob(db, 500)
            val legacy500Ms = measureNanoTime {
                for (chunk in legacyChunks) {
                    val now = System.currentTimeMillis()
                    db.withTransaction {
                        dao.updateChunkCompleted(chunk.id, translatedPayload, 100L, 150L, now)
                        dao.syncJobProgress(legacyJobId, now)
                    }
                }
            } / 1_000_000.0

            val (delta500JobId, delta500Chunks) = seedJob(db, 500)
            val delta500Ms = measureNanoTime {
                for (chunk in delta500Chunks) {
                    dao.markChunkCompletedAndSyncJob(
                        jobId = delta500JobId,
                        chunkId = chunk.id,
                        translatedText = translatedPayload,
                        inputTokens = 100L,
                        outputTokens = 150L,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            } / 1_000_000.0

            // Scaling from 100 to 1,000 chunks using O(1) delta
            val (job100, chunks100) = seedJob(db, 100)
            val delta100Ms = measureNanoTime {
                for (chunk in chunks100) {
                    dao.markChunkCompletedAndSyncJob(job100, chunk.id, translatedPayload, 100L, 150L, System.currentTimeMillis())
                }
            } / 1_000_000.0

            val (job1000, chunks1000) = seedJob(db, 1000)
            val delta1000Ms = measureNanoTime {
                for (chunk in chunks1000) {
                    dao.markChunkCompletedAndSyncJob(job1000, chunk.id, translatedPayload, 100L, 150L, System.currentTimeMillis())
                }
            } / 1_000_000.0

            val perChunk100Ms = delta100Ms / 100.0
            val perChunk1000Ms = delta1000Ms / 1000.0

            Log.i(
                TAG,
                "500-chunk live: legacy=%.2fms, delta=%.2fms | per-chunk 100=%.3fms vs 1000=%.3fms"
                    .format(legacy500Ms, delta500Ms, perChunk100Ms, perChunk1000Ms),
            )

            assertEquals(500, dao.jobById(delta500JobId)?.blockDone)
            assertEquals(1000, dao.jobById(job1000)?.blockDone)
            assertTrue("Expected O(1) delta ($delta500Ms ms) to beat legacy ($legacy500Ms ms)", delta500Ms < legacy500Ms)
            // Per-chunk latency at 1,000 chunks should stay within a tight constant factor of 100 chunks
            assertTrue(
                "Expected flat per-chunk scaling (100=$perChunk100Ms ms, 1000=$perChunk1000Ms ms)",
                perChunk1000Ms < perChunk100Ms * 2.5 + 1.0,
            )
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    companion object {
        private const val TAG = "PersistenceBenchmark"
    }
}
