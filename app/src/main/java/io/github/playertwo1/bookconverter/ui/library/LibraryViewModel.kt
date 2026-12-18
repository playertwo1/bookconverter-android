package io.github.playertwo1.bookconverter.ui.library

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookTranslationSummary
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.importEpub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class LibraryFilter { ALL, TRANSLATED, PENDING }

sealed interface BookTranslationStatus {
    data class Translated(val jobId: Long) : BookTranslationStatus
    data class InProgress(val jobId: Long, val percent: Int) : BookTranslationStatus
    data class Queued(val jobId: Long) : BookTranslationStatus
    data class Paused(val jobId: Long, val percent: Int) : BookTranslationStatus
    data object NotTranslated : BookTranslationStatus
}

data class LibraryBookItem(
    val book: Book,
    val translationStatus: BookTranslationStatus,
    val hasCompletedTranslation: Boolean,
)

private fun progressPercent(blockDone: Int, blockTotal: Int): Int {
    if (blockTotal <= 0) return 0
    return ((blockDone.toLong() * 100L) / blockTotal.toLong()).toInt().coerceIn(0, 100)
}

fun resolveBookTranslationStatus(
    jobs: List<BookTranslationSummary>,
): Pair<BookTranslationStatus, Boolean> {
    if (jobs.isEmpty()) return BookTranslationStatus.NotTranslated to false

    val ordered = jobs.sortedByDescending { it.updatedAt }
    val hasCompleted = ordered.any { it.status == JobStatus.COMPLETED }

    ordered.firstOrNull { it.status in JobStatus.IN_PROGRESS_STATUSES }?.let { active ->
        return BookTranslationStatus.InProgress(
            jobId = active.jobId,
            percent = progressPercent(active.blockDone, active.blockTotal),
        ) to hasCompleted
    }

    ordered.firstOrNull { it.status == JobStatus.QUEUED }?.let { queued ->
        return BookTranslationStatus.Queued(jobId = queued.jobId) to hasCompleted
    }

    ordered.firstOrNull { it.status == JobStatus.COMPLETED }?.let { completed ->
        return BookTranslationStatus.Translated(jobId = completed.jobId) to true
    }

    ordered.firstOrNull { it.status in JobStatus.PAUSED_STATUSES }?.let { paused ->
        return BookTranslationStatus.Paused(
            jobId = paused.jobId,
            percent = progressPercent(paused.blockDone, paused.blockTotal),
        ) to hasCompleted
    }

    return BookTranslationStatus.NotTranslated to hasCompleted
}

class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.get(app)
    private val dao = db.books()
    private val seriesDao = db.series()

    val books: StateFlow<List<Book>> = dao.all()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bookItems: StateFlow<List<LibraryBookItem>> = combine(
        dao.all(),
        db.translations().observeBookTranslationSummaries(),
    ) { allBooks, summaries ->
        val summariesByBookId = summaries.groupBy { it.bookId }
        allBooks.map { book ->
            val (status, hasCompleted) = resolveBookTranslationStatus(summariesByBookId[book.id].orEmpty())
            LibraryBookItem(
                book = book,
                translationStatus = status,
                hasCompletedTranslation = hasCompleted,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _filter = MutableStateFlow(LibraryFilter.ALL)
    val filter: StateFlow<LibraryFilter> = _filter.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    fun setFilter(filter: LibraryFilter) {
        _filter.value = filter
    }

    fun import(uri: Uri, onImported: (Long) -> Unit) {
        viewModelScope.launch {
            _importing.value = true
            try {
                val app = getApplication<Application>()
                val result = withContext(Dispatchers.IO) {
                    val resolver = app.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: "livro.epub"
                    val stream = resolver.openInputStream(uri) ?: error("não consegui abrir o arquivo")
                    stream.use {
                        importEpub(it, name, File(app.filesDir, "books"), dao, seriesDao = seriesDao)
                    }
                }
                _message.value = when {
                    result.alreadyInLibrary -> "“${result.book.title}” já está na biblioteca"
                    result.linkedSeriesName != null -> "“${result.book.title}” importado · série “${result.linkedSeriesName}”"
                    else -> "“${result.book.title}” importado"
                }
                if (!result.alreadyInLibrary) onImported(result.book.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: EpubException) {
                _message.value = e.message
            } catch (e: Exception) {
                _message.value = "Falha ao importar: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                _importing.value = false
            }
        }
    }

    fun clearMessage() {
        _message.value = null
    }
}
