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

    private fun deleteFileStrictlyInsideDir(filePath: String, rootDir: File): Boolean {
        if (filePath.isBlank()) return false
        val canonicalRootDir = rootDir.canonicalFile.toPath().let { path ->
            if (Files.exists(path)) path.toRealPath() else path
        }
        val rawTarget = File(filePath)
        val rawPath = rawTarget.toPath()
        if (Files.isSymbolicLink(rawPath)) {
            val resolvedLink = runCatching { rawPath.toRealPath() }.getOrNull() ?: return false
            if (!resolvedLink.startsWith(canonicalRootDir) || resolvedLink == canonicalRootDir) {
                return false
            }
        }
        val canonicalTarget = rawTarget.canonicalFile
        val targetPath = if (Files.exists(rawPath, LinkOption.NOFOLLOW_LINKS)) {
            runCatching { rawPath.toRealPath() }.getOrElse { canonicalTarget.toPath() }
        } else {
            canonicalTarget.toPath()
        }
        if (!targetPath.startsWith(canonicalRootDir) || targetPath == canonicalRootDir) {
            return false
        }
        return !canonicalTarget.exists() || canonicalTarget.delete()
    }

    /**
     * Deletes [privatePath] only if its canonical path is strictly inside [booksDir].
     * Returns `true` if the file was deleted or was already absent; `false` if the path
     * falls outside [booksDir] or could not be deleted.
     */
    internal fun deletePrivateBookFile(privatePath: String, booksDir: File): Boolean = deleteFileStrictlyInsideDir(privatePath, booksDir)

    /**
     * Deletes [coverPath] only if its canonical path is strictly inside [coversDir].
     * Returns `true` if [coverPath] is null/blank or if the file was deleted/absent; `false` if
     * the path falls outside [coversDir] or could not be deleted.
     */
    internal fun deletePrivateCoverFile(coverPath: String?, coversDir: File): Boolean {
        if (coverPath.isNullOrBlank()) return true
        return deleteFileStrictlyInsideDir(coverPath, coversDir)
    }

    /**
     * Cancels any active/queued translations for [bookId], quiesces background translation
     * executors via [QueueManager.withQuiescedWorkers], deletes the [Book] row (cascading
     * `TranslationJob`, `TranslationChunk`, and `BookAuthor` via foreign keys), removes its private
     * EPUB file inside `filesDir/books` and cover inside `filesDir/covers`, and resumes any
     * remaining runnable jobs for other books.
     */
    suspend fun deleteBook(context: Context, bookId: Long): BookDeleteResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val db = AppDatabase.get(app)
        val bookDao = db.books()
        val translationDao = db.translations()
        val booksDir = File(app.filesDir, "books")
        val coversDir = File(app.filesDir, "covers")
        MetadataEnrichmentCoordinator.cancelBookEnrichment(app, bookId)

        deleteBookInternal(
            bookId = bookId,
            cancelActiveJobs = { id, now -> translationDao.cancelActiveJobsForBook(id, now) },
            withQuiescedWorkers = { block -> QueueManager.withQuiescedWorkers(app, block) },
            findBook = { id -> bookDao.byId(id) },
            deleteBookRow = { id -> bookDao.deleteById(id) },
            deleteFile = { path -> deletePrivateBookFile(path, booksDir) },
            deleteCover = { path ->
                BookCoverManager.invalidateCache(path)
                deletePrivateCoverFile(path, coversDir)
            },
            resumeRemainingQueue = { QueueManager.resumeIfPending(app) },
        )
    }

    @Suppress("LongParameterList")
    internal suspend fun deleteBookInternal(
        bookId: Long,
        cancelActiveJobs: suspend (bookId: Long, now: Long) -> Int,
        withQuiescedWorkers: suspend (suspend () -> BookDeleteResult) -> BookDeleteResult,
        findBook: suspend (bookId: Long) -> Book?,
        deleteBookRow: suspend (bookId: Long) -> Int,
        deleteFile: (privatePath: String) -> Boolean,
        resumeRemainingQueue: suspend () -> Unit,
        deleteCover: (coverPath: String?) -> Boolean = { true },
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
                deleteCover(book.coverPath)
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
