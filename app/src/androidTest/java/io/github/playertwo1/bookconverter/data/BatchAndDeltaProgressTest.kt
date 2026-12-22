package io.github.playertwo1.bookconverter.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.provider.BatchItemResult
import io.github.playertwo1.bookconverter.core.provider.Provider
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
import org.junit.Assert.assertNull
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
            provider = Provider.OPENAI.name,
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

    @Test
    fun resumeJobAtomicallyResetsFailedChunksPreservesCompletedAndAttemptCount() = runBlocking {
        val db = openInMemoryDb()
        try {
            val dao = db.translations()
            val jobId = createJob(db, chunkCount = 3)
            val otherJobId = createJob(db, chunkCount = 1)
            val chunks = dao.chunksForJob(jobId)
            val otherChunks = dao.chunksForJob(otherJobId)

            dao.markChunkCompletedAndSyncJob(jobId, chunks[0].id, "⟦1⟧\nT0", 100L, 120L, 1000L)
            dao.markChunkFailed(chunks[1].id, attemptCount = 3, errorMessage = "Server 500", updatedAt = 1100L)
            dao.markChunkCompletedAndSyncJob(jobId, chunks[2].id, "⟦1⟧\nT2", 80L, 90L, 1200L)
            dao.markChunkFailed(otherChunks[0].id, attemptCount = 2, errorMessage = "Other job error", updatedAt = 1200L)

            dao.updateJobBudget(jobId, 5000L, 1250L)
            dao.updateJobBatchId(jobId, "batch_keep_me", JobStatus.WAITING_BATCH, 1260L)
            dao.updateJobStatus(jobId, JobStatus.FAILED, "Falha no provedor", 1300L)

            dao.resumeJob(jobId = jobId, clearBudget = false, updatedAt = 2000L)

            val resumedJob = requireNotNull(dao.jobById(jobId))
            assertEquals(JobStatus.QUEUED, resumedJob.status)
            assertNull(resumedJob.failureReason)
            assertEquals(5000L, resumedJob.tokenBudget)
            assertEquals("batch_keep_me", resumedJob.remoteBatchId)

            val chunk0 = requireNotNull(dao.chunkById(chunks[0].id))
            val chunk1 = requireNotNull(dao.chunkById(chunks[1].id))
            val chunk2 = requireNotNull(dao.chunkById(chunks[2].id))
            assertEquals(ChunkStatus.COMPLETED, chunk0.status)
            assertEquals("⟦1⟧\nT0", chunk0.translatedText)
            assertEquals(100L, chunk0.inputTokens)
            assertEquals(120L, chunk0.outputTokens)

            assertEquals(ChunkStatus.PENDING, chunk1.status)
            assertNull(chunk1.errorMessage)
            assertEquals(3, chunk1.attemptCount)

            assertEquals(ChunkStatus.COMPLETED, chunk2.status)
            assertEquals("⟦1⟧\nT2", chunk2.translatedText)
            assertEquals(80L, chunk2.inputTokens)
            assertEquals(90L, chunk2.outputTokens)

            assertMatchesSyncJobProgress(dao, jobId)
            assertEquals(0, dao.countChunksByStatus(jobId, ChunkStatus.FAILED))

            // Other job's failed chunk must remain untouched.
            val otherChunk = requireNotNull(dao.chunkById(otherChunks[0].id))
            assertEquals(ChunkStatus.FAILED, otherChunk.status)
            assertEquals("Other job error", otherChunk.errorMessage)

            // Resuming with clearBudget = true clears tokenBudget.
            dao.updateJobStatus(jobId, JobStatus.PAUSED_BUDGET, "Teto atingido", 2500L)
            dao.resumeJob(jobId = jobId, clearBudget = true, updatedAt = 3000L)
            val clearedBudgetJob = requireNotNull(dao.jobById(jobId))
            assertEquals(JobStatus.QUEUED, clearedBudgetJob.status)
            assertNull(clearedBudgetJob.failureReason)
            assertNull(clearedBudgetJob.tokenBudget)
        } finally {
            db.close()
        }
    }

    @Test
    fun clearJobBatchIdAndUpdateStatusAtomicallyClearsRemoteBatchId() = runBlocking {
        val db = openInMemoryDb()
        try {
            val dao = db.translations()
            val jobId = createJob(db, chunkCount = 2)

            dao.updateJobBatchId(jobId, "batch_expired_123", JobStatus.WAITING_BATCH, 1000L)
            assertEquals("batch_expired_123", dao.jobById(jobId)?.remoteBatchId)

            dao.clearJobBatchIdAndUpdateStatus(
                jobId = jobId,
                status = JobStatus.FAILED,
                failureReason = "Lote Batch expirado pelo provedor.",
                updatedAt = 2000L,
            )

            val updated = requireNotNull(dao.jobById(jobId))
            assertNull(updated.remoteBatchId)
            assertEquals(JobStatus.FAILED, updated.status)
            assertEquals("Lote Batch expirado pelo provedor.", updated.failureReason)
        } finally {
            db.close()
        }
    }

    @Test
    fun partialEditKeepsPendingOrFailedStatusAndPreservesEditsOnResume() = runBlocking {
        val db = openInMemoryDb()
        try {
            val dao = db.translations()
            val bookId = insertBook(db)
            val now = 1000L
            val chunksToInsert = (0 until 3).map { i ->
                TranslationChunk(
                    chunkIndex = i,
                    spineIndex = 0,
                    startBlockIndex = i * 3,
                    endBlockIndex = i * 3 + 2,
                    blockCount = 3,
                    sourceText = EpubExporter.encodeEditedBlocks(
                        listOf("S$i-1", "S$i-2", "S$i-3"),
                    ),
                    updatedAt = now,
                )
            }
            val jobId = dao.createJobWithChunks(
                TranslationJob(
                    bookId = bookId,
                    status = JobStatus.RUNNING,
                    provider = Provider.OPENAI.name,
                    modelId = "gpt-4o",
                    blockTotal = 3,
                    createdAt = now,
                    updatedAt = now,
                ),
                chunksToInsert,
            )
            val chunks = dao.chunksForJob(jobId)

            // 1. Partial edit on PENDING chunk 0 keeps PENDING, blockDone=0, and remains eligible for nextPendingChunk
            val partialChunk0 = EpubExporter.encodeEditedBlocks(listOf("Manual 0-1", "", ""))
            dao.saveEditedChunkAndSyncJob(
                jobId = jobId,
                chunkId = chunks[0].id,
                translatedText = partialChunk0,
                updatedAt = 1100L,
                markCompleted = false,
            )
            val chunk0AfterPartial = requireNotNull(dao.chunkById(chunks[0].id))
            assertEquals(ChunkStatus.PENDING, chunk0AfterPartial.status)
            assertEquals(partialChunk0, chunk0AfterPartial.translatedText)
            assertEquals(0, dao.jobById(jobId)!!.blockDone)
            assertEquals(chunks[0].id, dao.nextPendingChunk(jobId)?.id)
            assertMatchesSyncJobProgress(dao, jobId)

            // 2. Partial edit on FAILED chunk 1 keeps FAILED, preserves errorMessage, and keeps blockDone=0
            dao.markChunkFailed(chunks[1].id, attemptCount = 1, errorMessage = "Timeout", updatedAt = 1200L)
            val partialChunk1 = EpubExporter.encodeEditedBlocks(listOf("", "Manual 1-2", ""))
            dao.saveEditedChunkAndSyncJob(
                jobId = jobId,
                chunkId = chunks[1].id,
                translatedText = partialChunk1,
                updatedAt = 1300L,
                markCompleted = false,
            )
            val chunk1AfterPartial = requireNotNull(dao.chunkById(chunks[1].id))
            assertEquals(ChunkStatus.FAILED, chunk1AfterPartial.status)
            assertEquals("Timeout", chunk1AfterPartial.errorMessage)
            assertEquals(partialChunk1, chunk1AfterPartial.translatedText)
            assertEquals(0, dao.jobById(jobId)!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)

            // 3. Resumed live completion on chunk 0 preserves manual block 0 and fills blank siblings
            val aiChunk0 = EpubExporter.encodeEditedBlocks(listOf("IA 0-1", "IA 0-2", "IA 0-3"))
            dao.markChunkCompletedAndSyncJob(
                jobId = jobId,
                chunkId = chunks[0].id,
                translatedText = aiChunk0,
                inputTokens = 100L,
                outputTokens = 120L,
                updatedAt = 1400L,
            )
            val chunk0Completed = requireNotNull(dao.chunkById(chunks[0].id))
            assertEquals(ChunkStatus.COMPLETED, chunk0Completed.status)
            assertEquals(
                listOf("Manual 0-1", "IA 0-2", "IA 0-3"),
                EpubExporter.decodeChunkBlocks(chunk0Completed.translatedText, 3),
            )
            assertEquals(1, dao.jobById(jobId)!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)

            // 4. Clearing a block in COMPLETED chunk 0 downgrades to PENDING and decrements blockDone
            val downgradedChunk0 = EpubExporter.encodeEditedBlocks(listOf("Manual 0-1", "", "IA 0-3"))
            dao.saveEditedChunkAndSyncJob(
                jobId = jobId,
                chunkId = chunks[0].id,
                translatedText = downgradedChunk0,
                updatedAt = 1500L,
                markCompleted = false,
            )
            val chunk0Downgraded = requireNotNull(dao.chunkById(chunks[0].id))
            assertEquals(ChunkStatus.PENDING, chunk0Downgraded.status)
            assertEquals(0, dao.jobById(jobId)!!.blockDone)
            assertEquals(chunks[0].id, dao.nextPendingChunk(jobId)?.id)
            assertMatchesSyncJobProgress(dao, jobId)

            // 5. Partial edit on PENDING chunk 2 followed by batch completion preserves manual edit
            val partialChunk2 = EpubExporter.encodeEditedBlocks(listOf("", "", "Manual 2-3"))
            dao.saveEditedChunkAndSyncJob(
                jobId = jobId,
                chunkId = chunks[2].id,
                translatedText = partialChunk2,
                updatedAt = 1600L,
                markCompleted = false,
            )
            dao.applyBatchResultsAndSyncJob(
                jobId = jobId,
                completed = listOf(
                    BatchChunkCompletion(
                        chunkId = chunks[2].id,
                        translatedText = EpubExporter.encodeEditedBlocks(listOf("IA 2-1", "IA 2-2", "IA 2-3")),
                        inputTokens = 50L,
                        outputTokens = 60L,
                        updatedAt = 1700L,
                    )
                ),
                failed = emptyList(),
                updatedAt = 1700L,
            )
            val chunk2Completed = requireNotNull(dao.chunkById(chunks[2].id))
            assertEquals(ChunkStatus.COMPLETED, chunk2Completed.status)
            assertEquals(
                listOf("IA 2-1", "IA 2-2", "Manual 2-3"),
                EpubExporter.decodeChunkBlocks(chunk2Completed.translatedText, 3),
            )
            assertEquals(1, dao.jobById(jobId)!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)
        } finally {
            db.close()
        }
    }

    @Test
    fun windowedBatchCommitHandlesMultiWindowDuplicatesTransitionsEditsAndOver500Ids() = runBlocking {
        val db = openInMemoryDb()
        try {
            val dao = db.translations()
            val bookId = insertBook(db)
            val now = 1000L
            val chunkCount = 550
            val chunksToInsert = (0 until chunkCount).map { i ->
                TranslationChunk(
                    chunkIndex = i,
                    spineIndex = 0,
                    startBlockIndex = i * 2,
                    endBlockIndex = i * 2 + 1,
                    blockCount = 2,
                    sourceText = EpubExporter.encodeEditedBlocks(listOf("S$i-1", "S$i-2")),
                    updatedAt = now,
                )
            }
            val jobId = dao.createJobWithChunks(
                TranslationJob(
                    bookId = bookId,
                    status = JobStatus.RUNNING,
                    provider = Provider.OPENAI.name,
                    modelId = "gpt-4o",
                    blockTotal = chunkCount,
                    createdAt = now,
                    updatedAt = now,
                ),
                chunksToInsert,
            )
            val chunks = dao.chunksForJob(jobId)

            // Pre-seed a manual partial edit on chunk 0
            val partialChunk0 = EpubExporter.encodeEditedBlocks(listOf("Manual 0-1", ""))
            dao.saveEditedChunkAndSyncJob(
                jobId = jobId,
                chunkId = chunks[0].id,
                translatedText = partialChunk0,
                updatedAt = 1050L,
                markCompleted = false,
            )

            // 1. Multi-window commits (first 64 chunks in two 32-chunk windows)
            for (window in chunks.subList(0, 64).chunked(32)) {
                dao.applyBatchResultsWindowAndSyncJob(
                    jobId = jobId,
                    completed = window.map { c ->
                        BatchChunkCompletion(
                            chunkId = c.id,
                            translatedText = EpubExporter.encodeEditedBlocks(listOf("IA ${c.chunkIndex}-1", "IA ${c.chunkIndex}-2")),
                            inputTokens = 20L,
                            outputTokens = 30L,
                            updatedAt = 1100L,
                        )
                    },
                    failed = emptyList(),
                    updatedAt = 1100L,
                )
            }
            // Manual edit on chunk 0 was preserved
            assertEquals(
                listOf("Manual 0-1", "IA 0-2"),
                EpubExporter.decodeChunkBlocks(dao.chunkById(chunks[0].id)?.translatedText, 2),
            )
            assertEquals(64, dao.jobById(jobId)!!.blockDone)
            assertMatchesSyncJobProgress(dao, jobId)

            // 2. Duplicate chunkIds, COMPLETED -> FAILED transition, and failed + completed overlap
            dao.applyBatchResultsWindowAndSyncJob(
                jobId = jobId,
                failed = listOf(
                    // COMPLETED -> FAILED (must decrement blockDone once, even when duplicated)
                    BatchChunkFailure(chunks[1].id, attemptCount = 1, errorMessage = "Err 1", updatedAt = 1200L),
                    BatchChunkFailure(chunks[1].id, attemptCount = 2, errorMessage = "Err 1 dup", updatedAt = 1201L),
                    // Overlap: COMPLETED chunk 2 appears in both failed and completed (net blockDone delta = 0)
                    BatchChunkFailure(chunks[2].id, attemptCount = 1, errorMessage = "Transient", updatedAt = 1200L),
                    // PENDING chunk 64 fails
                    BatchChunkFailure(chunks[64].id, attemptCount = 1, errorMessage = "Fail 64", updatedAt = 1200L),
                ),
                completed = listOf(
                    // Overlap completion for chunk 2 with updated token counts
                    BatchChunkCompletion(
                        chunkId = chunks[2].id,
                        translatedText = EpubExporter.encodeEditedBlocks(listOf("IA 2-1 new", "IA 2-2 new")),
                        inputTokens = 45L,
                        outputTokens = 55L,
                        updatedAt = 1202L,
                    ),
                    // Duplicate completion for PENDING chunk 65 (must increment blockDone once and use final tokens)
                    BatchChunkCompletion(
                        chunkId = chunks[65].id,
                        translatedText = EpubExporter.encodeEditedBlocks(listOf("IA 65-1a", "IA 65-2a")),
                        inputTokens = 10L,
                        outputTokens = 15L,
                        updatedAt = 1202L,
                    ),
                    BatchChunkCompletion(
                        chunkId = chunks[65].id,
                        translatedText = EpubExporter.encodeEditedBlocks(listOf("IA 65-1b", "IA 65-2b")),
                        inputTokens = 25L,
                        outputTokens = 35L,
                        updatedAt = 1203L,
                    ),
                ),
                updatedAt = 1203L,
            )
            assertEquals(ChunkStatus.FAILED, dao.chunkById(chunks[1].id)?.status)
            assertEquals(ChunkStatus.COMPLETED, dao.chunkById(chunks[2].id)?.status)
            assertEquals(ChunkStatus.FAILED, dao.chunkById(chunks[64].id)?.status)
            assertEquals(ChunkStatus.COMPLETED, dao.chunkById(chunks[65].id)?.status)
            assertEquals(64, dao.jobById(jobId)!!.blockDone) // 64 - 1 (chunk1) + 1 (chunk65)
            assertMatchesSyncJobProgress(dao, jobId)

            // 3. Batch exceeding 500 IDs (all 550 chunks in one call -> sliced IN (:chunkIds) lookup)
            dao.applyBatchResultsWindowAndSyncJob(
                jobId = jobId,
                completed = chunks.map { c ->
                    BatchChunkCompletion(
                        chunkId = c.id,
                        translatedText = EpubExporter.encodeEditedBlocks(listOf("Final ${c.chunkIndex}-1", "Final ${c.chunkIndex}-2")),
                        inputTokens = 100L,
                        outputTokens = 120L,
                        updatedAt = 1300L,
                    )
                },
                failed = emptyList(),
                updatedAt = 1300L,
            )
            val summary = dao.batchApplySummary(jobId)
            assertEquals(chunkCount, summary.totalChunks)
            assertEquals(0, summary.pendingChunks)
            assertEquals(0, summary.failedChunks)
            val finalJob = requireNotNull(dao.jobById(jobId))
            assertEquals(chunkCount, finalJob.blockDone)
            assertEquals(chunkCount * 100L, finalJob.inputTokens)
            assertEquals(chunkCount * 120L, finalJob.outputTokens)
            assertMatchesSyncJobProgress(dao, jobId)
        } finally {
            db.close()
        }
    }

    @Test
    fun windowedBatchCommitUsesBatchedSnapshotReadsAndCoveringSummaryIndex() = runBlocking {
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
            val jobId = createJob(db, chunkCount = 100)
            val chunks = dao.chunksForJob(jobId)
            val window = chunks.take(32).map { c ->
                BatchChunkCompletion(c.id, "⟦1⟧\nWindow ${c.chunkIndex}", 50L, 60L, 2000L)
            }

            capturedSql.clear()
            recording.set(1)
            dao.applyBatchResultsWindowAndSyncJob(jobId, window, emptyList(), 2000L)
            recording.set(0)

            assertTrue("Expected SQL statements to be captured", capturedSql.isNotEmpty())
            var batchedSnapshotQueries = 0
            for (sql in capturedSql) {
                val normalized = sql.uppercase()
                assertFalse("Window commit must not run SUM() aggregate: $sql", normalized.contains("SUM("))
                assertFalse("Window commit must not run COUNT() aggregate: $sql", normalized.contains("COUNT("))
                assertFalse(
                    "Window commit must not query TranslationChunk by jobId: $sql",
                    normalized.contains("FROM TRANSLATIONCHUNK") && normalized.contains("WHERE JOBID"),
                )
                if (normalized.contains("FROM TRANSLATIONCHUNK") && normalized.contains("WHERE ID IN (")) {
                    batchedSnapshotQueries++
                }
            }
            assertEquals("Expected 1 batched snapshot query for 32-chunk window", 1, batchedSnapshotQueries)

            // Verify batchApplySummary uses COVERING INDEX index_TranslationChunk_jobId_status
            val sqliteDb = db.openHelper.writableDatabase
            val summarySql = """
                SELECT
                    COUNT(*) AS totalChunks,
                    COALESCE(SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END), 0) AS pendingChunks,
                    COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedChunks
                FROM TranslationChunk
                WHERE jobId = $jobId
            """.trimIndent()
            val details = mutableListOf<String>()
            sqliteDb.query("EXPLAIN QUERY PLAN $summarySql").use { cursor ->
                while (cursor.moveToNext()) {
                    details.add(cursor.getString(3))
                }
            }
            val plan = details.joinToString(" | ")
            assertTrue(
                "Expected covering index index_TranslationChunk_jobId_status for batchApplySummary, got: $plan",
                plan.contains("COVERING INDEX", ignoreCase = true) &&
                    plan.contains("index_TranslationChunk_jobId_status", ignoreCase = true),
            )
        } finally {
            db.close()
        }
    }
}
