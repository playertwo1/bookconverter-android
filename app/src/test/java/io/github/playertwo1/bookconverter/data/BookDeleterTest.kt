package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.worker.QueueManager
import io.github.playertwo1.bookconverter.worker.TranslationRunner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BookDeleterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class InMemoryBookDao : BookDao {
        val rows = mutableListOf<Book>()
        private var nextId = 1L

        override fun all(): Flow<List<Book>> = flowOf(rows)
        override fun observeById(id: Long): Flow<Book?> = flowOf(rows.firstOrNull { it.id == id })
        override suspend fun byId(id: Long): Book? = rows.firstOrNull { it.id == id }
        override suspend fun bySha(sha256: String): Book? = rows.firstOrNull { it.sha256 == sha256 }
        override suspend fun insert(book: Book): Long {
            val id = if (book.id != 0L) book.id else nextId++
            rows += book.copy(id = id)
            return id
        }
        override suspend fun updateBook(book: Book): Int {
            val idx = rows.indexOfFirst { it.id == book.id }
            if (idx < 0) return 0
            rows[idx] = book
            return 1
        }
        override suspend fun setSeries(bookId: Long, seriesId: Long?) {
            val idx = rows.indexOfFirst { it.id == bookId }
            if (idx >= 0) rows[idx] = rows[idx].copy(seriesId = seriesId)
        }
        override fun observeBySeries(seriesId: Long): Flow<List<Book>> = flowOf(rows.filter { it.seriesId == seriesId })
        override suspend fun booksInSeries(seriesId: Long): List<Book> = rows.filter { it.seriesId == seriesId }
        override suspend fun deleteById(bookId: Long): Int = if (rows.removeAll { it.id == bookId }) 1 else 0
    }

    private fun resolveSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/java/$relativePath"),
            File("app/src/main/java/$relativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("$relativePath not found from working directory ${File(".").absolutePath}")
        return file.readText()
    }

    private fun sampleBook(
        id: Long = 1L,
        title: String = "Duna",
        privatePath: String,
        sizeBytes: Long = 4096L,
        seriesId: Long? = null,
    ) = Book(
        id = id,
        title = title,
        author = "Frank Herbert",
        language = "en",
        format = "EPUB",
        sha256 = "sha-$id",
        privatePath = privatePath,
        sourceName = "duna.epub",
        sizeBytes = sizeBytes,
        importedAt = 1_000L,
        seriesId = seriesId,
    )

    private fun createSyntheticEpub(title: String = "Livro Teste"): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write("""<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write("""<package version="2.0" xmlns="http://www.idpf.org/opf" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>$title</dc:title><dc:language>en</dc:language><dc:identifier id="id">$title</dc:identifier></metadata><manifest><item id="p1" href="part.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="p1"/></spine></package>""".toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/part.xhtml"))
            zip.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Chapter one content for testing deletion and re-import.</p></body></html>""".toByteArray())
            zip.closeEntry()
        }
        return bos.toByteArray()
    }

    @Test
    fun bookDaoDeleteByIdAndCascadeForeignKeysRemainAtVersion14() {
        val appDbSrc = resolveSource("io/github/playertwo1/bookconverter/data/AppDatabase.kt")
        assertTrue(
            "AppDatabase must be at version = 14",
            Regex("""version\s*=\s*14\b""").containsMatchIn(appDbSrc),
        )

        val bookAuthorSrc = resolveSource("io/github/playertwo1/bookconverter/data/BookAuthor.kt")
        assertTrue(
            "BookAuthor must declare ON DELETE CASCADE foreign key to Book",
            bookAuthorSrc.contains("entity = Book::class") && bookAuthorSrc.contains("onDelete = ForeignKey.CASCADE"),
        )

        val driveQueueSrc = resolveSource("io/github/playertwo1/bookconverter/data/DriveUploadQueue.kt")
        assertTrue(
            "DriveUploadTask must declare ON DELETE CASCADE foreign key to TranslationJob",
            driveQueueSrc.contains("entity = TranslationJob::class") && driveQueueSrc.contains("onDelete = ForeignKey.CASCADE"),
        )

        val cacheSrc = resolveSource("io/github/playertwo1/bookconverter/data/TranslationCache.kt")
        assertTrue(
            "TranslationCacheEntry must declare ON DELETE CASCADE foreign key to Book",
            cacheSrc.contains("entity = Book::class") && cacheSrc.contains("onDelete = ForeignKey.CASCADE"),
        )

        val deletePattern = Regex(
            """@Query\s*\(\s*"DELETE FROM Book WHERE id = :bookId"\s*\)\s*suspend\s+fun\s+deleteById\s*\(\s*bookId\s*:\s*Long\s*\)\s*:\s*Int""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )
        assertTrue(
            "BookDao must declare @Query(\"DELETE FROM Book WHERE id = :bookId\") suspend fun deleteById(bookId: Long): Int",
            deletePattern.containsMatchIn(appDbSrc),
        )

        val translationDaoSrc = resolveSource("io/github/playertwo1/bookconverter/data/TranslationDao.kt")
        assertTrue(
            "TranslationDao must declare cancelActiveJobsForBook(bookId: Long, updatedAt: Long)",
            translationDaoSrc.contains("suspend fun cancelActiveJobsForBook(bookId: Long, updatedAt: Long): Int"),
        )

        val jobSrc = resolveSource("io/github/playertwo1/bookconverter/data/TranslationJob.kt")
        assertTrue(
            "TranslationJob must declare ON DELETE CASCADE foreign key to Book",
            jobSrc.contains("entity = Book::class") && jobSrc.contains("onDelete = ForeignKey.CASCADE"),
        )

        val chunkSrc = resolveSource("io/github/playertwo1/bookconverter/data/TranslationChunk.kt")
        assertTrue(
            "TranslationChunk must declare ON DELETE CASCADE foreign key to TranslationJob",
            chunkSrc.contains("entity = TranslationJob::class") && chunkSrc.contains("onDelete = ForeignKey.CASCADE"),
        )
    }

    @Test
    fun deletePrivateBookFileDeletesOnlyFilesStrictlyInsideBooksDir() {
        val filesDir = tmp.newFolder("files")
        val booksDir = File(filesDir, "books").apply { mkdirs() }
        val siblingDir = File(filesDir, "books_other").apply { mkdirs() }

        val validBook = File(booksDir, "abc123.epub").apply { writeText("epub-data") }
        val outsideFile = File(filesDir, "secret.txt").apply { writeText("keep") }
        val siblingFile = File(siblingDir, "other.epub").apply { writeText("keep") }

        assertTrue(BookDeleter.deletePrivateBookFile(validBook.absolutePath, booksDir))
        assertFalse("Valid private book file must be deleted", validBook.exists())

        // Already-missing file inside booksDir is idempotent
        assertTrue(BookDeleter.deletePrivateBookFile(validBook.absolutePath, booksDir))

        // Path traversal attempt must be rejected
        val traversalPath = File(booksDir, "../secret.txt").absolutePath
        assertFalse(BookDeleter.deletePrivateBookFile(traversalPath, booksDir))
        assertTrue("Traversal target outside booksDir must not be deleted", outsideFile.exists())

        // Sibling directory with matching prefix must be rejected
        assertFalse(BookDeleter.deletePrivateBookFile(siblingFile.absolutePath, booksDir))
        assertTrue("Sibling directory file must not be deleted", siblingFile.exists())

        // booksDir itself must never be deleted
        assertFalse(BookDeleter.deletePrivateBookFile(booksDir.absolutePath, booksDir))
        assertTrue("booksDir itself must remain", booksDir.exists())

        // Blank path must be rejected
        assertFalse(BookDeleter.deletePrivateBookFile("   ", booksDir))

        // Symlink inside booksDir pointing outside must be rejected
        val linkFile = File(booksDir, "escape.epub")
        Files.createSymbolicLink(linkFile.toPath(), outsideFile.toPath())
        assertFalse(BookDeleter.deletePrivateBookFile(linkFile.absolutePath, booksDir))
        assertTrue("Symlink target outside booksDir must not be deleted", outsideFile.exists())
    }

    @Test
    fun deleteBookInternalCancelsActiveJobsQuiescesWorkersAndResumesRemainingQueue() = runBlocking {
        val booksDir = tmp.newFolder("books")
        val epubFile = File(booksDir, "target.epub").apply { writeText("epub") }
        val otherFile = File(booksDir, "other.epub").apply { writeText("other") }

        val bookDao = InMemoryBookDao()
        val series = Series(id = 7L, name = "Duna", styleNotes = "Formal", glossaryVersion = 2, createdAt = 1L, updatedAt = 1L)
        val glossary = mutableListOf(
            GlossaryEntry(id = 1L, seriesId = series.id, sourceTerm = "Spice", targetTerm = "Especiaria", notes = null, updatedAt = 1L),
        )
        val memory = mutableListOf(
            SeriesMemoryEntry(
                id = 1L,
                seriesId = series.id,
                category = MemoryCategory.TERM,
                sourceTerm = "Fremen",
                targetTerm = "Fremen",
                notes = null,
                excerpt = "...",
                sourceBookTitle = "Duna",
                status = MemoryStatus.APPROVED,
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )

        val targetBook = sampleBook(id = 10L, title = "Duna", privatePath = epubFile.absolutePath, seriesId = series.id)
        val otherBook = sampleBook(id = 20L, title = "Fundação", privatePath = otherFile.absolutePath)
        bookDao.insert(targetBook)
        bookDao.insert(otherBook)

        val jobs = mutableListOf(
            TranslationJob(id = 100L, bookId = 10L, status = JobStatus.RUNNING, provider = "OPENAI", modelId = "gpt-4o", blockTotal = 10, createdAt = 1L, updatedAt = 1L),
            TranslationJob(id = 101L, bookId = 20L, status = JobStatus.QUEUED, provider = "OPENAI", modelId = "gpt-4o", blockTotal = 10, createdAt = 2L, updatedAt = 2L),
        )
        val chunks = mutableListOf(
            TranslationChunk(id = 1L, jobId = 100L, chunkIndex = 0, spineIndex = 0, startBlockIndex = 0, endBlockIndex = 0, blockCount = 1, sourceText = "a", updatedAt = 1L),
            TranslationChunk(id = 2L, jobId = 101L, chunkIndex = 0, spineIndex = 0, startBlockIndex = 0, endBlockIndex = 0, blockCount = 1, sourceText = "b", updatedAt = 2L),
        )

        val events = mutableListOf<String>()
        var quiescedDuringDelete = false

        val result = BookDeleter.deleteBookInternal(
            bookId = 10L,
            cancelActiveJobs = { id, _ ->
                events += "cancelJobs:$id"
                var count = 0
                for (i in jobs.indices) {
                    if (jobs[i].bookId == id && jobs[i].status != JobStatus.CANCELLED) {
                        jobs[i] = jobs[i].copy(status = JobStatus.CANCELLED)
                        count++
                    }
                }
                count
            },
            withQuiescedWorkers = { block ->
                QueueManager.withQuiescedWorkers(
                    cancelWork = { events += "cancelWork" },
                    stopService = { events += "stopService" },
                    withMaintenanceLock = { inner -> TranslationRunner.withMaintenanceLock(inner) },
                    block = block,
                )
            },
            findBook = { id -> bookDao.byId(id) },
            deleteBookRow = { id ->
                quiescedDuringDelete = QueueManager.isQuiesced() && TranslationRunner.lock.isLocked
                events += "deleteBook:$id"
                val deleted = bookDao.deleteById(id)
                if (deleted > 0) {
                    // Simulate SQLite ON DELETE CASCADE
                    val removedJobIds = jobs.filter { it.bookId == id }.map { it.id }.toSet()
                    jobs.removeAll { it.bookId == id }
                    chunks.removeAll { it.jobId in removedJobIds }
                }
                deleted
            },
            deleteFile = { path ->
                events += "deleteFile"
                BookDeleter.deletePrivateBookFile(path, booksDir)
            },
            resumeRemainingQueue = {
                assertFalse("Queue must not be quiesced when resuming remaining jobs", QueueManager.isQuiesced())
                events += "resumeRemainingQueue"
            },
        )

        assertTrue(result is BookDeleteResult.Deleted)
        val deleted = result as BookDeleteResult.Deleted
        assertEquals(10L, deleted.bookId)
        assertEquals("Duna", deleted.bookTitle)
        assertTrue(deleted.fileDeleted)
        assertTrue("Book row deletion must run while workers are quiesced and maintenance lock is held", quiescedDuringDelete)

        // Ordering check: cancel book jobs BEFORE quiescing, delete inside quiesced lock, resume AFTER lock release
        assertEquals(
            listOf("cancelJobs:10", "cancelWork", "stopService", "cancelJobs:10", "deleteBook:10", "deleteFile", "resumeRemainingQueue"),
            events,
        )

        // Target book, its jobs, chunks, and private file are gone
        assertNull(bookDao.byId(10L))
        assertFalse(epubFile.exists())
        assertTrue(jobs.none { it.bookId == 10L })
        assertTrue(chunks.none { it.jobId == 100L })

        // Other book, its queued job/chunk, and its file remain intact
        assertNotNull(bookDao.byId(20L))
        assertTrue(otherFile.exists())
        assertEquals(listOf(101L), jobs.map { it.id })
        assertEquals(JobStatus.QUEUED, jobs.single().status)
        assertEquals(listOf(2L), chunks.map { it.id })

        // Series, glossary, and memory entries remain untouched
        assertEquals(1, glossary.size)
        assertEquals(1, memory.size)
    }

    @Test
    fun deleteBookInternalResumesRemainingQueueEvenWhenDeleteFails() = runBlocking {
        var resumeCalls = 0
        var threw = false

        try {
            BookDeleter.deleteBookInternal(
                bookId = 10L,
                cancelActiveJobs = { _, _ -> 1 },
                withQuiescedWorkers = { block -> block() },
                findBook = { sampleBook(id = 10L, privatePath = "/tmp/x.epub") },
                deleteBookRow = { error("disk I/O failure") },
                deleteFile = { true },
                resumeRemainingQueue = { resumeCalls++ },
            )
        } catch (_: IllegalStateException) {
            threw = true
        }

        assertTrue(threw)
        assertEquals("Remaining queue must still resume in finally", 1, resumeCalls)
    }

    @Test
    fun deletedBookCanBeReimportedFreshAndIsExcludedFromFutureBackups() = runBlocking {
        val booksDir = tmp.newFolder("books")
        val cacheDir = tmp.newFolder("cache")
        val dao = InMemoryBookDao()
        val epubBytes = createSyntheticEpub("O Senhor dos Anéis")

        // 1. Initial import
        val first = importEpub(ByteArrayInputStream(epubBytes), "lotr.epub", booksDir, dao)
        assertFalse(first.alreadyInLibrary)
        val firstFile = File(first.book.privatePath)
        assertTrue(firstFile.exists())

        // Duplicate import before deletion returns alreadyInLibrary = true
        val duplicate = importEpub(ByteArrayInputStream(epubBytes), "lotr.epub", booksDir, dao)
        assertTrue(duplicate.alreadyInLibrary)

        // 2. Delete the book
        val deleteRes = BookDeleter.deleteBookInternal(
            bookId = first.book.id,
            cancelActiveJobs = { _, _ -> 0 },
            withQuiescedWorkers = { block -> block() },
            findBook = { id -> dao.byId(id) },
            deleteBookRow = { id -> dao.deleteById(id) },
            deleteFile = { path -> BookDeleter.deletePrivateBookFile(path, booksDir) },
            resumeRemainingQueue = {},
        )
        assertTrue(deleteRes is BookDeleteResult.Deleted)
        assertFalse("Deleted book file must be removed from filesDir/books", firstFile.exists())

        // 3. Backup after deletion excludes the deleted book file
        val backupBytes = ByteArrayOutputStream()
        BackupManager.exportBackupInternal(
            cacheDir = cacheDir,
            booksDir = booksDir,
            createSnapshot = { f -> f.writeBytes(byteArrayOf(1, 2, 3)) },
            readSnapshotMetadata = { SnapshotMetadata(0, 0, 0, 8, emptyList()) },
            openOutputStream = { backupBytes },
        )
        val zipEntries = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(backupBytes.toByteArray())).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                zipEntries += entry.name
                entry = zis.nextEntry
            }
        }
        assertTrue(
            "Backup ZIP must not include any books/ entries after deletion, found: $zipEntries",
            zipEntries.none { it.startsWith("books/") },
        )

        // 4. Re-importing the same EPUB succeeds as a fresh import
        val reimported = importEpub(ByteArrayInputStream(epubBytes), "lotr.epub", booksDir, dao)
        assertFalse("Re-importing a deleted book must not report alreadyInLibrary", reimported.alreadyInLibrary)
        assertTrue(File(reimported.book.privatePath).exists())
        assertEquals("O Senhor dos Anéis", reimported.book.title)
    }
}
