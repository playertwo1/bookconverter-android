package io.github.playertwo1.bookconverter.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import kotlinx.coroutines.flow.Flow

data class JobWithBook(
    @Embedded val job: TranslationJob,
    val bookTitle: String,
    val bookAuthor: String?,
) {
    val id: Long get() = job.id
    val bookId: Long get() = job.bookId
    val status: String get() = job.status
    val provider: String get() = job.provider
    val modelId: String get() = job.modelId
    val effort: String? get() = job.effort
    val tokenBudget: Long? get() = job.tokenBudget
    val blockTotal: Int get() = job.blockTotal
    val blockDone: Int get() = job.blockDone
    val inputTokens: Long get() = job.inputTokens
    val outputTokens: Long get() = job.outputTokens
    val failureReason: String? get() = job.failureReason
    val createdAt: Long get() = job.createdAt
    val updatedAt: Long get() = job.updatedAt
    val executionMode: String get() = job.executionMode
    val remoteBatchId: String? get() = job.remoteBatchId
    val moneyBudget: Double? get() = job.moneyBudget
    val budgetCurrency: String? get() = job.budgetCurrency
    val inputPricePerMillion: Double? get() = job.inputPricePerMillion
    val outputPricePerMillion: Double? get() = job.outputPricePerMillion

    val estimatedCost: Double?
        get() {
            val inRate = job.inputPricePerMillion ?: return null
            val outRate = job.outputPricePerMillion ?: return null
            return io.github.playertwo1.bookconverter.core.translate.ModelPricing.validateRate(inRate, outRate)
                ?.costFor(job.inputTokens, job.outputTokens)
        }
}

data class BookTranslationSummary(
    val jobId: Long,
    val bookId: Long,
    val status: String,
    val blockDone: Int,
    val blockTotal: Int,
    val updatedAt: Long,
)

data class ChunkProgressSnapshot(
    val id: Long,
    val jobId: Long,
    val status: String,
    val blockCount: Int,
    val sourceText: String,
    val translatedText: String?,
    val inputTokens: Long,
    val outputTokens: Long,
)

data class ChunkReplaceSnapshot(
    val id: Long,
    val blockCount: Int,
    val translatedText: String?,
    val status: String,
)

data class BulkChunkUpdate(
    val chunkId: Long,
    val translatedText: String?,
    val status: String,
)

private const val SNAPSHOT_BATCH_QUERY_SIZE = 500

private suspend fun loadChunkReplaceSnapshotsByIds(
    dao: TranslationDao,
    jobId: Long,
    chunkIds: Collection<Long>,
): Map<Long, ChunkReplaceSnapshot> {
    if (chunkIds.isEmpty()) return emptyMap()
    val distinctIds = chunkIds.distinct()
    val snapshotsById = HashMap<Long, ChunkReplaceSnapshot>(distinctIds.size)
    for (slice in distinctIds.chunked(SNAPSHOT_BATCH_QUERY_SIZE)) {
        for (snapshot in dao.chunkReplaceSnapshots(jobId, slice)) {
            snapshotsById[snapshot.id] = snapshot
        }
    }
    return snapshotsById
}

internal fun mergePreservingEditedBlocks(
    existingTranslatedText: String?,
    incomingTranslatedText: String,
    blockCount: Int,
): String {
    if (existingTranslatedText.isNullOrBlank()) return incomingTranslatedText
    val count = maxOf(1, blockCount)
    val existingBlocks = EpubExporter.decodeChunkBlocks(existingTranslatedText, count)
        ?: return incomingTranslatedText
    if (existingBlocks.none { it.isNotBlank() }) return incomingTranslatedText
    val incomingBlocks = EpubExporter.decodeChunkBlocks(incomingTranslatedText, count)
        ?: return incomingTranslatedText
    val merged = (0 until count).map { i ->
        existingBlocks.getOrNull(i)?.takeIf { it.isNotBlank() }
            ?: incomingBlocks.getOrNull(i)
            ?: ""
    }
    return EpubExporter.encodeEditedBlocks(merged)
}

data class BatchChunkMeta(
    val id: Long,
    val status: String,
    val blockCount: Int,
    val attemptCount: Int,
    val chunkIndex: Int = 0,
    val spineIndex: Int = -1,
)

data class ChunkSourceWindowRow(
    val id: Long,
    val chunkIndex: Int,
    val spineIndex: Int,
    val sourceText: String,
)

data class BatchChunkCompletion(
    val chunkId: Long,
    val translatedText: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val updatedAt: Long,
)

data class BatchChunkFailure(
    val chunkId: Long,
    val attemptCount: Int,
    val errorMessage: String,
    val updatedAt: Long,
)

data class BatchApplySummary(
    val totalChunks: Int,
    val pendingChunks: Int,
    val failedChunks: Int,
)

private data class BatchWindowDelta(
    val deltaDone: Int,
    val deltaInputTokens: Long,
    val deltaOutputTokens: Long,
    val wroteCacheEntry: Boolean,
    val latestCacheWriteAt: Long,
)

private suspend fun loadChunkProgressSnapshots(
    dao: TranslationDao,
    distinctIds: Set<Long>,
): HashMap<Long, ChunkProgressSnapshot> {
    val snapshotsById = HashMap<Long, ChunkProgressSnapshot>(distinctIds.size)
    for (slice in distinctIds.chunked(SNAPSHOT_BATCH_QUERY_SIZE)) {
        for (snapshot in dao.chunkProgressSnapshots(slice)) {
            snapshotsById[snapshot.id] = snapshot
        }
    }
    return snapshotsById
}

private suspend fun applyBatchWindowFailures(
    dao: TranslationDao,
    jobId: Long,
    failed: List<BatchChunkFailure>,
    snapshotsById: HashMap<Long, ChunkProgressSnapshot>,
): Int {
    var deltaDone = 0
    for (item in failed) {
        dao.markChunkFailed(
            chunkId = item.chunkId,
            attemptCount = item.attemptCount,
            errorMessage = item.errorMessage,
            updatedAt = item.updatedAt,
        )
        val previous = snapshotsById[item.chunkId] ?: continue
        if (previous.jobId == jobId && previous.status == ChunkStatus.COMPLETED) {
            deltaDone -= 1
        }
        snapshotsById[item.chunkId] = previous.copy(status = ChunkStatus.FAILED)
    }
    return deltaDone
}

private suspend fun applyBatchWindowCompletions(
    dao: TranslationDao,
    jobId: Long,
    completed: List<BatchChunkCompletion>,
    updatedAt: Long,
    cacheContext: TranslationCacheContext?,
    snapshotsById: HashMap<Long, ChunkProgressSnapshot>,
    precedingContextByChunkId: Map<Long, String?> = emptyMap(),
): BatchWindowDelta {
    var deltaDone = 0
    var deltaInputTokens = 0L
    var deltaOutputTokens = 0L
    var wroteCacheEntry = false
    var latestCacheWriteAt = updatedAt

    for (item in completed) {
        val previous = snapshotsById[item.chunkId]
        val finalTranslatedText = if (previous != null && previous.status != ChunkStatus.COMPLETED) {
            mergePreservingEditedBlocks(
                existingTranslatedText = previous.translatedText,
                incomingTranslatedText = item.translatedText,
                blockCount = previous.blockCount,
            )
        } else {
            item.translatedText
        }
        dao.updateChunkCompleted(
            chunkId = item.chunkId,
            translatedText = finalTranslatedText,
            inputTokens = item.inputTokens,
            outputTokens = item.outputTokens,
            updatedAt = item.updatedAt,
        )
        if (previous != null) {
            if (previous.jobId == jobId) {
                if (previous.status != ChunkStatus.COMPLETED) {
                    deltaDone += 1
                }
                deltaInputTokens += item.inputTokens - previous.inputTokens
                deltaOutputTokens += item.outputTokens - previous.outputTokens
            }
            if (upsertChunkCacheIfEligible(
                    dao = dao,
                    cacheContext = cacheContext,
                    sourceText = previous.sourceText,
                    translatedText = finalTranslatedText,
                    updatedAt = item.updatedAt,
                    precedingContext = precedingContextByChunkId[item.chunkId],
                )
            ) {
                wroteCacheEntry = true
                latestCacheWriteAt = maxOf(latestCacheWriteAt, item.updatedAt)
            }
            snapshotsById[item.chunkId] = previous.copy(
                status = ChunkStatus.COMPLETED,
                translatedText = finalTranslatedText,
                inputTokens = item.inputTokens,
                outputTokens = item.outputTokens,
            )
        }
    }
    return BatchWindowDelta(deltaDone, deltaInputTokens, deltaOutputTokens, wroteCacheEntry, latestCacheWriteAt)
}

@Dao
interface TranslationDao {

    @Insert
    suspend fun insertJob(job: TranslationJob): Long

    @Insert
    suspend fun insertChunks(chunks: List<TranslationChunk>)

    @Transaction
    suspend fun createJobWithChunks(job: TranslationJob, chunks: List<TranslationChunk>): Long {
        val jobId = insertJob(job)
        val chunksWithJobId = chunks.map { it.copy(jobId = jobId) }
        insertChunks(chunksWithJobId)
        return jobId
    }

    @Query(
        """
        SELECT TranslationJob.*, Book.title AS bookTitle, Book.author AS bookAuthor 
        FROM TranslationJob 
        INNER JOIN Book ON TranslationJob.bookId = Book.id 
        ORDER BY 
            CASE TranslationJob.status
                WHEN '${JobStatus.RUNNING}' THEN 1
                WHEN '${JobStatus.WAITING_BATCH}' THEN 2
                WHEN '${JobStatus.WAITING_NETWORK}' THEN 3
                WHEN '${JobStatus.WAITING_RATE_LIMIT}' THEN 4
                WHEN '${JobStatus.PAUSED_BUDGET}' THEN 5
                WHEN '${JobStatus.QUEUED}' THEN 6
                WHEN '${JobStatus.PAUSED}' THEN 7
                WHEN '${JobStatus.FAILED}' THEN 8
                WHEN '${JobStatus.CANCELLED}' THEN 9
                WHEN '${JobStatus.COMPLETED}' THEN 10
                ELSE 11
            END,
            TranslationJob.createdAt ASC
        """,
    )
    fun observeAllJobsWithBook(): Flow<List<JobWithBook>>

    @Query("SELECT * FROM TranslationJob WHERE id = :jobId")
    suspend fun jobById(jobId: Long): TranslationJob?

    @Query("SELECT * FROM TranslationJob WHERE id = :jobId")
    fun observeJobById(jobId: Long): Flow<TranslationJob?>

    @Query(
        """
        SELECT * FROM TranslationJob 
        WHERE status IN (
            '${JobStatus.RUNNING}',
            '${JobStatus.WAITING_BATCH}',
            '${JobStatus.WAITING_NETWORK}',
            '${JobStatus.WAITING_RATE_LIMIT}',
            '${JobStatus.QUEUED}'
        )
        ORDER BY 
            CASE status
                WHEN '${JobStatus.RUNNING}' THEN 1
                WHEN '${JobStatus.WAITING_BATCH}' THEN 2
                WHEN '${JobStatus.WAITING_NETWORK}' THEN 3
                WHEN '${JobStatus.WAITING_RATE_LIMIT}' THEN 4
                WHEN '${JobStatus.QUEUED}' THEN 5
                ELSE 6
            END,
            createdAt ASC
        LIMIT 1
        """,
    )
    suspend fun nextRunnableJob(): TranslationJob?

    @Query(
        """
        SELECT * FROM TranslationJob 
        WHERE status IN (
            '${JobStatus.RUNNING}',
            '${JobStatus.WAITING_BATCH}',
            '${JobStatus.WAITING_NETWORK}',
            '${JobStatus.WAITING_RATE_LIMIT}',
            '${JobStatus.QUEUED}'
        )
        AND id NOT IN (:excludedIds)
        ORDER BY 
            CASE status
                WHEN '${JobStatus.RUNNING}' THEN 1
                WHEN '${JobStatus.WAITING_BATCH}' THEN 2
                WHEN '${JobStatus.WAITING_NETWORK}' THEN 3
                WHEN '${JobStatus.WAITING_RATE_LIMIT}' THEN 4
                WHEN '${JobStatus.QUEUED}' THEN 5
                ELSE 6
            END,
            createdAt ASC
        LIMIT 1
        """,
    )
    suspend fun nextRunnableJobExcludingNonEmpty(excludedIds: Collection<Long>): TranslationJob?

    suspend fun nextRunnableJobExcluding(excludedIds: Collection<Long>): TranslationJob? = if (excludedIds.isEmpty()) nextRunnableJob() else nextRunnableJobExcludingNonEmpty(excludedIds)

    @Query("UPDATE TranslationJob SET status = :status, failureReason = :failureReason, updatedAt = :updatedAt WHERE id = :jobId")
    suspend fun updateJobStatus(jobId: Long, status: String, failureReason: String?, updatedAt: Long)

    @Query("UPDATE TranslationJob SET status = :status, failureReason = :failureReason, updatedAt = :updatedAt WHERE id = :jobId AND status = 'RUNNING'")
    suspend fun updateStatusIfRunning(jobId: Long, status: String, failureReason: String?, updatedAt: Long)

    @Query("UPDATE TranslationJob SET remoteBatchId = :remoteBatchId, status = :status, updatedAt = :updatedAt WHERE id = :jobId")
    suspend fun updateJobBatchId(jobId: Long, remoteBatchId: String?, status: String, updatedAt: Long)

    @Query("UPDATE TranslationJob SET remoteBatchId = NULL, status = :status, failureReason = :failureReason, updatedAt = :updatedAt WHERE id = :jobId")
    suspend fun clearJobBatchIdAndUpdateStatus(jobId: Long, status: String, failureReason: String?, updatedAt: Long)

    @Query("UPDATE TranslationJob SET effort = :effort, updatedAt = :updatedAt WHERE id = :jobId")
    suspend fun updateJobEffort(jobId: Long, effort: String?, updatedAt: Long)

    @Query("UPDATE TranslationJob SET tokenBudget = :tokenBudget, updatedAt = :updatedAt WHERE id = :jobId")
    suspend fun updateJobBudget(jobId: Long, tokenBudget: Long?, updatedAt: Long)

    @Query("UPDATE TranslationJob SET moneyBudget = :moneyBudget, updatedAt = :updatedAt WHERE id = :jobId")
    suspend fun updateJobMoneyBudget(jobId: Long, moneyBudget: Double?, updatedAt: Long)

    @Query("DELETE FROM TranslationJob WHERE id = :jobId")
    suspend fun deleteJob(jobId: Long)

    @Query(
        """
        UPDATE TranslationJob
        SET status = '${JobStatus.CANCELLED}',
            failureReason = NULL,
            updatedAt = :updatedAt
        WHERE bookId = :bookId
          AND status IN (
              '${JobStatus.RUNNING}',
              '${JobStatus.WAITING_BATCH}',
              '${JobStatus.WAITING_NETWORK}',
              '${JobStatus.WAITING_RATE_LIMIT}',
              '${JobStatus.QUEUED}',
              '${JobStatus.PAUSED}',
              '${JobStatus.PAUSED_BUDGET}'
          )
        """,
    )
    suspend fun cancelActiveJobsForBook(bookId: Long, updatedAt: Long): Int

    @Query("UPDATE TranslationChunk SET status = 'PENDING', updatedAt = :updatedAt WHERE jobId = :jobId AND status = 'IN_PROGRESS'")
    suspend fun reconcileInProgress(jobId: Long, updatedAt: Long)

    @Transaction
    suspend fun reconcileInProgressAndSyncJob(jobId: Long, updatedAt: Long) {
        reconcileInProgress(jobId, updatedAt)
        syncJobProgress(jobId, updatedAt)
    }

    @Query("UPDATE TranslationChunk SET status = 'PENDING', updatedAt = :updatedAt WHERE status = 'IN_PROGRESS'")
    suspend fun reconcileAllInProgress(updatedAt: Long)

    @Query("SELECT * FROM TranslationChunk WHERE jobId = :jobId AND status = 'PENDING' ORDER BY chunkIndex ASC LIMIT 1")
    suspend fun nextPendingChunk(jobId: Long): TranslationChunk?

    @Query("UPDATE TranslationChunk SET status = 'IN_PROGRESS', updatedAt = :updatedAt WHERE id = :chunkId")
    suspend fun markChunkInProgress(chunkId: Long, updatedAt: Long)

    @Query("UPDATE TranslationChunk SET status = 'PENDING', updatedAt = :updatedAt WHERE id = :chunkId")
    suspend fun resetChunkToPending(chunkId: Long, updatedAt: Long)

    @Query("UPDATE TranslationChunk SET status = 'FAILED', attemptCount = :attemptCount, errorMessage = :errorMessage, updatedAt = :updatedAt WHERE id = :chunkId")
    suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String?, updatedAt: Long)

    @Query("UPDATE TranslationChunk SET status = 'PENDING', errorMessage = NULL, updatedAt = :updatedAt WHERE jobId = :jobId AND status = 'FAILED'")
    suspend fun resetFailedChunksToPending(jobId: Long, updatedAt: Long)

    @Transaction
    suspend fun resumeJob(
        jobId: Long,
        clearBudget: Boolean,
        updatedAt: Long,
        retryFailed: Boolean = false,
    ) {
        if (retryFailed || countChunksByStatus(jobId, ChunkStatus.PENDING) == 0) {
            resetFailedChunksToPending(jobId, updatedAt)
        }
        if (clearBudget) {
            updateJobBudget(jobId, null, updatedAt)
            updateJobMoneyBudget(jobId, null, updatedAt)
        }
        updateJobStatus(jobId, JobStatus.QUEUED, null, updatedAt)
    }

    @Transaction
    suspend fun resumeJobWithBudget(
        jobId: Long,
        newBudget: Long,
        updatedAt: Long,
        retryFailed: Boolean = false,
    ) {
        if (retryFailed || countChunksByStatus(jobId, ChunkStatus.PENDING) == 0) {
            resetFailedChunksToPending(jobId, updatedAt)
        }
        updateJobBudget(jobId, newBudget, updatedAt)
        updateJobStatus(jobId, JobStatus.QUEUED, null, updatedAt)
    }

    @Transaction
    suspend fun resumeJobWithMoneyBudget(
        jobId: Long,
        newMoneyBudget: Double,
        updatedAt: Long,
        retryFailed: Boolean = false,
    ) {
        if (retryFailed || countChunksByStatus(jobId, ChunkStatus.PENDING) == 0) {
            resetFailedChunksToPending(jobId, updatedAt)
        }
        updateJobMoneyBudget(jobId, newMoneyBudget, updatedAt)
        updateJobStatus(jobId, JobStatus.QUEUED, null, updatedAt)
    }

    @Query(
        """
        UPDATE TranslationChunk 
        SET status = 'COMPLETED', 
            translatedText = :translatedText, 
            errorMessage = NULL,
            inputTokens = :inputTokens, 
            outputTokens = :outputTokens, 
            updatedAt = :updatedAt 
        WHERE id = :chunkId
    """,
    )
    suspend fun updateChunkCompleted(
        chunkId: Long,
        translatedText: String,
        inputTokens: Long,
        outputTokens: Long,
        updatedAt: Long,
    )

    @Query("SELECT id, jobId, status, blockCount, sourceText, translatedText, inputTokens, outputTokens FROM TranslationChunk WHERE id = :chunkId")
    suspend fun chunkProgressSnapshot(chunkId: Long): ChunkProgressSnapshot?

    @Query("SELECT id, jobId, status, blockCount, sourceText, translatedText, inputTokens, outputTokens FROM TranslationChunk WHERE id IN (:chunkIds)")
    suspend fun chunkProgressSnapshots(chunkIds: List<Long>): List<ChunkProgressSnapshot>

    @Query("SELECT id, blockCount, translatedText, status FROM TranslationChunk WHERE jobId = :jobId AND id IN (:chunkIds)")
    suspend fun chunkReplaceSnapshots(jobId: Long, chunkIds: List<Long>): List<ChunkReplaceSnapshot>

    suspend fun chunkReplaceSnapshotsByIds(
        jobId: Long,
        chunkIds: Collection<Long>,
    ): Map<Long, ChunkReplaceSnapshot> = loadChunkReplaceSnapshotsByIds(this, jobId, chunkIds)

    @Query(
        """
        SELECT
            COUNT(*) AS totalChunks,
            COALESCE(SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END), 0) AS pendingChunks,
            COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedChunks
        FROM TranslationChunk
        WHERE jobId = :jobId
        """,
    )
    suspend fun batchApplySummary(jobId: Long): BatchApplySummary

    @Query(
        """
        UPDATE TranslationJob
        SET blockDone = blockDone + :deltaDone,
            inputTokens = inputTokens + :deltaInputTokens,
            outputTokens = outputTokens + :deltaOutputTokens,
            updatedAt = :updatedAt
        WHERE id = :jobId
    """,
    )
    suspend fun applyJobProgressDelta(
        jobId: Long,
        deltaDone: Int,
        deltaInputTokens: Long,
        deltaOutputTokens: Long,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE TranslationJob 
        SET blockDone = (SELECT COUNT(*) FROM TranslationChunk WHERE jobId = :jobId AND status = 'COMPLETED'),
            inputTokens = (SELECT COALESCE(SUM(inputTokens), 0) FROM TranslationChunk WHERE jobId = :jobId),
            outputTokens = (SELECT COALESCE(SUM(outputTokens), 0) FROM TranslationChunk WHERE jobId = :jobId),
            updatedAt = :updatedAt 
        WHERE id = :jobId
    """,
    )
    suspend fun syncJobProgress(jobId: Long, updatedAt: Long)

    @Query("SELECT id, chunkIndex, spineIndex, sourceText FROM TranslationChunk WHERE jobId = :jobId ORDER BY chunkIndex ASC")
    suspend fun chunkSourceWindowRowsForJob(jobId: Long): List<ChunkSourceWindowRow>

    @Query(
        """
        SELECT id, chunkIndex, spineIndex, sourceText
        FROM TranslationChunk
        WHERE jobId = :jobId AND chunkIndex < :beforeChunkIndex
        ORDER BY chunkIndex DESC
        LIMIT :limit
        """,
    )
    suspend fun precedingChunkSourceWindowRows(
        jobId: Long,
        beforeChunkIndex: Int,
        limit: Int,
    ): List<ChunkSourceWindowRow>

    @Transaction
    suspend fun markChunkCompletedAndSyncJob(
        jobId: Long,
        chunkId: Long,
        translatedText: String,
        inputTokens: Long,
        outputTokens: Long,
        updatedAt: Long,
        cacheContext: TranslationCacheContext? = null,
        precedingContext: String? = null,
    ) {
        val previous = chunkProgressSnapshot(chunkId) ?: return
        val finalTranslatedText = if (previous.status != ChunkStatus.COMPLETED) {
            mergePreservingEditedBlocks(
                existingTranslatedText = previous.translatedText,
                incomingTranslatedText = translatedText,
                blockCount = previous.blockCount,
            )
        } else {
            translatedText
        }
        updateChunkCompleted(chunkId, finalTranslatedText, inputTokens, outputTokens, updatedAt)
        val deltaDone = if (previous.status == ChunkStatus.COMPLETED) 0 else 1
        val deltaInputTokens = inputTokens - previous.inputTokens
        val deltaOutputTokens = outputTokens - previous.outputTokens
        applyJobProgressDelta(
            jobId = previous.jobId,
            deltaDone = deltaDone,
            deltaInputTokens = deltaInputTokens,
            deltaOutputTokens = deltaOutputTokens,
            updatedAt = updatedAt,
        )
        if (upsertChunkCacheIfEligible(
                dao = this,
                cacheContext = cacheContext,
                sourceText = previous.sourceText,
                translatedText = finalTranslatedText,
                updatedAt = updatedAt,
                precedingContext = precedingContext,
            ) &&
            TranslationCacheEvictionCadence.shouldPruneAfterSingleWrite()
        ) {
            pruneCache(now = updatedAt)
        }
    }

    @Transaction
    suspend fun markChunkCompletedAndGetJob(
        jobId: Long,
        chunkId: Long,
        translatedText: String,
        inputTokens: Long,
        outputTokens: Long,
        updatedAt: Long,
        cacheContext: TranslationCacheContext? = null,
        precedingContext: String? = null,
    ): TranslationJob? {
        markChunkCompletedAndSyncJob(
            jobId = jobId,
            chunkId = chunkId,
            translatedText = translatedText,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            updatedAt = updatedAt,
            cacheContext = cacheContext,
            precedingContext = precedingContext,
        )
        return jobById(jobId)
    }

    @Transaction
    suspend fun applyBatchResultsWindowAndSyncJob(
        jobId: Long,
        completed: List<BatchChunkCompletion>,
        failed: List<BatchChunkFailure>,
        updatedAt: Long,
        cacheContext: TranslationCacheContext? = null,
        pruneCacheOnCommit: Boolean = true,
        precedingContextByChunkId: Map<Long, String?> = emptyMap(),
    ) = applyBatchResultsWindowAndSyncJobImpl(
        jobId = jobId,
        completed = completed,
        failed = failed,
        updatedAt = updatedAt,
        cacheContext = cacheContext,
        pruneCacheOnCommit = pruneCacheOnCommit,
        precedingContextByChunkId = precedingContextByChunkId,
    )

    @Transaction
    suspend fun applyBatchResultsAndSyncJob(
        jobId: Long,
        completed: List<BatchChunkCompletion>,
        failed: List<BatchChunkFailure>,
        updatedAt: Long,
        cacheContext: TranslationCacheContext? = null,
        precedingContextByChunkId: Map<Long, String?> = emptyMap(),
    ): BatchApplySummary {
        applyBatchResultsWindowAndSyncJob(
            jobId = jobId,
            completed = completed,
            failed = failed,
            updatedAt = updatedAt,
            cacheContext = cacheContext,
            precedingContextByChunkId = precedingContextByChunkId,
        )
        return batchApplySummary(jobId)
    }

    @Query(
        """
        UPDATE TranslationChunk 
        SET status = 'COMPLETED', 
            translatedText = :translatedText, 
            errorMessage = NULL, 
            updatedAt = :updatedAt 
        WHERE id = :chunkId
    """,
    )
    suspend fun updateChunkEdited(
        chunkId: Long,
        translatedText: String?,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE TranslationChunk
        SET status = :status,
            translatedText = :translatedText,
            updatedAt = :updatedAt
        WHERE id = :chunkId
    """,
    )
    suspend fun updateChunkPartialEdit(
        chunkId: Long,
        status: String,
        translatedText: String?,
        updatedAt: Long,
    )

    @Transaction
    suspend fun saveEditedChunkAndSyncJob(
        jobId: Long,
        chunkId: Long,
        translatedText: String?,
        updatedAt: Long,
        markCompleted: Boolean = true,
        cacheContext: TranslationCacheContext? = null,
        precedingContext: String? = null,
    ) = saveEditedChunkAndSyncJobImpl(
        dao = this,
        chunkId = chunkId,
        translatedText = translatedText,
        updatedAt = updatedAt,
        markCompleted = markCompleted,
        cacheContext = cacheContext,
        precedingContext = precedingContext,
    )

    @Transaction
    suspend fun applyBulkChunkUpdatesAndSyncJob(
        jobId: Long,
        updates: List<BulkChunkUpdate>,
        updatedAt: Long,
        cacheContext: TranslationCacheContext? = null,
        precedingContextByChunkId: Map<Long, String?> = emptyMap(),
    ) = applyBulkChunkUpdatesAndSyncJobImpl(
        dao = this,
        jobId = jobId,
        updates = updates,
        updatedAt = updatedAt,
        cacheContext = cacheContext,
        precedingContextByChunkId = precedingContextByChunkId,
    )

    @Query(
        """
        INSERT INTO TranslationCacheEntry (
            cacheKey, bookId, sourceTextHash, contextFingerprint, translatedText, updatedAt, byteSize
        ) VALUES (
            :cacheKey, :bookId, :sourceTextHash, :contextFingerprint, :translatedText, :updatedAt, LENGTH(CAST(:translatedText AS BLOB))
        )
        ON CONFLICT(cacheKey) DO UPDATE SET
            bookId = excluded.bookId,
            sourceTextHash = excluded.sourceTextHash,
            contextFingerprint = excluded.contextFingerprint,
            translatedText = excluded.translatedText,
            updatedAt = excluded.updatedAt,
            byteSize = excluded.byteSize
        """,
    )
    suspend fun upsertCacheEntry(
        cacheKey: String,
        bookId: Long,
        sourceTextHash: String,
        contextFingerprint: String,
        translatedText: String,
        updatedAt: Long,
    )

    @Query("SELECT * FROM TranslationCacheEntry WHERE cacheKey IN (:cacheKeys) AND updatedAt >= :minUpdatedAt")
    suspend fun findCacheEntriesByKeys(
        cacheKeys: List<String>,
        minUpdatedAt: Long = 0L,
    ): List<TranslationCacheEntry>

    @Query("UPDATE TranslationCacheEntry SET updatedAt = :updatedAt WHERE cacheKey IN (:cacheKeys)")
    suspend fun touchCacheEntries(cacheKeys: List<String>, updatedAt: Long): Int

    @Query("DELETE FROM TranslationCacheEntry WHERE updatedAt < :minUpdatedAt")
    suspend fun deleteExpiredCacheEntries(minUpdatedAt: Long): Int

    @Query("SELECT COUNT(*) AS entryCount, COALESCE(SUM(byteSize), 0) AS totalBytes FROM TranslationCacheEntry")
    suspend fun cacheStats(): TranslationCacheStats

    @Query("DELETE FROM TranslationCacheEntry WHERE id IN (SELECT id FROM TranslationCacheEntry ORDER BY updatedAt ASC, id ASC LIMIT :limit)")
    suspend fun deleteOldestCacheEntries(limit: Int): Int

    @Query("SELECT id, byteSize FROM TranslationCacheEntry ORDER BY updatedAt ASC, id ASC LIMIT :limit")
    suspend fun oldestCacheEntrySizes(limit: Int): List<CacheEntrySize>

    @Query("DELETE FROM TranslationCacheEntry WHERE id IN (:ids)")
    suspend fun deleteCacheEntriesByIds(ids: List<Long>): Int

    @Transaction
    suspend fun pruneCache(
        now: Long,
        ttlMs: Long = TranslationCachePolicy.DEFAULT_TTL_MS,
        maxEntries: Int = TranslationCachePolicy.DEFAULT_MAX_ENTRIES,
        maxTotalBytes: Long = TranslationCachePolicy.DEFAULT_MAX_TOTAL_BYTES,
    ): Int = pruneTranslationCache(this, now, ttlMs, maxEntries, maxTotalBytes)

    @Query("SELECT COUNT(*) FROM TranslationCacheEntry")
    fun observeCacheEntryCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM TranslationCacheEntry")
    suspend fun countCacheEntries(): Int

    @Query(
        """
        SELECT c.bookId AS bookId, b.title AS bookTitle, COUNT(*) AS entryCount
        FROM TranslationCacheEntry c
        INNER JOIN Book b ON b.id = c.bookId
        GROUP BY c.bookId, b.title
        ORDER BY entryCount DESC, b.title ASC
        """,
    )
    fun observeCachedBooks(): Flow<List<CachedBookSummary>>

    @Query("DELETE FROM TranslationCacheEntry")
    suspend fun clearAllCache(): Int

    @Query("DELETE FROM TranslationCacheEntry WHERE bookId = :bookId")
    suspend fun clearCacheForBook(bookId: Long): Int

    @Query("SELECT COUNT(*) FROM TranslationChunk WHERE jobId = :jobId")
    suspend fun countChunksForJob(jobId: Long): Int

    @Query("SELECT COUNT(*) FROM TranslationChunk WHERE jobId = :jobId AND status = :status")
    suspend fun countChunksByStatus(jobId: Long, status: String): Int

    @Query("SELECT COUNT(*) FROM TranslationChunk WHERE jobId = :jobId AND status = 'COMPLETED'")
    suspend fun countCompletedChunks(jobId: Long): Int

    @Query("SELECT id, status, blockCount, attemptCount, chunkIndex, spineIndex FROM TranslationChunk WHERE jobId = :jobId")
    suspend fun batchChunkMetaForJob(jobId: Long): List<BatchChunkMeta>

    @Query("SELECT * FROM TranslationChunk WHERE jobId = :jobId ORDER BY chunkIndex ASC")
    suspend fun chunksForJob(jobId: Long): List<TranslationChunk>

    @Query("SELECT * FROM TranslationChunk WHERE jobId = :jobId AND status = 'PENDING' ORDER BY chunkIndex ASC")
    suspend fun pendingChunksForJob(jobId: Long): List<TranslationChunk>

    @Query(
        """
        SELECT * FROM TranslationChunk
        WHERE jobId = :jobId AND status = 'PENDING' AND chunkIndex > :afterChunkIndex
        ORDER BY chunkIndex ASC
        LIMIT :limit
        """,
    )
    suspend fun pendingChunksPage(
        jobId: Long,
        afterChunkIndex: Int,
        limit: Int,
    ): List<TranslationChunk>

    @Query("SELECT * FROM TranslationChunk WHERE jobId = :jobId ORDER BY chunkIndex ASC")
    fun observeChunksForJob(jobId: Long): Flow<List<TranslationChunk>>

    @Query("SELECT * FROM TranslationChunk WHERE id = :chunkId")
    suspend fun chunkById(chunkId: Long): TranslationChunk?

    @Query("SELECT * FROM TranslationJob WHERE bookId = :bookId ORDER BY updatedAt DESC")
    fun observeJobsForBook(bookId: Long): Flow<List<TranslationJob>>

    @Query(
        "SELECT id AS jobId, bookId, status, blockDone, blockTotal, updatedAt " +
            "FROM TranslationJob ORDER BY updatedAt DESC",
    )
    fun observeBookTranslationSummaries(): Flow<List<BookTranslationSummary>>
}

private suspend fun TranslationDao.applyBatchResultsWindowAndSyncJobImpl(
    jobId: Long,
    completed: List<BatchChunkCompletion>,
    failed: List<BatchChunkFailure>,
    updatedAt: Long,
    cacheContext: TranslationCacheContext?,
    pruneCacheOnCommit: Boolean,
    precedingContextByChunkId: Map<Long, String?>,
) {
    if (failed.isEmpty() && completed.isEmpty()) return

    val distinctIds = LinkedHashSet<Long>(failed.size + completed.size)
    for (item in failed) distinctIds.add(item.chunkId)
    for (item in completed) distinctIds.add(item.chunkId)

    val snapshotsById = loadChunkProgressSnapshots(this, distinctIds)
    val failedDeltaDone = applyBatchWindowFailures(this, jobId, failed, snapshotsById)
    val completionDelta = applyBatchWindowCompletions(
        dao = this,
        jobId = jobId,
        completed = completed,
        updatedAt = updatedAt,
        cacheContext = cacheContext,
        snapshotsById = snapshotsById,
        precedingContextByChunkId = precedingContextByChunkId,
    )

    applyJobProgressDelta(
        jobId = jobId,
        deltaDone = failedDeltaDone + completionDelta.deltaDone,
        deltaInputTokens = completionDelta.deltaInputTokens,
        deltaOutputTokens = completionDelta.deltaOutputTokens,
        updatedAt = updatedAt,
    )
    if (completionDelta.wroteCacheEntry && pruneCacheOnCommit) {
        pruneCache(now = completionDelta.latestCacheWriteAt)
    }
}

private suspend fun saveEditedChunkAndSyncJobImpl(
    dao: TranslationDao,
    chunkId: Long,
    translatedText: String?,
    updatedAt: Long,
    markCompleted: Boolean,
    cacheContext: TranslationCacheContext?,
    precedingContext: String?,
) {
    val previous = dao.chunkProgressSnapshot(chunkId) ?: return
    val deltaDone = if (markCompleted) {
        dao.updateChunkEdited(chunkId, translatedText, updatedAt)
        if (previous.status == ChunkStatus.COMPLETED) 0 else 1
    } else {
        val nextStatus = if (previous.status == ChunkStatus.COMPLETED) {
            ChunkStatus.PENDING
        } else {
            previous.status
        }
        dao.updateChunkPartialEdit(chunkId, nextStatus, translatedText, updatedAt)
        if (previous.status == ChunkStatus.COMPLETED) -1 else 0
    }
    dao.applyJobProgressDelta(
        jobId = previous.jobId,
        deltaDone = deltaDone,
        deltaInputTokens = 0L,
        deltaOutputTokens = 0L,
        updatedAt = updatedAt,
    )
    if (markCompleted &&
        upsertChunkCacheIfEligible(
            dao = dao,
            cacheContext = cacheContext,
            sourceText = previous.sourceText,
            translatedText = translatedText,
            updatedAt = updatedAt,
            precedingContext = precedingContext,
        ) &&
        TranslationCacheEvictionCadence.shouldPruneAfterSingleWrite()
    ) {
        dao.pruneCache(now = updatedAt)
    }
}

private suspend fun applyBulkChunkUpdatesAndSyncJobImpl(
    dao: TranslationDao,
    jobId: Long,
    updates: List<BulkChunkUpdate>,
    updatedAt: Long,
    cacheContext: TranslationCacheContext?,
    precedingContextByChunkId: Map<Long, String?>,
) {
    if (updates.isEmpty()) return
    val ids = updates.mapTo(LinkedHashSet(updates.size)) { it.chunkId }
    val snapshotsById = loadChunkProgressSnapshots(dao, ids)
    var deltaDone = 0
    var wroteCacheEntry = false
    for (update in updates) {
        val previous = snapshotsById[update.chunkId] ?: continue
        if (update.status == ChunkStatus.COMPLETED) {
            dao.updateChunkEdited(update.chunkId, update.translatedText, updatedAt)
        } else {
            dao.updateChunkPartialEdit(update.chunkId, update.status, update.translatedText, updatedAt)
        }
        if (previous.jobId == jobId) {
            val wasCompleted = previous.status == ChunkStatus.COMPLETED
            val isCompleted = update.status == ChunkStatus.COMPLETED
            if (!wasCompleted && isCompleted) {
                deltaDone += 1
            } else if (wasCompleted && !isCompleted) {
                deltaDone -= 1
            }
        }
        if (update.status == ChunkStatus.COMPLETED &&
            upsertChunkCacheIfEligible(
                dao = dao,
                cacheContext = cacheContext,
                sourceText = previous.sourceText,
                translatedText = update.translatedText,
                updatedAt = updatedAt,
                precedingContext = precedingContextByChunkId[update.chunkId],
            )
        ) {
            wroteCacheEntry = true
        }
    }
    dao.applyJobProgressDelta(
        jobId = jobId,
        deltaDone = deltaDone,
        deltaInputTokens = 0L,
        deltaOutputTokens = 0L,
        updatedAt = updatedAt,
    )
    if (wroteCacheEntry) {
        dao.pruneCache(now = updatedAt)
    }
}
