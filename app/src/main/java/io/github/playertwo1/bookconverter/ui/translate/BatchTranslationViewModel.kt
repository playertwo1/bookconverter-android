package io.github.playertwo1.bookconverter.ui.translate

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.translationModels
import io.github.playertwo1.bookconverter.core.translate.CHARS_PER_TOKEN
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_ENABLED
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_PARAGRAPHS
import io.github.playertwo1.bookconverter.core.translate.Estimate
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.clampSlidingWindowParagraphs
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookTranslationSummary
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.SeriesSummary
import io.github.playertwo1.bookconverter.data.maxChunkChars
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface BatchBookScope {
    data object Pending : BatchBookScope
    data object Scanning : BatchBookScope
    data class Ready(val chunkCount: Int, val charCount: Long) : BatchBookScope
    data class Unavailable(val reason: String? = null) : BatchBookScope
}

data class BatchQueueScopeSummary(
    val totalBooks: Int,
    val scannedBooks: Int,
    val unavailableBooks: Int,
    val isScanning: Boolean,
    val totalChunks: Int,
    val totalChars: Long,
    val estimatedTokensLow: Long,
    val estimatedTokensHigh: Long,
) {
    val completedBooks: Int get() = scannedBooks + unavailableBooks
    val hasEstimate: Boolean get() = totalChunks > 0 && totalChars > 0L
}

data class BatchBookItem(
    val book: Book,
    val hasActiveOrQueuedJob: Boolean = false,
    val activeJobStatusLabel: String? = null,
    val scope: BatchBookScope = BatchBookScope.Pending,
)

data class BatchEnqueueProgress(
    val currentIndex: Int,
    val total: Int,
    val currentTitle: String,
)

internal fun estimateBatchQueueScope(
    items: List<BatchBookItem>,
    customInstructions: String? = null,
): BatchQueueScopeSummary {
    var scannedBooks = 0
    var unavailableBooks = 0
    var isScanning = false
    var totalChunks = 0
    var totalChars = 0L

    for (item in items) {
        when (val scope = item.scope) {
            BatchBookScope.Pending, BatchBookScope.Scanning -> isScanning = true
            is BatchBookScope.Ready -> {
                scannedBooks++
                totalChunks += scope.chunkCount
                totalChars += scope.charCount
            }
            is BatchBookScope.Unavailable -> unavailableBooks++
        }
    }

    val estimate = if (totalChunks > 0 && totalChars > 0L) {
        val normalizedInstructions = Prompt.normalizeCustomInstructions(customInstructions)
        val fixedPromptChars = Prompt.systemPrompt(customInstructions = normalizedInstructions).length
        val fixedPerCall = (fixedPromptChars / CHARS_PER_TOKEN).toLong()
        val textTokens = totalChars / CHARS_PER_TOKEN
        Estimate(
            calls = totalChunks,
            inputTokens = totalChunks * fixedPerCall + textTokens,
            outputTokens = textTokens,
        )
    } else {
        null
    }

    return BatchQueueScopeSummary(
        totalBooks = items.size,
        scannedBooks = scannedBooks,
        unavailableBooks = unavailableBooks,
        isScanning = isScanning,
        totalChunks = totalChunks,
        totalChars = totalChars,
        estimatedTokensLow = estimate?.low?.total ?: 0L,
        estimatedTokensHigh = estimate?.high?.total ?: 0L,
    )
}

internal suspend fun scanBatchBookScopes(
    books: List<Book>,
    shouldScanBook: (Long) -> Boolean = { true },
    loadChunksForBook: suspend (Book) -> List<Chunk>,
    onBookScopeUpdated: (bookId: Long, scope: BatchBookScope) -> Unit,
) {
    for (book in books) {
        currentCoroutineContext().ensureActive()
        if (!shouldScanBook(book.id)) continue
        onBookScopeUpdated(book.id, BatchBookScope.Scanning)
        val scope = runSuspendCatching {
            val chunks = loadChunksForBook(book)
            if (chunks.isEmpty()) {
                BatchBookScope.Unavailable("Nenhum texto traduzível encontrado.")
            } else {
                val chunkCount = chunks.size
                val charCount = chunks.sumOf { it.htmlChars.toLong() }
                BatchBookScope.Ready(chunkCount = chunkCount, charCount = charCount)
            }
        }.getOrElse { e ->
            BatchBookScope.Unavailable(e.message ?: e.javaClass.simpleName)
        }
        currentCoroutineContext().ensureActive()
        onBookScopeUpdated(book.id, scope)
    }
}

internal fun resolveActiveOrQueuedJobLabel(jobs: List<BookTranslationSummary>): String? {
    val activeStatuses = JobStatus.ACTIVE_STATUSES + JobStatus.QUEUED
    val relevant = jobs.filter { it.status in activeStatuses }
    if (relevant.isEmpty()) return null
    return when {
        relevant.any { it.status in JobStatus.IN_PROGRESS_STATUSES } -> "Em andamento"
        relevant.any { it.status == JobStatus.QUEUED } -> "Na fila"
        relevant.any { it.status in JobStatus.PAUSED_STATUSES } -> "Pausada"
        else -> "Ativa"
    }
}

internal fun resolveDefaultBatchSeriesId(books: List<Book>): Long? {
    if (books.isEmpty()) return null
    val distinctSeries = books.map { it.seriesId }.distinct()
    return distinctSeries.singleOrNull()
}

data class BatchTranslationState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val items: List<BatchBookItem> = emptyList(),
    val lastRemovedItems: List<BatchBookItem> = emptyList(),
    val available: List<Provider> = emptyList(),
    val provider: Provider? = null,
    val models: Models = Models.Idle,
    val model: String? = null,
    val effort: String? = "medium",
    val rejectedEfforts: Set<String> = emptySet(),
    val seriesList: List<SeriesSummary> = emptyList(),
    val selectedSeriesId: Long? = null,
    val seriesSelectionInitialized: Boolean = false,
    val customInstructions: String = "",
    val useBatchMode: Boolean = false,
    val useTranslationCache: Boolean = true,
    val useSlidingWindowContext: Boolean = DEFAULT_SLIDING_WINDOW_ENABLED,
    val slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    val budget: String = "",
    val batchWithoutCeilingFor: String? = null,
    val askConsent: Boolean = false,
    val starting: Boolean = false,
    val enqueueProgress: BatchEnqueueProgress? = null,
    val startError: String? = null,
    val partialEnqueueCreatedCount: Int = 0,
) {
    val supportsBatch: Boolean
        get() = when (provider) {
            Provider.OPENAI, Provider.ANTHROPIC, Provider.GEMINI -> true
            Provider.CHATGPT, Provider.OPENROUTER, null -> false
        }

    val batchMode: Boolean get() = useBatchMode && supportsBatch

    val batchCeilingConflict: Boolean
        get() = batchMode && (budget.toLongOrNull() ?: 0L) > 0L && batchWithoutCeilingFor != budget

    val selectedSeries: SeriesSummary?
        get() = seriesList.firstOrNull { it.series.id == selectedSeriesId }

    val normalizedCustomInstructions: String?
        get() = Prompt.normalizeCustomInstructions(customInstructions)

    val activeOrQueuedBooks: List<BatchBookItem>
        get() = items.filter { it.hasActiveOrQueuedJob }

    val canUndoRemoval: Boolean
        get() = lastRemovedItems.isNotEmpty()

    val scopeSummary: BatchQueueScopeSummary
        get() = estimateBatchQueueScope(items, customInstructions)

    val canStart: Boolean
        get() = !loading && items.isNotEmpty() && provider != null && model != null && !starting && !batchCeilingConflict

    fun moveBookUp(bookId: Long): BatchTranslationState {
        val idx = items.indexOfFirst { it.book.id == bookId }
        if (idx <= 0) return this
        val next = items.toMutableList()
        val item = next.removeAt(idx)
        next.add(idx - 1, item)
        return copy(items = next)
    }

    fun moveBookDown(bookId: Long): BatchTranslationState {
        val idx = items.indexOfFirst { it.book.id == bookId }
        if (idx < 0 || idx >= items.lastIndex) return this
        val next = items.toMutableList()
        val item = next.removeAt(idx)
        next.add(idx + 1, item)
        return copy(items = next)
    }

    fun removeBook(bookId: Long): BatchTranslationState {
        val removed = items.filter { it.book.id == bookId }
        if (removed.isEmpty()) return this
        return copy(
            items = items.filterNot { it.book.id == bookId },
            lastRemovedItems = removed,
        )
    }

    fun excludeActiveOrQueuedBooks(): BatchTranslationState {
        val removed = items.filter { it.hasActiveOrQueuedJob }
        if (removed.isEmpty()) return this
        return copy(
            items = items.filterNot { it.hasActiveOrQueuedJob },
            lastRemovedItems = removed,
        )
    }

    fun undoLastRemoval(): BatchTranslationState {
        if (lastRemovedItems.isEmpty()) return this
        val existingIds = items.mapTo(HashSet(items.size)) { it.book.id }
        val toRestore = lastRemovedItems.filter { it.book.id !in existingIds }
        return copy(
            items = items + toRestore,
            lastRemovedItems = emptyList(),
        )
    }

    fun withCustomInstructions(text: String): BatchTranslationState {
        val clamped = text.take(Prompt.MAX_CUSTOM_INSTRUCTIONS_CHARS)
        return if (clamped == customInstructions) this else copy(customInstructions = clamped)
    }

    fun withBatchMode(enabled: Boolean): BatchTranslationState {
        val next = copy(useBatchMode = enabled)
        return if (next.batchMode) {
            next.copy(batchWithoutCeilingFor = next.budget)
        } else {
            next
        }
    }

    fun withBookScope(bookId: Long, scope: BatchBookScope): BatchTranslationState {
        if (items.none { it.book.id == bookId }) return this
        return copy(
            items = items.map { item ->
                if (item.book.id == bookId) item.copy(scope = scope) else item
            },
        )
    }
}

internal fun tryClaimBatchEnqueue(
    stateFlow: MutableStateFlow<BatchTranslationState>,
): BatchTranslationState? {
    while (true) {
        val current = stateFlow.value
        val provider = current.provider ?: return null
        val model = current.model ?: return null
        val books = current.items.map { it.book }
        if (books.isEmpty() || current.starting || current.batchCeilingConflict) return null
        val next = current.copy(
            starting = true,
            startError = null,
            partialEnqueueCreatedCount = 0,
            enqueueProgress = BatchEnqueueProgress(1, books.size, books.first().title),
        )
        if (stateFlow.compareAndSet(current, next)) {
            return current.copy(provider = provider, model = model)
        }
    }
}

class BatchTranslationViewModel internal constructor(
    app: Application,
    private val initialBookIds: List<Long>,
    private val db: AppDatabase,
) : AndroidViewModel(app) {
    constructor(app: Application, bookIds: List<Long>) : this(app, bookIds, AppDatabase.get(app))

    private val settings = ProviderSettings(app)
    private val _state = MutableStateFlow(BatchTranslationState())
    private val seriesSummariesFlow: Flow<List<SeriesSummary>> = db.series()
        .observeAllSummaries()
        .distinctUntilChanged()
        .onStart { emit(emptyList()) }
    private val translationSummariesFlow: Flow<List<BookTranslationSummary>> = db.translations()
        .observeBookTranslationSummaries()
        .distinctUntilChanged()
        .onStart { emit(emptyList()) }

    val state: StateFlow<BatchTranslationState> = combine(
        _state,
        seriesSummariesFlow,
        translationSummariesFlow,
    ) { st, seriesSummaries, jobSummaries ->
        val summariesByBookId = jobSummaries.groupBy { it.bookId }
        val updatedItems = st.items.map { item ->
            val label = resolveActiveOrQueuedJobLabel(summariesByBookId[item.book.id].orEmpty())
            item.copy(
                hasActiveOrQueuedJob = label != null,
                activeJobStatusLabel = label,
            )
        }
        st.copy(
            items = updatedItems,
            seriesList = seriesSummaries,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BatchTranslationState(),
    )

    private var modelsJob: Job? = null
    private var scopeScanJob: Job? = null

    init {
        loadBooks()
        val available = Provider.entries.filter(settings::hasKey)
        val defaultUseCache = settings.useTranslationCacheByDefault
        val defaultUseSlidingWindow = settings.useSlidingWindowContextByDefault
        val defaultSlidingWindowLimit = settings.slidingWindowParagraphLimit
        _state.update {
            it.copy(
                available = available,
                useTranslationCache = defaultUseCache,
                useSlidingWindowContext = defaultUseSlidingWindow,
                slidingWindowParagraphLimit = defaultSlidingWindowLimit,
            )
        }
        (settings.lastProvider?.takeIf { it in available } ?: available.firstOrNull())?.let(::selectProvider)
    }

    override fun onCleared() {
        scopeScanJob?.cancel()
        super.onCleared()
    }

    fun loadBooks() {
        scopeScanJob?.cancel()
        viewModelScope.launch {
            _state.update {
                it.copy(
                    loading = true,
                    loadError = null,
                    startError = null,
                    partialEnqueueCreatedCount = 0,
                )
            }
            try {
                val loadedBooks = withContext(Dispatchers.IO) {
                    val bookDao = db.books()
                    initialBookIds.distinct().mapNotNull { id -> bookDao.byId(id) }
                }
                if (loadedBooks.isEmpty()) {
                    _state.update {
                        it.copy(
                            loading = false,
                            items = emptyList(),
                            loadError = "Nenhum livro selecionado encontrado na biblioteca.",
                        )
                    }
                    return@launch
                }
                _state.update { st ->
                    val defaultSeriesId = if (!st.seriesSelectionInitialized) {
                        resolveDefaultBatchSeriesId(loadedBooks)
                    } else {
                        st.selectedSeriesId
                    }
                    st.copy(
                        loading = false,
                        loadError = null,
                        items = loadedBooks.map { BatchBookItem(book = it) },
                        selectedSeriesId = defaultSeriesId,
                        seriesSelectionInitialized = true,
                    )
                }
                startScopeScan(loadedBooks)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        loading = false,
                        loadError = "Falha ao carregar livros: " + (e.message ?: e.javaClass.simpleName),
                    )
                }
            }
        }
    }

    private fun startScopeScan(books: List<Book>) {
        scopeScanJob?.cancel()
        if (books.isEmpty()) return
        val filterRules = settings.contentFilterRules
        scopeScanJob = viewModelScope.launch {
            scanBatchBookScopes(
                books = books,
                shouldScanBook = { bookId -> _state.value.items.any { it.book.id == bookId } },
                loadChunksForBook = { book ->
                    withContext(Dispatchers.IO) {
                        TranslationJobPreparer.loadAllChunksForBook(book, filterRules)
                    }
                },
                onBookScopeUpdated = { bookId, scope ->
                    _state.update { it.withBookScope(bookId, scope) }
                },
            )
        }
    }

    fun refreshProviders() {
        val available = Provider.entries.filter(settings::hasKey)
        val current = _state.value.provider
        _state.update { it.copy(available = available) }
        if (current == null || current !in available) {
            available.firstOrNull()?.let(::selectProvider)
                ?: _state.update { it.copy(provider = null, models = Models.Idle, model = null) }
        }
    }

    fun selectProvider(p: Provider) {
        if (_state.value.starting) return
        settings.lastProvider = p
        _state.update {
            val next = it.copy(
                provider = p,
                models = Models.Loading,
                model = null,
                effort = "medium",
                rejectedEfforts = emptySet(),
            )
            if (next.batchMode) next.copy(batchWithoutCeilingFor = next.budget) else next
        }
        loadModels(p)
    }

    fun retryModels() {
        if (_state.value.starting) return
        _state.value.provider?.let(::loadModels)
    }

    private fun loadModels(p: Provider) {
        modelsJob?.cancel()
        modelsJob = viewModelScope.launch {
            _state.update { it.copy(models = Models.Loading) }
            val result = withContext(Dispatchers.IO) {
                runSuspendCatching {
                    val client = settings.client(p)
                        ?: return@withContext Models.Failed("Chave não encontrada. Salve a chave de novo em Ajustes.")
                    Models.Ready(translationModels(client.listModels()))
                }.getOrElse { e ->
                    when (e) {
                        is ProviderError -> Models.Failed(e.userMessage)
                        else -> Models.Failed("Falha ao listar modelos: " + (e.message ?: e.javaClass.simpleName))
                    }
                }
            }
            if (_state.value.provider != p) return@launch
            _state.update { it.copy(models = result) }
            if (result is Models.Ready) {
                settings.lastModel(p)?.takeIf { it in result.ids }?.let(::selectModel)
            }
        }
    }

    fun selectModel(id: String) {
        if (_state.value.starting) return
        val p = _state.value.provider ?: return
        settings.setLastModel(p, id)
        val rejected = settings.rejectedEfforts(p, id)
        _state.update {
            it.copy(
                model = id,
                rejectedEfforts = rejected,
                effort = (it.effort ?: "medium").takeUnless { e -> e in rejected },
            )
        }
    }

    fun selectEffort(effort: String?) {
        if (_state.value.starting) return
        if (effort != null && effort in _state.value.rejectedEfforts) return
        _state.update { it.copy(effort = effort) }
    }

    fun selectSeries(seriesId: Long?) {
        if (_state.value.starting) return
        _state.update { it.copy(selectedSeriesId = seriesId, seriesSelectionInitialized = true) }
    }

    fun setCustomInstructions(text: String) {
        if (_state.value.starting) return
        _state.update { it.withCustomInstructions(text) }
    }

    fun setUseBatchMode(enabled: Boolean) {
        if (_state.value.starting) return
        _state.update { it.withBatchMode(enabled) }
    }

    fun confirmBatchWithoutCeiling() {
        if (_state.value.starting) return
        _state.update { it.copy(batchWithoutCeilingFor = it.budget) }
    }

    fun setUseTranslationCache(enabled: Boolean) {
        if (_state.value.starting) return
        _state.update { it.copy(useTranslationCache = enabled) }
    }

    fun setUseSlidingWindowContext(enabled: Boolean) {
        if (_state.value.starting) return
        _state.update { it.copy(useSlidingWindowContext = enabled) }
    }

    fun setSlidingWindowParagraphLimit(limit: Int) {
        if (_state.value.starting) return
        _state.update { it.copy(slidingWindowParagraphLimit = clampSlidingWindowParagraphs(limit)) }
    }

    fun setBudget(text: String) {
        if (_state.value.starting || _state.value.batchMode) return
        _state.update { it.copy(budget = text.filter(Char::isDigit).take(12)) }
    }

    fun moveBookUp(bookId: Long) {
        if (_state.value.starting) return
        _state.update { it.moveBookUp(bookId) }
    }

    fun moveBookDown(bookId: Long) {
        if (_state.value.starting) return
        _state.update { it.moveBookDown(bookId) }
    }

    fun removeBook(bookId: Long) {
        if (_state.value.starting) return
        _state.update { it.removeBook(bookId) }
    }

    fun excludeActiveOrQueuedBooks() {
        if (_state.value.starting) return
        _state.update { st ->
            st.copy(items = state.value.items).excludeActiveOrQueuedBooks()
        }
    }

    fun undoLastRemoval() {
        if (_state.value.starting) return
        _state.update { it.undoLastRemoval() }
        if (scopeScanJob?.isActive != true) {
            val pendingBooks = _state.value.items
                .filter { it.scope is BatchBookScope.Pending }
                .map { it.book }
            if (pendingBooks.isNotEmpty()) {
                startScopeScan(pendingBooks)
            }
        }
    }

    fun needsConsent(): Boolean {
        val provider = _state.value.provider ?: return false
        return !settings.consented(provider)
    }

    fun requestConsent() {
        _state.update { it.copy(askConsent = true) }
    }

    fun acceptConsent() {
        _state.value.provider?.let(settings::setConsented)
        _state.update { it.copy(askConsent = false) }
    }

    fun dismissConsent() {
        _state.update { it.copy(askConsent = false) }
    }

    fun enqueueAll(onStarted: () -> Unit) {
        val claimed = tryClaimBatchEnqueue(_state) ?: return
        val provider = claimed.provider ?: return
        val model = claimed.model ?: return
        val books = claimed.items.map { it.book }

        viewModelScope.launch {
            try {
                runSuspendCatching {
                    val tokenBudget = if (claimed.batchMode) null else claimed.budget.toLongOrNull()?.takeIf { it > 0 }
                    val config = PreparedTranslationJobConfig(
                        provider = provider,
                        modelId = model,
                        effort = claimed.effort,
                        tokenBudget = tokenBudget,
                        seriesId = claimed.selectedSeriesId,
                        customInstructions = claimed.normalizedCustomInstructions,
                        useBatchMode = claimed.batchMode,
                        useTranslationCache = claimed.useTranslationCache,
                        maxChunkChars = settings.maxChunkChars(provider),
                        useSlidingWindowContext = claimed.useSlidingWindowContext,
                        slidingWindowParagraphLimit = claimed.slidingWindowParagraphLimit,
                    )
                    val defaultFilterRules = settings.contentFilterRules
                    withContext(Dispatchers.IO) {
                        TranslationJobPreparer.enqueueBooksSequentially(
                            books = books,
                            config = config,
                            seriesDao = db.series(),
                            bookDao = db.books(),
                            translationDao = db.translations(),
                            loadChunksForBook = { book ->
                                TranslationJobPreparer.loadAllChunksForBook(
                                    book = book,
                                    filterRules = defaultFilterRules,
                                    maxChunkChars = config.maxChunkChars,
                                )
                            },
                            onBookProgress = { index, total, book ->
                                _state.update {
                                    it.copy(enqueueProgress = BatchEnqueueProgress(index + 1, total, book.title))
                                }
                            },
                            enqueueQueueManager = { QueueManager.enqueue(getApplication()) },
                        )
                    }
                }.onSuccess { result ->
                    if (result.failures.isEmpty()) {
                        _state.update { it.copy(starting = false, enqueueProgress = null) }
                        withContext(Dispatchers.Main) {
                            onStarted()
                        }
                    } else {
                        applyPartialEnqueueResult(result)
                    }
                }.onFailure { e ->
                    _state.update {
                        it.copy(
                            starting = false,
                            enqueueProgress = null,
                            startError = "Falha ao enfileirar traduções: " + (e.message ?: e.javaClass.simpleName),
                            partialEnqueueCreatedCount = 0,
                        )
                    }
                }
            } finally {
                _state.update { st ->
                    if (st.starting || st.enqueueProgress != null) {
                        st.copy(starting = false, enqueueProgress = null)
                    } else {
                        st
                    }
                }
            }
        }
    }

    private fun applyPartialEnqueueResult(result: BatchEnqueueResult) {
        val createdIds = result.createdJobs.mapTo(HashSet()) { it.bookId }
        val errorSummary = result.failures.take(2).joinToString("; ") { "${it.bookTitle}: ${it.reason}" }
        val prefix = if (result.createdJobs.isNotEmpty()) {
            "${result.createdJobs.size} enfileirado(s), mas houve falha em ${result.failures.size}: "
        } else {
            "Falha ao enfileirar: "
        }
        _state.update { st ->
            st.copy(
                starting = false,
                enqueueProgress = null,
                items = st.items.filterNot { it.book.id in createdIds },
                lastRemovedItems = emptyList(),
                startError = prefix + errorSummary,
                partialEnqueueCreatedCount = result.createdJobs.size,
            )
        }
    }
}
