package io.github.playertwo1.bookconverter.ui.translate

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.translationModels
import io.github.playertwo1.bookconverter.core.translate.Prompt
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

data class BatchBookItem(
    val book: Book,
    val hasActiveOrQueuedJob: Boolean = false,
    val activeJobStatusLabel: String? = null,
)

data class BatchEnqueueProgress(
    val currentIndex: Int,
    val total: Int,
    val currentTitle: String,
)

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
    val budget: String = "",
    val batchWithoutCeilingFor: String? = null,
    val askConsent: Boolean = false,
    val starting: Boolean = false,
    val enqueueProgress: BatchEnqueueProgress? = null,
    val startError: String? = null,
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

    init {
        loadBooks()
        val available = Provider.entries.filter(settings::hasKey)
        val defaultUseCache = settings.useTranslationCacheByDefault
        _state.update { it.copy(available = available, useTranslationCache = defaultUseCache) }
        (settings.lastProvider?.takeIf { it in available } ?: available.firstOrNull())?.let(::selectProvider)
    }

    fun loadBooks() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, loadError = null) }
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
            it.copy(
                provider = p,
                models = Models.Loading,
                model = null,
                effort = "medium",
                rejectedEfforts = emptySet(),
            )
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
        _state.update { it.copy(useBatchMode = enabled) }
    }

    fun confirmBatchWithoutCeiling() {
        if (_state.value.starting) return
        _state.update { it.copy(batchWithoutCeilingFor = it.budget) }
    }

    fun setUseTranslationCache(enabled: Boolean) {
        if (_state.value.starting) return
        _state.update { it.copy(useTranslationCache = enabled) }
    }

    fun setBudget(text: String) {
        if (_state.value.starting) return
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
        val s = state.value
        val provider = s.provider ?: return
        val model = s.model ?: return
        val books = s.items.map { it.book }
        if (books.isEmpty() || s.starting || s.batchCeilingConflict) return

        _state.update {
            it.copy(
                starting = true,
                startError = null,
                enqueueProgress = BatchEnqueueProgress(1, books.size, books.first().title),
            )
        }
        viewModelScope.launch {
            runSuspendCatching {
                val tokenBudget = if (s.batchMode) null else s.budget.toLongOrNull()?.takeIf { it > 0 }
                val config = PreparedTranslationJobConfig(
                    provider = provider,
                    modelId = model,
                    effort = s.effort,
                    tokenBudget = tokenBudget,
                    seriesId = s.selectedSeriesId,
                    customInstructions = s.normalizedCustomInstructions,
                    useBatchMode = s.batchMode,
                    useTranslationCache = s.useTranslationCache,
                    maxChunkChars = settings.maxChunkChars(provider),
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
                        )
                    }
                }
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        starting = false,
                        enqueueProgress = null,
                        startError = "Falha ao enfileirar traduções: " + (e.message ?: e.javaClass.simpleName),
                    )
                }
            }
        }
    }
}
