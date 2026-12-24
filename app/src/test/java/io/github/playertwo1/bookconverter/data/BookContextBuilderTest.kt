package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.metadata.MetadataNamedItem
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.core.metadata.serializeNamedItems
import io.github.playertwo1.bookconverter.core.translate.BookContextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BookContextBuilderTest {

    private fun sampleBook(
        title: String = "Dune",
        author: String? = "Frank Herbert",
        summary: String? = null,
        seriesPosition: String? = null,
        charactersJson: String? = null,
        locationsJson: String? = null,
    ) = Book(
        id = 1L,
        title = title,
        author = author,
        language = "en",
        format = "EPUB",
        sha256 = "sha_test",
        privatePath = "/tmp/book.epub",
        sourceName = "book.epub",
        sizeBytes = 1024L,
        importedAt = 100L,
        summary = summary,
        seriesPosition = seriesPosition,
        charactersJson = charactersJson,
        locationsJson = locationsJson,
    )

    private fun sampleSeries(
        name: String = "Dune Chronicles",
        summary: String? = null,
        charactersJson: String? = null,
        locationsJson: String? = null,
    ) = Series(
        id = 10L,
        name = name,
        author = "Frank Herbert",
        styleNotes = "",
        glossaryVersion = 1,
        createdAt = 100L,
        updatedAt = 100L,
        summary = summary,
        charactersJson = charactersJson,
        locationsJson = locationsJson,
    )

    @Test
    fun buildWithBookMetadataOnly() {
        val bookChars = serializeNamedItems(
            listOf(
                MetadataNamedItem("Paul Atreides", "Protagonist", source = MetadataSource.WIKIDATA),
                MetadataNamedItem("Chani", null, source = MetadataSource.HARDCOVER),
            ),
        )
        val bookLocs = serializeNamedItems(
            listOf(
                MetadataNamedItem("Arrakis", "Desert planet", source = MetadataSource.WIKIDATA),
            ),
        )
        val book = sampleBook(
            title = "Dune",
            author = "Frank Herbert",
            summary = "A desert planet holds the universe's most valuable spice.",
            seriesPosition = "1",
            charactersJson = bookChars,
            locationsJson = bookLocs,
        )

        val ctx = BookContextBuilder.build(book, series = null)

        assertNotNull(ctx)
        assertEquals("Dune", ctx!!.title)
        assertEquals("Frank Herbert", ctx.author)
        assertNull(ctx.seriesName)
        assertEquals("1", ctx.seriesPosition)
        assertEquals("A desert planet holds the universe's most valuable spice.", ctx.summary)
        assertEquals(
            listOf(
                BookContextItem("Paul Atreides", "Protagonist"),
                BookContextItem("Chani", null),
            ),
            ctx.characters,
        )
        assertEquals(
            listOf(BookContextItem("Arrakis", "Desert planet")),
            ctx.locations,
        )
    }

    @Test
    fun buildMergesBookAndSeriesWithCaseInsensitiveDeduplication() {
        val bookChars = serializeNamedItems(
            listOf(
                MetadataNamedItem("Paul Atreides", "Young duke", source = MetadataSource.WIKIDATA),
            ),
        )
        val seriesChars = serializeNamedItems(
            listOf(
                MetadataNamedItem("paul atreides", "Duplicate in series", source = MetadataSource.OPEN_LIBRARY),
                MetadataNamedItem("Lady Jessica", "Bene Gesserit", source = MetadataSource.WIKIDATA),
            ),
        )
        val bookLocs = serializeNamedItems(
            listOf(
                MetadataNamedItem("Arrakis", "Desert planet", source = MetadataSource.WIKIDATA),
            ),
        )
        val seriesLocs = serializeNamedItems(
            listOf(
                MetadataNamedItem("ARRAKIS", "Duplicate place", source = MetadataSource.HARDCOVER),
                MetadataNamedItem("Caladan", "Ocean planet", source = MetadataSource.WIKIDATA),
            ),
        )

        val book = sampleBook(
            title = "Dune",
            author = "Frank Herbert",
            summary = "   ",
            seriesPosition = "1",
            charactersJson = bookChars,
            locationsJson = bookLocs,
        )
        val series = sampleSeries(
            name = "Dune Chronicles",
            summary = "Epic sci-fi saga.",
            charactersJson = seriesChars,
            locationsJson = seriesLocs,
        )

        val ctx = BookContextBuilder.build(book, series)

        assertNotNull(ctx)
        assertEquals("Dune Chronicles", ctx!!.seriesName)
        assertEquals("Epic sci-fi saga.", ctx.summary)
        assertEquals(
            listOf(
                BookContextItem("Paul Atreides", "Young duke"),
                BookContextItem("Lady Jessica", "Bene Gesserit"),
            ),
            ctx.characters,
        )
        assertEquals(
            listOf(
                BookContextItem("Arrakis", "Desert planet"),
                BookContextItem("Caladan", "Ocean planet"),
            ),
            ctx.locations,
        )
    }

    @Test
    fun buildPrefersBookSummaryOverSeriesSummary() {
        val book = sampleBook(summary = "Book specific summary.")
        val series = sampleSeries(summary = "Series level summary.")

        val ctx = BookContextBuilder.build(book, series)

        assertNotNull(ctx)
        assertEquals("Book specific summary.", ctx!!.summary)
    }

    @Test
    fun buildReturnsNullForEmptyBookOrNullInputs() {
        assertNull(BookContextBuilder.build(null, null))

        val emptyBook = sampleBook(
            title = "   ",
            author = null,
            summary = null,
            seriesPosition = null,
            charactersJson = null,
            locationsJson = null,
        )
        assertNull(BookContextBuilder.build(emptyBook, null))
    }
}
