package io.github.playertwo1.bookconverter.ui.library

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookAuthor
import io.github.playertwo1.bookconverter.data.BookDeleteResult
import io.github.playertwo1.bookconverter.data.BookTranslationSummary
import io.github.playertwo1.bookconverter.data.ImportResult
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentMode
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentSettings
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.effectiveAuthorNames
import io.github.playertwo1.bookconverter.data.importEpub
import io.github.playertwo1.bookconverter.ui.components.formatBookDeletedMessage
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class LibraryFilter { ALL, TRANSLATED, PENDING }

enum class LibraryBannerSeverity {
    SUCCESS,
    WARNING,
    ERROR,
}

data class BatchImportProgress(
    val currentIndex: Int,
    val total: Int,
    val currentName: String,
)

data class BatchImportFailure(
    val displayName: String,
    val errorMessage: String,
)

data class BatchImportSummary(
    val importedBooks: List<Book>,
    val duplicates: List<Book>,
    val failures: List<BatchImportFailure>,
    val linkedSeriesNames: List<String> = emptyList(),
) {
    val importedBookIds: List<Long> get() = importedBooks.map { it.id }
}

fun formatBatchImportSummary(summary: BatchImportSummary): String {
    val parts = mutableListOf<String>()
    val importedCount = summary.importedBooks.size
    if (importedCount > 0) {
        parts += if (importedCount == 1) "1 livro importado" else "$importedCount livros importados"
    }
    val duplicateCount = summary.duplicates.size
    if (duplicateCount > 0) {
        parts += if (duplicateCount == 1) "1 já estava na biblioteca" else "$duplicateCount já estavam na biblioteca"
    }
    val failureCount = summary.failures.size
    if (failureCount > 0) {
        val label = if (failureCount == 1) "1 falha" else "$failureCount falhas"
        val preview = summary.failures.take(2).joinToString("; ") { "${it.displayName}: ${it.errorMessage}" }
        val overflow = if (failureCount > 2) "; +${failureCount - 2}" else ""
        parts += "$label ($preview$overflow)"
    }
    if (importedCount > 0 && summary.linkedSeriesNames.distinct().size == 1 && failureCount == 0 && duplicateCount == 0) {
        parts += "série “${summary.linkedSeriesNames.first()}”"
    }
    return parts.joinToString(" · ")
}

fun resolveBatchImportSeverity(summary: BatchImportSummary): LibraryBannerSeverity = when {
    summary.failures.isNotEmpty() && summary.importedBooks.isEmpty() && summary.duplicates.isEmpty() ->
        LibraryBannerSeverity.ERROR
    summary.failures.isNotEmpty() || summary.duplicates.isNotEmpty() ->
        LibraryBannerSeverity.WARNING
    else ->
        LibraryBannerSeverity.SUCCESS
}

internal suspend fun <T> importMultipleSequentially(
    items: List<T>,
    displayNameOf: (T) -> String,
    importOne: suspend (T) -> ImportResult,
    onFileProgress: (BatchImportProgress) -> Unit = {},
): BatchImportSummary {
    val imported = mutableListOf<Book>()
    val duplicates = mutableListOf<Book>()
    val failures = mutableListOf<BatchImportFailure>()
    val linkedSeries = mutableListOf<String>()
    val total = items.size

    items.forEachIndexed { index, item ->
        val name = displayNameOf(item)
        onFileProgress(
            BatchImportProgress(
                currentIndex = index + 1,
                total = total,
                currentName = name,
            ),
        )
        try {
            val result = importOne(item)
            if (result.alreadyInLibrary) {
                duplicates += result.book
            } else {
                imported += result.book
                result.linkedSeriesName?.let { linkedSeries += it }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: EpubException) {
            failures += BatchImportFailure(
                displayName = name,
                errorMessage = e.message ?: "Arquivo inválido",
            )
        } catch (e: Exception) {
            failures += BatchImportFailure(
                displayName = name,
                errorMessage = e.message ?: e.javaClass.simpleName,
            )
        }
    }

    return BatchImportSummary(
        importedBooks = imported,
        duplicates = duplicates,
        failures = failures,
        linkedSeriesNames = linkedSeries,
    )
}

data class LibrarySelectionState(
    val active: Boolean = false,
    val selectedBookIds: List<Long> = emptyList(),
) {
    val selectedCount: Int get() = selectedBookIds.size

    fun isSelected(bookId: Long): Boolean = bookId in selectedBookIds

    fun enter(initialIds: List<Long> = emptyList()): LibrarySelectionState = LibrarySelectionState(
        active = true,
        selectedBookIds = initialIds.distinct(),
    )

    fun toggle(bookId: Long): LibrarySelectionState {
        val next = if (bookId in selectedBookIds) {
            selectedBookIds.filterNot { it == bookId }
        } else {
            selectedBookIds + bookId
        }
        return copy(active = true, selectedBookIds = next)
    }

    fun selectAll(visibleIds: List<Long>): LibrarySelectionState {
        if (visibleIds.isEmpty()) return copy(active = true)
        val existing = selectedBookIds.toHashSet()
        val additions = visibleIds.filter { it !in existing }
        return copy(active = true, selectedBookIds = selectedBookIds + additions)
    }

    fun deselectAll(visibleIds: Set<Long>): LibrarySelectionState = copy(selectedBookIds = selectedBookIds.filterNot { it in visibleIds })

    fun prune(validIds: Set<Long>): LibrarySelectionState {
        val pruned = selectedBookIds.filter { it in validIds }
        return if (pruned.size == selectedBookIds.size) this else copy(selectedBookIds = pruned)
    }

    fun exit(): LibrarySelectionState = LibrarySelectionState(active = false, selectedBookIds = emptyList())
}

sealed interface BookTranslationStatus {
    data class Translated(val jobId: Long) : BookTranslationStatus
    data class InProgress(val jobId: Long, val percent: Int) : BookTranslationStatus
    data class Queued(val jobId: Long) : BookTranslationStatus
    data class Paused(val jobId: Long, val percent: Int) : BookTranslationStatus
    data class Failed(val jobId: Long, val percent: Int) : BookTranslationStatus
    data class Cancelled(val jobId: Long, val percent: Int) : BookTranslationStatus
    data object NotTranslated : BookTranslationStatus
}

data class LibraryBookItem(
    val book: Book,
    val translationStatus: BookTranslationStatus,
    val hasCompletedTranslation: Boolean,
    val latestCompletedJobId: Long? = null,
    val activeJobHasProgress: Boolean = false,
    val totalTranslations: Int = 0,
    val activeOrQueuedTranslations: Int = 0,
)

data class BookTranslationResolution(
    val status: BookTranslationStatus,
    val hasCompleted: Boolean,
    val latestCompletedJobId: Long? = null,
    val activeJobHasProgress: Boolean = false,
    val totalTranslations: Int = 0,
    val activeOrQueuedTranslations: Int = 0,
)

data class BookRowActions(
    val reviewJobId: Long? = null,
    val showOpenActivity: Boolean = false,
)

fun resolveBookRowActions(item: LibraryBookItem): BookRowActions = when (val status = item.translationStatus) {
    BookTranslationStatus.NotTranslated -> BookRowActions()
    is BookTranslationStatus.Translated -> BookRowActions(
        reviewJobId = item.latestCompletedJobId ?: status.jobId,
        showOpenActivity = false,
    )
    is BookTranslationStatus.InProgress -> BookRowActions(
        reviewJobId = item.latestCompletedJobId ?: status.jobId.takeIf { item.activeJobHasProgress },
        showOpenActivity = true,
    )
    is BookTranslationStatus.Queued -> BookRowActions(
        reviewJobId = item.latestCompletedJobId ?: status.jobId.takeIf { item.activeJobHasProgress },
        showOpenActivity = true,
    )
    is BookTranslationStatus.Paused -> BookRowActions(
        reviewJobId = item.latestCompletedJobId ?: status.jobId.takeIf { item.activeJobHasProgress },
        showOpenActivity = true,
    )
    is BookTranslationStatus.Failed -> BookRowActions(
        reviewJobId = item.latestCompletedJobId ?: status.jobId.takeIf { item.activeJobHasProgress },
        showOpenActivity = true,
    )
    is BookTranslationStatus.Cancelled -> BookRowActions(
        reviewJobId = item.latestCompletedJobId ?: status.jobId.takeIf { item.activeJobHasProgress },
        showOpenActivity = true,
    )
}

fun filterLibraryBookItems(
    items: List<LibraryBookItem>,
    filter: LibraryFilter,
    query: String,
    authorsByBookId: Map<Long, List<BookAuthor>> = emptyMap(),
): List<LibraryBookItem> {
    val byFilter = when (filter) {
        LibraryFilter.ALL -> items
        LibraryFilter.TRANSLATED -> items.filter { it.hasCompletedTranslation }
        LibraryFilter.PENDING -> items.filter { !it.hasCompletedTranslation }
    }
    val needle = query.trim()
    if (needle.isEmpty()) return byFilter
    return byFilter.filter { item ->
        item.book.title.contains(needle, ignoreCase = true) ||
            item.book.author.orEmpty().contains(needle, ignoreCase = true) ||
            effectiveAuthorNames(item.book.author, authorsByBookId[item.book.id].orEmpty()).any { it.contains(needle, ignoreCase = true) }
    }
}

private fun progressPercent(blockDone: Int, blockTotal: Int): Int {
    if (blockTotal <= 0) return 0
    return ((blockDone.toLong() * 100L) / blockTotal.toLong()).toInt().coerceIn(0, 100)
}

fun resolveBookTranslationStatus(
    jobs: List<BookTranslationSummary>,
): BookTranslationResolution {
    if (jobs.isEmpty()) {
        return BookTranslationResolution(
            status = BookTranslationStatus.NotTranslated,
            hasCompleted = false,
            latestCompletedJobId = null,
            activeJobHasProgress = false,
        )
    }

    val ordered = jobs.sortedByDescending { it.updatedAt }
    val latestCompletedJobId = ordered.firstOrNull { it.status == JobStatus.COMPLETED }?.jobId
    val hasCompleted = latestCompletedJobId != null
    val totalTranslations = jobs.size
    val activeOrQueuedTranslations = jobs.count { it.status in JobStatus.RUNNABLE_STATUSES }

    ordered.firstOrNull { it.status in JobStatus.IN_PROGRESS_STATUSES }?.let { active ->
        return BookTranslationResolution(
            status = BookTranslationStatus.InProgress(
                jobId = active.jobId,
                percent = progressPercent(active.blockDone, active.blockTotal),
            ),
            hasCompleted = hasCompleted,
            latestCompletedJobId = latestCompletedJobId,
            activeJobHasProgress = active.blockDone > 0,
            totalTranslations = totalTranslations,
            activeOrQueuedTranslations = activeOrQueuedTranslations,
        )
    }

    ordered.firstOrNull { it.status == JobStatus.QUEUED }?.let { queued ->
        return BookTranslationResolution(
            status = BookTranslationStatus.Queued(jobId = queued.jobId),
            hasCompleted = hasCompleted,
            latestCompletedJobId = latestCompletedJobId,
            activeJobHasProgress = queued.blockDone > 0,
            totalTranslations = totalTranslations,
            activeOrQueuedTranslations = activeOrQueuedTranslations,
        )
    }

    ordered.firstOrNull { it.status == JobStatus.COMPLETED }?.let { completed ->
        return BookTranslationResolution(
            status = BookTranslationStatus.Translated(jobId = completed.jobId),
            hasCompleted = true,
            latestCompletedJobId = completed.jobId,
            activeJobHasProgress = false,
            totalTranslations = totalTranslations,
            activeOrQueuedTranslations = activeOrQueuedTranslations,
        )
    }

    ordered.firstOrNull { it.status in JobStatus.PAUSED_STATUSES }?.let { paused ->
        return BookTranslationResolution(
            status = BookTranslationStatus.Paused(
                jobId = paused.jobId,
                percent = progressPercent(paused.blockDone, paused.blockTotal),
            ),
            hasCompleted = hasCompleted,
            latestCompletedJobId = latestCompletedJobId,
            activeJobHasProgress = paused.blockDone > 0,
            totalTranslations = totalTranslations,
            activeOrQueuedTranslations = activeOrQueuedTranslations,
        )
    }

    ordered.firstOrNull { it.status == JobStatus.FAILED || it.status == JobStatus.CANCELLED }?.let { terminal ->
        val percent = progressPercent(terminal.blockDone, terminal.blockTotal)
        val terminalStatus = if (terminal.status == JobStatus.FAILED) {
            BookTranslationStatus.Failed(jobId = terminal.jobId, percent = percent)
        } else {
            BookTranslationStatus.Cancelled(jobId = terminal.jobId, percent = percent)
        }
        return BookTranslationResolution(
            status = terminalStatus,
            hasCompleted = hasCompleted,
            latestCompletedJobId = latestCompletedJobId,
            activeJobHasProgress = terminal.blockDone > 0,
            totalTranslations = totalTranslations,
            activeOrQueuedTranslations = activeOrQueuedTranslations,
        )
    }

    return BookTranslationResolution(
        status = BookTranslationStatus.NotTranslated,
        hasCompleted = hasCompleted,
        latestCompletedJobId = latestCompletedJobId,
        activeJobHasProgress = false,
        totalTranslations = totalTranslations,
        activeOrQueuedTranslations = activeOrQueuedTranslations,
    )
}

internal class LibraryDeleteController(
    private val scope: CoroutineScope,
    private val deleteAction: suspend (Long) -> BookDeleteResult,
    private val onMessage: (String) -> Unit,
) {
    private val _deletingBookId = MutableStateFlow<Long?>(null)
    val deletingBookId: StateFlow<Long?> = _deletingBookId.asStateFlow()

    fun deleteBook(bookId: Long, onFinished: () -> Unit = {}) {
        if (!_deletingBookId.compareAndSet(null, bookId)) return
        scope.launch {
            try {
                when (val result = deleteAction(bookId)) {
                    is BookDeleteResult.Deleted -> {
                        onMessage(formatBookDeletedMessage(result.bookTitle, result.sizeBytes))
                    }
                    BookDeleteResult.NotFound -> {
                        onMessage("O livro já não está na biblioteca.")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                onMessage("Falha ao excluir livro: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                _deletingBookId.value = null
                onFinished()
            }
        }
    }
}

internal class LibraryImportController<T>(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val displayNameOf: (T) -> String,
    private val importOne: suspend (T) -> ImportResult,
    private val onMessage: (String, LibraryBannerSeverity) -> Unit,
    private val onActivateSelection: (List<Long>) -> Unit,
) {
    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private val _importProgress = MutableStateFlow<BatchImportProgress?>(null)
    val importProgress: StateFlow<BatchImportProgress?> = _importProgress.asStateFlow()

    private val _importActivatedSelection = MutableStateFlow(false)
    val importActivatedSelection: StateFlow<Boolean> = _importActivatedSelection.asStateFlow()

    fun clearActivatedSelection() {
        _importActivatedSelection.value = false
    }

    fun import(item: T, onImported: (Long) -> Unit) {
        if (!_importing.compareAndSet(false, true)) return
        scope.launch {
            _importProgress.value = null
            _importActivatedSelection.value = false
            try {
                runSuspendCatching { importOne(item) }
                    .onSuccess { result ->
                        val message = when {
                            result.alreadyInLibrary -> "“${result.book.title}” já está na biblioteca"
                            result.linkedSeriesName != null -> "“${result.book.title}” importado · série “${result.linkedSeriesName}”"
                            else -> "“${result.book.title}” importado"
                        }
                        val severity = if (result.alreadyInLibrary) {
                            LibraryBannerSeverity.WARNING
                        } else {
                            LibraryBannerSeverity.SUCCESS
                        }
                        onMessage(message, severity)
                        if (!result.alreadyInLibrary) onImported(result.book.id)
                    }
                    .onFailure { e ->
                        val message = if (e is EpubException) {
                            e.message ?: "Falha ao importar"
                        } else {
                            "Falha ao importar: " + (e.message ?: e.javaClass.simpleName)
                        }
                        onMessage(message, LibraryBannerSeverity.ERROR)
                    }
            } finally {
                _importing.value = false
                _importProgress.value = null
            }
        }
    }

    fun importMultiple(items: List<T>, onSingleImported: (Long) -> Unit) {
        if (items.isEmpty()) return
        if (items.size == 1) {
            import(items.first(), onSingleImported)
            return
        }
        if (!_importing.compareAndSet(false, true)) return
        scope.launch {
            _importActivatedSelection.value = false
            _importProgress.value = BatchImportProgress(
                currentIndex = 1,
                total = items.size,
                currentName = "",
            )
            try {
                runSuspendCatching {
                    withContext(ioDispatcher) {
                        importMultipleSequentially(
                            items = items,
                            displayNameOf = displayNameOf,
                            importOne = importOne,
                            onFileProgress = { progress ->
                                _importProgress.value = progress
                            },
                        )
                    }
                }.onSuccess { summary ->
                    onMessage(formatBatchImportSummary(summary), resolveBatchImportSeverity(summary))
                    if (summary.importedBookIds.isNotEmpty()) {
                        onActivateSelection(summary.importedBookIds)
                        _importActivatedSelection.value = true
                    }
                }.onFailure { e ->
                    onMessage("Falha ao importar: " + (e.message ?: e.javaClass.simpleName), LibraryBannerSeverity.ERROR)
                }
            } finally {
                _importing.value = false
                _importProgress.value = null
            }
        }
    }
}

internal fun enrichmentAttentionPriority(status: EnrichmentStatus): Int = when (status) {
    EnrichmentStatus.NEEDS_REVIEW -> 0
    EnrichmentStatus.FAILED -> 1
    EnrichmentStatus.WAITING_NETWORK -> 2
    else -> Int.MAX_VALUE
}

internal fun selectEnrichmentAttentionItems(items: List<LibraryBookItem>): List<LibraryBookItem> = items
    .filter { item ->
        val status = EnrichmentStatus.fromStorage(item.book.enrichmentStatus)
        status == EnrichmentStatus.NEEDS_REVIEW ||
            status == EnrichmentStatus.FAILED ||
            status == EnrichmentStatus.WAITING_NETWORK
    }
    .sortedWith(
        compareBy<LibraryBookItem> {
            enrichmentAttentionPriority(EnrichmentStatus.fromStorage(it.book.enrichmentStatus))
        }
            .thenByDescending { it.book.importedAt }
            .thenBy { it.book.id },
    )

internal class EnrichmentRetryTracker(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val retryAction: suspend (Long) -> Unit,
) {
    private val _retryingBookIds = MutableStateFlow<Set<Long>>(emptySet())
    val retryingBookIds: StateFlow<Set<Long>> = _retryingBookIds.asStateFlow()

    fun retry(bookId: Long) {
        var added = false
        _retryingBookIds.update { current ->
            if (bookId in current) {
                current
            } else {
                added = true
                current + bookId
            }
        }
        if (!added) return
        scope.launch(ioDispatcher) {
            try {
                retryAction(bookId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Coordinator updates the book status to FAILED when enrichment fails.
            } finally {
                _retryingBookIds.update { it - bookId }
            }
        }
    }
}

class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.get(app)
    private val dao = db.books()
    private val seriesDao = db.series()
    private val bookAuthorDao = db.bookAuthors()
    private val providerSettings = ProviderSettings(app)
    private val enrichmentSettings = MetadataEnrichmentSettings(app)

    val enrichmentMode: StateFlow<MetadataEnrichmentMode> = enrichmentSettings.modeFlow

    private val _hasConfiguredProvider = MutableStateFlow(true)
    val hasConfiguredProvider: StateFlow<Boolean> = _hasConfiguredProvider.asStateFlow()

    init {
        refreshProviderReadiness()
    }

    fun refreshProviderReadiness() {
        viewModelScope.launch {
            val configured = withContext(Dispatchers.IO) {
                Provider.entries.any { providerSettings.hasKey(it) }
            }
            _hasConfiguredProvider.value = configured
        }
    }

    val books: StateFlow<List<Book>> = dao.all()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bookItems: StateFlow<List<LibraryBookItem>> = combine(
        dao.all(),
        db.translations().observeBookTranslationSummaries(),
    ) { allBooks, summaries ->
        val summariesByBookId = summaries.groupBy { it.bookId }
        allBooks.map { book ->
            val resolution = resolveBookTranslationStatus(summariesByBookId[book.id].orEmpty())
            LibraryBookItem(
                book = book,
                translationStatus = resolution.status,
                hasCompletedTranslation = resolution.hasCompleted,
                latestCompletedJobId = resolution.latestCompletedJobId,
                activeJobHasProgress = resolution.activeJobHasProgress,
                totalTranslations = resolution.totalTranslations,
                activeOrQueuedTranslations = resolution.activeOrQueuedTranslations,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _filter = MutableStateFlow(LibraryFilter.ALL)
    val filter: StateFlow<LibraryFilter> = _filter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _viewMode = MutableStateFlow(LibraryViewMode.RECENTES)
    val viewMode: StateFlow<LibraryViewMode> = _viewMode.asStateFlow()

    private val _expandedAuthorKeys = MutableStateFlow<Set<String>>(emptySet())
    val expandedAuthorKeys: StateFlow<Set<String>> = _expandedAuthorKeys.asStateFlow()

    private val _expandedSeriesKeys = MutableStateFlow<Set<String>>(emptySet())
    val expandedSeriesKeys: StateFlow<Set<String>> = _expandedSeriesKeys.asStateFlow()

    val authorsByBookId: StateFlow<Map<Long, List<BookAuthor>>> = bookAuthorDao.observeAll()
        .map { authors -> authors.groupBy { it.bookId } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val seriesById: StateFlow<Map<Long, Series>> = seriesDao.observeAll()
        .map { seriesList -> seriesList.associateBy { it.id } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val visibleBookItems: StateFlow<List<LibraryBookItem>> = combine(
        bookItems,
        filter,
        searchQuery,
        authorsByBookId,
    ) { items, activeFilter, query, authorsMap ->
        filterLibraryBookItems(items, activeFilter, query, authorsMap)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val authorGroups: StateFlow<List<AuthorGroup>> = combine(
        visibleBookItems,
        authorsByBookId,
    ) { visible, authorsMap ->
        groupBooksByAuthor(visible, authorsMap)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val seriesGroups: StateFlow<List<SeriesGroup>> = combine(
        visibleBookItems,
        seriesById,
    ) { visible, seriesMap ->
        groupBooksBySeries(visible, seriesMap)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _messageSeverity = MutableStateFlow(LibraryBannerSeverity.SUCCESS)
    val messageSeverity: StateFlow<LibraryBannerSeverity> = _messageSeverity.asStateFlow()

    private val _selection = MutableStateFlow(LibrarySelectionState())
    val selection: StateFlow<LibrarySelectionState> = _selection.asStateFlow()

    private val importController = LibraryImportController<Uri>(
        scope = viewModelScope,
        displayNameOf = ::resolveDisplayName,
        importOne = ::importSingleUri,
        onMessage = { text, severity ->
            _message.value = text
            _messageSeverity.value = severity
        },
        onActivateSelection = { importedBookIds ->
            _selection.value = LibrarySelectionState(
                active = true,
                selectedBookIds = importedBookIds,
            )
        },
    )
    val importing: StateFlow<Boolean> = importController.importing
    val importProgress: StateFlow<BatchImportProgress?> = importController.importProgress
    val importActivatedSelection: StateFlow<Boolean> = importController.importActivatedSelection

    private val deleteController = LibraryDeleteController(
        scope = viewModelScope,
        deleteAction = { bookId -> QueueManager.deleteBook(getApplication<Application>(), bookId) },
        onMessage = { text ->
            _message.value = text
            _messageSeverity.value = when {
                text.startsWith("Falha ao excluir") -> LibraryBannerSeverity.ERROR
                text.contains("já não está na biblioteca") -> LibraryBannerSeverity.WARNING
                else -> LibraryBannerSeverity.SUCCESS
            }
        },
    )
    val deletingBookId: StateFlow<Long?> = deleteController.deletingBookId

    init {
        viewModelScope.launch {
            bookItems.collect { items ->
                val validIds = items.mapTo(HashSet(items.size)) { it.book.id }
                _selection.update { it.prune(validIds) }
            }
        }
    }

    fun setFilter(filter: LibraryFilter) {
        _filter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearFilters() {
        _filter.value = LibraryFilter.ALL
        _searchQuery.value = ""
    }

    fun setViewMode(mode: LibraryViewMode) {
        _viewMode.value = mode
    }

    fun toggleAuthorExpanded(key: String) {
        _expandedAuthorKeys.update { current ->
            if (key in current) current - key else current + key
        }
    }

    fun toggleSeriesExpanded(key: String) {
        _expandedSeriesKeys.update { current ->
            if (key in current) current - key else current + key
        }
    }

    fun enterSelectionMode(initialBookIds: List<Long> = emptyList()) {
        _selection.update { it.enter(initialBookIds) }
    }

    fun toggleSelectionMode() {
        importController.clearActivatedSelection()
        _selection.update { if (it.active) it.exit() else it.enter() }
    }

    fun toggleBookSelection(bookId: Long) {
        _selection.update { it.toggle(bookId) }
    }

    fun selectAllVisible(visibleBookIds: List<Long>) {
        _selection.update { it.selectAll(visibleBookIds) }
    }

    fun deselectAllVisible(visibleBookIds: Set<Long>) {
        _selection.update { it.deselectAll(visibleBookIds) }
    }

    fun clearSelection() {
        importController.clearActivatedSelection()
        _selection.value = LibrarySelectionState()
    }

    fun deleteBook(bookId: Long, onFinished: () -> Unit = {}) {
        deleteController.deleteBook(bookId, onFinished)
    }

    fun showMessage(text: String, severity: LibraryBannerSeverity = LibraryBannerSeverity.SUCCESS) {
        _message.value = text
        _messageSeverity.value = severity
    }

    private fun resolveDisplayName(uri: Uri): String {
        val resolver = getApplication<Application>().contentResolver
        return resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "livro.epub"
    }

    private suspend fun importSingleUri(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val resolver = app.contentResolver
        val name = resolveDisplayName(uri)
        val stream = resolver.openInputStream(uri) ?: error("não consegui abrir o arquivo")
        val result = stream.use {
            importEpub(
                input = it,
                sourceName = name,
                booksDir = File(app.filesDir, "books"),
                dao = dao,
                seriesDao = seriesDao,
                bookAuthorDao = bookAuthorDao,
                coversDir = File(app.filesDir, "covers"),
            )
        }
        if (!result.alreadyInLibrary) {
            MetadataEnrichmentCoordinator.scheduleBookEnrichment(
                context = app,
                bookId = result.book.id,
                metadataRevision = result.book.metadataRevision,
            )
        }
        result
    }

    fun setEnrichmentMode(mode: MetadataEnrichmentMode) {
        val app = getApplication<Application>()
        enrichmentSettings.setMode(mode)
        when (mode) {
            MetadataEnrichmentMode.ONLINE_AUTO -> MetadataEnrichmentCoordinator.triggerReconcileAsync(app)
            MetadataEnrichmentMode.LOCAL_ONLY,
            MetadataEnrichmentMode.UNDECIDED,
            -> MetadataEnrichmentCoordinator.cancelAllPending(app)
        }
    }

    private val enrichmentRetryTracker = EnrichmentRetryTracker(
        scope = viewModelScope,
        retryAction = { bookId ->
            MetadataEnrichmentCoordinator.get(getApplication()).enrichBook(
                bookId = bookId,
                forceManualRetry = true,
            )
        },
    )
    val retryingBookIds: StateFlow<Set<Long>> = enrichmentRetryTracker.retryingBookIds

    fun retryBookEnrichment(bookId: Long) {
        enrichmentRetryTracker.retry(bookId)
    }

    fun dismissBookEnrichmentReview(bookId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            MetadataEnrichmentCoordinator.cancelBookEnrichment(app, bookId)
            MetadataEnrichmentCoordinator.get(app).dismissPendingReview(bookId)
        }
    }

    fun import(uri: Uri, onImported: (Long) -> Unit) {
        importController.import(uri, onImported)
    }

    fun importMultiple(uris: List<Uri>, onSingleImported: (Long) -> Unit) {
        importController.importMultiple(uris, onSingleImported)
    }

    fun clearMessage() {
        _message.value = null
        importController.clearActivatedSelection()
    }
}
