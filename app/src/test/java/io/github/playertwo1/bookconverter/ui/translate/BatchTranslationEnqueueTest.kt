package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.data.BatchChunkMeta
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookContextBuilder
import io.github.playertwo1.bookconverter.data.BookDao
import io.github.playertwo1.bookconverter.data.BookTranslationSummary
import io.github.playertwo1.bookconverter.data.CacheEntrySize
import io.github.playertwo1.bookconverter.data.CachedBookSummary
import io.github.playertwo1.bookconverter.data.ChunkProgressSnapshot
import io.github.playertwo1.bookconverter.data.ChunkReplaceSnapshot
import io.github.playertwo1.bookconverter.data.GlossaryEntry
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.SeriesDao
import io.github.playertwo1.bookconverter.data.SeriesMemoryEntry
import io.github.playertwo1.bookconverter.data.SeriesSummary
import io.github.playertwo1.bookconverter.data.TranslationCacheContext
import io.github.playertwo1.bookconverter.data.TranslationCacheEntry
import io.github.playertwo1.bookconverter.data.TranslationCacheStats
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationDao
import io.github.playertwo1.bookconverter.data.TranslationJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BatchTranslationEnqueueTest {

    private fun sampleBook(id: Long, title: String = "Volume $id", seriesId: Long? = null) = Book(
        id = id,
        title = title,
        author = "Author",
        language = "en",
        format = "EPUB",
        sha256 = "sha-$id",
        privatePath = "/tmp/vol-$id.epub",
        sourceName = "vol-$id.epub",
        sizeBytes = 2048L,
        importedAt = 1_000L + id,
        seriesId = seriesId,
    )

    private fun sampleChunk(text: String, spineIndex: Int = 0, blockIndex: Int = 0): Chunk = Chunk(
        listOf(
            Block(
                spineIndex = spineIndex,
                index = blockIndex,
                html = "<p>$text</p>",
                text = text,
            ),
        ),
    )

    private class FakeBookDao(initial: List<Book>) : BookDao {
        val books = initial.associateBy { it.id }.toMutableMap()
        val seriesUpdates = mutableListOf<Pair<Long, Long?>>()

        override fun all(): Flow<List<Book>> = flowOf(books.values.toList())
        override suspend fun byId(id: Long): Book? = books[id]
        override fun observeById(id: Long): Flow<Book?> = flowOf(books[id])
        override suspend fun bySha(sha256: String): Book? = books.values.firstOrNull { it.sha256 == sha256 }
        override suspend fun insert(book: Book): Long = book.id
        override suspend fun updateBook(book: Book): Int = 1
        override suspend fun setSeries(bookId: Long, seriesId: Long?) {
            seriesUpdates += bookId to seriesId
            books[bookId]?.let { books[bookId] = it.copy(seriesId = seriesId) }
        }
        override fun observeBySeries(seriesId: Long): Flow<List<Book>> = flowOf(emptyList())
        override suspend fun booksInSeries(seriesId: Long): List<Book> = emptyList()
        override suspend fun deleteById(bookId: Long): Int = 0
    }

    private class FakeSeriesDao(
        private val series: Series? = null,
        private val glossary: List<GlossaryEntry> = emptyList(),
    ) : SeriesDao {
        override fun observeAllSummaries(): Flow<List<SeriesSummary>> = flowOf(emptyList())
        override fun observeAll(): Flow<List<Series>> = flowOf(listOfNotNull(series))
        override fun observeById(seriesId: Long): Flow<Series?> = flowOf(series?.takeIf { it.id == seriesId })
        override suspend fun byId(seriesId: Long): Series? = series?.takeIf { it.id == seriesId }
        override suspend fun findByNameIgnoreCase(name: String): Series? = null
        override suspend fun findAllByNameIgnoreCase(name: String): List<Series> = emptyList()
        override suspend fun insertSeries(series: Series): Long = series.id
        override suspend fun updateSeries(series: Series) {}
        override suspend fun bumpGlossaryVersion(seriesId: Long, updatedAt: Long) {}
        override suspend fun unlinkBooksFromSeries(seriesId: Long) {}
        override suspend fun deleteSeriesById(seriesId: Long) {}
        override fun observeGlossary(seriesId: Long): Flow<List<GlossaryEntry>> = flowOf(glossary)
        override suspend fun glossaryForSeries(seriesId: Long): List<GlossaryEntry> = glossary
        override suspend fun upsertGlossaryEntry(entry: GlossaryEntry): Long = 0L
        override suspend fun deleteGlossaryEntryById(entryId: Long) {}
        override suspend fun upsertGlossaryEntries(entries: List<GlossaryEntry>): List<Long> = emptyList()
        override fun observeMemoryEntries(seriesId: Long): Flow<List<SeriesMemoryEntry>> = flowOf(emptyList())
        override suspend fun approvedMemoryForSeries(seriesId: Long): List<SeriesMemoryEntry> = emptyList()
        override suspend fun memoryEntryById(entryId: Long): SeriesMemoryEntry? = null
        override suspend fun insertMemoryEntries(entries: List<SeriesMemoryEntry>) {}
        override suspend fun updateMemoryStatus(entryId: Long, status: String, targetTerm: String, updatedAt: Long) {}
        override suspend fun deleteMemoryEntry(entryId: Long) {}
    }

    private class FakeTranslationDao(
        private val cacheEntries: Map<String, TranslationCacheEntry> = emptyMap(),
    ) : TranslationDao {
        val insertedJobs = mutableListOf<TranslationJob>()
        val insertedChunksByJob = mutableMapOf<Long, List<TranslationChunk>>()
        private var nextJobId = 100L

        override suspend fun insertJob(job: TranslationJob): Long {
            val id = nextJobId++
            insertedJobs += job.copy(id = id)
            return id
        }

        override suspend fun insertChunks(chunks: List<TranslationChunk>) {
            val jobId = chunks.firstOrNull()?.jobId ?: return
            insertedChunksByJob[jobId] = chunks
        }

        override suspend fun chunkSourceWindowRowsForJob(jobId: Long): List<io.github.playertwo1.bookconverter.data.ChunkSourceWindowRow> = emptyList()

        override suspend fun precedingChunkSourceWindowRows(
            jobId: Long,
            beforeChunkIndex: Int,
            limit: Int,
        ): List<io.github.playertwo1.bookconverter.data.ChunkSourceWindowRow> = emptyList()

        override fun observeAllJobsWithBook(): Flow<List<JobWithBook>> = flowOf(emptyList())
        override suspend fun jobById(jobId: Long): TranslationJob? = insertedJobs.firstOrNull { it.id == jobId }
        override fun observeJobById(jobId: Long): Flow<TranslationJob?> = flowOf(null)
        override suspend fun nextRunnableJob(): TranslationJob? = null
        override suspend fun nextRunnableJobExcludingNonEmpty(excludedIds: Collection<Long>): TranslationJob? = null
        override suspend fun updateJobStatus(jobId: Long, status: String, failureReason: String?, updatedAt: Long) {}
        override suspend fun updateStatusIfRunning(jobId: Long, status: String, failureReason: String?, updatedAt: Long) {}
        override suspend fun updateJobBatchId(jobId: Long, remoteBatchId: String?, status: String, updatedAt: Long) {}
        override suspend fun clearJobBatchIdAndUpdateStatus(jobId: Long, status: String, failureReason: String?, updatedAt: Long) {}
        override suspend fun updateJobEffort(jobId: Long, effort: String?, updatedAt: Long) {}
        override suspend fun updateJobBudget(jobId: Long, tokenBudget: Long?, updatedAt: Long) {}
        override suspend fun updateJobCostBudget(jobId: Long, costBudget: Double?, updatedAt: Long) {}
        override suspend fun clearJobBudgets(jobId: Long, updatedAt: Long) {}
        override suspend fun deleteJob(jobId: Long) {}
        override suspend fun cancelActiveJobsForBook(bookId: Long, updatedAt: Long): Int = 0
        override suspend fun reconcileInProgress(jobId: Long, updatedAt: Long) {}
        override suspend fun reconcileAllInProgress(updatedAt: Long) {}
        override suspend fun nextPendingChunk(jobId: Long): TranslationChunk? = null
        override suspend fun markChunkInProgress(chunkId: Long, updatedAt: Long) {}
        override suspend fun resetChunkToPending(chunkId: Long, updatedAt: Long) {}
        override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String?, updatedAt: Long) {}
        override suspend fun resetFailedChunksToPending(jobId: Long, updatedAt: Long) {}
        override suspend fun updateChunkCompleted(chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long, updatedAt: Long) {}
        override suspend fun chunkProgressSnapshot(chunkId: Long): ChunkProgressSnapshot? = null
        override suspend fun chunkProgressSnapshots(chunkIds: List<Long>): List<ChunkProgressSnapshot> = emptyList()
        override suspend fun chunkReplaceSnapshots(jobId: Long, chunkIds: List<Long>): List<ChunkReplaceSnapshot> = emptyList()
        override suspend fun batchApplySummary(jobId: Long) = error("unused")
        override suspend fun applyJobProgressDelta(jobId: Long, deltaDone: Int, deltaInputTokens: Long, deltaOutputTokens: Long, updatedAt: Long) {}
        override suspend fun syncJobProgress(jobId: Long, updatedAt: Long) {}
        override suspend fun updateChunkEdited(chunkId: Long, translatedText: String?, updatedAt: Long) {}
        override suspend fun updateChunkPartialEdit(chunkId: Long, status: String, translatedText: String?, updatedAt: Long) {}
        override suspend fun upsertCacheEntry(cacheKey: String, bookId: Long, sourceTextHash: String, contextFingerprint: String, translatedText: String, updatedAt: Long) {}
        override suspend fun findCacheEntriesByKeys(
            cacheKeys: List<String>,
            minUpdatedAt: Long,
        ): List<TranslationCacheEntry> = cacheKeys.mapNotNull { cacheEntries[it] }.filter { it.updatedAt >= minUpdatedAt }
        override suspend fun touchCacheEntries(cacheKeys: List<String>, updatedAt: Long): Int = cacheKeys.count { it in cacheEntries }
        override suspend fun deleteExpiredCacheEntries(minUpdatedAt: Long): Int = 0
        override suspend fun cacheStats(): TranslationCacheStats = TranslationCacheStats(entryCount = cacheEntries.size, totalBytes = 0L)
        override suspend fun deleteOldestCacheEntries(limit: Int): Int = 0
        override suspend fun oldestCacheEntrySizes(limit: Int): List<CacheEntrySize> = emptyList()
        override suspend fun deleteCacheEntriesByIds(ids: List<Long>): Int = 0
        override fun observeCacheEntryCount(): Flow<Int> = flowOf(0)
        override suspend fun countCacheEntries(): Int = 0
        override fun observeCachedBooks(): Flow<List<CachedBookSummary>> = flowOf(emptyList())
        override suspend fun clearAllCache(): Int = 0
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

    @Test
    fun enqueueBooksSequentiallyCreatesOrderedJobsWithStrictlyIncreasingTimestampsAndSharedSettings() = runBlocking {
        val books = listOf(sampleBook(10L, "Vol 1"), sampleBook(20L, "Vol 2"), sampleBook(30L, "Vol 3"))
        val series = Series(
            id = 7L,
            name = "Chronicles",
            author = "Author",
            styleNotes = "Formal tone",
            glossaryVersion = 3,
            createdAt = 500L,
            updatedAt = 500L,
        )
        val glossary = listOf(
            GlossaryEntry(id = 1L, seriesId = 7L, sourceTerm = "Guild", targetTerm = "Guilda", notes = null, updatedAt = 500L),
        )
        val bookDao = FakeBookDao(books)
        val seriesDao = FakeSeriesDao(series, glossary)
        val translationDao = FakeTranslationDao()
        val loadedOrder = mutableListOf<Long>()
        val progressEvents = mutableListOf<Triple<Int, Int, Long>>()
        var queueEnqueueCalls = 0

        val result = TranslationJobPreparer.enqueueBooksSequentially(
            books = books,
            config = PreparedTranslationJobConfig(
                provider = Provider.OPENAI,
                modelId = "gpt-5.2",
                effort = "high",
                tokenBudget = 50_000L,
                seriesId = 7L,
                customInstructions = "Keep idioms natural.",
                useBatchMode = false,
                useTranslationCache = true,
            ),
            seriesDao = seriesDao,
            bookDao = bookDao,
            translationDao = translationDao,
            loadChunksForBook = { book ->
                loadedOrder += book.id
                listOf(sampleChunk("Chapter 1 of ${book.title}"))
            },
            // Same wall-clock millisecond for every call — preparer must still enforce strictly increasing createdAt!
            nowProvider = { 10_000L },
            onBookProgress = { index, total, book -> progressEvents += Triple(index, total, book.id) },
            enqueueQueueManager = { queueEnqueueCalls++ },
        )

        assertTrue(result.failures.isEmpty())
        assertEquals(3, result.createdJobs.size)
        assertEquals(listOf(10L, 20L, 30L), loadedOrder)
        assertEquals(listOf(Triple(0, 3, 10L), Triple(1, 3, 20L), Triple(2, 3, 30L)), progressEvents)
        assertEquals(1, queueEnqueueCalls)

        val jobs = translationDao.insertedJobs
        assertEquals(listOf(10L, 20L, 30L), jobs.map { it.bookId })
        assertEquals(listOf(10_000L, 10_001L, 10_002L), jobs.map { it.createdAt })
        assertTrue(jobs.all { it.status == JobStatus.QUEUED })
        assertTrue(jobs.all { it.provider == Provider.OPENAI.name && it.modelId == "gpt-5.2" && it.effort == "high" })
        assertTrue(jobs.all { it.tokenBudget == 50_000L })
        assertTrue(jobs.all { it.seriesId == 7L && it.glossaryVersion == 3 })
        assertTrue(jobs.all { it.styleNotesSnapshot == "Formal tone" })
        assertTrue(jobs.all { it.customInstructionsSnapshot == "Keep idioms natural." })
        assertTrue(jobs.all { it.glossarySnapshot?.contains("Guild") == true })
        assertEquals(listOf(10L to 7L, 20L to 7L, 30L to 7L), bookDao.seriesUpdates)
    }

    @Test
    fun enqueueBooksSequentiallyContinuesPastSingleBookFailureAndEnqueuesValidBooks() = runBlocking {
        val books = listOf(sampleBook(1L, "Good 1"), sampleBook(2L, "Empty 2"), sampleBook(3L, "Good 3"))
        val bookDao = FakeBookDao(books)
        val seriesDao = FakeSeriesDao()
        val translationDao = FakeTranslationDao()
        var enqueueCalls = 0

        val result = TranslationJobPreparer.enqueueBooksSequentially(
            books = books,
            config = PreparedTranslationJobConfig(
                provider = Provider.ANTHROPIC,
                modelId = "claude-sonnet-4-6",
                effort = null,
                tokenBudget = null,
                seriesId = null,
                customInstructions = null,
                useBatchMode = true,
                useTranslationCache = false,
            ),
            seriesDao = seriesDao,
            bookDao = bookDao,
            translationDao = translationDao,
            loadChunksForBook = { book ->
                if (book.id == 2L) emptyList() else listOf(sampleChunk("Text for ${book.title}"))
            },
            nowProvider = { 5_000L },
            enqueueQueueManager = { enqueueCalls++ },
        )

        assertEquals(listOf(1L, 3L), result.createdJobs.map { it.bookId })
        assertEquals(1, result.failures.size)
        assertEquals(2L, result.failures.single().bookId)
        assertEquals(1, enqueueCalls)
        assertEquals(listOf("BATCH", "BATCH"), translationDao.insertedJobs.map { it.executionMode })
    }

    @Test
    fun enqueueBooksSequentiallySchedulesQueueManagerWhenCancelledAfterQueuedJob() = runBlocking {
        val books = listOf(sampleBook(1L, "Vol 1"), sampleBook(2L, "Vol 2"), sampleBook(3L, "Vol 3"))
        val bookDao = FakeBookDao(books)
        val seriesDao = FakeSeriesDao()
        val translationDao = FakeTranslationDao()
        val loadedIds = mutableListOf<Long>()
        var enqueueCalls = 0

        val caught = runCatching {
            TranslationJobPreparer.enqueueBooksSequentially(
                books = books,
                config = PreparedTranslationJobConfig(
                    provider = Provider.OPENAI,
                    modelId = "gpt-5.2",
                    effort = null,
                    tokenBudget = null,
                    seriesId = null,
                    customInstructions = null,
                    useBatchMode = false,
                    useTranslationCache = false,
                ),
                seriesDao = seriesDao,
                bookDao = bookDao,
                translationDao = translationDao,
                loadChunksForBook = { book ->
                    loadedIds += book.id
                    if (book.id == 2L) throw CancellationException("Back navigation cancelled enqueue")
                    listOf(sampleChunk("Text for ${book.title}"))
                },
                nowProvider = { 5_000L },
                enqueueQueueManager = { enqueueCalls++ },
            )
        }.exceptionOrNull()

        assertTrue(caught is CancellationException)
        assertEquals(listOf(1L, 2L), loadedIds)
        assertEquals(listOf(1L), translationDao.insertedJobs.map { it.bookId })
        assertEquals(listOf(JobStatus.QUEUED), translationDao.insertedJobs.map { it.status })
        assertEquals(1, enqueueCalls)
    }

    @Test
    fun enqueueBooksSequentiallySkipsQueueManagerWhenCancelledBeforeAnyJobCommits() = runBlocking {
        val books = listOf(sampleBook(1L, "Vol 1"), sampleBook(2L, "Vol 2"))
        val bookDao = FakeBookDao(books)
        val seriesDao = FakeSeriesDao()
        val translationDao = FakeTranslationDao()
        val loadedIds = mutableListOf<Long>()
        var enqueueCalls = 0

        val caught = runCatching {
            TranslationJobPreparer.enqueueBooksSequentially(
                books = books,
                config = PreparedTranslationJobConfig(
                    provider = Provider.OPENAI,
                    modelId = "gpt-5.2",
                    effort = null,
                    tokenBudget = null,
                    seriesId = null,
                    customInstructions = null,
                    useBatchMode = false,
                    useTranslationCache = false,
                ),
                seriesDao = seriesDao,
                bookDao = bookDao,
                translationDao = translationDao,
                loadChunksForBook = { book ->
                    loadedIds += book.id
                    throw CancellationException("Cancelled before first commit")
                },
                nowProvider = { 5_000L },
                enqueueQueueManager = { enqueueCalls++ },
            )
        }.exceptionOrNull()

        assertTrue(caught is CancellationException)
        assertEquals(listOf(1L), loadedIds)
        assertTrue(translationDao.insertedJobs.isEmpty())
        assertEquals(0, enqueueCalls)
    }

    @Test
    fun enqueueBooksSequentiallySkipsQueueManagerWhenCancelledAfterAllCachedJobs() = runBlocking {
        val book1 = sampleBook(1L, "Cached Vol 1")
        val book2 = sampleBook(2L, "Cancelled Vol 2")
        val books = listOf(book1, book2)
        val chunk1 = sampleChunk("Already translated text")
        val encodedSource = Prompt.encode(chunk1)
        val cacheContext = TranslationCacheContext(
            bookId = book1.id,
            provider = Provider.OPENAI.name,
            modelId = "gpt-5.2",
            glossarySnapshot = null,
            styleNotesSnapshot = null,
            customInstructionsSnapshot = null,
            bookContext = BookContextBuilder.build(book1, null),
        )
        val keyParts = cacheContext.buildKeyParts(encodedSource)
        val cacheEntry = TranslationCacheEntry(
            cacheKey = keyParts.cacheKey,
            bookId = book1.id,
            sourceTextHash = keyParts.sourceTextHash,
            contextFingerprint = keyParts.contextFingerprint,
            translatedText = "Texto já traduzido",
            updatedAt = 1_000L,
        )
        val bookDao = FakeBookDao(books)
        val seriesDao = FakeSeriesDao()
        val translationDao = FakeTranslationDao(cacheEntries = mapOf(keyParts.cacheKey to cacheEntry))
        var enqueueCalls = 0

        val caught = runCatching {
            TranslationJobPreparer.enqueueBooksSequentially(
                books = books,
                config = PreparedTranslationJobConfig(
                    provider = Provider.OPENAI,
                    modelId = "gpt-5.2",
                    effort = null,
                    tokenBudget = null,
                    seriesId = null,
                    customInstructions = null,
                    useBatchMode = false,
                    useTranslationCache = true,
                ),
                seriesDao = seriesDao,
                bookDao = bookDao,
                translationDao = translationDao,
                loadChunksForBook = { book ->
                    if (book.id == 2L) throw CancellationException("Cancelled after cached job")
                    listOf(chunk1)
                },
                nowProvider = { 5_000L },
                enqueueQueueManager = { enqueueCalls++ },
            )
        }.exceptionOrNull()

        assertTrue(caught is CancellationException)
        assertEquals(listOf(1L), translationDao.insertedJobs.map { it.bookId })
        assertEquals(listOf(JobStatus.COMPLETED), translationDao.insertedJobs.map { it.status })
        assertEquals(0, enqueueCalls)
    }

    @Test
    fun enqueueBooksSequentiallyChecksCancellationBeforeCreatingJobAndStillSchedulesQueueManager() = runBlocking {
        val books = listOf(sampleBook(1L, "Vol 1"), sampleBook(2L, "Vol 2"), sampleBook(3L, "Vol 3"))
        val bookDao = FakeBookDao(books)
        val seriesDao = FakeSeriesDao()
        val translationDao = FakeTranslationDao()
        val loadedIds = mutableListOf<Long>()
        var enqueueCalls = 0
        lateinit var job: Job

        job = launch {
            TranslationJobPreparer.enqueueBooksSequentially(
                books = books,
                config = PreparedTranslationJobConfig(
                    provider = Provider.OPENAI,
                    modelId = "gpt-5.2",
                    effort = null,
                    tokenBudget = null,
                    seriesId = null,
                    customInstructions = null,
                    useBatchMode = false,
                    useTranslationCache = false,
                ),
                seriesDao = seriesDao,
                bookDao = bookDao,
                translationDao = translationDao,
                loadChunksForBook = { book ->
                    loadedIds += book.id
                    if (book.id == 2L) {
                        job.cancel()
                    }
                    listOf(sampleChunk("Text for ${book.title}"))
                },
                nowProvider = { 5_000L },
                enqueueQueueManager = { enqueueCalls++ },
            )
        }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(listOf(1L, 2L), loadedIds)
        assertEquals(listOf(1L), translationDao.insertedJobs.map { it.bookId })
        assertEquals(1, enqueueCalls)
    }

    @Test
    fun batchTranslationStateReordersRemovesAndExcludesActiveOrQueuedBooks() {
        val item1 = BatchBookItem(sampleBook(1L, "Vol 1", seriesId = 5L), hasActiveOrQueuedJob = false)
        val item2 = BatchBookItem(sampleBook(2L, "Vol 2", seriesId = 5L), hasActiveOrQueuedJob = true, activeJobStatusLabel = "Na fila")
        val item3 = BatchBookItem(sampleBook(3L, "Vol 3", seriesId = 5L), hasActiveOrQueuedJob = false)

        val state = BatchTranslationState(
            loading = false,
            items = listOf(item1, item2, item3),
            provider = Provider.OPENAI,
            model = "gpt-5.2",
        )

        assertEquals(5L, resolveDefaultBatchSeriesId(state.items.map { it.book }))
        assertNull(resolveDefaultBatchSeriesId(listOf(sampleBook(1L, seriesId = 5L), sampleBook(2L, seriesId = 6L))))

        // Move up/down
        val movedUp = state.moveBookUp(3L)
        assertEquals(listOf(1L, 3L, 2L), movedUp.items.map { it.book.id })
        val movedDown = movedUp.moveBookDown(1L)
        assertEquals(listOf(3L, 1L, 2L), movedDown.items.map { it.book.id })

        // Boundary moves are no-ops
        assertEquals(movedDown.items.map { it.book.id }, movedDown.moveBookUp(3L).items.map { it.book.id })
        assertEquals(movedDown.items.map { it.book.id }, movedDown.moveBookDown(2L).items.map { it.book.id })

        // Remove single book
        assertEquals(listOf(3L, 2L), movedDown.removeBook(1L).items.map { it.book.id })

        // Exclude active/queued books
        assertEquals(1, state.activeOrQueuedBooks.size)
        val excluded = state.excludeActiveOrQueuedBooks()
        assertEquals(listOf(1L, 3L), excluded.items.map { it.book.id })
        assertTrue(excluded.activeOrQueuedBooks.isEmpty())
    }

    @Test
    fun resolveActiveOrQueuedJobLabelFlagsActiveQueuedAndPausedButIgnoresHistory() {
        assertNull(
            resolveActiveOrQueuedJobLabel(
                listOf(
                    BookTranslationSummary(1L, 10L, JobStatus.COMPLETED, 10, 10, 1_000L),
                    BookTranslationSummary(2L, 10L, JobStatus.FAILED, 2, 10, 2_000L),
                    BookTranslationSummary(3L, 10L, JobStatus.CANCELLED, 0, 10, 3_000L),
                ),
            ),
        )
        assertEquals(
            "Na fila",
            resolveActiveOrQueuedJobLabel(listOf(BookTranslationSummary(4L, 10L, JobStatus.QUEUED, 0, 10, 4_000L))),
        )
        assertEquals(
            "Em andamento",
            resolveActiveOrQueuedJobLabel(listOf(BookTranslationSummary(5L, 10L, JobStatus.RUNNING, 3, 10, 5_000L))),
        )
        assertEquals(
            "Pausada",
            resolveActiveOrQueuedJobLabel(listOf(BookTranslationSummary(6L, 10L, JobStatus.PAUSED, 3, 10, 6_000L))),
        )
    }

    @Test
    fun batchCeilingConflictRequiresConfirmationWhenBatchModeAndBudgetSet() {
        val state = BatchTranslationState(
            loading = false,
            items = listOf(BatchBookItem(sampleBook(1L))),
            provider = Provider.OPENAI,
            model = "gpt-5.2",
            useBatchMode = true,
            budget = "10000",
        )
        assertTrue(state.batchCeilingConflict)
        assertFalse(state.canStart)

        val confirmed = state.copy(batchWithoutCeilingFor = "10000")
        assertFalse(confirmed.batchCeilingConflict)
        assertTrue(confirmed.canStart)
    }

    @Test
    fun removeBookAndExcludeActiveSupportUndoLastRemoval() {
        val item1 = BatchBookItem(sampleBook(1L, "Vol 1"), hasActiveOrQueuedJob = false)
        val item2 = BatchBookItem(sampleBook(2L, "Vol 2"), hasActiveOrQueuedJob = true, activeJobStatusLabel = "Em andamento")
        val item3 = BatchBookItem(sampleBook(3L, "Vol 3"), hasActiveOrQueuedJob = true, activeJobStatusLabel = "Na fila")

        val initial = BatchTranslationState(
            loading = false,
            items = listOf(item1, item2, item3),
            provider = Provider.OPENAI,
            model = "gpt-5.2",
        )
        assertFalse(initial.canUndoRemoval)

        // Removing a single book records it and undo restores it
        val afterRemoveOne = initial.removeBook(1L)
        assertEquals(listOf(2L, 3L), afterRemoveOne.items.map { it.book.id })
        assertTrue(afterRemoveOne.canUndoRemoval)
        assertEquals(listOf(1L), afterRemoveOne.lastRemovedItems.map { it.book.id })

        // No-op removal preserves existing undo state
        val afterNoOp = afterRemoveOne.removeBook(999L)
        assertEquals(afterRemoveOne, afterNoOp)

        val afterUndoOne = afterRemoveOne.undoLastRemoval()
        assertEquals(listOf(2L, 3L, 1L), afterUndoOne.items.map { it.book.id })
        assertFalse(afterUndoOne.canUndoRemoval)

        // Excluding active/queued books to an empty queue allows one-tap undo
        val allActive = BatchTranslationState(
            loading = false,
            items = listOf(item2, item3),
            provider = Provider.OPENAI,
            model = "gpt-5.2",
        )
        val afterExcludeAll = allActive.excludeActiveOrQueuedBooks()
        assertTrue(afterExcludeAll.items.isEmpty())
        assertTrue(afterExcludeAll.canUndoRemoval)
        assertEquals(listOf(2L, 3L), afterExcludeAll.lastRemovedItems.map { it.book.id })

        val afterUndoAll = afterExcludeAll.undoLastRemoval()
        assertEquals(listOf(2L, 3L), afterUndoAll.items.map { it.book.id })
        assertFalse(afterUndoAll.canUndoRemoval)
    }

    @Test
    fun startingBusyStateBlocksStartAndTracksEnqueueProgress() {
        val ready = BatchTranslationState(
            loading = false,
            items = listOf(BatchBookItem(sampleBook(1L, "Vol 1")), BatchBookItem(sampleBook(2L, "Vol 2"))),
            provider = Provider.OPENAI,
            model = "gpt-5.2",
            rejectedEfforts = setOf("high"),
        )
        assertTrue(ready.canStart)

        val busy = ready.copy(
            starting = true,
            enqueueProgress = BatchEnqueueProgress(currentIndex = 1, total = 2, currentTitle = "Vol 1"),
        )
        assertFalse(busy.canStart)
        assertEquals(1, busy.enqueueProgress?.currentIndex)
        assertEquals(2, busy.enqueueProgress?.total)
        assertEquals("Vol 1", busy.enqueueProgress?.currentTitle)
        assertTrue("high" in busy.rejectedEfforts)
        assertFalse("medium" in busy.rejectedEfforts)
    }

    @Test
    fun loadAllChunksForBookAndEnqueueRespectConfiguredMaxChunkChars() = runBlocking {
        val epubFile = createTempEpubWithParagraphs(paragraphCount = 8, charsPerParagraph = 400)
        try {
            val book = sampleBook(42L, "Chunked Book").copy(privatePath = epubFile.absolutePath)
            val smallChunks = TranslationJobPreparer.loadAllChunksForBook(book, maxChunkChars = 900)
            val largeChunks = TranslationJobPreparer.loadAllChunksForBook(book, maxChunkChars = 6_000)

            assertTrue(
                "Expected smaller maxChunkChars to produce more chunks ($smallChunks vs $largeChunks)",
                smallChunks.size > largeChunks.size,
            )

            val bookDao = FakeBookDao(listOf(book))
            val seriesDao = FakeSeriesDao()
            val translationDao = FakeTranslationDao()
            TranslationJobPreparer.enqueueBooksSequentially(
                books = listOf(book),
                config = PreparedTranslationJobConfig(
                    provider = Provider.OPENAI,
                    modelId = "gpt-5.2",
                    effort = null,
                    tokenBudget = null,
                    seriesId = null,
                    customInstructions = null,
                    useBatchMode = false,
                    useTranslationCache = false,
                    maxChunkChars = 900,
                ),
                seriesDao = seriesDao,
                bookDao = bookDao,
                translationDao = translationDao,
                nowProvider = { 12_345L },
                enqueueQueueManager = {},
            )

            val insertedJob = translationDao.insertedJobs.single()
            assertEquals(smallChunks.size, insertedJob.blockTotal)
            assertEquals(smallChunks.size, translationDao.insertedChunksByJob[insertedJob.id]?.size)
        } finally {
            epubFile.delete()
        }
    }

    private fun createTempEpubWithParagraphs(paragraphCount: Int, charsPerParagraph: Int): File {
        val file = Files.createTempFile("bookconverter-chunk-test", ".epub").toFile()
        val paragraphs = (1..paragraphCount).joinToString("\n") { idx ->
            "<p>Paragraph $idx: ${"x".repeat(charsPerParagraph)}</p>"
        }
        val entries = linkedMapOf(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Chunked Book</dc:title>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                  </spine>
                </package>
            """.trimIndent(),
            "OEBPS/ch1.xhtml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body>$paragraphs</body>
                </html>
            """.trimIndent(),
        )
        ZipOutputStream(file.outputStream()).use { zos ->
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.UTF_8)
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                crc = CRC32().apply { update(mimeBytes) }.value
            }
            zos.putNextEntry(mimeEntry)
            zos.write(mimeBytes)
            zos.closeEntry()

            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return file
    }

    @Test
    fun tryClaimBatchEnqueueOnlyAllowsOneConcurrentClaimAndGuardsScreenCallbacks() {
        val stateFlow = kotlinx.coroutines.flow.MutableStateFlow(
            BatchTranslationState(
                items = listOf(BatchBookItem(sampleBook(1L, "Dune")), BatchBookItem(sampleBook(2L, "Dune Messiah"))),
                provider = Provider.OPENAI,
                model = "gpt-4o-mini",
                starting = false,
            ),
        )

        val firstClaim = tryClaimBatchEnqueue(stateFlow)
        val secondClaim = tryClaimBatchEnqueue(stateFlow)

        assertTrue("First call must claim batch enqueue", firstClaim != null)
        assertNull("Second back-to-back call must be rejected synchronously", secondClaim)
        assertTrue(stateFlow.value.starting)
        assertEquals(BatchEnqueueProgress(1, 2, "Dune"), stateFlow.value.enqueueProgress)

        // Resetting starting allows a subsequent claim (e.g., retry after failure/cancellation).
        stateFlow.value = stateFlow.value.copy(starting = false, enqueueProgress = null)
        assertTrue(tryClaimBatchEnqueue(stateFlow) != null)
    }

    @Test
    fun batchTranslationScreenGuardsConsentAndNotificationCallbacksWhenStarting() {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/ui/translate/BatchTranslationScreen.kt"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/ui/translate/BatchTranslationScreen.kt"),
        )
        val src = candidates.first { it.isFile }.readText()

        assertTrue(
            "Consent confirm button must be disabled while state.starting is true",
            src.contains("enabled = !state.starting"),
        )
        val permissionBlock = src.substringAfter("ActivityResultContracts.RequestPermission()").substringBefore("val checkNotificationAndStart")
        assertTrue(
            "Notification permission callback must check !state.starting before calling enqueueAll",
            permissionBlock.contains("if (!state.starting)"),
        )
    }
}
