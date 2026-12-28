package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_PARAGRAPHS
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.MAX_CHUNK_CHARS
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.chunk
import io.github.playertwo1.bookconverter.core.translate.clampSlidingWindowParagraphs
import io.github.playertwo1.bookconverter.core.translate.computePrecedingContextsForChunks
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookContextBuilder
import io.github.playertwo1.bookconverter.data.BookDao
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.ProviderTuning
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.SeriesDao
import io.github.playertwo1.bookconverter.data.TranslationCacheContext
import io.github.playertwo1.bookconverter.data.TranslationCachePolicy
import io.github.playertwo1.bookconverter.data.TranslationDao
import io.github.playertwo1.bookconverter.data.TranslationJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

internal data class SeriesSnapshot(
    val series: Series? = null,
    val glossarySnapshot: String? = null,
    val styleNotesSnapshot: String? = null,
    val glossaryVersion: Int? = null,
)

internal data class PreparedTranslationJobConfig(
    val provider: Provider,
    val modelId: String,
    val effort: String?,
    val tokenBudget: Long?,
    val seriesId: Long?,
    val customInstructions: String?,
    val useBatchMode: Boolean,
    val useTranslationCache: Boolean,
    val maxChunkChars: Int = MAX_CHUNK_CHARS,
    val useSlidingWindowContext: Boolean = false,
    val slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
)

internal data class PreparedJobResult(
    val bookId: Long,
    val jobId: Long,
    val allCached: Boolean,
)

internal data class BatchBookEnqueueFailure(
    val bookId: Long,
    val bookTitle: String,
    val reason: String,
)

internal data class BatchEnqueueResult(
    val createdJobs: List<PreparedJobResult>,
    val failures: List<BatchBookEnqueueFailure>,
) {
    val hasQueuedJobs: Boolean get() = createdJobs.any { !it.allCached }
}

internal object TranslationJobPreparer {

    suspend fun loadSeriesSnapshot(
        seriesDao: SeriesDao,
        seriesId: Long?,
    ): SeriesSnapshot {
        val series = seriesId?.let { seriesDao.byId(it) } ?: return SeriesSnapshot()
        val entries = seriesDao.glossaryForSeries(series.id)
        val terms = entries.map { entry ->
            GlossaryTerm(
                source = entry.sourceTerm,
                target = entry.targetTerm,
                notes = entry.notes,
            )
        }
        return SeriesSnapshot(
            series = series,
            glossarySnapshot = Glossary.serializeSnapshot(terms),
            styleNotesSnapshot = series.styleNotes.takeIf { it.isNotBlank() },
            glossaryVersion = series.glossaryVersion,
        )
    }

    suspend fun findCachedTranslationsBySource(
        translationDao: TranslationDao,
        cacheContext: TranslationCacheContext,
        encodedSources: List<String>,
        now: Long = System.currentTimeMillis(),
        ttlMs: Long = TranslationCachePolicy.DEFAULT_TTL_MS,
        touchOnHit: Boolean = true,
    ): Map<String, String> {
        if (encodedSources.isEmpty()) return emptyMap()
        val keyBySource = LinkedHashMap<String, String>(encodedSources.size)
        val uniqueKeys = ArrayList<String>(encodedSources.size)
        for (source in encodedSources) {
            if (source !in keyBySource) {
                val key = cacheContext.buildKeyParts(source).cacheKey
                keyBySource[source] = key
                uniqueKeys += key
            }
        }
        val minUpdatedAt = if (ttlMs > 0L) now - ttlMs else 0L
        val translationByKey = HashMap<String, String>(uniqueKeys.size)
        for (slice in uniqueKeys.chunked(500)) {
            val hitKeys = ArrayList<String>()
            for (entry in translationDao.findCacheEntriesByKeys(slice, minUpdatedAt)) {
                if (entry.translatedText.isNotBlank()) {
                    translationByKey[entry.cacheKey] = entry.translatedText
                    hitKeys += entry.cacheKey
                }
            }
            if (touchOnHit && hitKeys.isNotEmpty()) {
                translationDao.touchCacheEntries(hitKeys, now)
            }
        }
        if (translationByKey.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>(translationByKey.size)
        for ((source, key) in keyBySource) {
            val translated = translationByKey[key]
            if (translated != null) {
                result[source] = translated
            }
        }
        return result
    }

    suspend fun findCachedTranslationsByIndex(
        translationDao: TranslationDao,
        cacheContext: TranslationCacheContext,
        encodedSources: List<String>,
        precedingContexts: List<String?> = emptyList(),
        now: Long = System.currentTimeMillis(),
        ttlMs: Long = TranslationCachePolicy.DEFAULT_TTL_MS,
        touchOnHit: Boolean = true,
    ): Map<Int, String> {
        if (encodedSources.isEmpty()) return emptyMap()
        val keyByIndex = ArrayList<String>(encodedSources.size)
        val uniqueKeysSet = LinkedHashSet<String>(encodedSources.size)
        for (index in encodedSources.indices) {
            val preceding = precedingContexts.getOrNull(index)
            val key = cacheContext.buildKeyParts(encodedSources[index], preceding).cacheKey
            keyByIndex += key
            uniqueKeysSet += key
        }
        val minUpdatedAt = if (ttlMs > 0L) now - ttlMs else 0L
        val translationByKey = HashMap<String, String>(uniqueKeysSet.size)
        for (slice in uniqueKeysSet.toList().chunked(500)) {
            val hitKeys = ArrayList<String>()
            for (entry in translationDao.findCacheEntriesByKeys(slice, minUpdatedAt)) {
                if (entry.translatedText.isNotBlank()) {
                    translationByKey[entry.cacheKey] = entry.translatedText
                    hitKeys += entry.cacheKey
                }
            }
            if (touchOnHit && hitKeys.isNotEmpty()) {
                translationDao.touchCacheEntries(hitKeys, now)
            }
        }
        if (translationByKey.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Int, String>(translationByKey.size)
        for (index in keyByIndex.indices) {
            val translated = translationByKey[keyByIndex[index]]
            if (translated != null) {
                result[index] = translated
            }
        }
        return result
    }

    data class CacheLookupQuery(
        val book: Book,
        val seriesId: Long?,
        val provider: Provider,
        val model: String,
        val customInstructions: String?,
        val useSlidingWindowContext: Boolean = false,
        val slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    )

    suspend fun lookupCachedSourceTexts(
        query: CacheLookupQuery,
        encodedSources: List<String>,
        seriesDao: SeriesDao,
        translationDao: TranslationDao,
        precedingContexts: List<String?> = emptyList(),
        now: Long = System.currentTimeMillis(),
        ttlMs: Long = TranslationCachePolicy.DEFAULT_TTL_MS,
        touchOnHit: Boolean = false,
    ): Map<String, String> {
        if (encodedSources.isEmpty()) return emptyMap()
        val snapshot = loadSeriesSnapshot(seriesDao, query.seriesId)
        val cacheContext = TranslationCacheContext(
            bookId = query.book.id,
            provider = query.provider.name,
            modelId = query.model,
            glossarySnapshot = snapshot.glossarySnapshot,
            styleNotesSnapshot = snapshot.styleNotesSnapshot,
            customInstructionsSnapshot = query.customInstructions,
            bookContext = BookContextBuilder.build(query.book, snapshot.series),
            useSlidingWindowContext = query.useSlidingWindowContext,
            slidingWindowParagraphLimit = clampSlidingWindowParagraphs(query.slidingWindowParagraphLimit),
        )
        if (!query.useSlidingWindowContext) {
            return findCachedTranslationsBySource(
                translationDao = translationDao,
                cacheContext = cacheContext,
                encodedSources = encodedSources,
                now = now,
                ttlMs = ttlMs,
                touchOnHit = touchOnHit,
            )
        }
        val byIndex = findCachedTranslationsByIndex(
            translationDao = translationDao,
            cacheContext = cacheContext,
            encodedSources = encodedSources,
            precedingContexts = precedingContexts,
            now = now,
            ttlMs = ttlMs,
            touchOnHit = touchOnHit,
        )
        val result = LinkedHashMap<String, String>(byIndex.size)
        for ((index, translated) in byIndex) {
            result[encodedSources[index]] = translated
        }
        return result
    }

    suspend fun countCachedChunks(
        query: CacheLookupQuery,
        chunks: List<Chunk>,
        seriesDao: SeriesDao,
        translationDao: TranslationDao,
        now: Long = System.currentTimeMillis(),
        ttlMs: Long = TranslationCachePolicy.DEFAULT_TTL_MS,
        touchOnHit: Boolean = false,
    ): Int {
        if (chunks.isEmpty()) return 0
        val snapshot = loadSeriesSnapshot(seriesDao, query.seriesId)
        val clampedLimit = clampSlidingWindowParagraphs(query.slidingWindowParagraphLimit)
        val cacheContext = TranslationCacheContext(
            bookId = query.book.id,
            provider = query.provider.name,
            modelId = query.model,
            glossarySnapshot = snapshot.glossarySnapshot,
            styleNotesSnapshot = snapshot.styleNotesSnapshot,
            customInstructionsSnapshot = query.customInstructions,
            bookContext = BookContextBuilder.build(query.book, snapshot.series),
            useSlidingWindowContext = query.useSlidingWindowContext,
            slidingWindowParagraphLimit = clampedLimit,
        )
        val encodedSources = chunks.map(Prompt::encode)
        val precedingContexts = computePrecedingContextsForChunks(
            chunks = chunks,
            enabled = query.useSlidingWindowContext,
            paragraphLimit = clampedLimit,
        )
        return findCachedTranslationsByIndex(
            translationDao = translationDao,
            cacheContext = cacheContext,
            encodedSources = encodedSources,
            precedingContexts = precedingContexts,
            now = now,
            ttlMs = ttlMs,
            touchOnHit = touchOnHit,
        ).size
    }

    fun loadAllChunksForBook(
        book: Book,
        filterRules: ContentFilterRules = ContentFilterRules.DEFAULT,
        maxChunkChars: Int = MAX_CHUNK_CHARS,
    ): List<Chunk> = Epub.open(File(book.privatePath)).use { epub ->
        val clampedMaxChars = maxChunkChars.coerceIn(
            ProviderTuning.MIN_CHUNK_CHARS,
            ProviderTuning.MAX_CHUNK_CHARS,
        )
        val spineChunks = chunk(epub.blocks(filterRules), clampedMaxChars)
        if (spineChunks.isEmpty()) return@use emptyList()
        val metadataAndTocChunks = chunk(epub.metadataAndTocBlocks(), clampedMaxChars)
        metadataAndTocChunks + spineChunks
    }

    suspend fun prepareAndCreateJob(
        book: Book,
        queuedChunks: List<Chunk>,
        config: PreparedTranslationJobConfig,
        seriesSnapshot: SeriesSnapshot,
        now: Long,
        bookDao: BookDao,
        translationDao: TranslationDao,
    ): PreparedJobResult {
        if (book.seriesId != config.seriesId) {
            bookDao.setSeries(book.id, config.seriesId)
        }

        val clampedParagraphLimit = clampSlidingWindowParagraphs(config.slidingWindowParagraphLimit)
        val precedingContexts = computePrecedingContextsForChunks(
            chunks = queuedChunks,
            enabled = config.useSlidingWindowContext,
            paragraphLimit = clampedParagraphLimit,
        )
        val cachedByIndex = if (config.useTranslationCache) {
            val cacheContext = TranslationCacheContext(
                bookId = book.id,
                provider = config.provider.name,
                modelId = config.modelId,
                glossarySnapshot = seriesSnapshot.glossarySnapshot,
                styleNotesSnapshot = seriesSnapshot.styleNotesSnapshot,
                customInstructionsSnapshot = config.customInstructions,
                bookContext = BookContextBuilder.build(book, seriesSnapshot.series),
                useSlidingWindowContext = config.useSlidingWindowContext,
                slidingWindowParagraphLimit = clampedParagraphLimit,
            )
            findCachedTranslationsByIndex(
                translationDao = translationDao,
                cacheContext = cacheContext,
                encodedSources = queuedChunks.map(Prompt::encode),
                precedingContexts = precedingContexts,
                now = now,
            )
        } else {
            emptyMap()
        }

        val chunkEntities = buildTranslationChunkEntities(
            chunks = queuedChunks,
            now = now,
            cachedTranslationsByIndex = cachedByIndex,
        )
        val cachedDoneCount = chunkEntities.count { it.status == ChunkStatus.COMPLETED }
        val allCached = cachedDoneCount == chunkEntities.size && chunkEntities.isNotEmpty()

        val job = TranslationJob(
            bookId = book.id,
            status = if (allCached) JobStatus.COMPLETED else JobStatus.QUEUED,
            provider = config.provider.name,
            modelId = config.modelId,
            effort = config.effort,
            tokenBudget = if (config.useBatchMode) null else config.tokenBudget,
            blockTotal = queuedChunks.size,
            blockDone = cachedDoneCount,
            inputTokens = 0,
            outputTokens = 0,
            failureReason = null,
            createdAt = now,
            updatedAt = now,
            seriesId = config.seriesId,
            glossaryVersion = seriesSnapshot.glossaryVersion,
            glossarySnapshot = seriesSnapshot.glossarySnapshot,
            styleNotesSnapshot = seriesSnapshot.styleNotesSnapshot,
            customInstructionsSnapshot = config.customInstructions,
            executionMode = if (config.useBatchMode) "BATCH" else "SYNC",
            useSlidingWindowContext = config.useSlidingWindowContext,
            slidingWindowParagraphLimit = clampedParagraphLimit,
        )

        val jobId = translationDao.createJobWithChunks(job, chunkEntities)
        return PreparedJobResult(
            bookId = book.id,
            jobId = jobId,
            allCached = allCached,
        )
    }

    /**
     * Parses, chunks, and enqueues each book sequentially one at a time so only one EPUB's chunks
     * are held in memory at once. Guarantees strictly increasing `createdAt` timestamps so the
     * background queue processes books in the exact order given.
     */
    suspend fun enqueueBooksSequentially(
        books: List<Book>,
        config: PreparedTranslationJobConfig,
        seriesDao: SeriesDao,
        bookDao: BookDao,
        translationDao: TranslationDao,
        loadChunksForBook: suspend (Book) -> List<Chunk> = { book -> loadAllChunksForBook(book, maxChunkChars = config.maxChunkChars) },
        nowProvider: () -> Long = System::currentTimeMillis,
        onBookProgress: (index: Int, total: Int, book: Book) -> Unit = { _, _, _ -> },
        enqueueQueueManager: () -> Unit,
    ): BatchEnqueueResult {
        if (books.isEmpty()) {
            return BatchEnqueueResult(emptyList(), emptyList())
        }
        val seriesSnapshot = loadSeriesSnapshot(seriesDao, config.seriesId)
        val created = ArrayList<PreparedJobResult>(books.size)
        val failures = ArrayList<BatchBookEnqueueFailure>()
        var lastTimestamp = Long.MIN_VALUE

        try {
            for ((index, book) in books.withIndex()) {
                currentCoroutineContext().ensureActive()
                onBookProgress(index, books.size, book)
                try {
                    val queuedChunks = loadChunksForBook(book)
                    if (queuedChunks.isEmpty()) {
                        failures += BatchBookEnqueueFailure(
                            bookId = book.id,
                            bookTitle = book.title,
                            reason = "Nenhum texto traduzível encontrado.",
                        )
                        continue
                    }
                    currentCoroutineContext().ensureActive()
                    val rawNow = nowProvider()
                    val timestamp = if (lastTimestamp == Long.MIN_VALUE) {
                        rawNow
                    } else {
                        maxOf(rawNow, lastTimestamp + 1L)
                    }
                    lastTimestamp = timestamp
                    created += prepareAndCreateJob(
                        book = book,
                        queuedChunks = queuedChunks,
                        config = config,
                        seriesSnapshot = seriesSnapshot,
                        now = timestamp,
                        bookDao = bookDao,
                        translationDao = translationDao,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    failures += BatchBookEnqueueFailure(
                        bookId = book.id,
                        bookTitle = book.title,
                        reason = e.message ?: e.javaClass.simpleName,
                    )
                }
            }
        } finally {
            if (created.any { !it.allCached }) {
                enqueueQueueManager()
            }
        }

        return BatchEnqueueResult(createdJobs = created, failures = failures)
    }
}
