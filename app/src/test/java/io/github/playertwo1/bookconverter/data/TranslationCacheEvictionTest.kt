package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.BatchItemResult
import io.github.playertwo1.bookconverter.core.provider.BatchJobState
import io.github.playertwo1.bookconverter.core.provider.BatchProviderClient
import io.github.playertwo1.bookconverter.core.provider.BatchRequestItem
import io.github.playertwo1.bookconverter.core.provider.BatchStatus
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.ui.translate.TranslationJobPreparer
import io.github.playertwo1.bookconverter.worker.TranslationRunner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TranslationCacheEvictionTest {

    @Before
    fun setUp() {
        TranslationCacheEvictionCadence.resetForTest()
    }

    private fun sampleContext(bookId: Long = 1L) = TranslationCacheContext(
        bookId = bookId,
        provider = Provider.OPENAI.name,
        modelId = "gpt-4o",
        glossarySnapshot = null,
        styleNotesSnapshot = null,
        customInstructionsSnapshot = null,
        bookContext = null,
    )

    @Test
    fun findCachedTranslationsBySourceTouchesUpdatedAtForHitsOnly() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()
        val hitParts = ctx.buildKeyParts("⟦1⟧Hello")
        val blankParts = ctx.buildKeyParts("⟦1⟧Blank")
        val untouchedParts = ctx.buildKeyParts("⟦1⟧Untouched")

        dao.upsertCacheEntry(hitParts.cacheKey, 1L, hitParts.sourceTextHash, hitParts.contextFingerprint, "⟦1⟧Olá", 1_000L)
        dao.upsertCacheEntry(blankParts.cacheKey, 1L, blankParts.sourceTextHash, blankParts.contextFingerprint, "   ", 1_000L)
        dao.upsertCacheEntry(untouchedParts.cacheKey, 1L, untouchedParts.sourceTextHash, untouchedParts.contextFingerprint, "⟦1⟧Intocado", 1_000L)

        val result = TranslationJobPreparer.findCachedTranslationsBySource(
            translationDao = dao,
            cacheContext = ctx,
            encodedSources = listOf("⟦1⟧Hello", "⟦1⟧Blank", "⟦1⟧Miss"),
            now = 9_000L,
        )

        assertEquals(mapOf("⟦1⟧Hello" to "⟦1⟧Olá"), result)
        assertEquals(9_000L, dao.entryByKey(hitParts.cacheKey)?.updatedAt)
        assertEquals(1_000L, dao.entryByKey(blankParts.cacheKey)?.updatedAt)
        assertEquals(1_000L, dao.entryByKey(untouchedParts.cacheKey)?.updatedAt)
        assertEquals(listOf(listOf(hitParts.cacheKey) to 9_000L), dao.touchCalls)
    }

    @Test
    fun findCachedTranslationsExcludesExpiredEntriesAndKeepsExactBoundary() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()
        val ttlMs = 1_000L
        val now = 10_000L
        val cutoff = now - ttlMs // 9_000L

        val expiredParts = ctx.buildKeyParts("⟦1⟧Expired")
        val boundaryParts = ctx.buildKeyParts("⟦1⟧Boundary")
        val freshParts = ctx.buildKeyParts("⟦1⟧Fresh")

        dao.upsertCacheEntry(expiredParts.cacheKey, 1L, expiredParts.sourceTextHash, expiredParts.contextFingerprint, "⟦1⟧Expirado", cutoff - 1L)
        dao.upsertCacheEntry(boundaryParts.cacheKey, 1L, boundaryParts.sourceTextHash, boundaryParts.contextFingerprint, "⟦1⟧Limite", cutoff)
        dao.upsertCacheEntry(freshParts.cacheKey, 1L, freshParts.sourceTextHash, freshParts.contextFingerprint, "⟦1⟧Fresco", now - 10L)

        val result = TranslationJobPreparer.findCachedTranslationsBySource(
            translationDao = dao,
            cacheContext = ctx,
            encodedSources = listOf("⟦1⟧Expired", "⟦1⟧Boundary", "⟦1⟧Fresh"),
            now = now,
            ttlMs = ttlMs,
            touchOnHit = true,
        )

        assertEquals(
            mapOf(
                "⟦1⟧Boundary" to "⟦1⟧Limite",
                "⟦1⟧Fresh" to "⟦1⟧Fresco",
            ),
            result,
        )
        // Expired row must not be touched or resurrected
        assertEquals(cutoff - 1L, dao.entryByKey(expiredParts.cacheKey)?.updatedAt)
        assertEquals(now, dao.entryByKey(boundaryParts.cacheKey)?.updatedAt)
        assertEquals(now, dao.entryByKey(freshParts.cacheKey)?.updatedAt)
        assertEquals(listOf(listOf(boundaryParts.cacheKey, freshParts.cacheKey) to now), dao.touchCalls)
    }

    @Test
    fun previewLookupSkipsTouchCacheEntriesAndRespectsTtl() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()
        val now = 100_000L
        val ttlMs = 10_000L
        val freshParts = ctx.buildKeyParts("⟦1⟧Fresh")
        val expiredParts = ctx.buildKeyParts("⟦1⟧Old")

        dao.upsertCacheEntry(freshParts.cacheKey, 1L, freshParts.sourceTextHash, freshParts.contextFingerprint, "⟦1⟧Recente", now - 1_000L)
        dao.upsertCacheEntry(expiredParts.cacheKey, 1L, expiredParts.sourceTextHash, expiredParts.contextFingerprint, "⟦1⟧Antigo", now - ttlMs - 1L)

        val bySource = TranslationJobPreparer.findCachedTranslationsBySource(
            translationDao = dao,
            cacheContext = ctx,
            encodedSources = listOf("⟦1⟧Fresh", "⟦1⟧Old"),
            now = now,
            ttlMs = ttlMs,
            touchOnHit = false,
        )
        assertEquals(mapOf("⟦1⟧Fresh" to "⟦1⟧Recente"), bySource)
        assertTrue("touchOnHit=false must make zero touchCacheEntries calls", dao.touchCalls.isEmpty())
        assertEquals(now - 1_000L, dao.entryByKey(freshParts.cacheKey)?.updatedAt)

        val byIndex = TranslationJobPreparer.findCachedTranslationsByIndex(
            translationDao = dao,
            cacheContext = ctx,
            encodedSources = listOf("⟦1⟧Fresh", "⟦1⟧Old"),
            now = now,
            ttlMs = ttlMs,
            touchOnHit = false,
        )
        assertEquals(mapOf(0 to "⟦1⟧Recente"), byIndex)
        assertTrue("findCachedTranslationsByIndex with touchOnHit=false must not touch cache", dao.touchCalls.isEmpty())
    }

    @Test
    fun pruneCacheEvictsExpiredRowsFirstThenLruByCountAndByteBudget() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()

        suspend fun put(source: String, translated: String, updatedAt: Long): String {
            val parts = ctx.buildKeyParts(source)
            dao.upsertCacheEntry(parts.cacheKey, 1L, parts.sourceTextHash, parts.contextFingerprint, translated, updatedAt)
            return parts.cacheKey
        }

        val expiredKey = put("s1", "a".repeat(20), updatedAt = 1_000L)
        val oldestActiveKey = put("s2", "b".repeat(20), updatedAt = 5_000L)
        val touchedKey = put("s3", "c".repeat(20), updatedAt = 6_000L)
        val newestKey = put("s4", "d".repeat(20), updatedAt = 8_000L)

        // Touch s3 so it becomes more recent than s4
        TranslationJobPreparer.findCachedTranslationsBySource(
            translationDao = dao,
            cacheContext = ctx,
            encodedSources = listOf("s3"),
            now = 9_500L,
        )

        // TTL = 5_000 at now = 10_000 -> cutoff = 5_000 (s1 expired, s2/s3/s4 valid)
        // Byte cap = 40 bytes -> must keep only 2 most recently used (s4 @ 8_000 and s3 @ 9_500)
        val deleted = dao.pruneCache(
            now = 10_000L,
            ttlMs = 5_000L,
            maxEntries = 10,
            maxTotalBytes = 40L,
        )

        assertEquals(2, deleted)
        assertFalse(dao.containsKey(expiredKey))
        assertFalse(dao.containsKey(oldestActiveKey))
        assertTrue(dao.containsKey(touchedKey))
        assertTrue(dao.containsKey(newestKey))
    }

    @Test
    fun pruneCacheEnforcesEntryCountCapInLruOrder() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()

        val keys = (1..5).map { idx ->
            val parts = ctx.buildKeyParts("chunk-$idx")
            dao.upsertCacheEntry(parts.cacheKey, 1L, parts.sourceTextHash, parts.contextFingerprint, "t-$idx", idx * 100L)
            parts.cacheKey
        }

        val deleted = dao.pruneCache(
            now = 1_000L,
            ttlMs = 10_000L,
            maxEntries = 3,
            maxTotalBytes = 10_000L,
        )

        assertEquals(2, deleted)
        assertFalse(dao.containsKey(keys[0]))
        assertFalse(dao.containsKey(keys[1]))
        assertTrue(dao.containsKey(keys[2]))
        assertTrue(dao.containsKey(keys[3]))
        assertTrue(dao.containsKey(keys[4]))
    }

    @Test
    fun singleWriteCadenceAndBatchWritePathsTriggerPruneAppropriately() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()
        dao.seedChunk(id = 1L, jobId = 10L, sourceText = "⟦1⟧One")
        dao.seedChunk(id = 2L, jobId = 10L, sourceText = "⟦1⟧Two")

        // Single-chunk writes prune only on cadence boundary (every 32 writes)
        repeat(TranslationCachePolicy.SINGLE_WRITE_PRUNE_CADENCE - 1) { step ->
            dao.markChunkCompletedAndSyncJob(
                jobId = 10L,
                chunkId = 1L,
                translatedText = "⟦1⟧Um-$step",
                inputTokens = 1L,
                outputTokens = 1L,
                updatedAt = 1_000L + step,
                cacheContext = ctx,
            )
        }
        assertEquals(0, dao.pruneCallCount)

        dao.saveEditedChunkAndSyncJob(
            jobId = 10L,
            chunkId = 1L,
            translatedText = "⟦1⟧Um-editado",
            updatedAt = 2_000L,
            markCompleted = true,
            cacheContext = ctx,
        )
        assertEquals(1, dao.pruneCallCount)

        // Batch window write prunes once at the end of the batch
        dao.applyBatchResultsWindowAndSyncJob(
            jobId = 10L,
            completed = listOf(
                BatchChunkCompletion(1L, "⟦1⟧Um-b", 1L, 1L, 3_000L),
                BatchChunkCompletion(2L, "⟦1⟧Dois-b", 1L, 1L, 3_100L),
            ),
            failed = emptyList(),
            updatedAt = 3_000L,
            cacheContext = ctx,
        )
        assertEquals(2, dao.pruneCallCount)
        assertEquals(3_100L, dao.lastPruneNow)

        // Bulk chunk updates prune once at the end of the bulk transaction
        dao.applyBulkChunkUpdatesAndSyncJob(
            jobId = 10L,
            updates = listOf(
                BulkChunkUpdate(1L, "⟦1⟧Um-bulk", ChunkStatus.COMPLETED),
                BulkChunkUpdate(2L, "⟦1⟧Dois-bulk", ChunkStatus.COMPLETED),
            ),
            updatedAt = 4_000L,
            cacheContext = ctx,
        )
        assertEquals(3, dao.pruneCallCount)
        assertEquals(4_000L, dao.lastPruneNow)
    }

    @Test
    fun upsertCacheEntryTracksMultiByteUtf8ByteSizeAndUpdatesOnConflict() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()
        val parts = ctx.buildKeyParts("⟦1⟧Hello")
        val ptText = "⟦1⟧Olá, ação!"
        val expectedBytes = ptText.toByteArray(Charsets.UTF_8).size.toLong()
        assertTrue("Multi-byte UTF-8 text must have more bytes than UTF-16 code units", expectedBytes > ptText.length)

        dao.upsertCacheEntry(parts.cacheKey, 1L, parts.sourceTextHash, parts.contextFingerprint, ptText, 1_000L)
        assertEquals(expectedBytes, dao.entryByKey(parts.cacheKey)?.byteSize)
        assertEquals(TranslationCacheStats(entryCount = 1, totalBytes = expectedBytes), dao.cacheStats())

        val updatedText = "⟦1⟧Tradução atualizada com acentuação"
        val updatedBytes = updatedText.toByteArray(Charsets.UTF_8).size.toLong()
        dao.upsertCacheEntry(parts.cacheKey, 1L, parts.sourceTextHash, parts.contextFingerprint, updatedText, 2_000L)
        assertEquals(updatedBytes, dao.entryByKey(parts.cacheKey)?.byteSize)
        assertEquals(TranslationCacheStats(entryCount = 1, totalBytes = updatedBytes), dao.cacheStats())
    }

    @Test
    fun pruneCacheSkipsSecondCacheStatsWhenUnderByteBudget() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()

        (1..5).forEach { idx ->
            val parts = ctx.buildKeyParts("small-$idx")
            dao.upsertCacheEntry(parts.cacheKey, 1L, parts.sourceTextHash, parts.contextFingerprint, "t-$idx", idx * 100L)
        }

        // Over entry limit (5 > 3), but well under byte budget -> only 1 cacheStats() call
        val deleted = dao.pruneCache(
            now = 1_000L,
            ttlMs = 10_000L,
            maxEntries = 3,
            maxTotalBytes = 10_000L,
        )
        assertEquals(2, deleted)
        assertEquals(1, dao.cacheStatsCallCount)

        // Now exceed both entry limit and byte budget -> refreshes cacheStats() after count eviction
        dao.cacheStatsCallCount = 0
        (6..9).forEach { idx ->
            val parts = ctx.buildKeyParts("large-$idx")
            dao.upsertCacheEntry(parts.cacheKey, 1L, parts.sourceTextHash, parts.contextFingerprint, "x".repeat(40), idx * 100L)
        }
        val deletedOverBytes = dao.pruneCache(
            now = 2_000L,
            ttlMs = 10_000L,
            maxEntries = 5,
            maxTotalBytes = 80L,
        )
        assertTrue(deletedOverBytes >= 2)
        assertEquals(2, dao.cacheStatsCallCount)
        assertTrue(dao.cacheStats().totalBytes <= 80L)
    }

    @Test
    fun batchDrainPrunesOnceAcrossMultipleWindows() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()
        (1L..5L).forEach { id ->
            dao.seedChunk(id = id, jobId = 10L, sourceText = "⟦1⟧Source $id")
        }

        val successClient = object : BatchProviderClient {
            override suspend fun submitBatch(model: String, effort: String?, items: Sequence<BatchRequestItem>, sampling: SamplingConfig): String = "batch-1"
            override suspend fun pollBatch(batchId: String): BatchStatus = BatchStatus(batchId, BatchJobState.COMPLETED, 5, 5)
            override suspend fun fetchResults(batchId: String, onItem: suspend (BatchItemResult) -> Unit) {
                (1L..5L).forEach { id ->
                    onItem(BatchItemResult(customId = id.toString(), text = "⟦1⟧Tradução $id", inputTokens = 10L, outputTokens = 12L))
                }
            }
        }

        var windowCommits = 0
        val committedAny = TranslationRunner.drainBatchResults(
            batchId = "batch-1",
            batchClient = successClient,
            chunksById = (1L..5L).associateWith { id ->
                BatchChunkMeta(id = id, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0)
            },
            commitTime = 5_000L,
            commitWindowSize = 2,
            applyBatchResults = { completed, failed, commitTime ->
                windowCommits++
                dao.applyBatchResultsWindowAndSyncJob(
                    jobId = 10L,
                    completed = completed,
                    failed = failed,
                    updatedAt = commitTime,
                    cacheContext = ctx,
                    pruneCacheOnCommit = false,
                )
            },
            pruneCache = { pruneNow -> dao.pruneCache(now = pruneNow) },
            nowProvider = { 5_000L },
        )

        assertTrue(committedAny)
        assertEquals(3, windowCommits)
        assertEquals(1, dao.pruneCallCount)
        assertEquals(5_000L, dao.lastPruneNow)
    }

    @Test
    fun batchDrainPrunesOnceInFinallyWhenFetchResultsThrowsAfterCommit() = runBlocking {
        val dao = InMemoryCacheTranslationDao()
        val ctx = sampleContext()
        (6L..9L).forEach { id ->
            dao.seedChunk(id = id, jobId = 10L, sourceText = "⟦1⟧Source $id")
        }

        val failingClient = object : BatchProviderClient {
            override suspend fun submitBatch(model: String, effort: String?, items: Sequence<BatchRequestItem>, sampling: SamplingConfig): String = "batch-2"
            override suspend fun pollBatch(batchId: String): BatchStatus = BatchStatus(batchId, BatchJobState.COMPLETED, 4, 4)
            override suspend fun fetchResults(batchId: String, onItem: suspend (BatchItemResult) -> Unit) {
                onItem(BatchItemResult(customId = "6", text = "⟦1⟧Tradução 6", inputTokens = 5L, outputTokens = 6L))
                onItem(BatchItemResult(customId = "7", text = "⟦1⟧Tradução 7", inputTokens = 5L, outputTokens = 6L))
                error("Stream interrupted after first window")
            }
        }

        val failure = runCatching {
            TranslationRunner.drainBatchResults(
                batchId = "batch-2",
                batchClient = failingClient,
                chunksById = (6L..9L).associateWith { id ->
                    BatchChunkMeta(id = id, status = ChunkStatus.PENDING, blockCount = 1, attemptCount = 0)
                },
                commitTime = 6_000L,
                commitWindowSize = 2,
                applyBatchResults = { completed, failed, commitTime ->
                    dao.applyBatchResultsWindowAndSyncJob(
                        jobId = 10L,
                        completed = completed,
                        failed = failed,
                        updatedAt = commitTime,
                        cacheContext = ctx,
                        pruneCacheOnCommit = false,
                    )
                },
                pruneCache = { pruneNow -> dao.pruneCache(now = pruneNow) },
                nowProvider = { 6_000L },
            )
        }

        assertTrue(failure.isFailure)
        assertEquals(1, dao.pruneCallCount)
        assertEquals(6_000L, dao.lastPruneNow)
    }

    private class InMemoryCacheTranslationDao : TranslationDao {
        private var nextEntryId = 1L
        private val entriesByKey = LinkedHashMap<String, TranslationCacheEntry>()
        private val chunksById = LinkedHashMap<Long, ChunkProgressSnapshot>()
        val touchCalls = mutableListOf<Pair<List<String>, Long>>()
        var pruneCallCount = 0
        var cacheStatsCallCount = 0
        var lastPruneNow: Long? = null

        fun seedChunk(id: Long, jobId: Long, sourceText: String) {
            chunksById[id] = ChunkProgressSnapshot(
                id = id,
                jobId = jobId,
                status = ChunkStatus.PENDING,
                blockCount = 1,
                sourceText = sourceText,
                translatedText = null,
                inputTokens = 0L,
                outputTokens = 0L,
            )
        }

        fun entryByKey(key: String): TranslationCacheEntry? = entriesByKey[key]
        fun containsKey(key: String): Boolean = key in entriesByKey

        override suspend fun chunkSourceWindowRowsForJob(jobId: Long): List<ChunkSourceWindowRow> = emptyList()

        override suspend fun precedingChunkSourceWindowRows(
            jobId: Long,
            beforeChunkIndex: Int,
            limit: Int,
        ): List<ChunkSourceWindowRow> = emptyList()

        override suspend fun pruneCache(
            now: Long,
            ttlMs: Long,
            maxEntries: Int,
            maxTotalBytes: Long,
        ): Int {
            pruneCallCount++
            lastPruneNow = now
            return super.pruneCache(now, ttlMs, maxEntries, maxTotalBytes)
        }

        override suspend fun upsertCacheEntry(
            cacheKey: String,
            bookId: Long,
            sourceTextHash: String,
            contextFingerprint: String,
            translatedText: String,
            updatedAt: Long,
        ) {
            val existing = entriesByKey[cacheKey]
            val id = existing?.id ?: nextEntryId++
            entriesByKey[cacheKey] = TranslationCacheEntry(
                id = id,
                cacheKey = cacheKey,
                bookId = bookId,
                sourceTextHash = sourceTextHash,
                contextFingerprint = contextFingerprint,
                translatedText = translatedText,
                updatedAt = updatedAt,
                byteSize = translatedText.toByteArray(Charsets.UTF_8).size.toLong(),
            )
        }

        override suspend fun findCacheEntriesByKeys(
            cacheKeys: List<String>,
            minUpdatedAt: Long,
        ): List<TranslationCacheEntry> = cacheKeys.mapNotNull { entriesByKey[it] }.filter { it.updatedAt >= minUpdatedAt }

        override suspend fun touchCacheEntries(cacheKeys: List<String>, updatedAt: Long): Int {
            touchCalls += cacheKeys.toList() to updatedAt
            var updated = 0
            for (key in cacheKeys) {
                val existing = entriesByKey[key] ?: continue
                entriesByKey[key] = existing.copy(updatedAt = updatedAt)
                updated++
            }
            return updated
        }

        override suspend fun deleteExpiredCacheEntries(minUpdatedAt: Long): Int {
            val expiredKeys = entriesByKey.values.filter { it.updatedAt < minUpdatedAt }.map { it.cacheKey }
            expiredKeys.forEach { entriesByKey.remove(it) }
            return expiredKeys.size
        }

        override suspend fun cacheStats(): TranslationCacheStats {
            cacheStatsCallCount++
            val totalBytes = entriesByKey.values.sumOf { it.byteSize }
            return TranslationCacheStats(entryCount = entriesByKey.size, totalBytes = totalBytes)
        }

        override suspend fun deleteOldestCacheEntries(limit: Int): Int {
            val toDelete = entriesByKey.values
                .sortedWith(compareBy<TranslationCacheEntry> { it.updatedAt }.thenBy { it.id })
                .take(limit)
            toDelete.forEach { entriesByKey.remove(it.cacheKey) }
            return toDelete.size
        }

        override suspend fun oldestCacheEntrySizes(limit: Int): List<CacheEntrySize> = entriesByKey.values
            .sortedWith(compareBy<TranslationCacheEntry> { it.updatedAt }.thenBy { it.id })
            .take(limit)
            .map { CacheEntrySize(id = it.id, byteSize = it.byteSize) }

        override suspend fun deleteCacheEntriesByIds(ids: List<Long>): Int {
            val idSet = ids.toSet()
            val keys = entriesByKey.values.filter { it.id in idSet }.map { it.cacheKey }
            keys.forEach { entriesByKey.remove(it) }
            return keys.size
        }

        override suspend fun chunkProgressSnapshot(chunkId: Long): ChunkProgressSnapshot? = chunksById[chunkId]
        override suspend fun chunkProgressSnapshots(chunkIds: List<Long>): List<ChunkProgressSnapshot> = chunkIds.mapNotNull { chunksById[it] }
        override suspend fun chunkReplaceSnapshots(jobId: Long, chunkIds: List<Long>): List<ChunkReplaceSnapshot> = chunkIds.mapNotNull { id ->
            chunksById[id]?.takeIf { it.jobId == jobId }?.let {
                ChunkReplaceSnapshot(
                    id = it.id,
                    blockCount = it.blockCount,
                    translatedText = it.translatedText,
                    status = it.status,
                )
            }
        }
        override suspend fun updateChunkCompleted(chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long, updatedAt: Long) {
            chunksById[chunkId]?.let {
                chunksById[chunkId] = it.copy(status = ChunkStatus.COMPLETED, translatedText = translatedText, inputTokens = inputTokens, outputTokens = outputTokens)
            }
        }
        override suspend fun updateChunkEdited(chunkId: Long, translatedText: String?, updatedAt: Long) {
            chunksById[chunkId]?.let {
                chunksById[chunkId] = it.copy(status = ChunkStatus.COMPLETED, translatedText = translatedText)
            }
        }
        override suspend fun updateChunkPartialEdit(chunkId: Long, status: String, translatedText: String?, updatedAt: Long) {
            chunksById[chunkId]?.let {
                chunksById[chunkId] = it.copy(status = status, translatedText = translatedText)
            }
        }

        override suspend fun insertJob(job: TranslationJob): Long = 1L
        override suspend fun insertChunks(chunks: List<TranslationChunk>) = Unit
        override fun observeAllJobsWithBook(): Flow<List<JobWithBook>> = flowOf(emptyList())
        override suspend fun jobById(jobId: Long): TranslationJob? = null
        override fun observeJobById(jobId: Long): Flow<TranslationJob?> = flowOf(null)
        override suspend fun nextRunnableJob(): TranslationJob? = null
        override suspend fun nextRunnableJobExcludingNonEmpty(excludedIds: Collection<Long>): TranslationJob? = null
        override suspend fun updateJobStatus(jobId: Long, status: String, failureReason: String?, updatedAt: Long) = Unit
        override suspend fun updateStatusIfRunning(jobId: Long, status: String, failureReason: String?, updatedAt: Long) = Unit
        override suspend fun updateJobBatchId(jobId: Long, remoteBatchId: String?, status: String, updatedAt: Long) = Unit
        override suspend fun clearJobBatchIdAndUpdateStatus(jobId: Long, status: String, failureReason: String?, updatedAt: Long) = Unit
        override suspend fun updateJobEffort(jobId: Long, effort: String?, updatedAt: Long) = Unit
        override suspend fun updateJobBudget(jobId: Long, tokenBudget: Long?, updatedAt: Long) = Unit
        override suspend fun updateJobCostBudget(jobId: Long, costBudget: Double?, updatedAt: Long) = Unit
        override suspend fun clearJobBudgets(jobId: Long, updatedAt: Long) = Unit
        override suspend fun deleteJob(jobId: Long) = Unit
        override suspend fun cancelActiveJobsForBook(bookId: Long, updatedAt: Long): Int = 0
        override suspend fun reconcileInProgress(jobId: Long, updatedAt: Long) = Unit
        override suspend fun reconcileAllInProgress(updatedAt: Long) = Unit
        override suspend fun nextPendingChunk(jobId: Long): TranslationChunk? = null
        override suspend fun markChunkInProgress(chunkId: Long, updatedAt: Long) = Unit
        override suspend fun resetChunkToPending(chunkId: Long, updatedAt: Long) = Unit
        override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String?, updatedAt: Long) = Unit
        override suspend fun resetFailedChunksToPending(jobId: Long, updatedAt: Long) = Unit
        override suspend fun batchApplySummary(jobId: Long): BatchApplySummary = BatchApplySummary(0, 0, 0)
        override suspend fun applyJobProgressDelta(jobId: Long, deltaDone: Int, deltaInputTokens: Long, deltaOutputTokens: Long, updatedAt: Long) = Unit
        override suspend fun syncJobProgress(jobId: Long, updatedAt: Long) = Unit
        override fun observeCacheEntryCount(): Flow<Int> = flowOf(entriesByKey.size)
        override suspend fun countCacheEntries(): Int = entriesByKey.size
        override fun observeCachedBooks(): Flow<List<CachedBookSummary>> = flowOf(emptyList())
        override suspend fun clearAllCache(): Int = entriesByKey.size.also { entriesByKey.clear() }
        override suspend fun clearCacheForBook(bookId: Long): Int = 0
        override suspend fun countChunksForJob(jobId: Long): Int = 0
        override suspend fun countChunksByStatus(jobId: Long, status: String): Int = 0
        override suspend fun countCompletedChunks(jobId: Long): Int = 0
        override suspend fun batchChunkMetaForJob(jobId: Long): List<BatchChunkMeta> = emptyList()
        override suspend fun chunksForJob(jobId: Long): List<TranslationChunk> = emptyList()
        override suspend fun pendingChunksForJob(jobId: Long): List<TranslationChunk> = emptyList()
        override suspend fun pendingChunksPage(jobId: Long, afterChunkIndex: Int, limit: Int): List<TranslationChunk> = emptyList()
        override fun observeChunksForJob(jobId: Long): Flow<List<TranslationChunk>> = flowOf(emptyList())
        override suspend fun chunkById(chunkId: Long): TranslationChunk? = null
        override fun observeJobsForBook(bookId: Long): Flow<List<TranslationJob>> = flowOf(emptyList())
        override fun observeBookTranslationSummaries(): Flow<List<BookTranslationSummary>> = flowOf(emptyList())
    }
}
