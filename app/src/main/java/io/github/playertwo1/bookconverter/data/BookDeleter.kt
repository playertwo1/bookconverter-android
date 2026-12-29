package io.github.playertwo1.bookconverter.data

import android.content.Context
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

sealed interface BookDeleteResult {
    data class Deleted(
        val bookId: Long,
        val bookTitle: String,
        val sizeBytes: Long,
        val fileDeleted: Boolean,
    ) : BookDeleteResult

    data object NotFound : BookDeleteResult
}

object BookDeleter {

    /**
     * Deletes [privatePath] only if its canonical path is strictly inside [booksDir].
     * Returns `true` if the file was deleted or was already absent; `false` if the path
     * falls outside [booksDir] or could not be deleted.
     */
    internal fun deletePrivateBookFile(privatePath: String, booksDir: File): Boolean {
        if (privatePath.isBlank()) return false
        val canonicalBooksDir = booksDir.canonicalFile.toPath().let { path ->
            if (Files.exists(path)) path.toRealPath() else path
        }
        val rawTarget = File(privatePath)
        val rawPath = rawTarget.toPath()
        if (Files.isSymbolicLink(rawPath)) {
            val resolvedLink = runCatching { rawPath.toRealPath() }.getOrNull() ?: return false
            if (!resolvedLink.startsWith(canonicalBooksDir) || resolvedLink == canonicalBooksDir) {
                return false
            }
        }
        val canonicalTarget = rawTarget.canonicalFile
        val targetPath = if (Files.exists(rawPath, LinkOption.NOFOLLOW_LINKS)) {
            runCatching { rawPath.toRealPath() }.getOrElse { canonicalTarget.toPath() }
        } else {
            canonicalTarget.toPath()
        }
        if (!targetPath.startsWith(canonicalBooksDir) || targetPath == canonicalBooksDir) {
            return false
        }
        return !canonicalTarget.exists() || canonicalTarget.delete()
    }

    /**
     * Cancels any active/queued translations for [bookId], quiesces background translation
     * executors via [QueueManager.withQuiescedWorkers], deletes the [Book] row (cascading
     * `TranslationJob` and `TranslationChunk` via foreign keys), removes its private EPUB
     * file inside `filesDir/books`, and resumes any remaining runnable jobs for other books.
     */
    suspend fun deleteBook(context: Context, bookId: Long): BookDeleteResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val db = AppDatabase.get(app)
        val bookDao = db.books()
        val translationDao = db.translations()
        val booksDir = File(app.filesDir, "books")

        deleteBookInternal(
            bookId = bookId,
            cancelActiveJobs = { id, now -> translationDao.cancelActiveJobsForBook(id, now) },
            withQuiescedWorkers = { block -> QueueManager.withQuiescedWorkers(app, block) },
            findBook = { id -> bookDao.byId(id) },
            deleteBookRow = { id -> bookDao.deleteById(id) },
            deleteFile = { path -> deletePrivateBookFile(path, booksDir) },
            resumeRemainingQueue = { QueueManager.resumeIfPending(app) },
        )
    }

    internal suspend fun deleteBookInternal(
        bookId: Long,
        cancelActiveJobs: suspend (bookId: Long, now: Long) -> Int,
        withQuiescedWorkers: suspend (suspend () -> BookDeleteResult) -> BookDeleteResult,
        findBook: suspend (bookId: Long) -> Book?,
        deleteBookRow: suspend (bookId: Long) -> Int,
        deleteFile: (privatePath: String) -> Boolean,
        resumeRemainingQueue: suspend () -> Unit,
        nowProvider: () -> Long = { System.currentTimeMillis() },
    ): BookDeleteResult {
        // Mark any active/queued jobs for this book CANCELLED before quiescing so an active
        // TranslationRunner stops promptly and its CancellationException handler does not
        // re-queue this book's job (while other books' running jobs safely re-queue).
        cancelActiveJobs(bookId, nowProvider())

        return try {
            withQuiescedWorkers {
                val book = findBook(bookId) ?: return@withQuiescedWorkers BookDeleteResult.NotFound
                cancelActiveJobs(bookId, nowProvider())
                val deletedRows = deleteBookRow(bookId)
                if (deletedRows <= 0) {
                    return@withQuiescedWorkers BookDeleteResult.NotFound
                }
                val fileDeleted = deleteFile(book.privatePath)
                BookDeleteResult.Deleted(
                    bookId = book.id,
                    bookTitle = book.title,
                    sizeBytes = book.sizeBytes,
                    fileDeleted = fileDeleted,
                )
            }
        } finally {
            withContext(NonCancellable) {
                resumeRemainingQueue()
            }
        }
    }
}
