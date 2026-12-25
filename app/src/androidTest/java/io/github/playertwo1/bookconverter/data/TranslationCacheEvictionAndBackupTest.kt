package io.github.playertwo1.bookconverter.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.ui.translate.TranslationJobPreparer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class TranslationCacheEvictionAndBackupTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun openInMemoryDb(): AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    private suspend fun insertBook(db: AppDatabase, title: String, sha: String): Long = db.books().insert(
        Book(
            title = title,
            author = "Author",
            language = "en",
            format = "EPUB",
            sha256 = sha,
            privatePath = "/data/$sha.epub",
            sourceName = "$sha.epub",
            sizeBytes = 1024L,
            importedAt = 1_000L,
        ),
    )

    @Test
    fun pruneCacheEvictsExpiredAndLruRowsWhilePreservingRecentlyAccessedEntries() = runBlocking {
        val db = openInMemoryDb()
        try {
            val bookId = insertBook(db, "Dune", "sha_prune_1")
            val dao = db.translations()
            val ctx = TranslationCacheContext(
                bookId = bookId,
                provider = Provider.OPENAI.name,
                modelId = "gpt-4o",
                glossarySnapshot = null,
                styleNotesSnapshot = null,
                customInstructionsSnapshot = null,
                bookContext = null,
            )

            suspend fun put(source: String, translated: String, updatedAt: Long): String {
                val parts = ctx.buildKeyParts(source)
                dao.upsertCacheEntry(parts.cacheKey, bookId, parts.sourceTextHash, parts.contextFingerprint, translated, updatedAt)
                return parts.cacheKey
            }

            val expiredKey = put("s1", "a".repeat(30), 1_000L)
            val lruKey = put("s2", "b".repeat(30), 6_000L)
            val touchedKey = put("s3", "c".repeat(30), 7_000L)
            val newestKey = put("s4", "d".repeat(30), 9_000L)

            val hit = TranslationJobPreparer.findCachedTranslationsBySource(
                translationDao = dao,
                cacheContext = ctx,
                encodedSources = listOf("s3"),
                now = 11_000L,
            )
            assertEquals(1, hit.size)

            val deleted = dao.pruneCache(
                now = 12_000L,
                ttlMs = 10_000L,
                maxEntries = 10,
                maxTotalBytes = 60L,
            )
            assertEquals(2, deleted)

            val remaining = dao.findCacheEntriesByKeys(listOf(expiredKey, lruKey, touchedKey, newestKey))
            assertEquals(setOf(touchedKey, newestKey), remaining.map { it.cacheKey }.toSet())
            assertEquals(11_000L, remaining.first { it.cacheKey == touchedKey }.updatedAt)

            // Deleting the book still cascades to TranslationCacheEntry
            db.books().deleteById(bookId)
            assertEquals(0, dao.countCacheEntries())
        } finally {
            db.close()
        }
    }

    @Test
    fun upsertPersistsMultiByteUtf8ByteSizeAndDeferredBatchWindowsPruneOnce() = runBlocking {
        val db = openInMemoryDb()
        try {
            val bookId = insertBook(db, "O Cortiço", "sha_utf8_batch")
            val dao = db.translations()
            val ctx = TranslationCacheContext(
                bookId = bookId,
                provider = Provider.OPENAI.name,
                modelId = "gpt-4o",
                glossarySnapshot = null,
                styleNotesSnapshot = null,
                customInstructionsSnapshot = null,
                bookContext = null,
            )

            val accented = "⟦1⟧Olá, ação e coração!"
            val expectedBytes = accented.toByteArray(Charsets.UTF_8).size.toLong()
            assertTrue(expectedBytes > accented.length)

            val parts = ctx.buildKeyParts("⟦1⟧Hello")
            dao.upsertCacheEntry(parts.cacheKey, bookId, parts.sourceTextHash, parts.contextFingerprint, accented, 1_000L)
            val stored = dao.findCacheEntriesByKeys(listOf(parts.cacheKey)).single()
            assertEquals(expectedBytes, stored.byteSize)
            assertEquals(TranslationCacheStats(entryCount = 1, totalBytes = expectedBytes), dao.cacheStats())

            // Conflict update refreshes byteSize
            val longerAccented = "⟦1⟧Tradução revisada com acentuação completa"
            val longerBytes = longerAccented.toByteArray(Charsets.UTF_8).size.toLong()
            dao.upsertCacheEntry(parts.cacheKey, bookId, parts.sourceTextHash, parts.contextFingerprint, longerAccented, 2_000L)
            assertEquals(longerBytes, dao.findCacheEntriesByKeys(listOf(parts.cacheKey)).single().byteSize)
            assertEquals(TranslationCacheStats(entryCount = 1, totalBytes = longerBytes), dao.cacheStats())

            // Multi-window batch commits with pruneCacheOnCommit = false defer pruning until a single pruneCache call
            val jobId = dao.createJobWithChunks(
                job = TranslationJob(
                    bookId = bookId,
                    status = JobStatus.WAITING_BATCH,
                    provider = Provider.OPENAI.name,
                    modelId = "gpt-4o",
                    blockTotal = 3,
                    createdAt = 2_000L,
                    updatedAt = 2_000L,
                    executionMode = "BATCH",
                    remoteBatchId = "batch-utf8",
                ),
                chunks = (0..2).map { idx ->
                    TranslationChunk(
                        chunkIndex = idx,
                        spineIndex = 0,
                        startBlockIndex = idx,
                        endBlockIndex = idx,
                        blockCount = 1,
                        sourceText = "⟦1⟧Chunk $idx",
                        updatedAt = 2_000L,
                    )
                },
            )
            val chunks = dao.chunksForJob(jobId)
            dao.applyBatchResultsWindowAndSyncJob(
                jobId = jobId,
                completed = listOf(
                    BatchChunkCompletion(chunks[0].id, "⟦1⟧Bloco um", 10L, 10L, 3_000L),
                    BatchChunkCompletion(chunks[1].id, "⟦1⟧Bloco dois", 10L, 10L, 3_100L),
                ),
                failed = emptyList(),
                updatedAt = 3_100L,
                cacheContext = ctx,
                pruneCacheOnCommit = false,
            )
            dao.applyBatchResultsWindowAndSyncJob(
                jobId = jobId,
                completed = listOf(
                    BatchChunkCompletion(chunks[2].id, "⟦1⟧Bloco três", 10L, 10L, 3_200L),
                ),
                failed = emptyList(),
                updatedAt = 3_200L,
                cacheContext = ctx,
                pruneCacheOnCommit = false,
            )
            // All 4 entries (1 initial + 3 batch) exist before the single post-drain prune
            assertEquals(4, dao.countCacheEntries())

            val evicted = dao.pruneCache(
                now = 4_000L,
                ttlMs = 10_000L,
                maxEntries = 2,
                maxTotalBytes = 10_000L,
            )
            assertEquals(2, evicted)
            assertEquals(2, dao.countCacheEntries())
        } finally {
            db.close()
        }
    }

    @Test
    fun backupExportStripsCacheEntriesCompactsSnapshotPassesIntegrityAndPreservesLiveCache() = runBlocking {
        val dbName = "backup-strip-cache-test.db"
        context.deleteDatabase(dbName)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val tempRoot = File(context.cacheDir, "backup_strip_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val bookId = insertBook(db, "Foundation", "sha_backup_strip")
            val dao = db.translations()
            val ctx = TranslationCacheContext(
                bookId = bookId,
                provider = Provider.OPENAI.name,
                modelId = "gpt-4o",
                glossarySnapshot = null,
                styleNotesSnapshot = null,
                customInstructionsSnapshot = null,
                bookContext = null,
            )
            val parts = ctx.buildKeyParts("⟦1⟧Terminus")
            dao.upsertCacheEntry(
                cacheKey = parts.cacheKey,
                bookId = bookId,
                sourceTextHash = parts.sourceTextHash,
                contextFingerprint = parts.contextFingerprint,
                translatedText = "⟦1⟧" + "Término ".repeat(500),
                updatedAt = 5_000L,
            )
            assertEquals(1, dao.countCacheEntries())
            assertEquals(1, dao.observeCachedBooks().first().single().entryCount)

            val zipBytes = ByteArrayOutputStream()
            val cacheDir = File(tempRoot, "cache").apply { mkdirs() }
            val booksDir = File(tempRoot, "books").apply { mkdirs() }

            BackupManager.exportBackupInternal(
                cacheDir = cacheDir,
                booksDir = booksDir,
                createSnapshot = { snapshotFile ->
                    db.openHelper.writableDatabase.execSQL("VACUUM INTO ?", arrayOf<Any>(snapshotFile.absolutePath))
                },
                sanitizeSnapshot = BackupManager::stripTranslationCacheFromSnapshot,
                readSnapshotMetadata = { snapshotFile ->
                    SQLiteDatabase.openDatabase(snapshotFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { sDb ->
                        val booksCount = sDb.rawQuery("SELECT COUNT(*) FROM Book", null).use { c ->
                            if (c.moveToFirst()) c.getInt(0) else 0
                        }
                        SnapshotMetadata(booksCount, 0, 0, sDb.version, emptyList())
                    }
                },
                openOutputStream = { zipBytes },
            )

            // Extract database/bookconverter.db from the exported ZIP
            val extractedDb = File(tempRoot, "extracted.db")
            ZipInputStream(ByteArrayInputStream(zipBytes.toByteArray())).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.name == "database/${AppDatabase.NAME}") {
                        extractedDb.writeBytes(zis.readBytes())
                    }
                    zis.closeEntry()
                }
            }
            assertTrue(extractedDb.exists())
            BackupManager.validateSqliteIntegrity(extractedDb)

            SQLiteDatabase.openDatabase(extractedDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { exportedDb ->
                val cacheCount = exportedDb.rawQuery("SELECT COUNT(*) FROM TranslationCacheEntry", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else -1
                }
                val bookCount = exportedDb.rawQuery("SELECT COUNT(*) FROM Book", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else -1
                }
                assertEquals(0, cacheCount)
                assertEquals(1, bookCount)
            }

            // Live cache on device must remain untouched
            assertEquals(1, dao.countCacheEntries())
        } finally {
            db.close()
            context.deleteDatabase(dbName)
            tempRoot.deleteRecursively()
        }
    }
}
