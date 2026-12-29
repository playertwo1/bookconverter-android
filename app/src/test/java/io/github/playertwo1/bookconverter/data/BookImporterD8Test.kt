package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.epub.PdfEpubPackager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookImporterD8Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeBookDao : BookDao {
        val rows = mutableListOf<Book>()
        private var nextId = 1L

        override fun all(): Flow<List<Book>> = flowOf(rows)
        override fun observeById(id: Long): Flow<Book?> = flowOf(rows.firstOrNull { it.id == id })
        override suspend fun byId(id: Long): Book? = rows.firstOrNull { it.id == id }
        override suspend fun bySha(sha256: String): Book? = rows.firstOrNull { it.sha256 == sha256 }
        override suspend fun insert(book: Book): Long {
            val id = nextId++
            rows += book.copy(id = id)
            return id
        }
        override suspend fun updateBook(book: Book): Int {
            val idx = rows.indexOfFirst { it.id == book.id }
            if (idx < 0) return 0
            rows[idx] = book
            return 1
        }
        override suspend fun setSeries(bookId: Long, seriesId: Long?) = Unit
        override fun observeBySeries(seriesId: Long): Flow<List<Book>> = flowOf(emptyList())
        override suspend fun booksInSeries(seriesId: Long): List<Book> = emptyList()
        override suspend fun deleteById(bookId: Long): Int = if (rows.removeAll { it.id == bookId }) 1 else 0
    }

    private class FakeBookAuthorDao : BookAuthorDao {
        val byBook = linkedMapOf<Long, List<BookAuthor>>()
        override suspend fun byBookId(bookId: Long): List<BookAuthor> = byBook[bookId].orEmpty()
        override fun observeAll(): Flow<List<BookAuthor>> = flowOf(byBook.values.flatten())
        override fun observeForBook(bookId: Long): Flow<List<BookAuthor>> = flowOf(byBook[bookId].orEmpty())
        override suspend fun deleteForBook(bookId: Long) {
            byBook.remove(bookId)
        }
        override suspend fun insertAll(authors: List<BookAuthor>) {
            for (author in authors) {
                byBook[author.bookId] = byBook[author.bookId].orEmpty() + author
            }
        }
    }

    private class FakeSeriesDao : SeriesDao {
        val rows = mutableListOf<Series>()
        private var nextId = 1L

        override fun observeAllSummaries(): Flow<List<SeriesSummary>> = flowOf(emptyList())
        override fun observeAll(): Flow<List<Series>> = flowOf(rows)
        override fun observeById(seriesId: Long): Flow<Series?> = flowOf(rows.firstOrNull { it.id == seriesId })
        override suspend fun byId(seriesId: Long): Series? = rows.firstOrNull { it.id == seriesId }
        override suspend fun findByNameIgnoreCase(name: String): Series? = rows.firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) }
        override suspend fun findAllByNameIgnoreCase(name: String): List<Series> = rows.filter { it.name.trim().equals(name.trim(), ignoreCase = true) }.sortedBy { it.id }

        override suspend fun insertSeries(series: Series): Long {
            val id = nextId++
            rows += series.copy(id = id)
            return id
        }

        override suspend fun updateSeries(series: Series) {
            val idx = rows.indexOfFirst { it.id == series.id }
            if (idx >= 0) rows[idx] = series
        }

        override suspend fun bumpGlossaryVersion(seriesId: Long, updatedAt: Long) = Unit
        override suspend fun unlinkBooksFromSeries(seriesId: Long) = Unit
        override suspend fun deleteSeriesById(seriesId: Long) {
            rows.removeAll { it.id == seriesId }
        }
        override fun observeGlossary(seriesId: Long): Flow<List<GlossaryEntry>> = flowOf(emptyList())
        override suspend fun glossaryForSeries(seriesId: Long): List<GlossaryEntry> = emptyList()
        override suspend fun upsertGlossaryEntry(entry: GlossaryEntry): Long = 0L
        override suspend fun deleteGlossaryEntryById(entryId: Long) = Unit
        override suspend fun upsertGlossaryEntries(entries: List<GlossaryEntry>): List<Long> = emptyList()
        override fun observeMemoryEntries(seriesId: Long): Flow<List<SeriesMemoryEntry>> = flowOf(emptyList())
        override suspend fun approvedMemoryForSeries(seriesId: Long): List<SeriesMemoryEntry> = emptyList()
        override suspend fun memoryEntryById(entryId: Long): SeriesMemoryEntry? = null
        override suspend fun insertMemoryEntries(entries: List<SeriesMemoryEntry>) = Unit
        override suspend fun updateMemoryStatus(entryId: Long, status: String, targetTerm: String, updatedAt: Long) = Unit
        override suspend fun deleteMemoryEntry(entryId: Long) = Unit
    }

    private fun buildEpubBytes(
        opf: String,
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(opf.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Texto do capítulo.</p></body></html>""".toByteArray())
            zip.closeEntry()
            for ((path, bytes) in extraEntries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    @Test
    fun importsEpub3WithCoauthorsMetadataCoverAndSeries() = runBlocking {
        val filesDir = tmp.newFolder("files")
        val booksDir = File(filesDir, "books")
        val coversDir = File(filesDir, "covers")
        val bookDao = FakeBookDao()
        val authorDao = FakeBookAuthorDao()
        val seriesDao = FakeSeriesDao()
        val coverBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)

        val opf = """
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">urn:isbn:9780441172719</dc:identifier>
                <dc:title>Duna</dc:title>
                <dc:creator id="a1">Frank Herbert</dc:creator>
                <meta refines="#a1" property="role">aut</meta>
                <dc:creator id="a2">Brian Herbert</dc:creator>
                <dc:creator id="e1">Editor Ignorado</dc:creator>
                <meta refines="#e1" property="role">edt</meta>
                <dc:language>en</dc:language>
                <dc:publisher>Chilton</dc:publisher>
                <dc:date>1965</dc:date>
                <dc:description>&lt;p&gt;Sinopse &lt;b&gt;limpa&lt;/b&gt;.&lt;/p&gt;&lt;script&gt;bad()&lt;/script&gt;</dc:description>
                <meta property="belongs-to-collection" id="s1">Duna</meta>
                <meta refines="#s1" property="collection-type">series</meta>
                <meta refines="#s1" property="group-position">1</meta>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="cov" href="cover.png" media-type="image/png" properties="cover-image"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()

        val result = importEpub(
            input = buildEpubBytes(opf, mapOf("OEBPS/cover.png" to coverBytes)).inputStream(),
            sourceName = "duna.epub",
            booksDir = booksDir,
            dao = bookDao,
            seriesDao = seriesDao,
            bookAuthorDao = authorDao,
            coversDir = coversDir,
        )

        assertFalse(result.alreadyInLibrary)
        assertEquals("Duna", result.book.title)
        assertFalse(result.book.titleIsProvisional)
        assertEquals("Frank Herbert", result.book.author)
        assertEquals("Chilton", result.book.publisher)
        assertEquals("1965", result.book.publishedDate)
        assertEquals("Sinopse limpa.", result.book.summary)
        assertEquals("9780441172719", result.book.isbn)
        assertEquals("1", result.book.seriesPosition)
        assertEquals("LOCAL_ONLY", result.book.enrichmentStatus)
        assertEquals("LOCAL_EMBEDDED", result.book.coverSource)
        assertNotNull(result.book.coverPath)
        val coverFile = File(result.book.coverPath!!)
        assertTrue(coverFile.exists())
        assertTrue(coverFile.parentFile?.canonicalFile == coversDir.canonicalFile)
        assertArrayEquals(coverBytes, coverFile.readBytes())

        val storedAuthors = authorDao.byBookId(result.book.id)
        assertEquals(listOf("Frank Herbert", "Brian Herbert"), storedAuthors.map { it.displayName })
        assertEquals(listOf(0, 1), storedAuthors.map { it.authorOrder })
    }

    @Test
    fun coverBackfillAddsEmbeddedCoverToOldBooksAndSkipsInvalidFiles() = runBlocking {
        val opf = """
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">old-1</dc:identifier><dc:title>Antigo</dc:title><dc:language>pt</dc:language>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()
        val coverBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 5, 6, 7, 8)
        val broken = tmp.newFile("broken.epub").apply { writeText("not a zip") }
        val old = tmp.newFile("old.epub").apply { writeBytes(buildEpubBytes(opf, mapOf("OEBPS/cover.png" to coverBytes))) }
        val bookDao = FakeBookDao()
        for (file in listOf(broken, old)) {
            bookDao.insert(
                Book(
                    title = file.name,
                    author = null,
                    language = "pt",
                    format = "EPUB",
                    sha256 = "sha-${file.name}",
                    privatePath = file.absolutePath,
                    sourceName = file.name,
                    sizeBytes = file.length(),
                    importedAt = 1L,
                ),
            )
        }

        assertEquals(1, CoverMaintenance.backfillEmbeddedCovers(bookDao, tmp.newFolder("covers")))

        assertNull(bookDao.rows[0].coverPath)
        assertEquals(BookCoverManager.COVER_SOURCE_LOCAL, bookDao.rows[1].coverSource)
        assertArrayEquals(coverBytes, File(bookDao.rows[1].coverPath!!).readBytes())
    }

    @Test
    fun importsProvisionalTitleAndMarksAmbiguousSeriesForReview() = runBlocking {
        val booksDir = tmp.newFolder("books")
        val coversDir = tmp.newFolder("covers")
        val bookDao = FakeBookDao()
        val seriesDao = FakeSeriesDao()

        val opf = """
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">id-ambig</dc:identifier>
                <meta property="belongs-to-collection" id="s1">Série A</meta>
                <meta refines="#s1" property="collection-type">series</meta>
                <meta name="calibre:series" content="Série B"/>
              </metadata>
              <manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()

        val result = importEpub(
            input = buildEpubBytes(opf).inputStream(),
            sourceName = "rascunho-sem-titulo.epub",
            booksDir = booksDir,
            dao = bookDao,
            seriesDao = seriesDao,
            coversDir = coversDir,
        )

        assertEquals("rascunho-sem-titulo", result.book.title)
        assertTrue(result.book.titleIsProvisional)
        assertNull(result.book.seriesId)
        assertNull(result.book.seriesPosition)
        assertEquals("NEEDS_REVIEW", result.book.enrichmentStatus)
        assertTrue(seriesDao.rows.isEmpty())
    }

    @Test
    fun importsConvertedPdfAndMobiAndDeduplicatesByShaNotIsbn() = runBlocking {
        val booksDir = tmp.newFolder("books")
        val coversDir = tmp.newFolder("covers")
        val bookDao = FakeBookDao()
        val authorDao = FakeBookAuthorDao()

        // 1. Converted PDF EPUB
        val pdfEpub = tmp.newFile("pdf.epub")
        PdfEpubPackager.write(
            output = pdfEpub,
            pageCount = 1,
            title = "Apostila PDF",
            language = "pt-BR",
            readPage = { "Conteúdo da página um." },
        )
        val pdfRes = pdfEpub.inputStream().use {
            importEpub(it, "Apostila PDF.epub", booksDir, bookDao, bookAuthorDao = authorDao, coversDir = coversDir)
        }
        assertEquals("Apostila PDF", pdfRes.book.title)
        assertFalse(pdfRes.book.titleIsProvisional)

        // 2. Two distinct EPUB files sharing the same ISBN remain distinct rows
        val opfA = """
            <package version="2.0" xmlns="http://www.idpf.org/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">urn:isbn:9780441172719</dc:identifier>
                <dc:title>Edição A</dc:title>
              </metadata>
              <manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()
        val opfB = opfA.replace("Edição A", "Edição B")

        val bytesA = buildEpubBytes(opfA)
        val bytesB = buildEpubBytes(opfB)

        val firstA = importEpub(bytesA.inputStream(), "a.epub", booksDir, bookDao, coversDir = coversDir)
        val dupA = importEpub(bytesA.inputStream(), "a-copy.epub", booksDir, bookDao, coversDir = coversDir)
        val distinctB = importEpub(bytesB.inputStream(), "b.epub", booksDir, bookDao, coversDir = coversDir)

        assertFalse(firstA.alreadyInLibrary)
        assertTrue(dupA.alreadyInLibrary)
        assertEquals(firstA.book.id, dupA.book.id)
        assertFalse(distinctB.alreadyInLibrary)
        assertNotEquals(firstA.book.id, distinctB.book.id)
        assertEquals(firstA.book.isbn, distinctB.book.isbn)

        // 3. MOBI conversion path
        val fakeMobi = ByteArray(128).also { buf ->
            "BOOKMOBI".toByteArray(Charsets.ISO_8859_1).copyInto(buf, destinationOffset = 60)
        }
        val mobiRes = importEpub(
            input = fakeMobi.inputStream(),
            sourceName = "livro.mobi",
            booksDir = booksDir,
            dao = bookDao,
            mobiToEpub = { _, target ->
                target.writeBytes(bytesA)
                MobiConvertedMeta(format = "MOBI", title = "Edição MOBI", author = "Autor MOBI", language = "en")
            },
            bookAuthorDao = authorDao,
            coversDir = coversDir,
        )
        assertEquals("Edição MOBI", mobiRes.book.title)
        assertEquals("Autor MOBI", mobiRes.book.author)
        assertEquals(listOf("Autor MOBI"), authorDao.byBookId(mobiRes.book.id).map { it.displayName })
    }

    @Test
    fun bookDeleterRemovesPrivateCoverStrictlyInsideCoversDir() = runBlocking {
        val filesDir = tmp.newFolder("files")
        val booksDir = File(filesDir, "books").apply { mkdirs() }
        val coversDir = File(filesDir, "covers").apply { mkdirs() }
        val outsideCover = File(filesDir, "keep-me.png").apply { writeBytes(byteArrayOf(1, 2)) }
        val bookFile = File(booksDir, "book.epub").apply { writeText("epub") }
        val coverFile = File(coversDir, "book.png").apply { writeBytes(byteArrayOf(3, 4)) }

        val bookDao = FakeBookDao()
        val id = bookDao.insert(
            Book(
                title = "Livro",
                author = "Autor",
                language = "pt",
                format = "EPUB",
                sha256 = "sha1",
                privatePath = bookFile.absolutePath,
                sourceName = "livro.epub",
                sizeBytes = 4L,
                importedAt = 1L,
                coverPath = coverFile.absolutePath,
                coverSource = "LOCAL_EMBEDDED",
            ),
        )

        val result = BookDeleter.deleteBookInternal(
            bookId = id,
            cancelActiveJobs = { _, _ -> 0 },
            withQuiescedWorkers = { block -> block() },
            findBook = { bookDao.byId(it) },
            deleteBookRow = { bookDao.deleteById(it) },
            deleteFile = { path -> BookDeleter.deletePrivateBookFile(path, booksDir) },
            deleteCover = { path -> BookDeleter.deletePrivateCoverFile(path, coversDir) },
            resumeRemainingQueue = {},
        )

        assertTrue(result is BookDeleteResult.Deleted)
        assertFalse(bookFile.exists())
        assertFalse(coverFile.exists())
        assertFalse(BookDeleter.deletePrivateCoverFile(outsideCover.absolutePath, coversDir))
        assertTrue(outsideCover.exists())
    }
}
