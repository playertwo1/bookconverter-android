package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.content.pm.PackageManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.github.playertwo1.bookconverter.core.metadata.AggregatedSearchResponse
import io.github.playertwo1.bookconverter.core.metadata.BookMetadataAggregator
import io.github.playertwo1.bookconverter.core.metadata.BookMetadataQuery
import io.github.playertwo1.bookconverter.core.metadata.CoverDownloadResult
import io.github.playertwo1.bookconverter.core.metadata.CoverDownloader
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentDecision
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.core.metadata.FieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.FieldProvenanceEntry
import io.github.playertwo1.bookconverter.core.metadata.HardcoverMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.MetadataEnrichmentPolicy
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.OpenLibraryMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.PendingReviewDiff
import io.github.playertwo1.bookconverter.core.metadata.SourceSearchResult
import io.github.playertwo1.bookconverter.core.metadata.WikidataMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.normalizeIsbn
import io.github.playertwo1.bookconverter.core.metadata.normalizeSeriesPosition
import io.github.playertwo1.bookconverter.core.metadata.parseFieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.parseMetadataSources
import io.github.playertwo1.bookconverter.core.metadata.parsePendingReview
import io.github.playertwo1.bookconverter.core.metadata.parseRetryAfterMillis
import io.github.playertwo1.bookconverter.core.metadata.serializeFieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.serializeMetadataSources
import io.github.playertwo1.bookconverter.core.metadata.serializePendingReview
import io.github.playertwo1.bookconverter.core.metadata.trimToBriefSummary
import io.github.playertwo1.bookconverter.worker.MetadataEnrichmentWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

data class NormalizedQueryCacheKey(
    val isbn: String,
    val title: String,
    val author: String,
    val hasHardcoverToken: Boolean,
)

sealed interface EnrichmentOutcome {
    data class Applied(val book: Book, val decision: EnrichmentDecision) : EnrichmentOutcome
    data class NeedsReview(val book: Book) : EnrichmentOutcome
    data class NotFound(val book: Book) : EnrichmentOutcome
    data class WaitingNetwork(val book: Book) : EnrichmentOutcome
    data class Failed(val book: Book?, val message: String) : EnrichmentOutcome
    data class Skipped(val reason: String) : EnrichmentOutcome
}

/**
 * Coordinates automatic and manual-retry metadata enrichment:
 * - Strictly gates automatic calls behind [MetadataEnrichmentSettings.isOnlineAutoEnabled].
 * - Deduplicates simultaneous/repeated searches via normalized in-memory cache.
 * - Limits transient retries to [MAX_TRANSIENT_ATTEMPTS] before marking FAILED.
 * - Performs optimistic, transactional writes via [BookDao.updateMetadataIfUnchanged] so deleted
 *   or manually-edited books are never recreated or overwritten.
 */
class MetadataEnrichmentCoordinator internal constructor(
    private val bookDao: BookDao,
    private val seriesDao: SeriesDao?,
    private val settings: MetadataEnrichmentSettings,
    private val searchFn: suspend (BookMetadataQuery) -> AggregatedSearchResponse,
    private val hasHardcoverToken: () -> Boolean = { false },
    private val sleepFn: suspend (Long) -> Unit = { delay(it) },
    private val isNetworkAvailable: () -> Boolean = { true },
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val coverDownloader: CoverDownloader? = null,
    private val coversDir: File? = null,
) {
    private val cacheMutex = Mutex()
    private val responseCache = LinkedHashMap<NormalizedQueryCacheKey, AggregatedSearchResponse>()
    private val inFlightSearches = HashMap<NormalizedQueryCacheKey, CompletableDeferred<AggregatedSearchResponse>>()
    private val activeBookJobs = ConcurrentHashMap<Long, Job>()

    fun clearCache() {
        responseCache.clear()
    }

    fun cancelBook(bookId: Long) {
        activeBookJobs.remove(bookId)?.cancel()
    }

    fun cancelAll() {
        val keys = activeBookJobs.keys.toList()
        keys.forEach { key ->
            activeBookJobs.remove(key)?.cancel()
        }
    }

    suspend fun enrichBook(
        bookId: Long,
        expectedRevision: Int? = null,
        forceManualRetry: Boolean = false,
    ): EnrichmentOutcome {
        val currentJob = coroutineContext[Job]
        if (currentJob != null) {
            activeBookJobs.put(bookId, currentJob)?.takeIf { it !== currentJob }?.cancel()
        }
        try {
            val precheck = prepareBookForEnrichment(bookId, expectedRevision, forceManualRetry)
            if (precheck is PrecheckResult.Skip) return EnrichmentOutcome.Skipped(precheck.reason)
            val initialBook = (precheck as PrecheckResult.Ready).book
            val query = BookMetadataQuery(
                isbn = initialBook.isbn,
                title = if (initialBook.titleIsProvisional) null else initialBook.title,
                author = initialBook.author,
            )
            return when {
                query.isBlank -> markBlankQueryNotFound(initialBook)
                !isNetworkAvailable() -> markWaitingNetwork(initialBook)
                else -> runSearchAndCommit(initialBook, query, forceManualRetry)
            }
        } finally {
            if (currentJob != null) {
                activeBookJobs.remove(bookId, currentJob)
            }
        }
    }

    private sealed interface PrecheckResult {
        data class Ready(val book: Book) : PrecheckResult
        data class Skip(val reason: String) : PrecheckResult
    }

    private suspend fun prepareBookForEnrichment(
        bookId: Long,
        expectedRevision: Int?,
        forceManualRetry: Boolean,
    ): PrecheckResult {
        if (!forceManualRetry && !settings.isOnlineAutoEnabled()) {
            return PrecheckResult.Skip("Consentimento automático não concedido")
        }
        val initialBook = bookDao.byId(bookId) ?: return PrecheckResult.Skip("Livro excluído")
        if (expectedRevision != null && initialBook.metadataRevision != expectedRevision) {
            return PrecheckResult.Skip("Revisão alterada antes da busca")
        }
        if (!forceManualRetry && isDismissedForRevision(initialBook)) {
            return PrecheckResult.Skip("Sugestão já descartada para esta revisão")
        }
        val currentStatus = EnrichmentStatus.fromStorage(initialBook.enrichmentStatus)
        return if (!forceManualRetry && currentStatus == EnrichmentStatus.ENRICHED) {
            PrecheckResult.Skip("Livro já enriquecido")
        } else {
            PrecheckResult.Ready(initialBook)
        }
    }

    private fun isDismissedForRevision(book: Book): Boolean {
        val existingReview = parsePendingReview(book.pendingReviewJson) ?: return false
        return existingReview.dismissed && existingReview.revision == book.metadataRevision
    }

    private suspend fun markBlankQueryNotFound(initialBook: Book): EnrichmentOutcome {
        val updated = bookDao.updateMetadataIfUnchanged(initialBook) { fresh ->
            if (fresh.metadataRevision != initialBook.metadataRevision) return@updateMetadataIfUnchanged null
            fresh.copy(enrichmentStatus = EnrichmentStatus.NOT_FOUND.storageValue, pendingReviewJson = null)
        }
        return if (updated != null) EnrichmentOutcome.NotFound(updated) else EnrichmentOutcome.Skipped("Livro alterado ou excluído")
    }

    private suspend fun markWaitingNetwork(initialBook: Book): EnrichmentOutcome {
        val updated = bookDao.updateMetadataIfUnchanged(initialBook) { fresh ->
            if (fresh.metadataRevision != initialBook.metadataRevision) return@updateMetadataIfUnchanged null
            fresh.copy(enrichmentStatus = EnrichmentStatus.WAITING_NETWORK.storageValue)
        }
        return if (updated != null) EnrichmentOutcome.WaitingNetwork(updated) else EnrichmentOutcome.Skipped("Livro alterado ou excluído")
    }

    private suspend fun runSearchAndCommit(
        initialBook: Book,
        query: BookMetadataQuery,
        forceManualRetry: Boolean,
    ): EnrichmentOutcome {
        val searchResult = runCatching {
            executeWithRetries(query, bypassCache = forceManualRetry)
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
        val response = searchResult.getOrElse { err ->
            val failedBook = bookDao.updateMetadataIfUnchanged(initialBook) { fresh ->
                if (fresh.metadataRevision != initialBook.metadataRevision) return@updateMetadataIfUnchanged null
                fresh.copy(enrichmentStatus = EnrichmentStatus.FAILED.storageValue)
            }
            return EnrichmentOutcome.Failed(failedBook, err.message ?: "Falha na consulta")
        }
        return commitDecision(initialBook, response)
    }

    private suspend fun commitDecision(
        initialBook: Book,
        response: AggregatedSearchResponse,
    ): EnrichmentOutcome {
        // Re-read before committing so any deletion or manual edit during the network call wins.
        val latestBeforeCommit = bookDao.byId(initialBook.id)
            ?: return EnrichmentOutcome.Skipped("Livro excluído durante a busca")
        if (latestBeforeCommit != initialBook || latestBeforeCommit.metadataRevision != initialBook.metadataRevision) {
            return EnrichmentOutcome.Skipped("Livro editado manualmente durante a busca")
        }

        val seriesName = latestBeforeCommit.seriesId?.let { sid -> seriesDao?.byId(sid)?.name }
        val snapshot = latestBeforeCommit.toLocalBookSnapshot(seriesName = seriesName)
        val decision = MetadataEnrichmentPolicy.evaluate(
            local = snapshot,
            response = response,
            existingPendingReview = parsePendingReview(latestBeforeCommit.pendingReviewJson),
        )
        val committed = bookDao.updateMetadataIfUnchanged(latestBeforeCommit) { fresh ->
            if (fresh.metadataRevision != latestBeforeCommit.metadataRevision) return@updateMetadataIfUnchanged null
            val targetSeriesId = resolveTargetSeriesIdForDecision(fresh, decision)
            applyEnrichmentDecisionToBook(
                existing = fresh,
                decision = decision,
                targetSeriesId = targetSeriesId,
                currentSeriesName = seriesName,
            )
        } ?: return EnrichmentOutcome.Skipped("Livro alterado ou excluído antes da gravação")

        return when (decision) {
            is EnrichmentDecision.EditionConfirmed -> {
                if (latestBeforeCommit.coverPath != null &&
                    committed.coverPath == null &&
                    coversDir != null
                ) {
                    BookCoverManager.invalidateRemoteCover(
                        coverPath = latestBeforeCommit.coverPath,
                        coverSource = latestBeforeCommit.coverSource,
                        coversDir = coversDir,
                    )
                }
                val finalBook = downloadConfirmedCoverIfNeeded(committed, decision)
                EnrichmentOutcome.Applied(finalBook, decision)
            }
            is EnrichmentDecision.WorkOnly -> EnrichmentOutcome.Applied(committed, decision)
            is EnrichmentDecision.NeedsReview -> EnrichmentOutcome.NeedsReview(committed)
            is EnrichmentDecision.NotFound -> EnrichmentOutcome.NotFound(committed)
            is EnrichmentDecision.WaitingNetwork -> EnrichmentOutcome.WaitingNetwork(committed)
        }
    }

    private suspend fun downloadConfirmedCoverIfNeeded(
        book: Book,
        decision: EnrichmentDecision.EditionConfirmed,
    ): Book {
        val downloader = coverDownloader
        val dir = coversDir
        if (downloader == null || dir == null) return book
        val hasExistingCover = !book.coverPath.isNullOrBlank() && File(book.coverPath).isFile
        if (book.coverSource == BookCoverManager.COVER_SOURCE_LOCAL || hasExistingCover) {
            return book
        }
        val confirmedIsbn = decision.fieldsToApply[MetadataField.ISBN]?.value ?: book.isbn
        val result = downloader.downloadConfirmedCover(
            coverId = decision.coverId,
            confirmedIsbn = confirmedIsbn,
        )
        val savedPath = (result as? CoverDownloadResult.Success)?.let { success ->
            withContext(Dispatchers.IO) {
                BookCoverManager.saveRemoteCover(
                    rawBytes = success.bytes,
                    extension = success.extension,
                    bookSha256 = book.sha256,
                    coversDir = dir,
                    oldCoverPath = book.coverPath,
                    oldCoverSource = book.coverSource,
                )
            }
        } ?: return book

        val updated = bookDao.updateMetadataIfUnchanged(book) { fresh ->
            if (fresh.coverSource == BookCoverManager.COVER_SOURCE_LOCAL || fresh.metadataRevision != book.metadataRevision) {
                null
            } else {
                fresh.copy(
                    coverPath = savedPath,
                    coverSource = BookCoverManager.COVER_SOURCE_OPEN_LIBRARY,
                )
            }
        }
        if (updated == null) {
            BookCoverManager.invalidateRemoteCover(savedPath, BookCoverManager.COVER_SOURCE_OPEN_LIBRARY, dir)
        }
        return updated ?: book
    }

    suspend fun applyPendingReview(
        bookId: Long,
        selectedFields: Set<MetadataField>,
    ): Book? {
        if (selectedFields.isEmpty()) return null
        val current = bookDao.byId(bookId) ?: return null
        val review = parsePendingReview(current.pendingReviewJson) ?: return null
        if (review.dismissed || review.revision != current.metadataRevision) return null
        val chosenDiffs = review.diffs.filter { it.field in selectedFields }
        if (chosenDiffs.isEmpty()) return null

        val diffsByField = chosenDiffs.associateBy { it.field }
        var shouldInvalidateRemoteCover = false
        val updated = bookDao.updateMetadataIfUnchanged(current) { fresh ->
            if (fresh.metadataRevision != current.metadataRevision) return@updateMetadataIfUnchanged null
            val effectiveAuthor = diffsByField[MetadataField.AUTHOR]?.proposedValue?.trim()
                ?.takeIf { it.isNotEmpty() } ?: fresh.author
            val targetSeriesId = resolveSeriesIdForReview(
                book = fresh,
                proposedSeriesName = diffsByField[MetadataField.SERIES_NAME]?.proposedValue,
                effectiveAuthor = effectiveAuthor,
            )
            val result = applySelectedReviewDiffs(
                fresh = fresh,
                diffsByField = diffsByField,
                targetSeriesId = targetSeriesId,
            )
            shouldInvalidateRemoteCover = result.invalidateRemoteCover
            result.book
        }
        if (updated != null && shouldInvalidateRemoteCover && coversDir != null) {
            BookCoverManager.invalidateRemoteCover(current.coverPath, current.coverSource, coversDir)
        }
        return updated
    }

    private data class ReviewApplyResult(
        val book: Book,
        val invalidateRemoteCover: Boolean,
    )

    private fun applySelectedReviewDiffs(
        fresh: Book,
        diffsByField: Map<MetadataField, PendingReviewDiff>,
        targetSeriesId: Long?,
    ): ReviewApplyResult {
        val provenance = parseFieldProvenance(fresh.fieldSourcesJson).toMutableMap()
        val sources = parseMetadataSources(fresh.metadataSourcesJson).toMutableMap()

        fun applyValue(field: MetadataField, currentValue: String?): String? {
            val diff = diffsByField[field] ?: return currentValue
            val cleaned = cleanReviewFieldValue(field, diff.proposedValue) ?: return currentValue
            sources[field] = diff.source
            provenance[field] = FieldProvenanceEntry(
                provenance = FieldProvenance.MANUAL_PROTECTED,
                source = diff.source,
            )
            return cleaned
        }

        val newTitle = applyValue(MetadataField.TITLE, fresh.title) ?: fresh.title
        val newAuthor = applyValue(MetadataField.AUTHOR, fresh.author)
        val newIsbn = applyValue(MetadataField.ISBN, fresh.isbn)
        val newPublisher = applyValue(MetadataField.PUBLISHER, fresh.publisher)
        val newPublishedDate = applyValue(MetadataField.PUBLISHED_DATE, fresh.publishedDate)
        val newLanguage = applyValue(MetadataField.LANGUAGE, fresh.language)
        val newSummary = applyValue(MetadataField.SUMMARY, fresh.summary)
        val newSeriesPosition = if (targetSeriesId != null) {
            applyValue(MetadataField.SERIES_POSITION, fresh.seriesPosition)
        } else {
            fresh.seriesPosition
        }
        val seriesDiff = diffsByField[MetadataField.SERIES_NAME]
        if (seriesDiff != null && targetSeriesId != null) {
            sources[MetadataField.SERIES_NAME] = seriesDiff.source
            provenance[MetadataField.SERIES_NAME] = FieldProvenanceEntry(
                provenance = FieldProvenance.MANUAL_PROTECTED,
                source = seriesDiff.source,
            )
        }
        val isbnChanged = MetadataField.ISBN in diffsByField &&
            newIsbn != fresh.isbn &&
            fresh.coverSource != BookCoverManager.COVER_SOURCE_LOCAL
        val updatedBook = fresh.copy(
            title = newTitle,
            author = newAuthor,
            isbn = newIsbn,
            publisher = newPublisher,
            publishedDate = newPublishedDate,
            language = newLanguage,
            summary = newSummary,
            seriesId = targetSeriesId,
            seriesPosition = newSeriesPosition,
            coverPath = if (isbnChanged) null else fresh.coverPath,
            coverSource = if (isbnChanged) null else fresh.coverSource,
            metadataSourcesJson = serializeMetadataSources(sources),
            fieldSourcesJson = serializeFieldProvenance(provenance),
            metadataRevision = fresh.metadataRevision + 1,
            pendingReviewJson = null,
            enrichmentStatus = EnrichmentStatus.ENRICHED.storageValue,
            titleIsProvisional = if (MetadataField.TITLE in diffsByField && newTitle != fresh.title) {
                false
            } else {
                fresh.titleIsProvisional
            },
        )
        return ReviewApplyResult(book = updatedBook, invalidateRemoteCover = isbnChanged)
    }

    private fun cleanReviewFieldValue(field: MetadataField, raw: String): String? = when (field) {
        MetadataField.ISBN -> normalizeIsbn(raw) ?: raw.trim()
        MetadataField.SERIES_POSITION -> normalizeSeriesPosition(raw) ?: raw.trim()
        MetadataField.SUMMARY, MetadataField.SERIES_SUMMARY -> trimToBriefSummary(raw, maxChars = 400) ?: raw.trim()
        else -> raw.trim()
    }.takeIf { it.isNotEmpty() }

    private suspend fun resolveSeriesIdForReview(
        book: Book,
        proposedSeriesName: String?,
        effectiveAuthor: String?,
    ): Long? {
        val cleanName = proposedSeriesName?.trim()?.takeIf { it.isNotEmpty() } ?: return book.seriesId
        val dao = seriesDao ?: return book.seriesId
        val matches = dao.findAllByNameIgnoreCase(cleanName)
        if (matches.isNotEmpty()) {
            return matchExistingSeriesForAuthor(
                matches = matches,
                cleanAuthor = effectiveAuthor,
                seriesDao = dao,
                now = nowProvider(),
            )?.id ?: book.seriesId
        }
        val created = Series(
            name = cleanName,
            author = effectiveAuthor?.trim()?.takeIf { it.isNotEmpty() },
            styleNotes = "",
            glossaryVersion = 1,
            createdAt = nowProvider(),
            updatedAt = nowProvider(),
        )
        return dao.insertSeries(created)
    }

    suspend fun dismissPendingReview(bookId: Long): Book? {
        val current = bookDao.byId(bookId) ?: return null
        val review = parsePendingReview(current.pendingReviewJson)
            ?: return bookDao.updateMetadataIfUnchanged(current) { fresh ->
                fresh.copy(enrichmentStatus = EnrichmentStatus.LOCAL_ONLY.storageValue, pendingReviewJson = null)
            }
        val dismissedReview = review.copy(revision = current.metadataRevision, dismissed = true)
        return bookDao.updateMetadataIfUnchanged(current) { fresh ->
            if (fresh.metadataRevision != current.metadataRevision) return@updateMetadataIfUnchanged null
            fresh.copy(
                enrichmentStatus = EnrichmentStatus.LOCAL_ONLY.storageValue,
                pendingReviewJson = serializePendingReview(dismissedReview),
            )
        }
    }

    /**
     * Records a manual edit to specific fields, bumping [Book.metadataRevision] and marking
     * those fields as [FieldProvenance.MANUAL_PROTECTED] (even if the user cleared them to empty).
     */
    suspend fun recordManualEdit(
        bookId: Long,
        editedFields: Set<MetadataField>,
        transform: (Book) -> Book,
    ): Book? {
        val current = bookDao.byId(bookId) ?: return null
        return bookDao.updateMetadataIfUnchanged(current) { fresh ->
            val updated = transform(fresh)
            val provenance = parseFieldProvenance(updated.fieldSourcesJson).toMutableMap()
            editedFields.forEach { field ->
                provenance[field] = FieldProvenanceEntry(provenance = FieldProvenance.MANUAL_PROTECTED)
            }
            val isbnChanged = MetadataField.ISBN in editedFields &&
                updated.isbn != fresh.isbn &&
                fresh.coverSource != BookCoverManager.COVER_SOURCE_LOCAL
            if (isbnChanged && coversDir != null) {
                BookCoverManager.invalidateRemoteCover(fresh.coverPath, fresh.coverSource, coversDir)
            }
            updated.copy(
                coverPath = if (isbnChanged) null else updated.coverPath,
                coverSource = if (isbnChanged) null else updated.coverSource,
                metadataRevision = fresh.metadataRevision + 1,
                fieldSourcesJson = serializeFieldProvenance(provenance),
                pendingReviewJson = null,
                enrichmentStatus = EnrichmentStatus.ENRICHED.storageValue,
            )
        }
    }

    private suspend fun resolveTargetSeriesIdForDecision(
        book: Book,
        decision: EnrichmentDecision,
    ): Long? {
        if (book.seriesId != null || seriesDao == null) return book.seriesId
        val fieldsToApply = when (decision) {
            is EnrichmentDecision.EditionConfirmed -> decision.fieldsToApply
            is EnrichmentDecision.WorkOnly -> decision.fieldsToApply
            else -> return book.seriesId
        }
        val proposedSeriesName = fieldsToApply[MetadataField.SERIES_NAME]?.value?.trim()?.takeIf { it.isNotEmpty() }
            ?: return book.seriesId
        val matches = seriesDao.findAllByNameIgnoreCase(proposedSeriesName)
        if (matches.isNotEmpty()) {
            return matchExistingSeriesForAuthor(
                matches = matches,
                cleanAuthor = book.author,
                seriesDao = seriesDao,
                now = nowProvider(),
            )?.id
        }
        val created = Series(
            name = proposedSeriesName,
            author = book.author?.trim()?.takeIf { it.isNotEmpty() },
            styleNotes = "",
            glossaryVersion = 1,
            createdAt = nowProvider(),
            updatedAt = nowProvider(),
        )
        return seriesDao.insertSeries(created)
    }

    private suspend fun executeWithRetries(
        query: BookMetadataQuery,
        bypassCache: Boolean,
    ): AggregatedSearchResponse {
        var attempt = 0
        var lastResponse: AggregatedSearchResponse? = null
        while (attempt < MAX_TRANSIENT_ATTEMPTS) {
            attempt++
            val response = searchWithDeduplication(query, bypassCache = bypassCache || attempt > 1)
            lastResponse = response

            val hasCandidates = response.candidates.isNotEmpty()
            val allFailed = response.activeSources.isEmpty() && response.failedSources.isNotEmpty()
            val allTransient = allFailed && response.failedSources.all { isTransientFailure(it) }

            if (hasCandidates || !allTransient) {
                return response
            }
            if (attempt < MAX_TRANSIENT_ATTEMPTS) {
                val retryAfterMs = response.failedSources.mapNotNull { extractRetryAfterDelayMs(it.message) }.maxOrNull()
                val backoffMs = retryAfterMs ?: (BASE_RETRY_DELAY_MS * attempt)
                sleepFn(backoffMs.coerceAtMost(MAX_RETRY_DELAY_MS))
            }
        }
        val reason = lastResponse?.failedSources?.joinToString("; ") { "${it.source.displayName}: ${it.message}" }
            ?: "Limite de tentativas atingido"
        throw TransientEnrichmentExhaustedException(reason)
    }

    private suspend fun searchWithDeduplication(
        query: BookMetadataQuery,
        bypassCache: Boolean,
    ): AggregatedSearchResponse {
        val key = NormalizedQueryCacheKey(
            isbn = MetadataEnrichmentPolicy.normalizeForExactMatch(query.normalizedIsbn).orEmpty(),
            title = MetadataEnrichmentPolicy.normalizeForExactMatch(query.cleanTitle).orEmpty(),
            author = MetadataEnrichmentPolicy.normalizeForExactMatch(query.cleanAuthor).orEmpty(),
            hasHardcoverToken = hasHardcoverToken(),
        )

        var owner = false
        val deferred = cacheMutex.withLock {
            if (!bypassCache) {
                responseCache[key]?.let { return it }
            }
            val existing = inFlightSearches[key]
            if (existing != null) {
                existing
            } else {
                owner = true
                CompletableDeferred<AggregatedSearchResponse>().also { inFlightSearches[key] = it }
            }
        }

        if (!owner) {
            return try {
                deferred.await()
            } catch (_: CancellationException) {
                // Only the owner was cancelled (its book was deleted or edited): search for ourselves.
                coroutineContext.ensureActive()
                searchWithDeduplication(query, bypassCache)
            }
        }

        return runCatching {
            val result = searchFn(query)
            cacheMutex.withLock {
                if (result.activeSources.isNotEmpty()) {
                    if (responseCache.size >= MAX_CACHE_ENTRIES) {
                        val oldestKey = responseCache.keys.firstOrNull()
                        if (oldestKey != null) responseCache.remove(oldestKey)
                    }
                    responseCache[key] = result
                }
                inFlightSearches.remove(key)
            }
            deferred.complete(result)
            result
        }.onFailure { t ->
            withContext(NonCancellable) {
                cacheMutex.withLock {
                    inFlightSearches.remove(key)
                }
                deferred.completeExceptionally(t)
            }
        }.getOrThrow()
    }

    private fun isTransientFailure(failed: SourceSearchResult.Failed): Boolean {
        val lower = failed.message.lowercase(Locale.ROOT)
        return "sem conexão" in lower ||
            "tempo esgotado" in lower ||
            "timeout" in lower ||
            "429" in lower ||
            "limite de requisições" in lower ||
            "500" in lower ||
            "502" in lower ||
            "503" in lower ||
            "504" in lower
    }

    private fun extractRetryAfterDelayMs(message: String): Long? {
        val parsed = parseRetryAfterMillis(message, nowProvider())
        if (parsed != null) return parsed
        val secMatch = RETRY_SECONDS_REGEX.find(message)?.groupValues?.getOrNull(1)?.toLongOrNull()
        return secMatch?.times(1000L)
    }

    private class TransientEnrichmentExhaustedException(message: String) : Exception(message)

    companion object {
        const val MAX_TRANSIENT_ATTEMPTS = 3
        private const val BASE_RETRY_DELAY_MS = 1_000L
        private const val MAX_RETRY_DELAY_MS = 30_000L
        private const val MAX_CACHE_ENTRIES = 128
        private val RETRY_SECONDS_REGEX = Regex("(\\d+)\\s*s")

        const val TAG_ALL = "metadata_enrichment"
        fun tagForBook(bookId: Long): String = "metadata_enrichment_book_$bookId"
        fun uniqueWorkName(bookId: Long, revision: Int): String = "metadata_enrichment_${bookId}_rev_$revision"

        @Volatile
        private var instance: MetadataEnrichmentCoordinator? = null
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun get(context: Context): MetadataEnrichmentCoordinator {
            val app = context.applicationContext
            return instance ?: synchronized(this) {
                instance ?: buildDefault(app).also { instance = it }
            }
        }

        private fun buildDefault(app: Context): MetadataEnrichmentCoordinator {
            val db = AppDatabase.get(app)
            val providerSettings = ProviderSettings(app)
            val enrichmentSettings = MetadataEnrichmentSettings(app)
            val appVersion = runCatching {
                app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0L)).versionName.orEmpty()
            }.getOrDefault("1.0")
            val aggregator = BookMetadataAggregator(
                listOf(
                    OpenLibraryMetadataProvider(appVersion = appVersion),
                    WikidataMetadataProvider(appVersion = appVersion),
                    HardcoverMetadataProvider(
                        tokenProvider = { providerSettings.hardcoverToken() },
                        appVersion = appVersion,
                    ),
                ),
            )
            return MetadataEnrichmentCoordinator(
                bookDao = db.books(),
                seriesDao = db.series(),
                settings = enrichmentSettings,
                searchFn = { query -> aggregator.search(query) },
                hasHardcoverToken = { providerSettings.hasHardcoverToken() },
                coverDownloader = CoverDownloader(appVersion = appVersion),
                coversDir = File(app.filesDir, "covers"),
            )
        }

        suspend fun scheduleBookEnrichment(context: Context, bookId: Long, metadataRevision: Int) {
            val app = context.applicationContext
            val mode = MetadataEnrichmentSettings(app).currentMode()
            if (mode == MetadataEnrichmentMode.LOCAL_ONLY) return
            val bookDao = AppDatabase.get(app).books()
            val current = bookDao.byId(bookId)
            if (current == null || current.metadataRevision != metadataRevision) return
            val status = EnrichmentStatus.fromStorage(current.enrichmentStatus)
            val target = when (status) {
                EnrichmentStatus.LOCAL_ONLY -> bookDao.updateMetadataIfUnchanged(current) { fresh ->
                    if (fresh.metadataRevision == metadataRevision) {
                        fresh.copy(enrichmentStatus = EnrichmentStatus.QUEUED.storageValue)
                    } else {
                        null
                    }
                }
                EnrichmentStatus.QUEUED,
                EnrichmentStatus.WAITING_NETWORK,
                -> current
                else -> null
            } ?: return
            // Undecided: stays QUEUED with no network call; reconcilePending picks it up on consent.
            if (mode != MetadataEnrichmentMode.ONLINE_AUTO) return
            enqueueWorker(app, target.id, target.metadataRevision, forceManualRetry = false)
        }

        fun scheduleManualRetry(context: Context, bookId: Long, metadataRevision: Int) {
            enqueueWorker(context.applicationContext, bookId, metadataRevision, forceManualRetry = true)
        }

        private fun enqueueWorker(
            app: Context,
            bookId: Long,
            metadataRevision: Int,
            forceManualRetry: Boolean,
        ) {
            val request = OneTimeWorkRequestBuilder<MetadataEnrichmentWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setInputData(
                    workDataOf(
                        MetadataEnrichmentWorker.KEY_BOOK_ID to bookId,
                        MetadataEnrichmentWorker.KEY_EXPECTED_REVISION to metadataRevision,
                        MetadataEnrichmentWorker.KEY_FORCE_MANUAL_RETRY to forceManualRetry,
                    ),
                )
                .addTag(TAG_ALL)
                .addTag(tagForBook(bookId))
                .build()

            WorkManager.getInstance(app).enqueueUniqueWork(
                uniqueWorkName(bookId, metadataRevision),
                ExistingWorkPolicy.KEEP,
                request,
            )
        }

        fun cancelBookEnrichment(context: Context, bookId: Long) {
            val app = context.applicationContext
            get(app).cancelBook(bookId)
            runCatching {
                WorkManager.getInstance(app).cancelAllWorkByTag(tagForBook(bookId))
            }
        }

        fun cancelAllPending(context: Context) {
            val app = context.applicationContext
            get(app).cancelAll()
            runCatching {
                WorkManager.getInstance(app).cancelAllWorkByTag(TAG_ALL)
            }
        }

        /** Drops the singleton and its DAOs. Must run before the database is closed (backup restore). */
        fun reset(context: Context) {
            cancelAllPending(context)
            synchronized(this) { instance = null }
        }

        suspend fun reconcilePending(context: Context) {
            val app = context.applicationContext
            reconcilePendingBooks(
                bookDao = AppDatabase.get(app).books(),
                settings = MetadataEnrichmentSettings(app),
            ) { bookId, revision ->
                scheduleBookEnrichment(app, bookId, revision)
            }
        }

        internal suspend fun reconcilePendingBooks(
            bookDao: BookDao,
            settings: MetadataEnrichmentSettings,
            onSchedule: suspend (bookId: Long, metadataRevision: Int) -> Unit,
        ) {
            if (!settings.isOnlineAutoEnabled()) return
            val books = bookDao.all().first()
            books.forEach { book ->
                val status = EnrichmentStatus.fromStorage(book.enrichmentStatus)
                if (status == EnrichmentStatus.QUEUED ||
                    status == EnrichmentStatus.WAITING_NETWORK
                ) {
                    val review = parsePendingReview(book.pendingReviewJson)
                    val dismissedSameRev = review != null && review.dismissed && review.revision == book.metadataRevision
                    if (!dismissedSameRev) {
                        onSchedule(book.id, book.metadataRevision)
                    }
                }
            }
        }

        fun triggerReconcileAsync(context: Context) {
            val app = context.applicationContext
            scope.launch {
                reconcilePending(app)
            }
        }
    }
}
