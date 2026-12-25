package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.MAX_CHUNK_CHARS
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.chunk
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookContextBuilder
import io.github.playertwo1.bookconverter.data.BookDao
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.ProviderTuning
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.SeriesDao
import io.github.playertwo1.bookconverter.data.TranslationCacheContext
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
        val translationByKey = HashMap<String, String>(uniqueKeys.size)
        for (slice in uniqueKeys.chunked(500)) {
            val hitKeys = ArrayList<String>()
            for (entry in translationDao.findCacheEntriesByKeys(slice)) {
                if (entry.translatedText.isNotBlank()) {
                    translationByKey[entry.cacheKey] = entry.translatedText
                    hitKeys += entry.cacheKey
                }
            }
            if (hitKeys.isNotEmpty()) {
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

    suspend fun lookupCachedSourceTexts(
        book: Book,
        seriesId: Long?,
        provider: Provider,
        model: String,
        customInstructions: String?,
        encodedSources: List<String>,
        seriesDao: SeriesDao,
        translationDao: TranslationDao,
    ): Map<String, String> {
        if (encodedSources.isEmpty()) return emptyMap()
        val snapshot = loadSeriesSnapshot(seriesDao, seriesId)
        val cacheContext = TranslationCacheContext(
            bookId = book.id,
            provider = provider.name,
            modelId = model,
            glossarySnapshot = snapshot.glossarySnapshot,
            styleNotesSnapshot = snapshot.styleNotesSnapshot,
            customInstructionsSnapshot = customInstructions,
            bookContext = BookContextBuilder.build(book, snapshot.series),
        )
        return findCachedTranslationsBySource(translationDao, cacheContext, encodedSources)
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

        val cachedBySource = if (config.useTranslationCache) {
            val cacheContext = TranslationCacheContext(
                bookId = book.id,
                provider = config.provider.name,
                modelId = config.modelId,
                glossarySnapshot = seriesSnapshot.glossarySnapshot,
                styleNotesSnapshot = seriesSnapshot.styleNotesSnapshot,
                customInstructionsSnapshot = config.customInstructions,
                bookContext = BookContextBuilder.build(book, seriesSnapshot.series),
            )
            findCachedTranslationsBySource(
                translationDao = translationDao,
                cacheContext = cacheContext,
                encodedSources = queuedChunks.map(Prompt::encode),
                now = now,
            )
        } else {
            emptyMap()
        }

        val chunkEntities = buildTranslationChunkEntities(
            chunks = queuedChunks,
            now = now,
            cachedTranslationsBySource = cachedBySource,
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
