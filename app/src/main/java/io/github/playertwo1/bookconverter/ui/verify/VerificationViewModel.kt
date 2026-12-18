package io.github.playertwo1.bookconverter.ui.verify

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.Verification
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.matchExistingSeriesForAuthor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
    ) : VerifyState
    data class Failed(val message: String) : VerifyState
}

internal class VerificationRunner(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val jobsFlow: Flow<List<TranslationJob>> = emptyFlow(),
    private val verifyAction: suspend () -> VerifyState,
) {
    private val _state = MutableStateFlow<VerifyState>(VerifyState.Loading)
    val state: StateFlow<VerifyState> = _state.asStateFlow()

    private val _jobs = MutableStateFlow<List<TranslationJob>>(emptyList())
    val jobs: StateFlow<List<TranslationJob>> = _jobs.asStateFlow()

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
                result.copy(jobs = _jobs.value)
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
}

class VerificationViewModel(app: Application, private val bookId: Long) : AndroidViewModel(app) {
    private val db = AppDatabase.get(app)
    private val dao = db.books()
    private val seriesDao = db.series()

    private val runner = VerificationRunner(
        scope = viewModelScope,
        jobsFlow = db.translations().observeJobsForBook(bookId),
        verifyAction = {
            val book = dao.byId(bookId) ?: return@VerificationRunner VerifyState.Failed("Livro não encontrado")
            val v = Epub.open(File(book.privatePath)).use { it.verify() }
            val series = book.seriesId?.let { seriesDao.byId(it) }
            VerifyState.Ready(book, v, series)
        },
    )
    val state: StateFlow<VerifyState> = runner.state
    val jobs: StateFlow<List<TranslationJob>> = runner.jobs

    init {
        verify()
    }

    private fun verify() {
        runner.verify()
    }

    fun retry() {
        runner.retry()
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
