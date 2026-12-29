package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookAuthor
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.ui.theme.BookconverterMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryMotionAndScaleTest {

    private fun testBook(
        id: Long,
        title: String,
        author: String? = null,
        seriesId: Long? = null,
        seriesPosition: String? = null,
        coverPath: String? = null,
    ): Book = Book(
        id = id,
        title = title,
        author = author,
        language = "pt",
        format = "EPUB",
        sha256 = "sha-scale-$id",
        privatePath = "/tmp/scale-book-$id.epub",
        sourceName = "scale-book-$id.epub",
        sizeBytes = 2048L,
        importedAt = 1_000_000L + id,
        seriesId = seriesId,
        seriesPosition = seriesPosition,
        coverPath = coverPath,
    )

    private fun testItem(book: Book): LibraryBookItem = LibraryBookItem(
        book = book,
        translationStatus = BookTranslationStatus.NotTranslated,
        hasCompletedTranslation = false,
    )

    private data class SyntheticLibraryFixture(
        val items: List<LibraryBookItem>,
        val authorsByBookId: Map<Long, List<BookAuthor>>,
        val seriesById: Map<Long, Series>,
    )

    private fun buildSynthetic500BookFixture(): SyntheticLibraryFixture {
        // Two homonymous series with different IDs and authors must stay distinct.
        val seriesById = buildMap {
            put(1L, Series(id = 1L, name = "Crônicas do Vento", author = "Autora Alfa", createdAt = 1L, updatedAt = 1L))
            put(2L, Series(id = 2L, name = "Crônicas do Vento", author = "Autor Beta", createdAt = 2L, updatedAt = 2L))
            for (sId in 3L..40L) {
                put(sId, Series(id = sId, name = "Saga $sId", author = "Autora $sId", createdAt = sId, updatedAt = sId))
            }
        }

        val decimalAndSpecialPositions = listOf("1", "1,5", "2.5", "10", "Especial", "", null)
        val authorsByBookId = HashMap<Long, List<BookAuthor>>(500)
        val items = (1L..500L).map { id ->
            val seriesId = when {
                id <= 10L -> 1L
                id <= 20L -> 2L
                id % 10L == 0L -> null
                else -> 3L + (id % 38L)
            }
            val position = syntheticPositionFor(id, seriesId, decimalAndSpecialPositions)
            val isUnknownAuthor = id % 25L == 0L
            val primaryAuthor = if (isUnknownAuthor) null else "Autor ${(id % 30L) + 1}"
            if (primaryAuthor != null) {
                val authors = mutableListOf(BookAuthor(bookId = id, authorOrder = 0, displayName = primaryAuthor))
                if (id % 5L == 0L) {
                    authors += BookAuthor(bookId = id, authorOrder = 1, displayName = "Coautor ${(id % 12L) + 1}")
                }
                authorsByBookId[id] = authors
            }
            testItem(
                testBook(
                    id = id,
                    title = "Livro Sintético $id",
                    author = primaryAuthor,
                    seriesId = seriesId,
                    seriesPosition = position,
                ),
            )
        }
        return SyntheticLibraryFixture(items = items, authorsByBookId = authorsByBookId, seriesById = seriesById)
    }

    private fun syntheticPositionFor(
        id: Long,
        seriesId: Long?,
        fallbackPositions: List<String?>,
    ): String? = when (id) {
        1L -> "10"
        2L -> "1,5"
        3L -> "2.5"
        4L -> "1"
        5L -> "Especial"
        6L -> null
        else -> if (seriesId == null) null else fallbackPositions[(id % fallbackPositions.size).toInt()]
    }

    @Test
    fun synthetic500BookLibraryMaintainsUniqueLazyColumnKeysAndAccurateGroupingAndSorting() {
        val (items, authorsByBookId, seriesById) = buildSynthetic500BookFixture()

        // 1. Recent mode keys must be 500 and unique.
        val recentKeys = items.map { "recent:${it.book.id}" }
        assertEquals(500, recentKeys.size)
        assertEquals(500, recentKeys.toSet().size)

        // 2. Author grouping: unique group keys, unknown last, coauthored books counted in each author without inflating total.
        val authorGroups = groupBooksByAuthor(items, authorsByBookId)
        val authorKeys = authorGroups.map { "author:${it.key}" }
        assertEquals(authorKeys.size, authorKeys.toSet().size)
        assertTrue(authorGroups.last().isUnknown)
        val distinctBookIdsAcrossAuthors = authorGroups.flatMap { g -> g.books.map { it.book.id } }.toSet()
        assertEquals(500, distinctBookIdsAcrossAuthors.size)

        // 3. Series grouping: unique group keys, homonymous series kept separate, decimal volumes before unknown positions.
        val seriesGroups = groupBooksBySeries(items, seriesById)
        val seriesKeys = seriesGroups.map { "series:${it.key}" }
        assertEquals(seriesKeys.size, seriesKeys.toSet().size)
        assertTrue(seriesGroups.last().isUnassigned)

        val homonymousGroups = seriesGroups.filter { it.name == "Crônicas do Vento" }
        assertEquals(2, homonymousGroups.size)

        val firstSeriesPositions = homonymousGroups.first { it.seriesId == 1L }.books.map { it.book.seriesPosition }
        val idx1 = firstSeriesPositions.indexOf("1")
        val idx15 = firstSeriesPositions.indexOf("1,5")
        val idx25 = firstSeriesPositions.indexOf("2.5")
        val idx10 = firstSeriesPositions.indexOf("10")
        val idxSpecial = firstSeriesPositions.indexOf("Especial")
        val idxNull = firstSeriesPositions.indexOf(null)
        assertTrue(idx1 < idx15 && idx15 < idx25 && idx25 < idx10)
        assertTrue(idx10 < idxSpecial && idx10 < idxNull)
    }

    @Test
    fun motionDurationsReturnZeroWhenReducedMotionIsEnabled() {
        val motion = BookconverterMotion()
        assertEquals(150, motion.durationOrZero(motion.stateChangeMs, reducedMotion = false))
        assertEquals(200, motion.durationOrZero(motion.expansionMs, reducedMotion = false))
        assertEquals(240, motion.durationOrZero(motion.navigationMs, reducedMotion = false))

        assertEquals(0, motion.durationOrZero(motion.stateChangeMs, reducedMotion = true))
        assertEquals(0, motion.durationOrZero(motion.expansionMs, reducedMotion = true))
        assertEquals(0, motion.durationOrZero(motion.navigationMs, reducedMotion = true))
    }
}
