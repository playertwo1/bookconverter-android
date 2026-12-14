package io.github.playertwo1.bookconverter.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.core.provider.BatchItemResult
import io.github.playertwo1.bookconverter.worker.TranslationRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class BatchAndDeltaProgressTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun openInMemoryDb(queryCallback: RoomDatabase.QueryCallback? = null): AppDatabase {
        val builder = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
        if (queryCallback != null) {
            builder.setQueryCallback(queryCallback, Executors.newSingleThreadExecutor())
        }
        return builder.build()
    }

    private suspend fun insertBook(db: AppDatabase): Long {
        return db.books().insert(
            Book(
                title = "Livro Teste",
                author = "Autor",
                language = "en",
                format = "EPUB",
                sha256 = "sha_${System.nanoTime()}_${(1..100000).random()}",
                privatePath = "/tmp/book_${System.nanoTime()}.epub",
                sourceName = "book.epub",
                sizeBytes = 1024L,
                importedAt = System.currentTimeMillis(),
            )
        )
    }

    private suspend fun createJob(db: AppDatabase, chunkCount: Int): Long {
        val bookId = insertBook(db)
        val now = System.currentTimeMillis()
        val chunks = (0 until chunkCount).map { i ->
            TranslationChunk(
                chunkIndex = i,
                spineIndex = 0,
                startBlockIndex = i,
                endBlockIndex = i,
                blockCount = 1,
                sourceText = "⟦1⟧\nSource block $i",
                updatedAt = now,
            )
        }
        val job = TranslationJob(
            bookId = bookId,
            status = JobStatus.RUNNING,
            provider = TranslationProvider.OPENAI,
            modelId = "gpt-4o",
            blockTotal = chunkCount,
            createdAt = now,
            updatedAt = now,
        )
        return db.translations().createJobWithChunks(job, chunks)
    }

    private suspend fun assertMatchesSyncJobProgress(dao: TranslationDao, jobId: Long) {
        val beforeSync = requireNotNull(dao.jobById(jobId))
        dao.syncJobProgress(jobId, System.currentTimeMillis())
        val afterSync = requireNotNull(dao.jobById(jobId))
        assertEquals("blockDone mismatch vs syncJobProgress", afterSync.blockDone, beforeSync.blockDone)
        assertEquals("inputTokens mismatch vs syncJobProgress", afterSync.inputTokens, beforeSync.inputTokens)
        assertEquals("outputTokens mismatch vs syncJobProgress", afterSync.outputTokens, beforeSync.outputTokens)
    }

    @Test
    fun batchIngestionAndLiveDeltaMatchSyncJobProgress() = runBlocking {
        val db = openInMemoryDb()
        try {
            val dao = db.translations()
            val jobId = createJob(db, chunkCount = 10)
            val chunks = dao.chunksForJob(jobId)

            // 1. Batch ingestion with mixed COMPLETED, FAILED, duplicate customId, and untouched PENDING
            val metaById = dao.batchChunkMetaForJob(jobId).associateBy { it.id }
            val batchResults = listOf(
                BatchItemResult(chunks[0].id.toString(), "⟦1⟧\nT0", inputTokens = 100L, outputTokens = 120L),
                // Duplicate customId for chunk 0 (must not double-count)
                BatchItemResult(chunks[0].id.toString(), "⟦1⟧\nT0_dup", inputTokens = 999L, outputTokens = 999L),
                BatchItemResult(chunks[1].id.toString(), "⟦1⟧\nT1", inputTokens = 80L, outputTokens = 90L),
                BatchItemResult(chunks[2].id.toString(), null, errorMessage = "Provider error"),
                BatchItemResult(chunks[3].id.toString(), "malformed without markers", inputTokens = 10L, outputTokens = 10L),
                // Duplicate customId where failure precedes valid completion
                BatchItemResult(chunks[4].id.toString(), "", errorMessage = null),
                BatchItemResult(chunks[4].id.toString(), "⟦1⟧\nT4", inputTokens = 70L, outputTokens = 60L),
            )
            val prepared = TranslationRunner.prepareBatchChunkUpdates(
                results = batchResults,
                chunksById = metaById,
                updatedAt = 1000L,
            )
            val summary = dao.applyBatchResultsAndSyncJob(
                jobId = jobId,
                completed = prepared.completed,
                failed = prepared.failed,
                updatedAt = 1000L,
            )

            assertEquals(10, summary.totalChunks)
            assertEquals(5, summary.pendingChunks)
            assertEquals(2, summary.failedChunks)
            val afterBatch = requireNotNull(dao.jobById(jobId))
            assertEquals(3, afterBatch.blockDone)
            assertEquals(250L, afterBatch.inputTokens)
            assertEquals(270L, afterBatch.outputTokens)
            assertMatchesSyncJobProgress(dao, jobId)

            // 2. Direct applyBatchResultsAndSyncJob with duplicate chunkIds in completed list
            dao.applyBatchResultsAndSyncJob(
                jobId = jobId,
                completed = listOf(
                    BatchChunkCompletion(chunks[5].id, "⟦1⟧\nT5a", 50L, 60L, 1100L),
                    BatchChunkCompletion(chunks[5].id, "⟦1⟧\nT5b", 55L, 65L, 1101L),
                ),
                failed = emptyList(),
                updatedAt = 1101L,
            )
            assertMatchesSyncJobProgress(dao, jobId)

            // 3. Live completion via markChunkCompletedAndGetJob (PENDING -> COMPLETED)
            val jobAfterLive = dao.markChunkCompletedAndGetJob(
                jobId = jobId,
                chunkId = chunks[6].id,
                translatedText = "⟦1⟧\nT6",
                inputTokens = 110L,
                outputTokens = 130L,
                updatedAt = 1200L,
            )
            assertNotNull(jobAfterLive)
            assertEquals(5, jobAfterLive!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)

            // 4. Re-completing an already COMPLETED chunk with different token counts
            dao.markChunkCompletedAndSyncJob(
                jobId = jobId,
                chunkId = chunks[6].id,
                translatedText = "⟦1⟧\nT6_v2",
                inputTokens = 200L,
                outputTokens = 90L,
                updatedAt = 1300L,
            )
            assertEquals(5, dao.jobById(jobId)!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)

            // 5. Editing a PENDING chunk -> COMPLETED via saveEditedChunkAndSyncJob
            dao.saveEditedChunkAndSyncJob(jobId, chunks[7].id, "⟦1⟧\nEdited pending", 1400L)
            assertEquals(6, dao.jobById(jobId)!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)

            // 6. Editing a FAILED chunk -> COMPLETED via saveEditedChunkAndSyncJob
            dao.saveEditedChunkAndSyncJob(jobId, chunks[2].id, "⟦1⟧\nEdited failed", 1500L)
            assertEquals(7, dao.jobById(jobId)!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)

            // 7. Re-editing an already COMPLETED chunk -> blockDone must not increment
            dao.saveEditedChunkAndSyncJob(jobId, chunks[0].id, "⟦1⟧\nRe-edited completed", 1600L)
            assertEquals(7, dao.jobById(jobId)!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)

            // 8. Startup reconciliation fixes drifted job counters before deltas run
            dao.markChunkInProgress(chunks[8].id, 1700L)
            dao.applyJobProgressDelta(jobId, deltaDone = 5, deltaInputTokens = 1000L, deltaOutputTokens = 1000L, updatedAt = 1700L)
            dao.reconcileInProgressAndSyncJob(jobId, 1800L)
            assertEquals(ChunkStatus.PENDING, dao.chunkById(chunks[8].id)?.status)
            assertMatchesSyncJobProgress(dao, jobId)
        } finally {
            db.close()
        }
    }

    @Test
    fun batchCommitRollsBackEntireBatchOnFailure() = runBlocking {
        val db = openInMemoryDb()
        try {
            val dao = db.translations()
            val jobId = createJob(db, chunkCount = 5)
            val chunks = dao.chunksForJob(jobId)

            var caught = false
            try {
                db.withTransaction {
                    dao.applyBatchResultsAndSyncJob(
                        jobId = jobId,
                        completed = chunks.map {
                            BatchChunkCompletion(it.id, "⟦1⟧\nTranslated", 10L, 20L, 2000L)
                        },
                        failed = emptyList(),
                        updatedAt = 2000L,
                    )
                    error("Simulated crash before commit")
                }
            } catch (_: IllegalStateException) {
                caught = true
            }

            assertTrue(caught)
            val jobAfterRollback = requireNotNull(dao.jobById(jobId))
            assertEquals(0, jobAfterRollback.blockDone)
            assertEquals(0L, jobAfterRollback.inputTokens)
            assertEquals(0L, jobAfterRollback.outputTokens)
            assertEquals(5, dao.countChunksByStatus(jobId, ChunkStatus.PENDING))
        } finally {
            db.close()
        }
    }

    @Test
    fun batchIngestionTriggersAtMostOneObserverEmission() = runBlocking {
        val db = openInMemoryDb()
        try {
            val dao = db.translations()
            val chunkCount = 200
            val jobId = createJob(db, chunkCount = chunkCount)
            val chunks = dao.chunksForJob(jobId)

            val chunkEmissions = AtomicInteger(0)
            val jobEmissions = AtomicInteger(0)

            val chunksCollector = launch(Dispatchers.IO) {
                dao.observeChunksForJob(jobId).collect {
                    chunkEmissions.incrementAndGet()
                }
            }
            val jobCollector = launch(Dispatchers.IO) {
                dao.observeJobById(jobId).collect {
                    jobEmissions.incrementAndGet()
                }
            }

            // Wait for initial snapshots
            var waited = 0
            while ((chunkEmissions.get() < 1 || jobEmissions.get() < 1) && waited < 2000) {
                delay(10)
                waited += 10
            }
            val initialChunkEmissions = chunkEmissions.get()
            val initialJobEmissions = jobEmissions.get()
            assertTrue("Expected initial chunks emission", initialChunkEmissions >= 1)
            assertTrue("Expected initial job emission", initialJobEmissions >= 1)

            val completed = chunks.map { c ->
                BatchChunkCompletion(
                    chunkId = c.id,
                    translatedText = "⟦1⟧\nTraduzido ${c.chunkIndex}",
                    inputTokens = 10L,
                    outputTokens = 15L,
                    updatedAt = 3000L,
                )
            }
            val summary = dao.applyBatchResultsAndSyncJob(
                jobId = jobId,
                completed = completed,
                failed = emptyList(),
                updatedAt = 3000L,
            )
            assertEquals(chunkCount, summary.totalChunks)
            assertEquals(0, summary.pendingChunks)
            assertEquals(0, summary.failedChunks)

            // Allow Room invalidation tracker to deliver post-commit notifications
            delay(250)

            val postCommitChunkEmissions = chunkEmissions.get() - initialChunkEmissions
            val postCommitJobEmissions = jobEmissions.get() - initialJobEmissions

            chunksCollector.cancel()
            jobCollector.cancel()

            assertTrue(
                "Expected at most 1 chunks observer emission after 200-chunk batch commit, got $postCommitChunkEmissions",
                postCommitChunkEmissions in 1..1,
            )
            assertTrue(
                "Expected at most 1 job observer emission after 200-chunk batch commit, got $postCommitJobEmissions",
                postCommitJobEmissions in 1..1,
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun liveChunkCompletionUsesPrimaryKeyLookupsOnly() = runBlocking {
        val capturedSql = CopyOnWriteArrayList<String>()
        val recording = AtomicInteger(0)
        val db = openInMemoryDb(
            queryCallback = RoomDatabase.QueryCallback { sqlQuery, _ ->
                if (recording.get() == 1) {
                    capturedSql.add(sqlQuery)
                }
            }
        )
        try {
            val dao = db.translations()
            val jobId = createJob(db, chunkCount = 500)
            val chunks = dao.chunksForJob(jobId)
            val targetChunk = chunks[250]

            // 1. Verify EXPLAIN QUERY PLAN for all O(1) statements used in live completion & edit
            val sqliteDb = db.openHelper.writableDatabase
            val plans = listOf(
                "SELECT jobId, status, inputTokens, outputTokens FROM TranslationChunk WHERE id = ${targetChunk.id}",
                "UPDATE TranslationChunk SET status = 'COMPLETED', translatedText = 'x', inputTokens = 10, outputTokens = 20, updatedAt = 1 WHERE id = ${targetChunk.id}",
                "UPDATE TranslationJob SET blockDone = blockDone + 1, inputTokens = inputTokens + 10, outputTokens = outputTokens + 20, updatedAt = 1 WHERE id = $jobId",
                "UPDATE TranslationChunk SET status = 'COMPLETED', translatedText = 'y', errorMessage = NULL, updatedAt = 2 WHERE id = ${targetChunk.id}",
            )
            for (sql in plans) {
                val details = mutableListOf<String>()
                sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
                    while (cursor.moveToNext()) {
                        details.add(cursor.getString(3))
                    }
                }
                val combined = details.joinToString(" | ")
                assertTrue(
                    "Expected INTEGER PRIMARY KEY lookup for [$sql], got: $combined",
                    combined.contains("INTEGER PRIMARY KEY", ignoreCase = true),
                )
                assertFalse(
                    "Unexpected jobId scan in plan for [$sql]: $combined",
                    combined.contains("index_TranslationChunk_jobId", ignoreCase = true) ||
                        combined.contains("SCAN TranslationChunk", ignoreCase = true),
                )
            }

            // 2. Hook SQL executed during markChunkCompletedAndSyncJob and saveEditedChunkAndSyncJob
            capturedSql.clear()
            recording.set(1)
            dao.markChunkCompletedAndSyncJob(
                jobId = jobId,
                chunkId = targetChunk.id,
                translatedText = "⟦1⟧\nLive chunk",
                inputTokens = 100L,
                outputTokens = 150L,
                updatedAt = 4000L,
            )
            dao.saveEditedChunkAndSyncJob(
                jobId = jobId,
                chunkId = chunks[251].id,
                translatedText = "⟦1⟧\nEdited chunk",
                updatedAt = 4100L,
            )
            recording.set(0)

            assertTrue("Expected SQL statements to be captured", capturedSql.isNotEmpty())
            for (sql in capturedSql) {
                val normalized = sql.uppercase()
                assertFalse("Live completion/edit must not run SUM() aggregate: $sql", normalized.contains("SUM("))
                assertFalse("Live completion/edit must not run COUNT() aggregate: $sql", normalized.contains("COUNT("))
                assertFalse(
                    "Live completion/edit must not query TranslationChunk by jobId: $sql",
                    normalized.contains("FROM TRANSLATIONCHUNK") && normalized.contains("WHERE JOBID"),
                )
            }
        } finally {
            db.close()
        }
    }
}
