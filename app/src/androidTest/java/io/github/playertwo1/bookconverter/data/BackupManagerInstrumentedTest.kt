package io.github.playertwo1.bookconverter.data

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BackupManagerInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var testWorkDir: File

    @Before
    fun setUp() {
        AppDatabase.closeInstance()
        context.deleteDatabase(AppDatabase.NAME)
        testWorkDir = File(context.cacheDir, "backup_instrumented_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        AppDatabase.closeInstance()
        context.deleteDatabase(AppDatabase.NAME)
        if (::testWorkDir.isInitialized) {
            testWorkDir.deleteRecursively()
        }
    }

    @Test
    fun exportAndRestorePreservesUncheckpointedWalWritesWhileReaderStaysOpen() = runBlocking {
        val now = System.currentTimeMillis()
        val db = AppDatabase.get(context)

        // Seed an initial row so the database file and WAL are initialized.
        val initialBookId = db.books().insert(
            Book(
                title = "Initial Book",
                author = "Author A",
                language = "en",
                format = "EPUB",
                sha256 = "sha-initial-wal-test",
                privatePath = "/tmp/initial.epub",
                sourceName = "initial.epub",
                sizeBytes = 128L,
                importedAt = now,
            ),
        )
        assertTrue(initialBookId > 0)

        val dbFile = context.getDatabasePath(AppDatabase.NAME)
        val backupZip = File(testWorkDir, "wal_backup.zip")

        // Hold an open read transaction on a separate connection so subsequent writes stay in WAL.
        val readerDb = SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        )
        val seriesId: Long
        val walBookId: Long
        val walJobId: Long
        try {
            readerDb.rawQuery("BEGIN", null).use { it.moveToFirst() }
            readerDb.rawQuery("SELECT COUNT(*) FROM Book", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }

            // Write new rows while the reader holds the older WAL read-mark.
            seriesId = db.series().insertSeries(
                Series(
                    name = "WAL Chronicle",
                    author = "Author B",
                    styleNotes = "Keep tone formal",
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            db.series().upsertGlossaryEntry(
                GlossaryEntry(
                    seriesId = seriesId,
                    sourceTerm = "Starship",
                    targetTerm = "Nave Estelar",
                    notes = "Capitalized in titles",
                    updatedAt = now,
                ),
            )
            walBookId = db.books().insert(
                Book(
                    title = "WAL Uncheckpointed Book",
                    author = "Author B",
                    language = "en",
                    format = "EPUB",
                    sha256 = "sha-wal-only-row",
                    privatePath = "/tmp/wal.epub",
                    sourceName = "wal.epub",
                    sizeBytes = 256L,
                    importedAt = now + 1,
                    seriesId = seriesId,
                ),
            )
            walJobId = db.translations().insertJob(
                TranslationJob(
                    bookId = walBookId,
                    status = JobStatus.PAUSED,
                    provider = TranslationProvider.OPENAI,
                    modelId = "gpt-5",
                    blockTotal = 10,
                    blockDone = 3,
                    createdAt = now,
                    updatedAt = now,
                    seriesId = seriesId,
                ),
            )

            // Export backup while the reader transaction is still open.
            val summary = BackupManager.exportBackup(context, Uri.fromFile(backupZip))
            assertEquals(2, summary.booksCount)
            assertEquals(1, summary.seriesCount)
            assertEquals(1, summary.jobsCount)
            assertTrue(summary.sizeBytes > 0L)
        } finally {
            runCatching { readerDb.rawQuery("COMMIT", null).use { it.moveToFirst() } }
            readerDb.close()
        }

        // Verify temporary snapshot files were cleaned up from cacheDir.
        val leftoverSnapshots = context.cacheDir.listFiles { _, name ->
            name.startsWith("backup_snapshot_")
        }.orEmpty()
        assertTrue("Temporary snapshot files must be cleaned up", leftoverSnapshots.isEmpty())

        // Verify ZIP contains manifest, database, and series glossary from the snapshot.
        val zipEntries = mutableMapOf<String, ByteArray>()
        ZipInputStream(backupZip.inputStream().buffered()).use { zipIn ->
            while (true) {
                val entry = zipIn.nextEntry ?: break
                zipEntries[entry.name] = zipIn.readBytes()
                zipIn.closeEntry()
            }
        }
        assertTrue(zipEntries.containsKey("manifest.json"))
        assertTrue(zipEntries.containsKey("database/${AppDatabase.NAME}"))
        val glossaryText = zipEntries["glossaries/series_$seriesId.txt"]?.toString(Charsets.UTF_8)
        assertNotNull("Expected exported glossary for WAL series", glossaryText)
        assertTrue(glossaryText!!.contains("Starship"))
        assertTrue(glossaryText.contains("Nave Estelar"))

        // Wipe the live database completely, then restore from the exported backup.
        AppDatabase.closeInstance()
        context.deleteDatabase(AppDatabase.NAME)

        val restoreResult = BackupManager.restoreBackup(context, Uri.fromFile(backupZip))
        assertTrue(restoreResult.dbRestored)

        val restoredDb = AppDatabase.get(context)
        val restoredBook = restoredDb.books().bySha("sha-wal-only-row")
        assertNotNull("WAL-written book must be present after restore", restoredBook)
        assertEquals("WAL Uncheckpointed Book", restoredBook!!.title)
        assertEquals(seriesId, restoredBook.seriesId)

        val restoredSeries = restoredDb.series().byId(seriesId)
        assertNotNull("WAL-written series must be present after restore", restoredSeries)
        assertEquals("WAL Chronicle", restoredSeries!!.name)

        val restoredGlossary = restoredDb.series().glossaryForSeries(seriesId)
        assertEquals(1, restoredGlossary.size)
        assertEquals("Starship", restoredGlossary[0].sourceTerm)
        assertEquals("Nave Estelar", restoredGlossary[0].targetTerm)

        val restoredJob = restoredDb.translations().jobById(walJobId)
        assertNotNull("WAL-written translation job must be present after restore", restoredJob)
        assertEquals(walBookId, restoredJob!!.bookId)
        assertEquals(3, restoredJob.blockDone)
    }

    @Test
    fun restoreRejectsCorruptedSqliteFileWithValidHeaderAndPreservesLiveDatabase() = runBlocking {
        val now = System.currentTimeMillis()
        val db = AppDatabase.get(context)
        db.books().insert(
            Book(
                title = "Live Sentinel Book",
                author = "Author Live",
                language = "en",
                format = "EPUB",
                sha256 = "sha-live-sentinel",
                privatePath = "/tmp/live.epub",
                sourceName = "live.epub",
                sizeBytes = 64L,
                importedAt = now,
            ),
        )

        // Build a ZIP whose database has a valid 16-byte SQLite magic header but corrupted/truncated body.
        val corruptSqliteBytes = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) +
            ByteArray(4096) { index -> ((index * 37) and 0xFF).toByte() }
        val corruptZip = File(testWorkDir, "corrupt_backup.zip")
        ZipOutputStream(corruptZip.outputStream().buffered()).use { zipOut ->
            zipOut.putNextEntry(ZipEntry("manifest.json"))
            zipOut.write("""{"version":1,"dbVersion":7,"createdAt":$now}""".toByteArray(Charsets.UTF_8))
            zipOut.closeEntry()

            zipOut.putNextEntry(ZipEntry("database/${AppDatabase.NAME}"))
            zipOut.write(corruptSqliteBytes)
            zipOut.closeEntry()
        }

        try {
            BackupManager.restoreBackup(context, Uri.fromFile(corruptZip))
            fail("Expected IOException when restoring corrupted SQLite database")
        } catch (_: IOException) {
            // Expected: PRAGMA quick_check / SQLiteDatabase.openDatabase rejected the corrupted file.
        }

        // Verify live database remained intact and untouched.
        val liveBook = AppDatabase.get(context).books().bySha("sha-live-sentinel")
        assertNotNull("Live database must remain untouched after rejected restore", liveBook)
        assertEquals("Live Sentinel Book", liveBook!!.title)
    }

    @Test
    fun restoreRejectsHigherVersionSqliteArchiveAndPreservesLiveDatabase() = runBlocking {
        val now = System.currentTimeMillis()
        val db = AppDatabase.get(context)
        db.books().insert(
            Book(
                title = "Live Higher Version Sentinel",
                author = "Author Live",
                language = "en",
                format = "EPUB",
                sha256 = "sha-live-higher-version",
                privatePath = "/tmp/live-higher.epub",
                sourceName = "live-higher.epub",
                sizeBytes = 96L,
                importedAt = now,
            ),
        )

        val futureVersion = AppDatabase.CURRENT_VERSION + 1
        val futureDbFile = File(testWorkDir, "future_v$futureVersion.db")
        SQLiteDatabase.openOrCreateDatabase(futureDbFile, null).use { futureDb ->
            futureDb.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            futureDb.execSQL("CREATE TABLE Book (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL)")
            futureDb.version = futureVersion
        }

        val futureZip = File(testWorkDir, "future_backup.zip")
        ZipOutputStream(futureZip.outputStream().buffered()).use { zipOut ->
            zipOut.putNextEntry(ZipEntry("manifest.json"))
            zipOut.write("""{"version":1,"dbVersion":$futureVersion,"createdAt":$now}""".toByteArray(Charsets.UTF_8))
            zipOut.closeEntry()

            zipOut.putNextEntry(ZipEntry("database/${AppDatabase.NAME}"))
            futureDbFile.inputStream().buffered().use { it.copyTo(zipOut) }
            zipOut.closeEntry()
        }

        try {
            BackupManager.restoreBackup(context, Uri.fromFile(futureZip))
            fail("Expected IOException when restoring higher-version SQLite database")
        } catch (e: IOException) {
            assertTrue(
                "Error message should mention newer version and update guidance: ${e.message}",
                e.message.orEmpty().contains("v$futureVersion") &&
                    e.message.orEmpty().contains("Atualize o aplicativo"),
            )
        }

        // Verify live database remained readable and untouched.
        val liveBook = AppDatabase.get(context).books().bySha("sha-live-higher-version")
        assertNotNull("Live database must remain readable with existing rows intact", liveBook)
        assertEquals("Live Higher Version Sentinel", liveBook!!.title)
    }

    @Test
    fun restoreRejectsSqliteArchiveMissingRequiredTablesAndPreservesLiveDatabase() = runBlocking {
        val now = System.currentTimeMillis()
        val db = AppDatabase.get(context)
        db.books().insert(
            Book(
                title = "Live Schema Sentinel",
                author = "Author Live",
                language = "en",
                format = "EPUB",
                sha256 = "sha-live-schema-sentinel",
                privatePath = "/tmp/live-schema.epub",
                sourceName = "live-schema.epub",
                sizeBytes = 112L,
                importedAt = now,
            ),
        )

        val unrelatedDbFile = File(testWorkDir, "unrelated_app.db")
        SQLiteDatabase.openOrCreateDatabase(unrelatedDbFile, null).use { otherDb ->
            otherDb.execSQL("CREATE TABLE OtherAppNotes (id INTEGER PRIMARY KEY, body TEXT)")
            otherDb.version = AppDatabase.CURRENT_VERSION
        }

        val unrelatedZip = File(testWorkDir, "unrelated_backup.zip")
        ZipOutputStream(unrelatedZip.outputStream().buffered()).use { zipOut ->
            zipOut.putNextEntry(ZipEntry("manifest.json"))
            zipOut.write("""{"version":1,"dbVersion":${AppDatabase.CURRENT_VERSION},"createdAt":$now}""".toByteArray(Charsets.UTF_8))
            zipOut.closeEntry()

            zipOut.putNextEntry(ZipEntry("database/${AppDatabase.NAME}"))
            unrelatedDbFile.inputStream().buffered().use { it.copyTo(zipOut) }
            zipOut.closeEntry()
        }

        try {
            BackupManager.restoreBackup(context, Uri.fromFile(unrelatedZip))
            fail("Expected IOException when restoring SQLite archive missing required tables")
        } catch (e: IOException) {
            assertTrue(
                "Error message should mention missing required tables: ${e.message}",
                e.message.orEmpty().contains("Book") &&
                    e.message.orEmpty().contains("room_master_table"),
            )
        }

        val liveBook = AppDatabase.get(context).books().bySha("sha-live-schema-sentinel")
        assertNotNull("Live database must remain readable with existing rows intact", liveBook)
        assertEquals("Live Schema Sentinel", liveBook!!.title)
    }
}
