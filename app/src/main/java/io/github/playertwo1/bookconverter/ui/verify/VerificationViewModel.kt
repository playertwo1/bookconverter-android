package io.github.playertwo1.bookconverter.ui.verify

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.Verification
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookAuthor
import io.github.playertwo1.bookconverter.data.BookDeleteResult
import io.github.playertwo1.bookconverter.data.EnrichmentOutcome
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.matchExistingSeriesForAuthor
import io.github.playertwo1.bookconverter.ui.components.formatBookDeletedMessage
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface VerifyState {
    data object Loading : VerifyState
    data class Ready(
        val book: Book,
        val v: Verification,
        val series: Series? = null,
        val jobs: List<TranslationJob> = emptyList(),
        val authors: List<String> = emptyList(),
    ) : VerifyState
    data class Failed(val message: String) : VerifyState
}

internal class VerificationRunner(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val jobsFlow: Flow<List<TranslationJob>> = emptyFlow(),
    private val bookFlow: Flow<Book?> = emptyFlow(),
    private val authorsFlow: Flow<List<BookAuthor>> = emptyFlow(),
    private val seriesResolver: suspend (Long) -> Series? = { null },
    private val verifyAction: suspend () -> VerifyState,
    private val deleteAction: suspend () -> BookDeleteResult = { BookDeleteResult.NotFound },
    private val linkToSeriesAction: suspend (Long) -> Series? = { null },
) {
    private val _state = MutableStateFlow<VerifyState>(VerifyState.Loading)
    val state: StateFlow<VerifyState> = _state.asStateFlow()

    private val _jobs = MutableStateFlow<List<TranslationJob>>(emptyList())
    val jobs: StateFlow<List<TranslationJob>> = _jobs.asStateFlow()

    private val latestAuthorsState = MutableStateFlow<List<String>>(emptyList())

    /** Kept so a change that arrives while the EPUB is being verified is not lost. */
    private val latestBookState = MutableStateFlow<Pair<Book, Series?>?>(null)

    private val _deleting = MutableStateFlow(false)
    val deleting: StateFlow<Boolean> = _deleting.asStateFlow()

    private val _deleteError = MutableStateFlow<String?>(null)
    val deleteError: StateFlow<String?> = _deleteError.asStateFlow()

    private var verifyJob: Job? = null

    init {
        scope.launch {
            jobsFlow.collect { latestJobs ->
                _jobs.value = latestJobs
                _state.update { current ->
                    if (current is VerifyState.Ready) current.copy(jobs = latestJobs) else current
                }
            }
        }
        scope.launch {
            authorsFlow.collect { latestAuthors ->
                val names = latestAuthors.mapNotNull { it.displayName.trim().takeIf(String::isNotEmpty) }
                latestAuthorsState.value = names
                _state.update { current ->
                    if (current is VerifyState.Ready) current.copy(authors = names) else current
                }
            }
        }
        scope.launch {
            bookFlow.collect { latestBook ->
                if (latestBook == null) return@collect
                val resolvedSeries = latestBook.seriesId?.let { sid ->
                    withContext(ioDispatcher) { seriesResolver(sid) }
                }
                latestBookState.value = latestBook to resolvedSeries
                _state.update { current ->
                    if (current is VerifyState.Ready) {
                        current.copy(book = latestBook, series = resolvedSeries)
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun verify() {
        verifyJob?.cancel()
        _state.value = VerifyState.Loading
        verifyJob = scope.launch {
            val result = withContext(ioDispatcher) {
                try {
                    verifyAction()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: EpubException) {
                    VerifyState.Failed(e.message ?: "Falha na verificação")
                } catch (e: Exception) {
                    VerifyState.Failed("Falha na verificação: " + (e.message ?: e.javaClass.simpleName))
                }
            }
            _state.value = if (result is VerifyState.Ready) {
                val latest = latestBookState.value
                result.copy(
                    book = latest?.first ?: result.book,
                    series = if (latest != null) latest.second else result.series,
                    jobs = _jobs.value,
                    authors = result.authors.ifEmpty { latestAuthorsState.value },
                )
            } else {
                result
            }
        }
    }

    fun retry() {
        verify()
    }

    fun updateIfReady(transform: (VerifyState.Ready) -> VerifyState.Ready) {
        _state.update { current ->
            if (current is VerifyState.Ready) transform(current) else current
        }
    }

    fun linkBookToSeries(seriesId: Long) {
        scope.launch {
            val linked = withContext(ioDispatcher) { linkToSeriesAction(seriesId) } ?: return@launch
            updateIfReady { current ->
                current.copy(
                    book = current.book.copy(seriesId = linked.id),
                    series = linked,
                )
            }
        }
    }

    fun deleteBook(onDeleted: (String) -> Unit, onFinished: () -> Unit = {}) {
        if (_deleting.value) return
        scope.launch {
            _deleting.value = true
            _deleteError.value = null
            try {
                when (val result = withContext(ioDispatcher) { deleteAction() }) {
                    is BookDeleteResult.Deleted -> {
                        onDeleted(formatBookDeletedMessage(result.bookTitle, result.sizeBytes))
                    }
                    BookDeleteResult.NotFound -> {
                        onDeleted("O livro já não está na biblioteca.")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _deleteError.value = "Falha ao excluir livro: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                _deleting.value = false
                onFinished()
            }
        }
    }
}

class VerificationViewModel(app: Application, private val bookId: Long) : AndroidViewModel(app) {
    private val db = AppDatabase.get(app)
    private val dao = db.books()
    private val seriesDao = db.series()
    private val bookAuthorDao = db.bookAuthors()

    private val runner = VerificationRunner(
        scope = viewModelScope,
        jobsFlow = db.translations().observeJobsForBook(bookId),
        bookFlow = dao.observeById(bookId),
        authorsFlow = bookAuthorDao.observeForBook(bookId),
        seriesResolver = { sid -> seriesDao.byId(sid) },
        verifyAction = {
            val book = dao.byId(bookId) ?: return@VerificationRunner VerifyState.Failed("Livro não encontrado")
            val v = Epub.open(File(book.privatePath)).use { it.verify() }
            val series = book.seriesId?.let { seriesDao.byId(it) }
            val authors = bookAuthorDao.byBookId(bookId)
                .mapNotNull { it.displayName.trim().takeIf(String::isNotEmpty) }
            VerifyState.Ready(book = book, v = v, series = series, authors = authors)
        },
        deleteAction = { QueueManager.deleteBook(app, bookId) },
        linkToSeriesAction = { seriesId ->
            val series = seriesDao.byId(seriesId) ?: return@VerificationRunner null
            dao.setSeries(bookId, series.id)
            series
        },
    )
    val state: StateFlow<VerifyState> = runner.state
    val jobs: StateFlow<List<TranslationJob>> = runner.jobs
    val deleting: StateFlow<Boolean> = runner.deleting
    val deleteError: StateFlow<String?> = runner.deleteError
    val allSeries: StateFlow<List<Series>> = seriesDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _isReviewBusy = MutableStateFlow(false)
    val isReviewBusy: StateFlow<Boolean> = _isReviewBusy.asStateFlow()

    private val _reviewMessage = MutableStateFlow<String?>(null)
    val reviewMessage: StateFlow<String?> = _reviewMessage.asStateFlow()

    fun clearReviewMessage() {
        _reviewMessage.value = null
    }

    fun applyPendingReview(selectedFields: Set<MetadataField>) {
        if (_isReviewBusy.value || selectedFields.isEmpty()) return
        viewModelScope.launch {
            _isReviewBusy.value = true
            _reviewMessage.value = null
            try {
                runSuspendCatching {
                    withContext(Dispatchers.IO) {
                        MetadataEnrichmentCoordinator.get(getApplication()).applyPendingReview(
                            bookId = bookId,
                            selectedFields = selectedFields,
                        )
                    }
                }.onSuccess { applied ->
                    _reviewMessage.value = if (applied != null) {
                        "Metadados atualizados."
                    } else {
                        "Não há sugestões pendentes para aplicar."
                    }
                }.onFailure { err ->
                    _reviewMessage.value = "Falha ao aplicar metadados: ${err.message ?: err.javaClass.simpleName}"
                }
            } finally {
                _isReviewBusy.value = false
            }
        }
    }

    fun dismissPendingReview() {
        if (_isReviewBusy.value) return
        viewModelScope.launch {
            _isReviewBusy.value = true
            _reviewMessage.value = null
            try {
                runSuspendCatching {
                    withContext(Dispatchers.IO) {
                        MetadataEnrichmentCoordinator.get(getApplication()).dismissPendingReview(bookId)
                    }
                }.onSuccess {
                    _reviewMessage.value = "Sugestões de metadados ignoradas."
                }.onFailure { err ->
                    _reviewMessage.value = "Falha ao ignorar sugestões: ${err.message ?: err.javaClass.simpleName}"
                }
            } finally {
                _isReviewBusy.value = false
            }
        }
    }

    fun retryEnrichment() {
        if (_isReviewBusy.value) return
        viewModelScope.launch {
            _isReviewBusy.value = true
            _reviewMessage.value = null
            try {
                runSuspendCatching {
                    withContext(Dispatchers.IO) {
                        MetadataEnrichmentCoordinator.get(getApplication()).enrichBook(
                            bookId = bookId,
                            forceManualRetry = true,
                        )
                    }
                }.onSuccess { outcome ->
                    _reviewMessage.value = when (outcome) {
                        is EnrichmentOutcome.Applied -> "Metadados atualizados automaticamente."
                        is EnrichmentOutcome.NeedsReview -> "Sugestões prontas para revisão abaixo."
                        is EnrichmentOutcome.NotFound -> "Nenhuma informação encontrada nas fontes online."
                        is EnrichmentOutcome.WaitingNetwork -> "Sem conexão no momento. Tente novamente quando estiver online."
                        is EnrichmentOutcome.Failed -> outcome.message
                        is EnrichmentOutcome.Skipped -> null
                    }
                }.onFailure { err ->
                    _reviewMessage.value = "Falha ao buscar metadados: ${err.message ?: err.javaClass.simpleName}"
                }
            } finally {
                _isReviewBusy.value = false
            }
        }
    }

    init {
        verify()
    }

    private fun verify() {
        runner.verify()
    }

    fun retry() {
        runner.retry()
    }

    fun deleteBook(onDeleted: (String) -> Unit, onFinished: () -> Unit = {}) {
        runner.deleteBook(onDeleted = onDeleted, onFinished = onFinished)
    }

    fun linkBookToSeries(seriesId: Long) {
        runner.linkBookToSeries(seriesId)
    }

    fun createSeriesForBook(name: String, author: String?) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val cleanAuthor = author?.trim()?.ifEmpty { null }
        viewModelScope.launch {
            val linked = withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val matches = seriesDao.findAllByNameIgnoreCase(cleanName)
                val series = matchExistingSeriesForAuthor(matches, cleanAuthor, seriesDao, now)
                    ?: run {
                        val created = Series(
                            name = cleanName,
                            author = cleanAuthor,
                            styleNotes = "",
                            glossaryVersion = 1,
                            createdAt = now,
                            updatedAt = now,
                        )
                        created.copy(id = seriesDao.insertSeries(created))
                    }
                dao.setSeries(bookId, series.id)
                series
            }
            runner.updateIfReady { current ->
                current.copy(
                    book = current.book.copy(seriesId = linked.id),
                    series = linked,
                )
            }
        }
    }
}
