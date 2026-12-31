package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookAuthor
import io.github.playertwo1.bookconverter.data.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class LibraryGroupingTest {

    private fun testBook(
        id: Long,
        title: String,
        author: String? = null,
        seriesId: Long? = null,
        seriesPosition: String? = null,
        coverPath: String? = null,
        importedAt: Long = 1_000L + id,
    ): Book = Book(
        id = id,
        title = title,
        author = author,
        language = "pt",
        format = "EPUB",
        sha256 = "sha-$id",
        privatePath = "/tmp/book-$id.epub",
        sourceName = "book-$id.epub",
        sizeBytes = 1024L,
        importedAt = importedAt,
        seriesId = seriesId,
        seriesPosition = seriesPosition,
        coverPath = coverPath,
    )

    private fun testItem(
        book: Book,
        translated: Boolean = false,
    ): LibraryBookItem = LibraryBookItem(
        book = book,
        translationStatus = if (translated) {
            BookTranslationStatus.Translated(jobId = book.id * 10)
        } else {
            BookTranslationStatus.NotTranslated
        },
        hasCompletedTranslation = translated,
    )

    private fun testSeries(
        id: Long,
        name: String,
        author: String? = null,
    ): Series = Series(
        id = id,
        name = name,
        author = author,
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

    @Test
    fun coauthoredBookAppearsInBothAuthorGroupsWithoutDuplicatingTotals() {
        val coauthored = testItem(testBook(id = 1L, title = "Belas Maldições", author = "Neil Gaiman, Terry Pratchett"))
        val solo = testItem(testBook(id = 2L, title = "Deuses Americanos", author = "Neil Gaiman"))
        val allItems = listOf(coauthored, solo)

        val authorsByBookId = mapOf(
            1L to listOf(
                BookAuthor(bookId = 1L, authorOrder = 0, displayName = "Neil Gaiman"),
                BookAuthor(bookId = 1L, authorOrder = 1, displayName = "Terry Pratchett"),
            ),
            2L to listOf(
                BookAuthor(bookId = 2L, authorOrder = 0, displayName = "Neil Gaiman"),
            ),
        )

        val groups = groupBooksByAuthor(allItems, authorsByBookId)

        assertEquals(2, allItems.size)
        assertEquals(listOf("Neil Gaiman", "Terry Pratchett"), groups.map { it.displayName })
        assertEquals(listOf(1L, 2L), groups[0].books.map { it.book.id })
        assertEquals(listOf(1L), groups[1].books.map { it.book.id })
    }

    @Test
    fun manuallyEditedAuthorReplacesTheImportedAuthorList() {
        val edited = testItem(testBook(id = 1L, title = "Duna", author = "Frank Herbert"))
        val imported = mapOf(1L to listOf(BookAuthor(bookId = 1L, authorOrder = 0, displayName = "Autor Errado")))

        assertEquals(listOf("Frank Herbert"), groupBooksByAuthor(listOf(edited), imported).map { it.displayName })
    }

    @Test
    fun authorGroupingNormalizesWhitespaceAndCaseWhilePreservingAccentsAndOriginalSpelling() {
        val b1 = testItem(testBook(id = 1L, title = "A Hora da Estrela", author = "  Clarice   Lispector "))
        val b2 = testItem(testBook(id = 2L, title = "Laços de Família", author = "clarice lispector"))
        val b3 = testItem(testBook(id = 3L, title = "Sem Acento", author = "Érico Veríssimo"))
        val b4 = testItem(testBook(id = 4L, title = "Com Acento", author = "Erico Verissimo"))

        val groups = groupBooksByAuthor(
            books = listOf(b1, b2, b3, b4),
            authorsByBookId = emptyMap(),
        )

        assertEquals(3, groups.size)
        val clarice = groups.first { it.key == "clarice lispector" }
        assertEquals("Clarice   Lispector", clarice.displayName)
        assertEquals(listOf(1L, 2L), clarice.books.map { it.book.id })

        // Accents are preserved during normalization, so "Érico Veríssimo" and "Erico Verissimo" stay distinct.
        assertTrue(groups.any { it.displayName == "Érico Veríssimo" })
        assertTrue(groups.any { it.displayName == "Erico Verissimo" })
    }

    @Test
    fun unknownAuthorGroupIsAlwaysPlacedLast() {
        val unknownBlank = testItem(testBook(id = 1L, title = "Manuscrito", author = "   "))
        val unknownNull = testItem(testBook(id = 2L, title = "Diário", author = null))
        val ziraldo = testItem(testBook(id = 3L, title = "O Menino Maluquinho", author = "Ziraldo"))
        val alencar = testItem(testBook(id = 4L, title = "Iracema", author = "José de Alencar"))

        val groups = groupBooksByAuthor(
            books = listOf(unknownBlank, ziraldo, unknownNull, alencar),
            authorsByBookId = emptyMap(),
        )

        assertEquals(listOf("José de Alencar", "Ziraldo", "Autor desconhecido"), groups.map { it.displayName })
        assertFalse(groups[0].isUnknown)
        assertFalse(groups[1].isUnknown)
        assertTrue(groups[2].isUnknown)
        assertEquals(listOf(1L, 2L), groups[2].books.map { it.book.id })
    }

    @Test
    fun homonymousSeriesFromDistinctAuthorsStaySeparatedAndUnassignedLast() {
        val seriesA = testSeries(id = 10L, name = "Crônicas", author = "Autora A")
        val seriesB = testSeries(id = 20L, name = "Crônicas", author = "Autor B")

        val bookA1 = testItem(testBook(id = 1L, title = "Vol 1 A", author = "Autora A", seriesId = 10L, seriesPosition = "1", coverPath = null))
        val bookA2 = testItem(testBook(id = 2L, title = "Vol 2 A", author = "Autora A", seriesId = 10L, seriesPosition = "2", coverPath = "/covers/a2.jpg"))
        val bookB1 = testItem(testBook(id = 3L, title = "Vol 1 B", author = "Autor B", seriesId = 20L, seriesPosition = "1", coverPath = "/covers/b1.jpg"))
        val standalone = testItem(testBook(id = 4L, title = "Avulso", author = "Outro", seriesId = null))

        val groups = groupBooksBySeries(
            books = listOf(standalone, bookB1, bookA2, bookA1),
            seriesById = mapOf(10L to seriesA, 20L to seriesB),
        )

        assertEquals(3, groups.size)
        assertEquals(10L, groups[0].seriesId)
        assertEquals("Autora A", groups[0].author)
        assertEquals("/covers/a2.jpg", groups[0].coverPath)
        assertEquals(2, groups[0].volumeCount)
        assertEquals(listOf(1L, 2L), groups[0].books.map { it.book.id })

        assertEquals(20L, groups[1].seriesId)
        assertEquals("Autor B", groups[1].author)
        assertEquals("/covers/b1.jpg", groups[1].coverPath)
        assertEquals(1, groups[1].volumeCount)

        assertNull(groups[2].seriesId)
        assertEquals("Sem série", groups[2].name)
        assertTrue(groups[2].isUnassigned)
        assertEquals(listOf(4L), groups[2].books.map { it.book.id })
    }

    @Test
    fun seriesVolumeComparatorOrdersNumericDecimalsBeforeSpecialAndUnknownPositions() {
        assertEquals(BigDecimal("0"), parseSeriesPosition("0"))
        assertEquals(BigDecimal("1.5"), parseSeriesPosition("1,5"))
        assertNull(parseSeriesPosition("Prólogo"))
        assertNull(parseSeriesPosition("Extra"))
        assertNull(parseSeriesPosition("-1"))
        assertNull(parseSeriesPosition("   "))

        val books = listOf(
            testBook(id = 10L, title = "Volume Dez", seriesPosition = "10", importedAt = 1L),
            testBook(id = 2L, title = "Volume Dois", seriesPosition = "2", importedAt = 2L),
            testBook(id = 99L, title = "Prólogo", seriesPosition = "Prólogo", importedAt = 3L),
            testBook(id = 15L, title = "Interlúdio", seriesPosition = "1,5", importedAt = 4L),
            testBook(id = 50L, title = "Extra B", seriesPosition = "Extra", importedAt = 5L),
            testBook(id = 1L, title = "Volume Um", seriesPosition = "1", importedAt = 6L),
            testBook(id = 30L, title = "Desconhecido", seriesPosition = null, importedAt = 7L),
            testBook(id = 0L, title = "Volume Zero", seriesPosition = "0", importedAt = 8L),
            testBook(id = 5L, title = "Extra A", seriesPosition = "Extra", importedAt = 9L),
        )

        val sorted = books.sortedWith(SeriesVolumeComparator)

        assertEquals(
            listOf(0L, 1L, 15L, 2L, 10L, 30L, 5L, 50L, 99L),
            sorted.map { it.id },
        )
        // Original special labels remain intact on the Book instances.
        assertEquals("Prólogo", sorted.last().seriesPosition)
        assertEquals("1,5", sorted[2].seriesPosition)
    }

    @Test
    fun sortBooksBySeriesVolumeMatchesSeriesVolumeComparatorAcrossEdgeCases() {
        val books = listOf(
            testBook(id = 10L, title = "Volume Dez", seriesPosition = "10"),
            testBook(id = 2L, title = "Volume Dois", seriesPosition = "2"),
            testBook(id = 99L, title = "Prólogo", seriesPosition = "Prólogo"),
            testBook(id = 15L, title = "Interlúdio", seriesPosition = "1,5"),
            testBook(id = 16L, title = "Interludio", seriesPosition = "1.50"),
            testBook(id = 50L, title = "Extra B", seriesPosition = "Extra"),
            testBook(id = 1L, title = "Volume Um", seriesPosition = "1"),
            testBook(id = 30L, title = "Água", seriesPosition = null),
            testBook(id = 31L, title = "Agua", seriesPosition = null),
            testBook(id = 32L, title = "  água  ", seriesPosition = ""),
            testBook(id = 33L, title = "Bola", seriesPosition = "   "),
            testBook(id = 0L, title = "Volume Zero", seriesPosition = "0"),
            testBook(id = 5L, title = "Extra A", seriesPosition = "Extra"),
            testBook(id = 7L, title = "Coração", seriesPosition = "Especial"),
            testBook(id = 6L, title = "Coracao", seriesPosition = "Especial"),
            testBook(id = 4L, title = "Mesmo Título", seriesPosition = "3"),
            testBook(id = 3L, title = "mesmo   título", seriesPosition = "3.0"),
        )

        val expectedIds = books.sortedWith(SeriesVolumeComparator).map { it.id }
        val actualBookIds = sortBooksBySeriesVolume(books).map { it.id }
        val actualItemIds = sortBookItemsBySeriesVolume(books.map { testItem(it) }).map { it.book.id }

        assertEquals(expectedIds, actualBookIds)
        assertEquals(expectedIds, actualItemIds)
    }

    @Test
    fun sortBooksBySeriesVolumeIsSafeAcrossConcurrentThreads() {
        val baseBooks = (1L..120L).map { id ->
            val position = when ((id % 8L).toInt()) {
                0 -> null
                1 -> "1"
                2 -> "1,5"
                3 -> "2.5"
                4 -> "10"
                5 -> "Prólogo"
                6 -> "Extra"
                else -> "0"
            }
            val title = when ((id % 5L).toInt()) {
                0 -> "Árvore $id"
                1 -> "Arvore ${id / 2}"
                2 -> "Coração $id"
                3 -> "Épico   $id"
                else -> "épico $id"
            }
            testBook(id = id, title = title, seriesPosition = position)
        }

        val expectedIds = baseBooks.sortedWith(SeriesVolumeComparator).map { it.id }
        val executor = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 32).map { index ->
                Callable {
                    val rotated = baseBooks.drop(index % baseBooks.size) + baseBooks.take(index % baseBooks.size)
                    val sortedByHelper = sortBooksBySeriesVolume(rotated).map { it.id }
                    val sortedByComparator = rotated.sortedWith(SeriesVolumeComparator).map { it.id }
                    sortedByHelper to sortedByComparator
                }
            }
            val results = executor.invokeAll(tasks).map { it.get() }
            for ((helperIds, comparatorIds) in results) {
                assertEquals(expectedIds, helperIds)
                assertEquals(expectedIds, comparatorIds)
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun filtersAndSearchAreAppliedBeforeGrouping() {
        val series = testSeries(id = 1L, name = "Fundação", author = "Isaac Asimov")
        val translatedBook = testItem(
            testBook(id = 1L, title = "Fundação", author = "Isaac Asimov", seriesId = 1L, seriesPosition = "1"),
            translated = true,
        )
        val pendingBook = testItem(
            testBook(id = 2L, title = "Fundação e Império", author = "Isaac Asimov", seriesId = 1L, seriesPosition = "2"),
            translated = false,
        )
        val otherAuthorPending = testItem(
            testBook(id = 3L, title = "Duna", author = "Frank Herbert", seriesId = null),
            translated = false,
        )

        val allItems = listOf(translatedBook, pendingBook, otherAuthorPending)
        val filteredTranslated = filterLibraryBookItems(allItems, LibraryFilter.TRANSLATED, "")
        val authorGroups = groupBooksByAuthor(filteredTranslated, emptyMap())
        val seriesGroups = groupBooksBySeries(filteredTranslated, mapOf(1L to series))

        assertEquals(1, authorGroups.size)
        assertEquals("Isaac Asimov", authorGroups.single().displayName)
        assertEquals(listOf(1L), authorGroups.single().books.map { it.book.id })

        assertEquals(1, seriesGroups.size)
        assertEquals("Fundação", seriesGroups.single().name)
        assertEquals(listOf(1L), seriesGroups.single().books.map { it.book.id })

        val filteredByQuery = filterLibraryBookItems(allItems, LibraryFilter.PENDING, "duna")
        val queryAuthorGroups = groupBooksByAuthor(filteredByQuery, emptyMap())
        assertEquals(listOf("Frank Herbert"), queryAuthorGroups.map { it.displayName })
    }
}
