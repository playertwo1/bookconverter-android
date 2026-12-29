package io.github.playertwo1.bookconverter.data

import android.content.Context
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubException
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException

/** Local-only upkeep of `filesDir/covers`, run when the app starts. Never touches the network. */
object CoverMaintenance {
    private const val PREFS_NAME = "cover_maintenance"
    private const val KEY_BACKFILL_DONE = "embedded_backfill_done"

    suspend fun run(context: Context) {
        val app = context.applicationContext
        val bookDao = AppDatabase.get(app).books()
        val coversDir = File(app.filesDir, "covers")
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_BACKFILL_DONE, false)) {
            backfillEmbeddedCovers(bookDao, coversDir)
            prefs.edit().putBoolean(KEY_BACKFILL_DONE, true).apply()
        }
        BookCoverManager.pruneOrphanCovers(
            coversDir = coversDir,
            activeCoverPaths = bookDao.all().first().mapNotNull { it.coverPath }.toSet(),
            // An import writes the cover before its row, so a recent file may not be an orphan.
            modifiedBefore = System.currentTimeMillis() - ORPHAN_MIN_AGE_MS,
        )
    }

    /** Books imported before 1.9.0 have no cover on record, though their private EPUB may hold one. */
    internal suspend fun backfillEmbeddedCovers(bookDao: BookDao, coversDir: File): Int {
        var added = 0
        for (book in bookDao.all().first()) {
            val epubFile = File(book.privatePath)
            if (book.coverPath != null || !epubFile.isFile) continue
            val coverPath = try {
                Epub.open(epubFile).use { epub ->
                    saveCoverAtomic(epub.readCoverBytes(MAX_COVER_BYTES), epub.coverEntryPath, book.sha256, coversDir)
                }
            } catch (_: IOException) {
                null
            } catch (_: EpubException) {
                null
            }
            if (coverPath != null) {
                val updated = bookDao.updateMetadataIfUnchanged(book) { fresh ->
                    fresh.copy(coverPath = coverPath, coverSource = BookCoverManager.COVER_SOURCE_LOCAL)
                }
                if (updated != null) added++
            }
        }
        return added
    }

    private const val ORPHAN_MIN_AGE_MS = 24L * 60 * 60 * 1000
}
