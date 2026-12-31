package io.github.playertwo1.bookconverter.ui.translate

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.epub.ContentFilterEvaluator
import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.epub.ContentFilterStats
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubFilterSession
import io.github.playertwo1.bookconverter.core.epub.TocEntry
import io.github.playertwo1.bookconverter.core.metadata.AggregatedSearchResponse
import io.github.playertwo1.bookconverter.core.metadata.BookMetadataAggregator
import io.github.playertwo1.bookconverter.core.metadata.BookMetadataQuery
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.core.metadata.HardcoverMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.OpenLibraryMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.WikidataMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.parsePendingReview
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.CostEstimate
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_ENABLED
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_PARAGRAPHS
import io.github.playertwo1.bookconverter.core.translate.Estimate
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.ModelPriceRate
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.core.translate.PreviewResult
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.averagePrecedingContextChars
import io.github.playertwo1.bookconverter.core.translate.chunk
import io.github.playertwo1.bookconverter.core.translate.clampSlidingWindowParagraphs
import io.github.playertwo1.bookconverter.core.translate.computePrecedingContextsForChunks
import io.github.playertwo1.bookconverter.core.translate.estimate
import io.github.playertwo1.bookconverter.core.translate.estimateCost
import io.github.playertwo1.bookconverter.core.translate.preview
import io.github.playertwo1.bookconverter.core.translate.sampleChunk
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookContextBuilder
import io.github.playertwo1.bookconverter.data.BookMetadataReviewSelection
import io.github.playertwo1.bookconverter.data.EnrichmentOutcome
import io.github.playertwo1.bookconverter.data.MemoryCategory
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentSettings
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.ProviderTuning
import io.github.playertwo1.bookconverter.data.SeriesSummary
import io.github.playertwo1.bookconverter.data.applyMetadataToBook
import io.github.playertwo1.bookconverter.data.buildNewGlossaryEntries
import io.github.playertwo1.bookconverter.data.defaultAppliedFields
import io.github.playertwo1.bookconverter.data.maxChunkChars
import io.github.playertwo1.bookconverter.data.modelPriceRate
import io.github.playertwo1.bookconverter.data.setModelPriceRate
import io.github.playertwo1.bookconverter.data.tuning
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import io.github.playertwo1.bookconverter.ui.series.BookMetadataLookupUiState
import io.github.playertwo1.bookconverter.ui.series.buildMetadataLookupUiState
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class BudgetMode {
    TOKENS,
    CURRENCY,
}

sealed interface Models {
    data object Idle : Models
    data object Loading : Models
    data class Ready(val ids: List<String>) : Models
    data class Failed(val message: String) : Models
}

sealed interface PreviewState {
    data object Idle : PreviewState
    data object Running : PreviewState

    /** [estimate] is null when the provider reported no token usage. */
    data class Done(val result: PreviewResult, val estimate: Estimate?) : PreviewState
    data class Failed(val message: String) : PreviewState
}

sealed interface BookMetadataFetchState {
    data object Idle : BookMetadataFetchState
    data object Loading : BookMetadataFetchState
    data object ReviewRequired : BookMetadataFetchState
    data class Ready(val autoApplied: Boolean = false, val note: String? = null) : BookMetadataFetchState
    data class NotFound(val message: String) : BookMetadataFetchState
    data class Failed(val message: String) : BookMetadataFetchState
}

sealed interface ContentFilterPreviewState {
    data object Idle : ContentFilterPreviewState
    data object Computing : ContentFilterPreviewState
    data class Ready(val rules: ContentFilterRules, val stats: ContentFilterStats) : ContentFilterPreviewState
    data class Error(val message: String) : ContentFilterPreviewState
}

fun Book.hasEnrichedMetadata(): Boolean = !metadataSourcesJson.isNullOrBlank() ||
    !summary.isNullOrBlank() ||
    !charactersJson.isNullOrBlank() ||
    !locationsJson.isNullOrBlank()

data class NewTranslationState(
    val book: Book? = null,
    /** Null while the EPUB is being read. */
    val chunks: List<Chunk>? = null,
    /** Pre-encoded [Prompt.encode] strings index-aligned with [chunks]. */
    val encodedChunks: List<String> = emptyList(),
    /** Compact OPF metadata and TOC label chunks queued alongside selected spine chunks. */
    val metadataAndTocChunks: List<Chunk> = emptyList(),
    /** Pre-encoded [Prompt.encode] strings index-aligned with [metadataAndTocChunks]. */
    val encodedMetadataAndTocChunks: List<String> = emptyList(),
    val chapters: List<TranslationChapter> = emptyList(),
    /** Null means all translatable chunks are selected; emptySet means zero chapters selected. */
    val selectedSpineIndices: Set<Int>? = null,
    val loadError: String? = null,
    /** Providers with a saved key, in enum order. */
    val available: List<Provider> = emptyList(),
    val provider: Provider? = null,
    val models: Models = Models.Idle,
    val model: String? = null,
    /** null = provider default. */
    val effort: String? = "medium",
    /** Levels the selected model refused before; shown as unavailable (AC06). */
    val rejectedEfforts: Set<String> = emptySet(),
    val preview: PreviewState = PreviewState.Idle,
    /** Consent dialog open (first send to this provider). */
    val askConsent: Boolean = false,
    /** Token ceiling typed by the user (D11/D12); digits only. Stored on the job in P2. */
    val budget: String = "",
    val budgetMode: BudgetMode = BudgetMode.TOKENS,
    /** Monetary ceiling typed by the user when [budgetMode] is [BudgetMode.CURRENCY]. */
    val moneyBudget: String = "",
    val pricingCurrency: String = ModelPricing.DEFAULT_CURRENCY,
    val modelPriceRate: ModelPriceRate? = null,
    val starting: Boolean = false,
    val startError: String? = null,
    val seriesList: List<SeriesSummary> = emptyList(),
    val selectedSeriesId: Long? = null,
    val seriesSelectionInitialized: Boolean = false,
    val customInstructions: String = "",
    val useBatchMode: Boolean = false,
    val useTranslationCache: Boolean = true,
    val useSlidingWindowContext: Boolean = DEFAULT_SLIDING_WINDOW_ENABLED,
    val slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    /** Zero-based indices in [queuedChunks] that already match a cached translation for the current settings. */
    val cachedQueuedChunkIndices: Set<Int> = emptySet(),
    /** Ceiling the user expressly chose to send in Batch without; null = not confirmed. */
    val batchWithoutCeilingFor: String? = null,
    val metadataFetch: BookMetadataFetchState = BookMetadataFetchState.Idle,
    val showMetadataLookup: Boolean = false,
    val metadataLookup: BookMetadataLookupUiState = BookMetadataLookupUiState(),
    val contentFilterRules: ContentFilterRules = ContentFilterRules.DEFAULT,
    val contentFilterStats: ContentFilterStats = ContentFilterStats(),
    val contentFilterPreview: ContentFilterPreviewState = ContentFilterPreviewState.Idle,
    val contentFilterReloading: Boolean = false,
    val contentFilterError: String? = null,
    val maxChunkChars: Int = ProviderTuning.DEFAULT_MAX_CHUNK_CHARS,
) {
    val supportsBatch: Boolean
        get() = provider.supportsBatchTranslation()
    val selectedSeries: SeriesSummary?
        get() = seriesList.firstOrNull { it.series.id == selectedSeriesId }
    val effectiveSelectedSpineIndices: Set<Int>
        get() = selectedSpineIndices ?: chapters.mapTo(linkedSetOf()) { it.spineIndex }
    val selectedChunks: List<Chunk>
        get() {
            val all = chunks ?: return emptyList()
            val selected = selectedSpineIndices ?: return all
            if (selected.isEmpty()) return emptyList()
            return all.filter { it.blocks.first().spineIndex in selected }
        }

    /** All chunks queued for translation: OPF metadata + TOC labels followed by selected spine chunks. */
    val queuedChunks: List<Chunk>
        get() {
            val spineSelected = selectedChunks
            if (spineSelected.isEmpty()) return emptyList()
            return metadataAndTocChunks + spineSelected
        }

    /** Chunks that actually need an LLM API call (excluding cache hits when caching is enabled). */
    val uncachedQueuedChunks: List<Chunk>
        get() {
            val queued = queuedChunks
            if (queued.isEmpty()) return emptyList()
            if (!useTranslationCache || cachedQueuedChunkIndices.isEmpty()) return queued
            return queued.filterIndexed { index, _ -> index !in cachedQueuedChunkIndices }
        }
    val cachedChunkCount: Int
        get() {
            if (!useTranslationCache || cachedQueuedChunkIndices.isEmpty()) return 0
            val queuedSize = queuedChunks.size
            if (queuedSize == 0) return 0
            return cachedQueuedChunkIndices.count { it in 0 until queuedSize }
        }
    val selectedChapterCount: Int
        get() = chapters.count { it.spineIndex in effectiveSelectedSpineIndices }
    val allChaptersSelected: Boolean
        get() = chapters.isNotEmpty() && selectedChapterCount == chapters.size
    val isPartialSelection: Boolean
        get() = chapters.isNotEmpty() && selectedChapterCount in 1 until chapters.size
    val sample: Chunk? get() = selectedChunks.let { if (it.isEmpty()) null else sampleChunk(it, maxChunkChars) }
    val bookChars: Int get() = selectedChunks.sumOf { it.htmlChars }
    val canPreview: Boolean
        get() = provider != null && model != null && sample != null && preview != PreviewState.Running && !contentFilterReloading
    val canStart: Boolean
        get() = provider != null &&
            model != null &&
            selectedChunks.isNotEmpty() &&
            preview != PreviewState.Running &&
            !starting &&
            !batchCeilingConflict &&
            !contentFilterReloading
    val batchMode: Boolean get() = useBatchMode && supportsBatch

    val supportsModelPricing: Boolean
        get() = provider != null && provider != Provider.LOCAL && provider != Provider.CHATGPT && model != null

    val parsedMoneyBudget: Double?
        get() = moneyBudget.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }

    val costEstimate: CostEstimate?
        get() {
            val done = preview as? PreviewState.Done ?: return null
            val est = done.estimate ?: return null
            val rate = modelPriceRate ?: return null
            return estimateCost(done.result, est, rate, pricingCurrency)
        }

    val sampleCost: Double?
        get() {
            val done = preview as? PreviewState.Done ?: return null
            val rate = modelPriceRate ?: return null
            val inTok = done.result.inputTokens ?: return null
            val outTok = done.result.outputTokens ?: return null
            return rate.costFor(inTok, outTok)
        }

    val activeBudgetCeilingKey: String
        get() = if (budgetMode == BudgetMode.CURRENCY && modelPriceRate != null) {
            parsedMoneyBudget?.let { "money:$pricingCurrency:${moneyBudget.trim()}" }.orEmpty()
        } else {
            budget
        }

    /** Batch sends every pending block at once and cannot stop at the ceiling: the user must choose. */
    val batchCeilingConflict: Boolean
        get() = if (budgetMode == BudgetMode.CURRENCY && modelPriceRate != null) {
            batchMode && parsedMoneyBudget != null && batchWithoutCeilingFor != activeBudgetCeilingKey
        } else {
            hasBatchCeilingConflict(batchMode, budget, batchWithoutCeilingFor)
        }

    /** Upper estimate above the ceiling: the screen warns before the user starts. */
    val overBudget: Boolean
        get() = if (budgetMode == BudgetMode.CURRENCY && modelPriceRate != null) {
            val highCost = costEstimate?.highCost ?: return false
            parsedMoneyBudget?.let { highCost > it } ?: false
        } else {
            val high = ((preview as? PreviewState.Done)?.estimate ?: return false).high.total
            budget.toLongOrNull()?.let { high > it } ?: false
        }

    val normalizedCustomInstructions: String?
        get() = Prompt.normalizeCustomInstructions(customInstructions)

    fun withCustomInstructions(text: String): NewTranslationState {
        val clamped = text.take(Prompt.MAX_CUSTOM_INSTRUCTIONS_CHARS)
        if (clamped == customInstructions) return this
        return copy(customInstructions = clamped, preview = PreviewState.Idle)
    }

    fun averagePrecedingContextCharsForUncached(): Int {
        if (!useSlidingWindowContext) return 0
        val queued = queuedChunks
        if (queued.isEmpty()) return 0
        val contexts = computePrecedingContextsForChunks(
            chunks = queued,
            enabled = true,
            paragraphLimit = slidingWindowParagraphLimit,
        )
        val uncachedContexts = if (!useTranslationCache || cachedQueuedChunkIndices.isEmpty()) {
            contexts
        } else {
            contexts.filterIndexed { index, _ -> index !in cachedQueuedChunkIndices }
        }
        return averagePrecedingContextChars(uncachedContexts)
    }

    fun withRecalculatedPreview(): NewTranslationState {
        val done = preview as? PreviewState.Done ?: return this
        val uncached = uncachedQueuedChunks
        val nextEstimate = if (uncached.isEmpty()) {
            null
        } else {
            estimate(
                result = done.result,
                chunks = uncached,
                customInstructions = normalizedCustomInstructions,
                averagePrecedingContextChars = averagePrecedingContextCharsForUncached(),
            )
        }
        return copy(preview = done.copy(estimate = nextEstimate))
    }

    internal fun withRechunkedData(data: RechunkedBookData): NewTranslationState {
        val validSpineIndices = data.chapters.mapTo(linkedSetOf()) { it.spineIndex }
        val preservedSelection = selectedSpineIndices?.filterTo(linkedSetOf()) { it in validSpineIndices }
            ?: validSpineIndices
        return copy(
            chunks = data.chunks,
            encodedChunks = data.encodedChunks,
            metadataAndTocChunks = data.metadataAndTocChunks,
            encodedMetadataAndTocChunks = data.encodedMetadataAndTocChunks,
            chapters = data.chapters,
            selectedSpineIndices = preservedSelection,
            cachedQueuedChunkIndices = emptySet(),
            maxChunkChars = data.maxChunkChars,
            preview = PreviewState.Idle,
        )
    }
}

internal data class RawBookBlocks(
    val spineBlocks: List<Block>,
    val metadataAndTocBlocks: List<Block>,
    val spine: List<String>,
    val toc: List<TocEntry>,
)

internal data class RechunkedBookData(
    val chunks: List<Chunk>,
    val encodedChunks: List<String>,
    val metadataAndTocChunks: List<Chunk>,
    val encodedMetadataAndTocChunks: List<String>,
    val chapters: List<TranslationChapter>,
    val maxChunkChars: Int,
)

private fun clampChunkChars(maxChunkChars: Int): Int = maxChunkChars.coerceIn(
    ProviderTuning.MIN_CHUNK_CHARS,
    ProviderTuning.MAX_CHUNK_CHARS,
)

private data class PreparedEpubBook(
    val rawBlocks: RawBookBlocks,
    val rechunked: RechunkedBookData,
    val filterStats: ContentFilterStats,
)

internal data class EpubFilterSessionKey(
    val bookId: Long,
    val privatePath: String,
    val sha256: String,
)

internal class EpubFilterSessionCache(
    private val buildSession: (Book) -> EpubFilterSession = { book ->
        Epub.open(File(book.privatePath)).use { epub -> epub.buildFilterSession() }
    },
) {
    private val mutex = Mutex()

    @Volatile
    private var cachedKey: EpubFilterSessionKey? = null

    @Volatile
    private var cachedSession: EpubFilterSession? = null

    suspend fun getOrBuild(book: Book): EpubFilterSession = mutex.withLock {
        val key = EpubFilterSessionKey(book.id, book.privatePath, book.sha256)
        val existing = cachedSession
        if (existing != null && cachedKey == key) {
            return existing
        }
        val built = buildSession(book)
        cachedKey = key
        cachedSession = built
        built
    }

    suspend fun clear() = mutex.withLock {
        cachedKey = null
        cachedSession = null
    }

    fun clearAsync(scope: CoroutineScope) {
        scope.launch { clear() }
    }

    fun clearImmediate() {
        cachedKey = null
        cachedSession = null
    }
}

private fun prepareEpubBookFromSession(
    session: EpubFilterSession,
    filterRules: ContentFilterRules,
    maxChunkChars: Int,
): PreparedEpubBook {
    val extracted = session.extractBlocks(filterRules)
    val rawBlocks = RawBookBlocks(
        spineBlocks = extracted.blocks,
        metadataAndTocBlocks = session.metadataAndTocBlocks,
        spine = session.spine,
        toc = session.toc,
    )
    val rechunked = rechunkRawBookBlocks(rawBlocks, maxChunkChars)
    return PreparedEpubBook(
        rawBlocks = rawBlocks,
        rechunked = rechunked,
        filterStats = extracted.stats,
    )
}

private fun prepareEpubBook(
    book: Book,
    filterRules: ContentFilterRules,
    maxChunkChars: Int,
): PreparedEpubBook = Epub.open(File(book.privatePath)).use { epub ->
    val extracted = epub.extractBlocks(filterRules)
    val rawBlocks = RawBookBlocks(
        spineBlocks = extracted.blocks,
        metadataAndTocBlocks = epub.metadataAndTocBlocks(),
        spine = epub.spine,
        toc = epub.toc,
    )
    val rechunked = rechunkRawBookBlocks(rawBlocks, maxChunkChars)
    PreparedEpubBook(
        rawBlocks = rawBlocks,
        rechunked = rechunked,
        filterStats = extracted.stats,
    )
}

private suspend fun reconcileStaleChunking(
    rawBlocks: RawBookBlocks?,
    chunkedMaxChars: Int?,
    latestMaxChunkChars: Int,
    ioDispatcher: CoroutineDispatcher,
): RechunkedBookData? {
    val targetMaxChars = clampChunkChars(latestMaxChunkChars)
    if (rawBlocks == null || chunkedMaxChars == targetMaxChars) return null
    return withContext(ioDispatcher) {
        rechunkRawBookBlocks(rawBlocks, targetMaxChars)
    }
}

internal fun rechunkRawBookBlocks(
    rawBlocks: RawBookBlocks,
    maxChunkChars: Int,
): RechunkedBookData {
    val clampedMaxChars = clampChunkChars(maxChunkChars)
    val chunks = chunk(rawBlocks.spineBlocks, clampedMaxChars)
    val metadataAndTocChunks = chunk(rawBlocks.metadataAndTocBlocks, clampedMaxChars)
    val chapters = buildTranslationChapters(
        spine = rawBlocks.spine,
        toc = rawBlocks.toc,
        chunks = chunks,
    )
    return RechunkedBookData(
        chunks = chunks,
        encodedChunks = chunks.map(Prompt::encode),
        metadataAndTocChunks = metadataAndTocChunks,
        encodedMetadataAndTocChunks = metadataAndTocChunks.map(Prompt::encode),
        chapters = chapters,
        maxChunkChars = clampedMaxChars,
    )
}

internal data class LoadedBookContent(
    val book: Book,
    val chunks: List<Chunk>,
    val chapters: List<TranslationChapter>,
    val metadataAndTocChunks: List<Chunk> = emptyList(),
    val encodedChunks: List<String> = emptyList(),
    val encodedMetadataAndTocChunks: List<String> = emptyList(),
    val contentFilterStats: ContentFilterStats = ContentFilterStats(),
    val rawBlocks: RawBookBlocks? = null,
    val chunkedMaxChars: Int = ProviderTuning.DEFAULT_MAX_CHUNK_CHARS,
    val contentFilterRules: ContentFilterRules = ContentFilterRules.DEFAULT,
)

internal data class FilteredBookContent(
    val chunks: List<Chunk>,
    val encodedChunks: List<String>,
    val chapters: List<TranslationChapter>,
    val stats: ContentFilterStats,
    val metadataAndTocChunks: List<Chunk>? = null,
    val encodedMetadataAndTocChunks: List<String>? = null,
    val rawBlocks: RawBookBlocks? = null,
    val chunkedMaxChars: Int? = null,
)

internal fun NewTranslationState.canStartTranslationNow(): Boolean = book != null &&
    provider != null &&
    model != null &&
    queuedChunks.isNotEmpty() &&
    !starting &&
    !batchCeilingConflict &&
    !contentFilterReloading

internal fun isPreviewResponseStale(
    state: NewTranslationState,
    provider: Provider,
    model: String,
    customInstructions: String?,
    filterRules: ContentFilterRules,
    useSlidingWindowContext: Boolean = state.useSlidingWindowContext,
    slidingWindowParagraphLimit: Int = state.slidingWindowParagraphLimit,
): Boolean = state.provider != provider ||
    state.model != model ||
    state.normalizedCustomInstructions != customInstructions ||
    state.contentFilterRules != filterRules ||
    state.useSlidingWindowContext != useSlidingWindowContext ||
    state.slidingWindowParagraphLimit != slidingWindowParagraphLimit ||
    state.contentFilterReloading

internal const val CACHE_INSTRUCTIONS_DEBOUNCE_MS = 300L

internal data class CacheLookupSignature(
    val book: Book?,
    val chunks: List<Chunk>?,
    val metadataAndTocChunks: List<Chunk>,
    val encodedChunks: List<String>,
    val encodedMetadataAndTocChunks: List<String>,
    val selectedSpineIndices: Set<Int>?,
    val provider: Provider?,
    val model: String?,
    val seriesId: Long?,
    val glossaryVersion: Int?,
    val styleNotes: String?,
    val customInstructions: String?,
    val useCache: Boolean,
    val useSlidingWindowContext: Boolean = false,
    val slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
) {
    fun resolveQueuedChunks(): List<Chunk> {
        val all = chunks ?: return emptyList()
        val selected = selectedSpineIndices
        if (selected != null && selected.isEmpty()) return emptyList()
        val selectedMain = if (selected == null) all else all.filter { it.blocks.first().spineIndex in selected }
        if (selectedMain.isEmpty()) return emptyList()
        return if (metadataAndTocChunks.isEmpty()) selectedMain else metadataAndTocChunks + selectedMain
    }

    fun resolveQueuedEncodedSources(): List<String> {
        val all = chunks ?: return emptyList()
        val selected = selectedSpineIndices
        if (selected != null && selected.isEmpty()) return emptyList()

        val usePreEncodedMain = encodedChunks.size == all.size
        val selectedMainEncoded = ArrayList<String>(all.size)
        for (i in all.indices) {
            if (selected == null || all[i].blocks.first().spineIndex in selected) {
                selectedMainEncoded.add(if (usePreEncodedMain) encodedChunks[i] else Prompt.encode(all[i]))
            }
        }
        if (selectedMainEncoded.isEmpty()) return emptyList()

        if (metadataAndTocChunks.isEmpty()) return selectedMainEncoded
        val usePreEncodedMeta = encodedMetadataAndTocChunks.size == metadataAndTocChunks.size
        val result = ArrayList<String>(metadataAndTocChunks.size + selectedMainEncoded.size)
        for (i in metadataAndTocChunks.indices) {
            result.add(if (usePreEncodedMeta) encodedMetadataAndTocChunks[i] else Prompt.encode(metadataAndTocChunks[i]))
        }
        result.addAll(selectedMainEncoded)
        return result
    }
}

internal fun cacheLookupSignatureFrom(st: NewTranslationState): CacheLookupSignature {
    val selectedSeries = st.selectedSeries?.series
    return CacheLookupSignature(
        book = st.book,
        chunks = st.chunks,
        metadataAndTocChunks = st.metadataAndTocChunks,
        encodedChunks = st.encodedChunks,
        encodedMetadataAndTocChunks = st.encodedMetadataAndTocChunks,
        selectedSpineIndices = st.selectedSpineIndices,
        provider = st.provider,
        model = st.model,
        seriesId = st.selectedSeriesId,
        glossaryVersion = selectedSeries?.glossaryVersion,
        styleNotes = selectedSeries?.styleNotes,
        customInstructions = st.normalizedCustomInstructions,
        useCache = st.useTranslationCache,
        useSlidingWindowContext = st.useSlidingWindowContext,
        slidingWindowParagraphLimit = st.slidingWindowParagraphLimit,
    )
}

internal fun isOnlyCustomInstructionsChanged(
    previous: CacheLookupSignature?,
    current: CacheLookupSignature,
): Boolean = previous != null &&
    previous.customInstructions != current.customInstructions &&
    previous.copy(customInstructions = current.customInstructions) == current

internal class BookLoadRunner(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<NewTranslationState>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val loadAction: suspend () -> Pair<Book, List<Chunk>> = { error("loadAction not provided") },
    private val onLoadedNeedingMetadata: (Book) -> Unit = {},
    private val loadContentAction: (suspend () -> LoadedBookContent)? = null,
    private val onRulesApplied: (ContentFilterRules) -> Unit = {},
) {
    private var loadJob: Job? = null
    private var rechunkJob: Job? = null
    private var loadedRawBlocks: RawBookBlocks? = null

    fun loadBook() {
        loadJob?.cancel()
        rechunkJob?.cancel()
        loadedRawBlocks = null
        state.update {
            it.copy(
                loadError = null,
                book = null,
                chunks = null,
                encodedChunks = emptyList(),
                metadataAndTocChunks = emptyList(),
                encodedMetadataAndTocChunks = emptyList(),
                chapters = emptyList(),
                selectedSpineIndices = null,
                cachedQueuedChunkIndices = emptySet(),
                contentFilterError = null,
            )
        }
        loadJob = scope.launch {
            val loaded = withContext(ioDispatcher) {
                try {
                    val rawContent = if (loadContentAction != null) {
                        loadContentAction()
                    } else {
                        val (book, chunks) = loadAction()
                        LoadedBookContent(
                            book = book,
                            chunks = chunks,
                            chapters = buildTranslationChapters(
                                spine = emptyList(),
                                toc = emptyList(),
                                chunks = chunks,
                            ),
                        )
                    }
                    val encodedChunks = if (rawContent.encodedChunks.size == rawContent.chunks.size) {
                        rawContent.encodedChunks
                    } else {
                        rawContent.chunks.map(Prompt::encode)
                    }
                    val encodedMetadataAndTocChunks = if (rawContent.encodedMetadataAndTocChunks.size == rawContent.metadataAndTocChunks.size) {
                        rawContent.encodedMetadataAndTocChunks
                    } else {
                        rawContent.metadataAndTocChunks.map(Prompt::encode)
                    }
                    Result.success(
                        rawContent.copy(
                            encodedChunks = encodedChunks,
                            encodedMetadataAndTocChunks = encodedMetadataAndTocChunks,
                        ),
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            loaded.onSuccess { content ->
                if (state.value.loadError != null) return@onSuccess
                loadedRawBlocks = content.rawBlocks
                val finalData = reconcileStaleChunking(
                    rawBlocks = content.rawBlocks,
                    chunkedMaxChars = content.chunkedMaxChars,
                    latestMaxChunkChars = state.value.maxChunkChars,
                    ioDispatcher = ioDispatcher,
                ) ?: RechunkedBookData(
                    chunks = content.chunks,
                    encodedChunks = content.encodedChunks,
                    metadataAndTocChunks = content.metadataAndTocChunks,
                    encodedMetadataAndTocChunks = content.encodedMetadataAndTocChunks,
                    chapters = content.chapters,
                    maxChunkChars = content.chunkedMaxChars,
                )
                val book = content.book
                val alreadyEnriched = book.hasEnrichedMetadata()
                val defaultSelection = finalData.chapters.mapTo(linkedSetOf()) { it.spineIndex }
                onRulesApplied(content.contentFilterRules)
                state.update { st ->
                    val selectedId = if (!st.seriesSelectionInitialized) book.seriesId else st.selectedSeriesId
                    st.copy(
                        book = book,
                        chunks = finalData.chunks,
                        encodedChunks = finalData.encodedChunks,
                        metadataAndTocChunks = finalData.metadataAndTocChunks,
                        encodedMetadataAndTocChunks = finalData.encodedMetadataAndTocChunks,
                        chapters = finalData.chapters,
                        selectedSpineIndices = defaultSelection,
                        selectedSeriesId = selectedId,
                        seriesSelectionInitialized = true,
                        contentFilterStats = content.contentFilterStats,
                        contentFilterReloading = false,
                        contentFilterError = null,
                        maxChunkChars = finalData.maxChunkChars,
                        metadataFetch = if (alreadyEnriched) {
                            BookMetadataFetchState.Ready(autoApplied = false)
                        } else {
                            st.metadataFetch
                        },
                    )
                }
                if (!alreadyEnriched) {
                    onLoadedNeedingMetadata(book)
                }
            }.onFailure { e ->
                state.update { it.copy(loadError = "Falha ao ler o livro: " + (e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    fun rechunkIfLoaded(maxChunkChars: Int) {
        val targetMaxChars = clampChunkChars(maxChunkChars)
        state.update { it.copy(maxChunkChars = targetMaxChars) }
        val rawBlocks = loadedRawBlocks ?: return
        rechunkJob?.cancel()
        rechunkJob = scope.launch {
            val rechunked = withContext(ioDispatcher) {
                rechunkRawBookBlocks(rawBlocks, targetMaxChars)
            }
            state.update { st ->
                if (st.book == null || st.maxChunkChars != targetMaxChars) {
                    st
                } else {
                    st.withRechunkedData(rechunked)
                }
            }
        }
    }

    fun updateLoadedRawBlocks(rawBlocks: RawBookBlocks) {
        rechunkJob?.cancel()
        loadedRawBlocks = rawBlocks
    }

    fun retryLoadBook() {
        loadBook()
    }
}

internal class ContentFilterReloadCoordinator(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<NewTranslationState>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val saveDefaultRules: (ContentFilterRules) -> Unit = {},
    private val onReloadInitialBook: () -> Unit = {},
    private val onCancelPreview: () -> Unit = {},
    private val onRawBlocksUpdated: (RawBookBlocks) -> Unit = {},
    private val reloadAction: suspend (Book, ContentFilterRules) -> FilteredBookContent,
    initialAppliedRules: ContentFilterRules = state.value.contentFilterRules,
) {
    private var filterReloadJob: Job? = null
    private var lastAppliedRules: ContentFilterRules = initialAppliedRules.normalized()

    fun recordAppliedRules(rules: ContentFilterRules) {
        lastAppliedRules = rules.normalized()
    }

    fun cancel() {
        filterReloadJob?.cancel()
    }

    fun applyRules(rules: ContentFilterRules, saveAsDefault: Boolean = false) {
        if (state.value.starting) return
        val normalized = rules.normalized()
        if (!ContentFilterEvaluator.validate(normalized).isValid) return
        if (saveAsDefault) {
            saveDefaultRules(normalized)
        }
        val currentBook = state.value.book
        val rulesChanged = state.value.contentFilterRules != normalized
        if (!rulesChanged) {
            if (state.value.contentFilterError != null) {
                state.update { it.copy(contentFilterError = null) }
            }
            return
        }
        onCancelPreview()
        state.update {
            it.copy(
                contentFilterRules = normalized,
                contentFilterError = null,
                preview = PreviewState.Idle,
                contentFilterReloading = currentBook != null,
            )
        }
        if (currentBook == null) {
            filterReloadJob?.cancel()
            onReloadInitialBook()
            return
        }
        reloadFilteredBookContent(currentBook, normalized)
    }

    private fun reloadFilteredBookContent(book: Book, filterRules: ContentFilterRules) {
        filterReloadJob?.cancel()
        filterReloadJob = scope.launch {
            val result = withContext(ioDispatcher) {
                runSuspendCatching {
                    reloadAction(book, filterRules)
                }
            }
            if (state.value.contentFilterRules != filterRules) return@launch
            result.onSuccess { content ->
                lastAppliedRules = filterRules
                content.rawBlocks?.let(onRawBlocksUpdated)
                val rechunked = reconcileStaleChunking(
                    rawBlocks = content.rawBlocks,
                    chunkedMaxChars = content.chunkedMaxChars,
                    latestMaxChunkChars = state.value.maxChunkChars,
                    ioDispatcher = ioDispatcher,
                )
                val finalChunks = rechunked?.chunks ?: content.chunks
                val finalEncodedChunks = rechunked?.encodedChunks ?: content.encodedChunks
                val finalChapters = rechunked?.chapters ?: content.chapters
                val finalMetaChunks = rechunked?.metadataAndTocChunks ?: content.metadataAndTocChunks
                val finalEncodedMetaChunks = rechunked?.encodedMetadataAndTocChunks ?: content.encodedMetadataAndTocChunks
                val finalMaxChars = rechunked?.maxChunkChars ?: content.chunkedMaxChars
                state.update { st ->
                    if (st.contentFilterRules != filterRules) return@update st
                    val availableIndices = finalChapters.mapTo(linkedSetOf()) { it.spineIndex }
                    val nextSelection = when {
                        st.selectedSpineIndices == null || st.allChaptersSelected -> availableIndices
                        else -> st.selectedSpineIndices.filterTo(linkedSetOf()) { it in availableIndices }
                    }
                    st.copy(
                        chunks = finalChunks,
                        encodedChunks = finalEncodedChunks,
                        metadataAndTocChunks = finalMetaChunks ?: st.metadataAndTocChunks,
                        encodedMetadataAndTocChunks = finalEncodedMetaChunks ?: st.encodedMetadataAndTocChunks,
                        chapters = finalChapters,
                        selectedSpineIndices = nextSelection,
                        cachedQueuedChunkIndices = emptySet(),
                        contentFilterStats = content.stats,
                        contentFilterReloading = false,
                        contentFilterError = null,
                        maxChunkChars = finalMaxChars ?: st.maxChunkChars,
                        preview = PreviewState.Idle,
                    )
                }
            }.onFailure { e ->
                val fallbackRules = lastAppliedRules
                val errorMessage = "Falha ao aplicar filtros: " + (e.message ?: e.javaClass.simpleName)
                state.update { st ->
                    if (st.contentFilterRules != filterRules) return@update st
                    st.copy(
                        contentFilterRules = fallbackRules,
                        contentFilterReloading = false,
                        contentFilterError = errorMessage,
                    )
                }
            }
        }
    }
}

internal const val CONTENT_FILTER_PREVIEW_DEBOUNCE_MS = 300L

internal class ContentFilterPreviewCoordinator(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<NewTranslationState>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val debounceMs: Long = CONTENT_FILTER_PREVIEW_DEBOUNCE_MS,
    private val previewAction: suspend (Book, ContentFilterRules) -> ContentFilterStats,
) {
    private var filterPreviewJob: Job? = null

    fun previewDraftRules(draftRules: ContentFilterRules) {
        filterPreviewJob?.cancel()
        val normalized = draftRules.normalized()
        if (!ContentFilterEvaluator.validate(normalized).isValid) {
            state.update { it.copy(contentFilterPreview = ContentFilterPreviewState.Idle) }
            return
        }
        val current = state.value
        if (normalized == current.contentFilterRules) {
            state.update {
                it.copy(
                    contentFilterPreview = ContentFilterPreviewState.Ready(
                        rules = normalized,
                        stats = current.contentFilterStats,
                    ),
                )
            }
            return
        }
        val book = current.book
        if (book == null) {
            state.update { it.copy(contentFilterPreview = ContentFilterPreviewState.Idle) }
            return
        }
        state.update { it.copy(contentFilterPreview = ContentFilterPreviewState.Computing) }
        filterPreviewJob = scope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            val result = withContext(ioDispatcher) {
                runSuspendCatching {
                    previewAction(book, normalized)
                }
            }
            if (state.value.book?.id != book.id) return@launch
            result.onSuccess { stats ->
                state.update {
                    it.copy(
                        contentFilterPreview = ContentFilterPreviewState.Ready(
                            rules = normalized,
                            stats = stats,
                        ),
                    )
                }
            }.onFailure { error ->
                state.update {
                    it.copy(
                        contentFilterPreview = ContentFilterPreviewState.Error(
                            "Não foi possível calcular o impacto dos filtros: " +
                                (error.message ?: error.javaClass.simpleName),
                        ),
                    )
                }
            }
        }
    }

    fun cancelAndReset() {
        filterPreviewJob?.cancel()
        filterPreviewJob = null
        state.update { it.copy(contentFilterPreview = ContentFilterPreviewState.Idle) }
    }
}

class NewTranslationViewModel internal constructor(
    app: Application,
    private val bookId: Long,
    private val db: AppDatabase,
    private val searchMetadata: (suspend (BookMetadataQuery) -> AggregatedSearchResponse)?,
) : AndroidViewModel(app) {
    constructor(app: Application, bookId: Long) : this(app, bookId, AppDatabase.get(app), null)

    private val settings = ProviderSettings(app)
    private val enrichmentSettings = MetadataEnrichmentSettings(app)
    private val appVersion: String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0L)).versionName.orEmpty()
    }.getOrDefault("1.0")
    private val metadataAggregator: BookMetadataAggregator by lazy {
        BookMetadataAggregator(
            listOf(
                OpenLibraryMetadataProvider(appVersion = appVersion),
                WikidataMetadataProvider(appVersion = appVersion),
                HardcoverMetadataProvider(
                    tokenProvider = { settings.hardcoverToken() },
                    appVersion = appVersion,
                ),
            ),
        )
    }
    private val _state = MutableStateFlow(NewTranslationState())
    private val bookExistsFlow: Flow<Boolean> = db.books()
        .observeById(bookId)
        .map { it != null }
        .distinctUntilChanged()
        .onEach { exists ->
            if (!exists) onBookRemoved()
        }
        .onStart { emit(true) }
    private val seriesSummariesFlow: Flow<List<SeriesSummary>> = db.series()
        .observeAllSummaries()
        .distinctUntilChanged()
        .onStart { emit(emptyList()) }
    val state: StateFlow<NewTranslationState> = combine(
        _state,
        seriesSummariesFlow,
        bookExistsFlow,
    ) { st, summaries, _ ->
        val selectedId = if (!st.seriesSelectionInitialized && st.book != null) {
            st.book.seriesId
        } else {
            st.selectedSeriesId
        }
        st.copy(
            seriesList = summaries,
            selectedSeriesId = selectedId,
            seriesSelectionInitialized = st.seriesSelectionInitialized || (st.book != null),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NewTranslationState(),
    )
    private var previewJob: Job? = null
    private var autoMetadataJob: Job? = null
    private var manualMetadataJob: Job? = null
    private var metadataReviewBook: Book? = null
    private val providerModelCoordinator: ProviderModelSelectionCoordinator = ProviderModelSelectionCoordinator(
        scope = viewModelScope,
        store = settings.asSelectionStore(),
        callbacks = ProviderSelectionCallbacks(
            currentProvider = { _state.value.provider },
            currentRejectedEfforts = { _state.value.rejectedEfforts },
            onAvailableProvidersUpdated = { available -> _state.update { it.copy(available = available) } },
            onNoProviderAvailable = { _state.update { it.copy(provider = null, models = Models.Idle, model = null) } },
            onActiveProviderRetained = { current ->
                val updatedMaxChunkChars = settings.maxChunkChars(current)
                if (updatedMaxChunkChars != _state.value.maxChunkChars) {
                    bookLoadRunner.rechunkIfLoaded(updatedMaxChunkChars)
                }
            },
            onProviderSelected = { p ->
                val providerMaxChunkChars = settings.maxChunkChars(p)
                val chunkSizeChanged = providerMaxChunkChars != _state.value.maxChunkChars
                _state.update {
                    it.copy(
                        provider = p,
                        models = Models.Loading,
                        model = null,
                        effort = "medium",
                        rejectedEfforts = emptySet(),
                        preview = PreviewState.Idle,
                        maxChunkChars = providerMaxChunkChars,
                        modelPriceRate = null,
                        budgetMode = BudgetMode.TOKENS,
                    )
                }
                if (chunkSizeChanged) {
                    bookLoadRunner.rechunkIfLoaded(providerMaxChunkChars)
                }
            },
            onModelsStateChanged = { result -> _state.update { it.copy(models = result) } },
            onModelSelected = { id, rejected ->
                val currentProvider = _state.value.provider
                val rate = if (currentProvider != null) {
                    settings.modelPriceRate(currentProvider, id)
                } else {
                    null
                }
                _state.update {
                    it.copy(
                        model = id,
                        rejectedEfforts = rejected,
                        effort = resolveEffortForModel(it.effort, rejected),
                        preview = PreviewState.Idle,
                        modelPriceRate = rate,
                        budgetMode = if (rate == null) BudgetMode.TOKENS else it.budgetMode,
                    )
                }
            },
            onEffortSelected = { effort -> _state.update { it.copy(effort = effort, preview = PreviewState.Idle) } },
        ),
    )
    private val filterSessionCache = EpubFilterSessionCache()
    private val contentFilterPreviewCoordinator: ContentFilterPreviewCoordinator = ContentFilterPreviewCoordinator(
        scope = viewModelScope,
        state = _state,
        previewAction = { book, filterRules ->
            filterSessionCache.getOrBuild(book).previewFilterStats(filterRules)
        },
    )
    private val contentFilterReloadCoordinator: ContentFilterReloadCoordinator = ContentFilterReloadCoordinator(
        scope = viewModelScope,
        state = _state,
        saveDefaultRules = { settings.contentFilterRules = it },
        onReloadInitialBook = ::loadBook,
        onCancelPreview = { previewJob?.cancel() },
        onRawBlocksUpdated = { bookLoadRunner.updateLoadedRawBlocks(it) },
        reloadAction = { book, filterRules ->
            val session = filterSessionCache.getOrBuild(book)
            val prepared = try {
                prepareEpubBookFromSession(
                    session = session,
                    filterRules = filterRules,
                    maxChunkChars = _state.value.maxChunkChars,
                )
            } finally {
                filterSessionCache.clear()
            }
            FilteredBookContent(
                chunks = prepared.rechunked.chunks,
                encodedChunks = prepared.rechunked.encodedChunks,
                chapters = prepared.rechunked.chapters,
                stats = prepared.filterStats,
                metadataAndTocChunks = prepared.rechunked.metadataAndTocChunks,
                encodedMetadataAndTocChunks = prepared.rechunked.encodedMetadataAndTocChunks,
                rawBlocks = prepared.rawBlocks,
                chunkedMaxChars = prepared.rechunked.maxChunkChars,
            )
        },
    )
    private val bookLoadRunner: BookLoadRunner = BookLoadRunner(
        scope = viewModelScope,
        state = _state,
        onLoadedNeedingMetadata = ::autoFetchBookMetadata,
        onRulesApplied = contentFilterReloadCoordinator::recordAppliedRules,
        loadContentAction = {
            val book = db.books().byId(bookId) ?: throw Exception("Livro não encontrado")
            val filterRules = _state.value.contentFilterRules
            val prepared = prepareEpubBook(
                book = book,
                filterRules = filterRules,
                maxChunkChars = _state.value.maxChunkChars,
            )
            LoadedBookContent(
                book = book,
                chunks = prepared.rechunked.chunks,
                chapters = prepared.rechunked.chapters,
                metadataAndTocChunks = prepared.rechunked.metadataAndTocChunks,
                encodedChunks = prepared.rechunked.encodedChunks,
                encodedMetadataAndTocChunks = prepared.rechunked.encodedMetadataAndTocChunks,
                contentFilterStats = prepared.filterStats,
                rawBlocks = prepared.rawBlocks,
                chunkedMaxChars = prepared.rechunked.maxChunkChars,
                contentFilterRules = filterRules,
            )
        },
    )

    init {
        val available = Provider.entries.filter(settings::hasKey)
        val defaultUseCache = settings.useTranslationCacheByDefault
        val defaultUseSlidingWindow = settings.useSlidingWindowContextByDefault
        val defaultSlidingWindowLimit = settings.slidingWindowParagraphLimit
        val defaultFilterRules = settings.contentFilterRules
        val initialCurrency = settings.pricingCurrency
        val initialProvider = settings.lastProvider?.takeIf { it in available } ?: available.firstOrNull()
        val initialMaxChunkChars = initialProvider?.let(settings::maxChunkChars) ?: ProviderTuning.DEFAULT_MAX_CHUNK_CHARS
        contentFilterReloadCoordinator.recordAppliedRules(defaultFilterRules)
        _state.update {
            it.copy(
                available = available,
                useTranslationCache = defaultUseCache,
                useSlidingWindowContext = defaultUseSlidingWindow,
                slidingWindowParagraphLimit = defaultSlidingWindowLimit,
                contentFilterRules = defaultFilterRules,
                maxChunkChars = initialMaxChunkChars,
                pricingCurrency = initialCurrency,
            )
        }
        loadBook()
        initialProvider?.let(::selectProvider)

        viewModelScope.launch {
            var previousSig: CacheLookupSignature? = null
            state
                .map(::cacheLookupSignatureFrom)
                .distinctUntilChanged()
                .collectLatest { sig ->
                    val prev = previousSig
                    previousSig = sig
                    if (isOnlyCustomInstructionsChanged(prev, sig) && sig.useCache) {
                        kotlinx.coroutines.delay(CACHE_INSTRUCTIONS_DEBOUNCE_MS)
                    }
                    val matchedIndices = if (
                        !sig.useCache ||
                        sig.book == null ||
                        sig.provider == null ||
                        sig.model == null ||
                        sig.chunks.isNullOrEmpty()
                    ) {
                        emptySet()
                    } else {
                        withContext(Dispatchers.IO) {
                            val encodedSources = sig.resolveQueuedEncodedSources()
                            if (encodedSources.isEmpty()) {
                                emptySet()
                            } else {
                                val precedingContexts = if (sig.useSlidingWindowContext) {
                                    computePrecedingContextsForChunks(
                                        chunks = sig.resolveQueuedChunks(),
                                        enabled = true,
                                        paragraphLimit = sig.slidingWindowParagraphLimit,
                                    )
                                } else {
                                    emptyList()
                                }
                                lookupCachedChunkIndices(
                                    book = sig.book,
                                    seriesId = sig.seriesId,
                                    provider = sig.provider,
                                    model = sig.model,
                                    customInstructions = sig.customInstructions,
                                    encodedSources = encodedSources,
                                    useSlidingWindowContext = sig.useSlidingWindowContext,
                                    slidingWindowParagraphLimit = sig.slidingWindowParagraphLimit,
                                    precedingContexts = precedingContexts,
                                )
                            }
                        }
                    }
                    _state.update { st ->
                        if (cacheLookupSignatureFrom(st) != sig || st.cachedQueuedChunkIndices == matchedIndices) {
                            st
                        } else {
                            st.copy(cachedQueuedChunkIndices = matchedIndices).withRecalculatedPreview()
                        }
                    }
                }
        }
    }

    fun setUseTranslationCache(enabled: Boolean) {
        _state.update { st ->
            if (st.useTranslationCache == enabled) {
                st
            } else {
                st.copy(
                    useTranslationCache = enabled,
                    cachedQueuedChunkIndices = if (enabled) st.cachedQueuedChunkIndices else emptySet(),
                ).withRecalculatedPreview()
            }
        }
    }

    fun setUseSlidingWindowContext(enabled: Boolean) {
        _state.update { st ->
            if (st.useSlidingWindowContext == enabled) {
                st
            } else {
                st.copy(
                    useSlidingWindowContext = enabled,
                    cachedQueuedChunkIndices = emptySet(),
                    preview = PreviewState.Idle,
                )
            }
        }
    }

    fun setSlidingWindowParagraphLimit(limit: Int) {
        val clamped = clampSlidingWindowParagraphs(limit)
        _state.update { st ->
            if (st.slidingWindowParagraphLimit == clamped) {
                st
            } else {
                st.copy(
                    slidingWindowParagraphLimit = clamped,
                    cachedQueuedChunkIndices = emptySet(),
                    preview = PreviewState.Idle,
                )
            }
        }
    }

    private suspend fun lookupCachedChunkIndices(
        book: Book,
        seriesId: Long?,
        provider: Provider,
        model: String,
        customInstructions: String?,
        encodedSources: List<String>,
        useSlidingWindowContext: Boolean = false,
        slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
        precedingContexts: List<String?> = emptyList(),
    ): Set<Int> = TranslationJobPreparer.lookupCachedChunkIndices(
        query = TranslationJobPreparer.CacheLookupQuery(
            book = book,
            seriesId = seriesId,
            provider = provider,
            model = model,
            customInstructions = customInstructions,
            useSlidingWindowContext = useSlidingWindowContext,
            slidingWindowParagraphLimit = slidingWindowParagraphLimit,
        ),
        encodedSources = encodedSources,
        seriesDao = db.series(),
        translationDao = db.translations(),
        precedingContexts = precedingContexts,
    )

    private fun loadBook() {
        bookLoadRunner.loadBook()
    }

    fun retryLoadBook() {
        bookLoadRunner.retryLoadBook()
    }

    /** Call when returning from the providers screen: a key, chunk size, or model pricing may have changed. */
    fun refreshProviders() {
        providerModelCoordinator.refreshProviders()
        val currency = settings.pricingCurrency
        val current = _state.value
        val provider = current.provider
        val model = current.model
        val rate = if (provider != null && model != null) {
            settings.modelPriceRate(provider, model)
        } else {
            null
        }
        _state.update {
            it.copy(
                pricingCurrency = currency,
                modelPriceRate = rate,
                budgetMode = if (rate == null) BudgetMode.TOKENS else it.budgetMode,
            )
        }
    }

    fun selectProvider(p: Provider) = providerModelCoordinator.selectProvider(p)

    fun retryModels() = providerModelCoordinator.retryModels()

    fun selectModel(id: String) = providerModelCoordinator.selectModel(id)

    fun selectEffort(effort: String?) = providerModelCoordinator.selectEffort(effort)

    fun selectSeries(seriesId: Long?) {
        _state.update { it.copy(selectedSeriesId = seriesId, seriesSelectionInitialized = true) }
    }

    fun setCustomInstructions(text: String) {
        _state.update { it.withCustomInstructions(text) }
    }

    fun previewContentFilterRules(rules: ContentFilterRules) {
        contentFilterPreviewCoordinator.previewDraftRules(rules)
    }

    fun cancelContentFilterPreview() {
        contentFilterPreviewCoordinator.cancelAndReset()
        if (!_state.value.contentFilterReloading) {
            filterSessionCache.clearAsync(viewModelScope)
        }
    }

    fun applyContentFilterRules(rules: ContentFilterRules, saveAsDefault: Boolean = false) {
        contentFilterPreviewCoordinator.cancelAndReset()
        contentFilterReloadCoordinator.applyRules(rules, saveAsDefault = saveAsDefault)
    }

    fun toggleChapter(spineIndex: Int) {
        _state.update { st ->
            val current = st.effectiveSelectedSpineIndices.toMutableSet()
            if (!current.add(spineIndex)) {
                current.remove(spineIndex)
            }
            st.copy(selectedSpineIndices = current, cachedQueuedChunkIndices = emptySet()).withRecalculatedPreview()
        }
    }

    fun selectAllChapters() {
        _state.update { st ->
            val all = st.chapters.mapTo(linkedSetOf()) { it.spineIndex }
            st.copy(selectedSpineIndices = all, cachedQueuedChunkIndices = emptySet()).withRecalculatedPreview()
        }
    }

    fun clearAllChapters() {
        _state.update { st ->
            st.copy(selectedSpineIndices = emptySet(), cachedQueuedChunkIndices = emptySet()).withRecalculatedPreview()
        }
    }

    fun selectChapterRange(fromOneBased: Int, toOneBased: Int) {
        _state.update { st ->
            val rangeSelection = resolveChapterRange(st.chapters, fromOneBased, toOneBased)
            st.copy(selectedSpineIndices = rangeSelection, cachedQueuedChunkIndices = emptySet()).withRecalculatedPreview()
        }
    }

    fun setUseBatchMode(enabled: Boolean) {
        _state.update { it.copy(useBatchMode = enabled) }
    }

    /** Keeps the typed ceiling on screen; the Batch job is created without it. */
    fun confirmBatchWithoutCeiling() = _state.update { it.copy(batchWithoutCeilingFor = it.activeBudgetCeilingKey) }

    fun setBudget(text: String) = _state.update { it.copy(budget = text.filter(Char::isDigit).take(12)) }

    fun setBudgetMode(mode: BudgetMode) = _state.update { st ->
        if (mode == BudgetMode.CURRENCY && st.modelPriceRate == null) {
            st
        } else {
            st.copy(budgetMode = mode, batchWithoutCeilingFor = null)
        }
    }

    fun setMoneyBudget(text: String) = _state.update { st ->
        val filtered = text.filter { it.isDigit() || it == '.' || it == ',' }.take(10)
        st.copy(moneyBudget = filtered)
    }

    fun saveInlineModelPriceRate(inputPerMillion: String, outputPerMillion: String): String? {
        val st = _state.value
        val provider = st.provider
        val model = st.model
        val input = inputPerMillion.trim().replace(',', '.').toDoubleOrNull()
        val output = outputPerMillion.trim().replace(',', '.').toDoubleOrNull()
        val validated = if (input != null && output != null) {
            ModelPricing.validateRate(input, output)
        } else {
            null
        }
        return when {
            provider == null -> "Selecione um provedor."
            model == null -> "Selecione um modelo."
            validated == null -> "Informe valores numéricos maiores ou iguais a zero."
            validated.inputPerMillion == 0.0 && validated.outputPerMillion == 0.0 ->
                "Informe ao menos um valor maior que zero."
            else -> {
                settings.setModelPriceRate(provider, model, validated)
                _state.update { it.copy(modelPriceRate = validated) }
                null
            }
        }
    }

    fun clearInlineModelPriceRate() {
        val st = _state.value
        val provider = st.provider ?: return
        val model = st.model ?: return
        settings.setModelPriceRate(provider, model, null)
        _state.update {
            it.copy(
                modelPriceRate = null,
                budgetMode = BudgetMode.TOKENS,
                moneyBudget = "",
            )
        }
    }

    private fun mapPersistedFetchState(book: Book): BookMetadataFetchState {
        val status = EnrichmentStatus.fromStorage(book.enrichmentStatus)
        return when {
            status == EnrichmentStatus.ENRICHED || book.hasEnrichedMetadata() -> BookMetadataFetchState.Ready()
            status == EnrichmentStatus.NEEDS_REVIEW -> BookMetadataFetchState.ReviewRequired
            status == EnrichmentStatus.NOT_FOUND -> BookMetadataFetchState.NotFound(
                "Não identificado nas fontes online. Você pode buscar manualmente ou continuar mesmo assim.",
            )
            status == EnrichmentStatus.WAITING_NETWORK -> BookMetadataFetchState.Failed(
                "Aguardando rede para completar os metadados.",
            )
            status == EnrichmentStatus.FAILED -> BookMetadataFetchState.Failed(
                "Não foi possível consultar as fontes online. Você pode tentar de novo ou continuar mesmo assim.",
            )
            else -> BookMetadataFetchState.Idle
        }
    }

    private fun shouldRunAutoMetadataFetch(book: Book, persistedState: BookMetadataFetchState): Boolean {
        if (!enrichmentSettings.isOnlineAutoEnabled() || persistedState != BookMetadataFetchState.Idle) {
            return false
        }
        val pendingReview = parsePendingReview(book.pendingReviewJson)
        val dismissedSameRev = pendingReview?.dismissed == true && pendingReview.revision == book.metadataRevision
        if (dismissedSameRev) return false
        val status = EnrichmentStatus.fromStorage(book.enrichmentStatus)
        return status == EnrichmentStatus.LOCAL_ONLY ||
            status == EnrichmentStatus.QUEUED ||
            status == EnrichmentStatus.WAITING_NETWORK
    }

    private fun autoFetchBookMetadata(book: Book) {
        autoMetadataJob?.cancel()
        val persistedState = mapPersistedFetchState(book)

        // Zero automatic calls without explicit ONLINE_AUTO consent, and never re-run if already enriched/reviewed/dismissed.
        if (!shouldRunAutoMetadataFetch(book, persistedState)) {
            _state.update { it.copy(metadataFetch = persistedState) }
            return
        }

        if (searchMetadata == null) {
            launchCoordinatorAutoFetch(book)
            return
        }

        val query = BookMetadataQuery(
            isbn = book.isbn,
            title = book.title,
            author = book.author,
        )
        if (query.isBlank) {
            _state.update {
                it.copy(
                    metadataFetch = BookMetadataFetchState.NotFound(
                        "Nenhuma informação encontrada online. Você pode buscar manualmente ou continuar mesmo assim.",
                    ),
                )
            }
            return
        }
        _state.update { it.copy(metadataFetch = BookMetadataFetchState.Loading) }
        autoMetadataJob = viewModelScope.launch {
            try {
                val response = withContext(Dispatchers.IO) {
                    searchMetadata?.invoke(query) ?: metadataAggregator.search(query)
                }
                val lookupUiState = buildMetadataLookupUiState(response)
                val candidate = response.confirmedEditionForAutoApply(book.isbn)
                val updatedBook = if (candidate != null) {
                    withContext(Dispatchers.IO) {
                        db.books().updateMetadataIfUnchanged(book) { freshBook ->
                            if (freshBook.hasEnrichedMetadata()) return@updateMetadataIfUnchanged null
                            val values = candidate.fields.mapValues { (_, proposal) -> proposal.selectedValue }
                            val sources = candidate.fields.mapValues { (_, proposal) -> proposal.selectedSource }
                            val appliedFields = defaultAppliedFields(
                                candidate = candidate,
                                existingBook = freshBook,
                                existingSeries = null,
                            )
                            val selection = BookMetadataReviewSelection(
                                values = values,
                                sources = sources,
                                appliedFields = appliedFields,
                                openLibraryKey = candidate.openLibraryKey,
                                wikidataQid = candidate.wikidataQid,
                                hardcoverId = candidate.hardcoverId,
                                seriesOpenLibraryKey = candidate.seriesOpenLibraryKey,
                                seriesWikidataQid = candidate.seriesWikidataQid,
                                seriesHardcoverId = candidate.seriesHardcoverId,
                                characters = candidate.characters,
                                locations = candidate.places,
                                bookAuthorApplied = freshBook.author.isNullOrBlank() && MetadataField.AUTHOR in values,
                            )
                            applyMetadataToBook(freshBook, selection, targetSeriesId = freshBook.seriesId)
                        }
                    }
                } else {
                    null
                }
                if (updatedBook == null && !checkMetadataSnapshot(book)) return@launch
                if (_state.value.book == null) return@launch
                if (updatedBook != null) {
                    _state.update {
                        it.copy(
                            book = updatedBook,
                            metadataLookup = lookupUiState,
                            metadataFetch = BookMetadataFetchState.Ready(
                                autoApplied = true,
                                note = "Dados encontrados automaticamente",
                            ),
                        )
                    }
                } else {
                    val allFailed = response.activeSources.isEmpty() && response.failedSources.isNotEmpty()
                    val nextFetch = if (candidate != null) {
                        BookMetadataFetchState.Failed("Não foi possível salvar os dados do livro.")
                    } else if (response.candidates.isNotEmpty()) {
                        BookMetadataFetchState.ReviewRequired
                    } else if (allFailed) {
                        val details = response.failedSources.joinToString("; ") { "${it.source.displayName}: ${it.message}" }
                        BookMetadataFetchState.Failed(
                            "Não foi possível consultar as fontes online ($details). Você pode tentar novamente ou continuar mesmo assim.",
                        )
                    } else {
                        BookMetadataFetchState.NotFound(
                            "Nenhuma informação encontrada online. Você pode buscar manualmente ou continuar mesmo assim.",
                        )
                    }
                    _state.update {
                        it.copy(
                            metadataLookup = lookupUiState,
                            metadataFetch = nextFetch,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        metadataFetch = BookMetadataFetchState.Failed(
                            "Falha ao buscar informações do livro: ${e.message ?: e.javaClass.simpleName}",
                        ),
                    )
                }
            }
        }
    }

    private fun onBookRemoved() {
        autoMetadataJob?.cancel()
        manualMetadataJob?.cancel()
        previewJob?.cancel()
        contentFilterPreviewCoordinator.cancelAndReset()
        contentFilterReloadCoordinator.cancel()
        filterSessionCache.clearAsync(viewModelScope)
        metadataReviewBook = null
        _state.update {
            it.copy(
                book = null,
                loadError = "Livro não encontrado",
                showMetadataLookup = false,
                metadataLookup = BookMetadataLookupUiState(),
                metadataFetch = BookMetadataFetchState.Idle,
            )
        }
    }

    private suspend fun checkMetadataSnapshot(expected: Book): Boolean {
        val current = withContext(Dispatchers.IO) {
            db.books().byId(expected.id)
        }
        if (current == null) {
            onBookRemoved()
            return false
        }
        if (current == expected) return _state.value.book != null
        metadataReviewBook = null
        _state.update {
            if (it.book == null) {
                it
            } else {
                it.copy(
                    book = current,
                    selectedSeriesId = if (it.selectedSeriesId == it.book.seriesId) current.seriesId else it.selectedSeriesId,
                    showMetadataLookup = false,
                    metadataLookup = BookMetadataLookupUiState(),
                    metadataFetch = if (current.hasEnrichedMetadata()) {
                        BookMetadataFetchState.Ready()
                    } else {
                        BookMetadataFetchState.Failed("O livro foi alterado durante a busca. Busque novamente.")
                    },
                )
            }
        }
        return false
    }

    private fun launchCoordinatorAutoFetch(book: Book) {
        _state.update { it.copy(metadataFetch = BookMetadataFetchState.Loading) }
        autoMetadataJob = viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    MetadataEnrichmentCoordinator.get(getApplication()).enrichBook(
                        bookId = book.id,
                        expectedRevision = book.metadataRevision,
                    )
                }
                applyEnrichmentOutcomeToUi(outcome)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        metadataFetch = BookMetadataFetchState.Failed(
                            "Falha ao buscar informações do livro: ${e.message ?: e.javaClass.simpleName}",
                        ),
                    )
                }
            }
        }
    }

    private suspend fun applyEnrichmentOutcomeToUi(outcome: EnrichmentOutcome) {
        when (outcome) {
            is EnrichmentOutcome.Applied -> _state.update {
                it.copy(
                    book = outcome.book,
                    metadataFetch = BookMetadataFetchState.Ready(
                        autoApplied = true,
                        note = "Dados encontrados automaticamente",
                    ),
                )
            }
            is EnrichmentOutcome.NeedsReview -> _state.update {
                it.copy(
                    book = outcome.book,
                    metadataFetch = BookMetadataFetchState.ReviewRequired,
                )
            }
            is EnrichmentOutcome.NotFound -> _state.update {
                it.copy(
                    book = outcome.book,
                    metadataFetch = BookMetadataFetchState.NotFound(
                        "Não identificado nas fontes online. Você pode buscar manualmente ou continuar mesmo assim.",
                    ),
                )
            }
            is EnrichmentOutcome.WaitingNetwork -> _state.update {
                it.copy(
                    book = outcome.book,
                    metadataFetch = BookMetadataFetchState.Failed("Aguardando rede para completar os metadados."),
                )
            }
            is EnrichmentOutcome.Failed -> _state.update {
                it.copy(
                    book = outcome.book ?: it.book,
                    metadataFetch = BookMetadataFetchState.Failed(outcome.message),
                )
            }
            is EnrichmentOutcome.Skipped -> {
                val currentBook = _state.value.book ?: return
                val freshBook = withContext(Dispatchers.IO) {
                    db.books().byId(currentBook.id)
                } ?: currentBook
                _state.update {
                    if (it.book?.id != freshBook.id) {
                        it
                    } else {
                        it.copy(
                            book = freshBook,
                            metadataFetch = mapPersistedFetchState(freshBook),
                        )
                    }
                }
            }
        }
    }

    fun retryAutoMetadataFetch() {
        val book = _state.value.book ?: return
        if (searchMetadata != null) {
            autoFetchBookMetadata(book)
            return
        }
        autoMetadataJob?.cancel()
        _state.update { it.copy(metadataFetch = BookMetadataFetchState.Loading) }
        autoMetadataJob = viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    MetadataEnrichmentCoordinator.get(getApplication()).enrichBook(
                        bookId = book.id,
                        forceManualRetry = true,
                    )
                }
                applyEnrichmentOutcomeToUi(outcome)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        metadataFetch = BookMetadataFetchState.Failed(
                            "Falha ao buscar informações do livro: ${e.message ?: e.javaClass.simpleName}",
                        ),
                    )
                }
            }
        }
    }

    fun openMetadataLookup() {
        metadataReviewBook = _state.value.book ?: return
        _state.update { it.copy(showMetadataLookup = true) }
    }

    fun dismissMetadataLookup() {
        manualMetadataJob?.cancel()
        metadataReviewBook = null
        _state.update {
            it.copy(
                showMetadataLookup = false,
                metadataLookup = it.metadataLookup.copy(isLoading = false),
            )
        }
    }

    fun searchBookMetadata(isbn: String, title: String, author: String) {
        val book = _state.value.book ?: return
        val query = BookMetadataQuery(isbn = isbn, title = title, author = author)
        if (query.isBlank) {
            _state.update {
                it.copy(
                    metadataLookup = BookMetadataLookupUiState(
                        error = "Informe ISBN, título ou autor para buscar.",
                    ),
                )
            }
            return
        }
        manualMetadataJob?.cancel()
        metadataReviewBook = book
        _state.update { it.copy(metadataLookup = BookMetadataLookupUiState(isLoading = true)) }
        manualMetadataJob = viewModelScope.launch {
            try {
                val response = withContext(Dispatchers.IO) {
                    searchMetadata?.invoke(query) ?: metadataAggregator.search(query)
                }
                if (checkMetadataSnapshot(book)) {
                    _state.update { it.copy(metadataLookup = buildMetadataLookupUiState(response)) }
                }
            } catch (_: CancellationException) {
                _state.update { it.copy(metadataLookup = it.metadataLookup.copy(isLoading = false)) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        metadataLookup = BookMetadataLookupUiState(
                            isLoading = false,
                            hasSearched = true,
                            error = "Falha na busca: ${e.message ?: e.javaClass.simpleName}",
                        ),
                    )
                }
            }
        }
    }

    fun cancelBookMetadataSearch() {
        manualMetadataJob?.cancel()
        _state.update { it.copy(metadataLookup = it.metadataLookup.copy(isLoading = false)) }
    }

    fun applyBookMetadata(selection: BookMetadataReviewSelection) {
        val currentState = _state.value
        val expected = metadataReviewBook ?: return
        val selectedSeriesId = currentState.selectedSeriesId
        autoMetadataJob?.cancel()
        manualMetadataJob?.cancel()
        MetadataEnrichmentCoordinator.cancelBookEnrichment(getApplication(), expected.id)
        metadataReviewBook = null
        viewModelScope.launch {
            try {
                val updatedBook = withContext(Dispatchers.IO) {
                    db.withTransaction {
                        val applied = db.books().updateMetadataIfUnchanged(expected) { freshBook ->
                            applyMetadataToBook(
                                freshBook,
                                selection,
                                targetSeriesId = freshBook.seriesId,
                                markManualEdit = true,
                            )
                        } ?: return@withTransaction null

                        if (selectedSeriesId != null &&
                            (selection.charactersForGlossary.isNotEmpty() || selection.locationsForGlossary.isNotEmpty())
                        ) {
                            val now = System.currentTimeMillis()
                            val existingGlossary = db.series().glossaryForSeries(selectedSeriesId)
                            val newGlossary = buildNewGlossaryEntries(
                                seriesId = selectedSeriesId,
                                existingGlossary = existingGlossary,
                                charactersForGlossary = selection.charactersForGlossary,
                                locationsForGlossary = selection.locationsForGlossary,
                                now = now,
                            )
                            if (newGlossary.isNotEmpty()) {
                                db.series().importGlossaryEntriesAndBump(selectedSeriesId, newGlossary, now)
                            }
                        }
                        applied
                    }
                }
                if (updatedBook == null) {
                    if (checkMetadataSnapshot(expected)) {
                        _state.update {
                            it.copy(
                                showMetadataLookup = false,
                                metadataLookup = BookMetadataLookupUiState(),
                                metadataFetch = BookMetadataFetchState.Failed("Não foi possível salvar os dados do livro."),
                            )
                        }
                    }
                    return@launch
                }
                if (_state.value.book == null) return@launch
                _state.update {
                    it.copy(
                        book = updatedBook,
                        showMetadataLookup = false,
                        metadataLookup = BookMetadataLookupUiState(),
                        metadataFetch = BookMetadataFetchState.Ready(
                            autoApplied = false,
                            note = "Dados atualizados",
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        showMetadataLookup = false,
                        metadataFetch = BookMetadataFetchState.Failed(
                            "Falha ao salvar informações: ${e.message ?: e.javaClass.simpleName}",
                        ),
                    )
                }
            }
        }
    }

    /** Asks for consent the first time a provider would receive book text; otherwise sends the sample. */
    fun requestPreview() {
        val s = _state.value
        val p = s.provider ?: return
        if (!s.canPreview) return
        if (!settings.consented(p)) _state.update { it.copy(askConsent = true) } else runPreview()
    }

    fun acceptConsent() {
        _state.value.provider?.let(settings::setConsented)
        _state.update { it.copy(askConsent = false) }
        runPreview()
    }

    fun dismissConsent() = _state.update { it.copy(askConsent = false) }

    private fun runPreview() {
        val s = state.value
        val p = s.provider ?: return
        val model = s.model ?: return
        val sample = s.sample ?: return
        val queuedChunks = s.queuedChunks
        val customInstructions = s.normalizedCustomInstructions
        val filterRules = s.contentFilterRules
        val useSlidingWindow = s.useSlidingWindowContext
        val slidingWindowLimit = s.slidingWindowParagraphLimit
        if (queuedChunks.isEmpty() || !s.canPreview) return
        val samplePrecedingContext = if (useSlidingWindow) {
            val contexts = computePrecedingContextsForChunks(
                chunks = queuedChunks,
                enabled = true,
                paragraphLimit = slidingWindowLimit,
            )
            val sampleIndex = queuedChunks.indexOfFirst { it === sample }.takeIf { it >= 0 }
                ?: queuedChunks.indexOfFirst {
                    it.blocks.firstOrNull()?.spineIndex == sample.blocks.firstOrNull()?.spineIndex &&
                        it.blocks.firstOrNull()?.index == sample.blocks.firstOrNull()?.index
                }
            if (sampleIndex >= 0) contexts.getOrNull(sampleIndex) else null
        } else {
            null
        }
        previewJob?.cancel()
        _state.update { it.copy(preview = PreviewState.Running) }
        previewJob = viewModelScope.launch {
            val next = withContext(Dispatchers.IO) {
                runSuspendCatching {
                    val client = settings.client(p) ?: return@withContext PreviewState.Failed("Chave não encontrada. Salve a chave de novo em Ajustes.")
                    val db = AppDatabase.get(getApplication())
                    val selectedSeriesId = s.selectedSeriesId
                    val series = selectedSeriesId?.let { db.series().byId(it) } ?: s.selectedSeries?.series
                    val glossaryTerms = if (selectedSeriesId != null) {
                        db.series().glossaryForSeries(selectedSeriesId).map { entry ->
                            GlossaryTerm(entry.sourceTerm, entry.targetTerm, entry.notes)
                        }
                    } else {
                        emptyList()
                    }
                    val approvedMemory = if (selectedSeriesId != null) {
                        db.series().approvedMemoryForSeries(selectedSeriesId)
                    } else {
                        emptyList()
                    }
                    val characters = approvedMemory
                        .filter { it.category == MemoryCategory.CHARACTER }
                        .map { GlossaryTerm(it.sourceTerm, it.targetTerm, it.notes) }
                    val examplePairs = approvedMemory
                        .filter { it.category == MemoryCategory.PAIR }
                        .map { GlossaryTerm(it.sourceTerm, it.targetTerm, it.notes) }
                    val styleNotes = series?.styleNotes?.takeIf { it.isNotBlank() }
                    val bookContext = BookContextBuilder.build(s.book, series)

                    val r = preview(
                        client = client,
                        model = model,
                        effort = s.effort,
                        sample = sample,
                        glossary = glossaryTerms,
                        styleNotes = styleNotes,
                        characters = characters,
                        examplePairs = examplePairs,
                        bookContext = bookContext,
                        customInstructions = customInstructions,
                        precedingContext = samplePrecedingContext,
                    )
                    if (r.effortRejected && s.effort != null) settings.rejectEffort(p, model, s.effort)
                    val uncached = s.uncachedQueuedChunks
                    PreviewState.Done(
                        r,
                        if (uncached.isEmpty()) {
                            null
                        } else {
                            estimate(
                                result = r,
                                chunks = uncached,
                                customInstructions = customInstructions,
                                averagePrecedingContextChars = s.averagePrecedingContextCharsForUncached(),
                            )
                        },
                    )
                }.getOrElse { e ->
                    when (e) {
                        is ProviderError -> PreviewState.Failed(e.userMessage)
                        else -> PreviewState.Failed("Falha na prévia: " + (e.message ?: e.javaClass.simpleName))
                    }
                }
            }
            _state.update { st ->
                // Selection, instructions, filter rules, or context window changed while waiting: drop the stale answer.
                if (isPreviewResponseStale(
                        state = st,
                        provider = p,
                        model = model,
                        customInstructions = customInstructions,
                        filterRules = filterRules,
                        useSlidingWindowContext = useSlidingWindow,
                        slidingWindowParagraphLimit = slidingWindowLimit,
                    )
                ) {
                    return@update st
                }
                val done = next as? PreviewState.Done
                val recalculated = if (done != null) {
                    val currentUncached = st.uncachedQueuedChunks
                    done.copy(
                        estimate = if (currentUncached.isEmpty()) {
                            null
                        } else {
                            estimate(
                                result = done.result,
                                chunks = currentUncached,
                                customInstructions = st.normalizedCustomInstructions,
                                averagePrecedingContextChars = st.averagePrecedingContextCharsForUncached(),
                            )
                        },
                    )
                } else {
                    next
                }
                val recalculatedDone = recalculated as? PreviewState.Done
                val rejected = if (done?.result?.effortRejected == true) settings.rejectedEfforts(p, model) else st.rejectedEfforts
                st.copy(
                    preview = recalculated,
                    rejectedEfforts = rejected,
                    effort = if (done?.result?.effortRejected == true) null else st.effort,
                    budget = st.budget.ifEmpty { recalculatedDone?.estimate?.high?.total?.toString().orEmpty() },
                )
            }
        }
    }

    fun startTranslation(onStarted: () -> Unit) {
        val s = _state.value
        if (!s.canStartTranslationNow()) return
        val book = s.book ?: return
        val queuedChunks = s.queuedChunks
        val provider = s.provider ?: return
        val model = s.model ?: return

        _state.update { it.copy(starting = true, startError = null) }
        viewModelScope.launch {
            runSuspendCatching {
                withContext(Dispatchers.IO) {
                    val db = AppDatabase.get(getApplication())
                    val now = System.currentTimeMillis()
                    // Batch cannot apply a ceiling; it only gets here after "Batch sem teto".
                    val useMoneyCap = !s.batchMode && s.budgetMode == BudgetMode.CURRENCY && s.modelPriceRate != null && s.parsedMoneyBudget != null
                    val tokenBudget = if (s.batchMode || useMoneyCap) null else s.budget.toLongOrNull()?.takeIf { it > 0 }
                    val moneyBudget = if (useMoneyCap) s.parsedMoneyBudget else null
                    val providerTuning = settings.tuning(provider)
                    val seriesSnapshot = TranslationJobPreparer.loadSeriesSnapshot(db.series(), s.selectedSeriesId)
                    val result = TranslationJobPreparer.prepareAndCreateJob(
                        book = book,
                        queuedChunks = queuedChunks,
                        config = PreparedTranslationJobConfig(
                            provider = provider,
                            modelId = model,
                            effort = s.effort,
                            tokenBudget = tokenBudget,
                            seriesId = s.selectedSeriesId,
                            customInstructions = s.normalizedCustomInstructions,
                            useBatchMode = s.batchMode,
                            useTranslationCache = s.useTranslationCache,
                            useSlidingWindowContext = s.useSlidingWindowContext,
                            slidingWindowParagraphLimit = s.slidingWindowParagraphLimit,
                            moneyBudget = moneyBudget,
                            budgetCurrency = s.modelPriceRate?.let { s.pricingCurrency },
                            inputPricePerMillion = s.modelPriceRate?.inputPerMillion,
                            outputPricePerMillion = s.modelPriceRate?.outputPerMillion,
                            temperature = if (provider == Provider.CHATGPT) null else providerTuning.temperature,
                            topP = if (provider == Provider.CHATGPT) null else providerTuning.topP,
                        ),
                        seriesSnapshot = seriesSnapshot,
                        now = now,
                        bookDao = db.books(),
                        translationDao = db.translations(),
                    )
                    if (!result.allCached) {
                        QueueManager.enqueue(getApplication())
                    }
                }
                _state.update { it.copy(starting = false) }
                withContext(Dispatchers.Main) {
                    onStarted()
                }
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        starting = false,
                        startError = "Falha ao iniciar tradução: " + (e.message ?: e.javaClass.simpleName),
                    )
                }
            }
        }
    }

    override fun onCleared() {
        filterSessionCache.clearImmediate()
        super.onCleared()
    }
}
