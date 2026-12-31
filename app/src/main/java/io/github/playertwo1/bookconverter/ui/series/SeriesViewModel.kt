package io.github.playertwo1.bookconverter.ui.series

import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import io.github.playertwo1.bookconverter.core.metadata.AggregatedBookCandidate
import io.github.playertwo1.bookconverter.core.metadata.AggregatedSearchResponse
import io.github.playertwo1.bookconverter.core.metadata.BookMetadataAggregator
import io.github.playertwo1.bookconverter.core.metadata.BookMetadataQuery
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.core.metadata.FieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.FieldProvenanceEntry
import io.github.playertwo1.bookconverter.core.metadata.HardcoverMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.core.metadata.OpenLibraryMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.WikidataMetadataProvider
import io.github.playertwo1.bookconverter.core.metadata.parseFieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.parseMetadataSources
import io.github.playertwo1.bookconverter.core.metadata.serializeFieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.serializeMetadataSources
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.translate.ExtractionResult
import io.github.playertwo1.bookconverter.core.translate.ExtractionStatus
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.SeriesMemoryExtractor
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookDao
import io.github.playertwo1.bookconverter.data.BookMetadataReviewSelection
import io.github.playertwo1.bookconverter.data.GlossaryEntry
import io.github.playertwo1.bookconverter.data.MemoryCategory
import io.github.playertwo1.bookconverter.data.MemoryStatus
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.SeriesDao
import io.github.playertwo1.bookconverter.data.SeriesMemoryEntry
import io.github.playertwo1.bookconverter.data.SeriesSummary
import io.github.playertwo1.bookconverter.data.applyMetadataToBook
import io.github.playertwo1.bookconverter.data.applyMetadataToSeries
import io.github.playertwo1.bookconverter.data.buildNewGlossaryEntries
import io.github.playertwo1.bookconverter.data.unlinkMetadata
import io.github.playertwo1.bookconverter.ui.library.sortBooksBySeriesVolume
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
data class BookMetadataLookupUiState(
    val isLoading: Boolean = false,
    val hasSearched: Boolean = false,
    val candidates: List<AggregatedBookCandidate> = emptyList(),
    val activeSources: List<MetadataSource> = emptyList(),
    val warnings: List<String> = emptyList(),
    val error: String? = null,
)

internal fun buildMetadataLookupUiState(response: AggregatedSearchResponse): BookMetadataLookupUiState {
    val warnings = response.failedSources.map { "${it.source.displayName}: ${it.message}" }
    val allFailed = response.activeSources.isEmpty() && response.failedSources.isNotEmpty()
    return BookMetadataLookupUiState(
        isLoading = false,
        hasSearched = true,
        candidates = response.candidates,
        activeSources = response.activeSources,
        warnings = warnings,
        error = if (allFailed) warnings.joinToString(" ") else null,
    )
}

/** Message shown after a series-memory scan; "Nenhuma proposta" only for a valid empty analysis. */
internal fun buildMemoryExtractionMessage(result: ExtractionResult, bookTitle: String): String {
    val saved = result.proposals.size
    val tokens = result.inputTokens + result.outputTokens
    val tokenInfo = if (tokens > 0) " ($tokens tokens consumidos)" else ""
    return when (result.status) {
        ExtractionStatus.UNREADABLE ->
            "Erro ao extrair memória: não foi possível ler o EPUB \"$bookTitle\"."
        ExtractionStatus.NO_TEXT ->
            "Erro ao extrair memória: \"$bookTitle\" não tem texto para analisar."
        ExtractionStatus.FAILED ->
            "Erro ao extrair memória: nenhum trecho de \"$bookTitle\" foi analisado com sucesso " +
                "(falha do provedor ou resposta inválida). Tente novamente."
        ExtractionStatus.PARTIAL ->
            "Análise parcial de \"$bookTitle\": ${result.chunksFailed} de ${result.chunksTotal} trecho(s) falharam. " +
                if (saved > 0) {
                    "$saved proposta(s) válida(s) salva(s) para revisão$tokenInfo."
                } else {
                    "Nenhuma proposta nos trechos analisados."
                }
        ExtractionStatus.EMPTY ->
            "Nenhuma proposta de memória gerada a partir de \"$bookTitle\"."
        ExtractionStatus.SUCCESS ->
            "Memória extraída: $saved proposta(s) gerada(s) a partir de \"$bookTitle\"$tokenInfo."
    }
}

internal suspend fun unlinkMetadataInStorage(
    seriesDao: SeriesDao,
    bookDao: BookDao,
    seriesId: Long,
    bookId: Long?,
    now: Long = System.currentTimeMillis(),
): Boolean {
    if (bookId == null) {
        val series = seriesDao.byId(seriesId) ?: return false
        seriesDao.updateSeries(series.unlinkMetadata(now))
    } else {
        val book = bookDao.byId(bookId) ?: return false
        if (book.seriesId != seriesId) return false
        bookDao.updateBook(book.unlinkMetadata())
    }
    return true
}

internal enum class SeriesDetailTab(val label: String) {
    OVERVIEW("Visão geral"),
    GLOSSARY("Glossário"),
    MEMORY("Memória IA"),
}

sealed interface SeriesDetailLoadState {
    data object Loading : SeriesDetailLoadState
    data class Found(val series: Series) : SeriesDetailLoadState
    data object Missing : SeriesDetailLoadState
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeSeriesDetailLoadState(
    selectedSeriesId: Flow<Long?>,
    observeById: (Long) -> Flow<Series?>,
): Flow<SeriesDetailLoadState> = selectedSeriesId.flatMapLatest { id ->
    if (id == null) {
        flowOf(SeriesDetailLoadState.Loading)
    } else {
        observeById(id)
            .map { series ->
                if (series != null) SeriesDetailLoadState.Found(series) else SeriesDetailLoadState.Missing
            }
            .onStart { emit(SeriesDetailLoadState.Loading) }
    }
}

internal fun isSeriesErrorMessage(message: String): Boolean {
    val trimmed = message.trim()
    return trimmed.startsWith("Erro", ignoreCase = true) ||
        trimmed.startsWith("Falha", ignoreCase = true) ||
        trimmed.startsWith("Não foi possível", ignoreCase = true) ||
        trimmed.startsWith("Nenhum provedor", ignoreCase = true) ||
        trimmed.startsWith("Credencial", ignoreCase = true) ||
        trimmed.contains("inválid", ignoreCase = true)
}

internal fun groupBooksBySeriesIdSorted(books: List<Book>): Map<Long, List<Book>> {
    val grouped = LinkedHashMap<Long, MutableList<Book>>()
    for (book in books) {
        val seriesId = book.seriesId ?: continue
        grouped.getOrPut(seriesId) { mutableListOf() }.add(book)
    }
    return grouped.mapValues { (_, list) -> sortBooksBySeriesVolume(list) }
}

internal fun filterAndSortBooksForSeries(
    books: List<Book>,
    seriesId: Long?,
): List<Book> = if (seriesId == null) {
    emptyList()
} else {
    sortBooksBySeriesVolume(books.filter { it.seriesId == seriesId })
}

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.get(app)
    private val seriesDao = db.series()
    private val bookDao = db.books()
    private val settings = ProviderSettings(app)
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
    private var metadataSearchJob: Job? = null
    private val _metadataLookupState = MutableStateFlow(BookMetadataLookupUiState())
    val metadataLookupState: StateFlow<BookMetadataLookupUiState> = _metadataLookupState.asStateFlow()

    val seriesList: StateFlow<List<SeriesSummary>> = seriesDao.observeAllSummaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allBooks: StateFlow<List<Book>> = bookDao.all()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val booksBySeriesId: StateFlow<Map<Long, List<Book>>> = allBooks
        .map(::groupBooksBySeriesIdSorted)
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private val _selectedSeriesId = MutableStateFlow<Long?>(null)
    val selectedSeriesId: StateFlow<Long?> = _selectedSeriesId.asStateFlow()

    val selectedSeriesBooks: StateFlow<List<Book>> = combine(allBooks, _selectedSeriesId, ::filterAndSortBooksForSeries)
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedSeriesLoadState: StateFlow<SeriesDetailLoadState> = observeSeriesDetailLoadState(
        selectedSeriesId = _selectedSeriesId,
        observeById = seriesDao::observeById,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SeriesDetailLoadState.Loading)

    val selectedSeries: StateFlow<Series?> = _selectedSeriesId.flatMapLatest { id ->
        if (id != null) seriesDao.observeById(id) else flowOf(null)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val selectedGlossary: StateFlow<List<GlossaryEntry>> = _selectedSeriesId.flatMapLatest { id ->
        if (id != null) seriesDao.observeGlossary(id) else flowOf(emptyList())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedMemoryEntries: StateFlow<List<SeriesMemoryEntry>> = _selectedSeriesId.flatMapLatest { id ->
        if (id != null) seriesDao.observeMemoryEntries(id) else flowOf(emptyList())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isExtractingMemory = MutableStateFlow(false)
    val isExtractingMemory: StateFlow<Boolean> = _isExtractingMemory.asStateFlow()

    private val _extractionProgress = MutableStateFlow<String?>(null)
    val extractionProgress: StateFlow<String?> = _extractionProgress.asStateFlow()

    private var extractionJob: Job? = null

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun selectSeries(seriesId: Long?) {
        _selectedSeriesId.value = seriesId
    }

    fun clearMessage() {
        _message.value = null
    }

    fun createSeries(
        name: String,
        author: String? = null,
        styleNotes: String = "",
        linkBookId: Long? = null,
        summary: String? = null,
        metadataSelection: BookMetadataReviewSelection? = null,
        onCreated: (Long) -> Unit = {},
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return
        val cleanAuthor = author?.trim()?.ifEmpty { null }
        val cleanSummary = summary?.trim()?.ifEmpty { null }
        viewModelScope.launch {
            runSuspendCatching {
                val now = System.currentTimeMillis()
                val baseSeries = Series(
                    name = trimmedName,
                    author = cleanAuthor,
                    styleNotes = styleNotes.trim(),
                    glossaryVersion = 1,
                    createdAt = now,
                    updatedAt = now,
                    summary = cleanSummary,
                )
                val seriesToInsert = if (metadataSelection != null) {
                    val matchingSources = metadataSelection.sources.filterKeys { field ->
                        val current = when (field) {
                            MetadataField.SERIES_NAME -> trimmedName
                            MetadataField.AUTHOR -> cleanAuthor
                            MetadataField.SERIES_SUMMARY -> cleanSummary
                            else -> null
                        }
                        current != null && current == metadataSelection.appliedValue(field)
                    }
                    applyMetadataToSeries(baseSeries, metadataSelection, now).copy(
                        name = trimmedName,
                        author = cleanAuthor,
                        summary = cleanSummary,
                        metadataSourcesJson = serializeMetadataSources(matchingSources),
                    )
                } else {
                    baseSeries
                }
                val id = seriesDao.insertSeries(seriesToInsert)
                if (linkBookId != null) {
                    linkBookToCreatedSeries(linkBookId, id, metadataSelection)
                }
                var addedGlossaryCount = 0
                if (metadataSelection != null) {
                    val newGlossary = buildNewGlossaryEntries(
                        seriesId = id,
                        existingGlossary = emptyList(),
                        charactersForGlossary = metadataSelection.charactersForGlossary,
                        locationsForGlossary = metadataSelection.locationsForGlossary,
                        now = now,
                    )
                    if (newGlossary.isNotEmpty()) {
                        seriesDao.importGlossaryEntriesAndBump(id, newGlossary, now)
                        addedGlossaryCount = newGlossary.size
                    }
                }
                _selectedSeriesId.value = id
                _message.value = if (addedGlossaryCount > 0) {
                    "Série \"$trimmedName\" criada · $addedGlossaryCount termo(s) no glossário."
                } else {
                    "Série \"$trimmedName\" criada."
                }
                onCreated(id)
            }.onFailure { e ->
                _message.value = "Erro ao criar série: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun updateSeries(
        seriesId: Long,
        name: String,
        author: String?,
        styleNotes: String,
        summary: String? = null,
        keepExistingSummary: Boolean = true,
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                val current = seriesDao.byId(seriesId) ?: return@launch
                val trimmedName = name.trim().ifEmpty { current.name }
                val cleanAuthor = author?.trim()?.ifEmpty { null }
                val finalSummary = if (keepExistingSummary) current.summary else summary?.trim()?.ifEmpty { null }
                val now = System.currentTimeMillis()
                val sources = parseMetadataSources(current.metadataSourcesJson).filterKeys { field ->
                    when (field) {
                        MetadataField.SERIES_NAME -> trimmedName == current.name
                        MetadataField.AUTHOR -> cleanAuthor == current.author
                        MetadataField.SERIES_SUMMARY -> finalSummary == current.summary
                        else -> true
                    }
                }
                seriesDao.updateSeries(
                    current.copy(
                        name = trimmedName,
                        author = cleanAuthor,
                        styleNotes = styleNotes.trim(),
                        summary = finalSummary,
                        metadataSourcesJson = serializeMetadataSources(sources),
                        updatedAt = now,
                    ),
                )
                _message.value = "Alterações salvas."
            }.onFailure { e ->
                _message.value = "Erro ao salvar alterações: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun searchBookMetadata(isbn: String, title: String, author: String) {
        val query = BookMetadataQuery(isbn = isbn, title = title, author = author)
        if (query.isBlank) {
            _metadataLookupState.value = BookMetadataLookupUiState(
                error = "Informe ISBN, título ou autor para buscar.",
            )
            return
        }
        metadataSearchJob?.cancel()
        _metadataLookupState.value = BookMetadataLookupUiState(isLoading = true)
        metadataSearchJob = viewModelScope.launch {
            try {
                val response = withContext(Dispatchers.IO) {
                    metadataAggregator.search(query)
                }
                _metadataLookupState.value = buildMetadataLookupUiState(response)
            } catch (_: CancellationException) {
                _metadataLookupState.value = _metadataLookupState.value.copy(isLoading = false)
            } catch (e: Exception) {
                _metadataLookupState.value = BookMetadataLookupUiState(
                    isLoading = false,
                    hasSearched = true,
                    error = "Falha na busca: ${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
    }

    fun cancelBookMetadataSearch() {
        metadataSearchJob?.cancel()
        _metadataLookupState.value = _metadataLookupState.value.copy(isLoading = false)
    }

    fun clearBookMetadataSearch() {
        metadataSearchJob?.cancel()
        _metadataLookupState.value = BookMetadataLookupUiState()
    }

    fun applyBookAndSeriesMetadata(
        seriesId: Long,
        bookId: Long?,
        selection: BookMetadataReviewSelection,
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                val now = System.currentTimeMillis()
                var addedGlossaryCount = 0
                db.withTransaction {
                    val currentSeries = seriesDao.byId(seriesId)
                        ?: return@withTransaction
                    seriesDao.updateSeries(applyMetadataToSeries(currentSeries, selection, now))
                    if (bookId != null) {
                        val currentBook = bookDao.byId(bookId)
                        if (currentBook != null) {
                            bookDao.updateBook(
                                applyMetadataToBook(
                                    currentBook,
                                    selection,
                                    targetSeriesId = seriesId,
                                    markManualEdit = true,
                                ),
                            )
                        }
                    }
                    val existingGlossary = seriesDao.glossaryForSeries(seriesId)
                    val newGlossary = buildNewGlossaryEntries(
                        seriesId = seriesId,
                        existingGlossary = existingGlossary,
                        charactersForGlossary = selection.charactersForGlossary,
                        locationsForGlossary = selection.locationsForGlossary,
                        now = now,
                    )
                    if (newGlossary.isNotEmpty()) {
                        seriesDao.importGlossaryEntriesAndBump(seriesId, newGlossary, now)
                        addedGlossaryCount = newGlossary.size
                    }
                }
                _message.value = if (addedGlossaryCount > 0) {
                    "Informações salvas · $addedGlossaryCount termo(s) no glossário."
                } else {
                    "Informações salvas."
                }
            }.onFailure { e ->
                _message.value = "Erro ao salvar informações: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun unlinkMetadata(seriesId: Long, bookId: Long?) {
        viewModelScope.launch {
            runSuspendCatching {
                if (unlinkMetadataInStorage(seriesDao, bookDao, seriesId, bookId)) {
                    _message.value = "Informações desvinculadas."
                }
            }.onFailure { e ->
                _message.value = "Erro ao desvincular informações: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun deleteSeries(seriesId: Long, onDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            runSuspendCatching {
                seriesDao.deleteSeries(seriesId)
                if (_selectedSeriesId.value == seriesId) {
                    _selectedSeriesId.value = null
                }
                _message.value = "Série excluída. Os livros foram mantidos na biblioteca."
                onDeleted()
            }.onFailure { e ->
                _message.value = "Erro ao excluir série: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    private suspend fun linkBookToCreatedSeries(
        linkBookId: Long,
        seriesId: Long,
        metadataSelection: BookMetadataReviewSelection?,
    ) {
        val existingBook = bookDao.byId(linkBookId)
        when {
            existingBook != null && metadataSelection != null -> bookDao.updateBook(
                applyMetadataToBook(
                    existingBook,
                    metadataSelection,
                    targetSeriesId = seriesId,
                    markManualEdit = true,
                ),
            )
            existingBook != null -> bookDao.updateBook(applyManualSeriesLink(existingBook, seriesId))
            else -> bookDao.setSeries(linkBookId, seriesId)
        }
    }

    private fun applyManualSeriesLink(current: Book, newSeriesId: Long?): Book {
        val provenance = parseFieldProvenance(current.fieldSourcesJson).toMutableMap()
        provenance[MetadataField.SERIES_NAME] = FieldProvenanceEntry(provenance = FieldProvenance.MANUAL_PROTECTED)
        val updatedStatus = if (current.enrichmentStatus == EnrichmentStatus.NEEDS_REVIEW.storageValue) {
            EnrichmentStatus.ENRICHED.storageValue
        } else {
            current.enrichmentStatus
        }
        return current.copy(
            seriesId = newSeriesId,
            metadataRevision = current.metadataRevision + 1,
            fieldSourcesJson = serializeFieldProvenance(provenance),
            pendingReviewJson = null,
            enrichmentStatus = updatedStatus,
        )
    }

    fun toggleBookSeries(book: Book, targetSeriesId: Long) {
        viewModelScope.launch {
            runSuspendCatching {
                val newSeriesId = if (book.seriesId == targetSeriesId) null else targetSeriesId
                val current = bookDao.byId(book.id) ?: return@launch
                bookDao.updateBook(applyManualSeriesLink(current, newSeriesId))
            }.onFailure { e ->
                _message.value = "Erro ao vincular livro: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun saveGlossaryEntry(
        entryId: Long = 0,
        seriesId: Long,
        source: String,
        target: String,
        notes: String? = null,
    ) {
        val src = source.trim()
        val tgt = target.trim()
        if (src.isEmpty() || tgt.isEmpty()) return
        viewModelScope.launch {
            runSuspendCatching {
                val now = System.currentTimeMillis()
                seriesDao.saveGlossaryEntryAndBump(
                    GlossaryEntry(
                        id = entryId,
                        seriesId = seriesId,
                        sourceTerm = src,
                        targetTerm = tgt,
                        notes = notes?.trim()?.ifEmpty { null },
                        updatedAt = now,
                    ),
                    now = now,
                )
                _message.value = if (entryId == 0L) "Termo \"$src\" adicionado." else "Termo \"$src\" atualizado."
            }.onFailure { e ->
                _message.value = "Erro ao salvar termo: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun deleteGlossaryEntry(entryId: Long, seriesId: Long) {
        viewModelScope.launch {
            runSuspendCatching {
                val now = System.currentTimeMillis()
                seriesDao.deleteGlossaryEntryAndBump(entryId, seriesId, now)
                _message.value = "Termo removido."
            }.onFailure { e ->
                _message.value = "Erro ao remover termo: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    private sealed interface MemoryExtractionPreflight {
        data class Ready(val provider: Provider, val client: ProviderClient) : MemoryExtractionPreflight
        data class Failed(val message: String) : MemoryExtractionPreflight
    }

    fun importGlossaryTxt(seriesId: Long, uri: Uri) {
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val result = withContext(Dispatchers.IO) {
                    val resolver = app.contentResolver
                    val content = resolver.openInputStream(uri)?.use { stream ->
                        stream.bufferedReader(Charsets.UTF_8).readText()
                    } ?: error("Não foi possível abrir o arquivo.")
                    Glossary.parseDesktopTxt(content)
                }
                if (result.terms.isEmpty()) {
                    _message.value = "Nenhum termo válido encontrado no arquivo TXT."
                    return@launch
                }

                val now = System.currentTimeMillis()
                val entries = result.terms.map { term ->
                    GlossaryEntry(
                        seriesId = seriesId,
                        sourceTerm = term.source,
                        targetTerm = term.target,
                        notes = term.notes,
                        updatedAt = now,
                    )
                }

                seriesDao.importGlossaryEntriesAndBump(seriesId, entries, now)

                val countMsg = if (result.terms.size == 1) "1 termo importado" else "${result.terms.size} termos importados"
                val conflictsMsg = if (result.conflicts.isNotEmpty()) {
                    " · ${result.conflicts.size} conflito(s) resolvido(s)"
                } else {
                    ""
                }
                val skippedMsg = if (result.skippedLines > 0) {
                    " · ${result.skippedLines} linha(s) ignorada(s)"
                } else {
                    ""
                }

                _message.value = "$countMsg$conflictsMsg$skippedMsg com sucesso."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Erro na importação: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun exportGlossaryTxt(seriesId: Long, uri: Uri) {
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val entries = seriesDao.glossaryForSeries(seriesId)
                val (termCount, hashWarning) = withContext(Dispatchers.IO) {
                    val resolver = app.contentResolver
                    val terms = entries.map {
                        GlossaryTerm(source = it.sourceTerm, target = it.targetTerm, notes = it.notes)
                    }
                    val text = Glossary.formatDesktopTxt(terms)
                    resolver.openOutputStream(uri)?.use { stream ->
                        stream.write(text.toByteArray(Charsets.UTF_8))
                    } ?: error("Não foi possível gravar no arquivo.")
                    terms.size to Glossary.literalHashExportWarning(terms)
                }
                val countMsg = if (termCount == 1) "1 termo exportado" else "$termCount termos exportados"
                _message.value = if (hashWarning == null) {
                    "Glossário exportado ($countMsg)."
                } else {
                    "Glossário exportado ($countMsg). $hashWarning"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Erro na exportação: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun extractMemoryFromBook(seriesId: Long, book: Book) {
        if (_isExtractingMemory.value || extractionJob?.isActive == true) return

        _isExtractingMemory.value = true
        _extractionProgress.value = "Iniciando análise de \"${book.title}\"…"

        lateinit var currentJob: Job
        currentJob = viewModelScope.launch {
            try {
                val file = File(book.privatePath)
                val preflight = withContext(Dispatchers.IO) {
                    if (!file.exists()) {
                        return@withContext MemoryExtractionPreflight.Failed(
                            "Arquivo do livro não encontrado: ${book.title}",
                        )
                    }

                    val provider = settings.lastProvider?.takeIf { settings.hasKey(it) }
                        ?: Provider.entries.firstOrNull { settings.hasKey(it) }
                        ?: return@withContext MemoryExtractionPreflight.Failed(
                            "Nenhum provedor configurado. Configure uma chave ou login em Ajustes.",
                        )

                    val client = runSuspendCatching {
                        settings.client(provider)
                    }.getOrNull() ?: return@withContext MemoryExtractionPreflight.Failed(
                        "Credencial ausente ou expirada para ${provider.label}. Configure em Ajustes.",
                    )

                    MemoryExtractionPreflight.Ready(provider, client)
                }

                val (provider, client) = when (preflight) {
                    is MemoryExtractionPreflight.Failed -> {
                        _message.value = preflight.message
                        return@launch
                    }
                    is MemoryExtractionPreflight.Ready -> preflight.provider to preflight.client
                }

                val model = withContext(Dispatchers.IO) {
                    settings.resolveModel(provider, client)
                }

                val existingEntries = withContext(Dispatchers.IO) {
                    seriesDao.glossaryForSeries(seriesId)
                }
                val existingTerms = existingEntries.map {
                    GlossaryTerm(source = it.sourceTerm, target = it.targetTerm, notes = it.notes)
                }

                val result = withContext(Dispatchers.IO) {
                    SeriesMemoryExtractor.extractFromEpub(
                        epubFile = file,
                        sourceBookTitle = book.title,
                        client = client,
                        model = model,
                        effort = null,
                        existingTerms = existingTerms,
                        onProgress = { cur, tot ->
                            _extractionProgress.value = "Analisando trecho $cur de $tot…"
                        },
                    )
                }

                val now = System.currentTimeMillis()
                val entries = result.proposals.map { p ->
                    SeriesMemoryEntry(
                        seriesId = seriesId,
                        category = p.category.name,
                        sourceTerm = p.source,
                        targetTerm = p.target,
                        notes = p.notes,
                        excerpt = p.excerpt,
                        sourceBookTitle = p.sourceBookTitle,
                        conflictWarning = p.conflictWarning,
                        status = MemoryStatus.PENDING,
                        createdAt = now,
                        updatedAt = now,
                    )
                }

                if (entries.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        seriesDao.insertMemoryEntries(entries)
                    }
                }
                _message.value = buildMemoryExtractionMessage(result, book.title)
            } catch (_: CancellationException) {
                // Cancelled by user
            } catch (e: Exception) {
                _message.value = "Erro ao extrair memória: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (extractionJob === currentJob) {
                    _isExtractingMemory.value = false
                    _extractionProgress.value = null
                    extractionJob = null
                }
            }
        }
        extractionJob = currentJob
    }

    fun cancelMemoryExtraction() {
        extractionJob?.cancel()
        extractionJob = null
        _isExtractingMemory.value = false
        _extractionProgress.value = null
        _message.value = "Extração de memória cancelada."
    }

    fun approveProposal(entryId: Long, editedTarget: String? = null) {
        viewModelScope.launch {
            runSuspendCatching {
                val now = System.currentTimeMillis()
                seriesDao.approveMemoryProposal(entryId, editedTarget, now)
                _message.value = "Proposta aprovada."
            }.onFailure { e ->
                _message.value = "Erro ao aprovar proposta: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun rejectProposal(entryId: Long) {
        viewModelScope.launch {
            runSuspendCatching {
                val entry = seriesDao.memoryEntryById(entryId) ?: return@launch
                val now = System.currentTimeMillis()
                seriesDao.updateMemoryStatus(entryId, MemoryStatus.REJECTED, entry.targetTerm, now)
                _message.value = "Proposta rejeitada."
            }.onFailure { e ->
                _message.value = "Erro ao rejeitar proposta: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun deleteMemoryEntry(entryId: Long) {
        viewModelScope.launch {
            runSuspendCatching {
                seriesDao.deleteMemoryEntry(entryId)
                _message.value = "Entrada removida."
            }.onFailure { e ->
                _message.value = "Erro ao excluir entrada: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun updateMemoryEntry(entryId: Long, editedTarget: String) {
        val trimmedTarget = editedTarget.trim()
        if (trimmedTarget.isEmpty()) return
        viewModelScope.launch {
            runSuspendCatching {
                val entry = seriesDao.memoryEntryById(entryId) ?: return@launch
                val now = System.currentTimeMillis()
                seriesDao.updateMemoryStatus(entryId, entry.status, trimmedTarget, now)
                if (entry.status == MemoryStatus.APPROVED && entry.category == MemoryCategory.TERM) {
                    seriesDao.approveMemoryProposal(entryId, trimmedTarget, now)
                }
                _message.value = "Entrada atualizada."
            }.onFailure { e ->
                _message.value = "Erro ao atualizar entrada: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }
}
