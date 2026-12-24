package io.github.playertwo1.bookconverter.core.metadata

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookMetadataAggregatorTest {

    private class StubProvider(
        override val source: MetadataSource,
        private val result: SourceSearchResult,
    ) : BookMetadataProvider {
        override suspend fun search(query: BookMetadataQuery): SourceSearchResult = result
    }

    @Test
    fun autoApplyRequiresOneCandidateWithAValidMatchingEditionIsbn() = runBlocking {
        val source = MetadataSource.OPEN_LIBRARY
        val other = SourceBookCandidate(source = source, title = "Mesmo título", isbn = "9780000000026")
        val matching = SourceBookCandidate(source = source, title = other.title, isbn = "9780000000019")
        val aggregator = BookMetadataAggregator(
            listOf(
                StubProvider(source, SourceSearchResult.Success(source, listOf(other, matching))),
            ),
        )
        val result = aggregator.search(BookMetadataQuery(title = other.title))

        assertEquals(other.isbn, result.candidates.first().value(MetadataField.ISBN))
        assertEquals(matching.isbn, result.confirmedEditionForAutoApply("0-00000001-9")?.value(MetadataField.ISBN))
        assertEquals(matching.isbn, result.confirmedEditionForAutoApply("978-0-00000001-9")?.value(MetadataField.ISBN))
        assertNull(result.confirmedEditionForAutoApply(null))
        assertNull(result.confirmedEditionForAutoApply("9780000000018")) // dígito inválido
        assertNull(result.confirmedEditionForAutoApply("9780441172719")) // ISBN válido de outra edição
        assertEquals(2, result.candidates.size) // os dois continuam disponíveis para revisão
        val candidate = checkNotNull(result.confirmedEditionForAutoApply(matching.isbn))
        assertNull(
            result.copy(candidates = listOf(candidate, candidate.copy(id = "duplicate")))
                .confirmedEditionForAutoApply(matching.isbn),
        )
    }

    @Test
    fun sameIsbnWithDisagreeingTitleOrAuthorNeedsReview() = runBlocking {
        val base = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "O Jardim de Vidro",
            author = "Lia Fontes",
            isbn = "9780000000019",
        )
        for (other in listOf(base.copy(title = "Outra Obra"), base.copy(author = "Outro Nome"))) {
            val records = listOf(base, other.copy(source = MetadataSource.HARDCOVER))
            val aggregator = BookMetadataAggregator(
                records.map {
                    StubProvider(it.source, SourceSearchResult.Success(it.source, listOf(it)))
                },
            )
            val result = aggregator.search(BookMetadataQuery(isbn = base.isbn))

            assertEquals(1, result.candidates.size)
            assertNull(result.confirmedEditionForAutoApply(base.isbn))
        }
    }

    @Test
    fun keepsPublisherAndDateWithTheirOwnIsbn() = runBlocking {
        val firstEdition = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "O Jardim de Vidro",
            author = "Lia Fontes",
            isbn = "9780000000019",
            openLibraryKey = "/works/OL1W",
        )
        val secondEdition = firstEdition.copy(
            source = MetadataSource.HARDCOVER,
            isbn = "9780000000026",
            publisher = "Editora Horizonte",
            publishedDate = "2025",
        )
        val aggregator = BookMetadataAggregator(
            listOf(firstEdition, secondEdition).map {
                StubProvider(it.source, SourceSearchResult.Success(it.source, listOf(it)))
            },
        )

        val candidates = aggregator.search(BookMetadataQuery(isbn = firstEdition.isbn)).candidates
        assertEquals(firstEdition.isbn, candidates.first().value(MetadataField.ISBN))
        assertNull(candidates.first().displayPublisher)
        assertNull(candidates.first().displayYear)
        assertEquals(2, candidates.size)
        assertEquals(secondEdition.isbn, candidates.last().value(MetadataField.ISBN))
        assertEquals(secondEdition.publisher, candidates.last().displayPublisher)
        assertEquals(secondEdition.publishedDate, candidates.last().displayYear)
    }

    @Test
    fun sharesWorkDetailsWithoutUsingAnIsbnlessRecordToBridgeEditions() = runBlocking {
        val work = SourceBookCandidate(
            source = MetadataSource.WIKIDATA,
            title = "O Jardim de Vidro",
            author = "Lia Fontes",
            publisher = "Editora Desconhecida",
            publishedDate = "1980",
            language = "en",
            summary = "Uma botânica encontra um jardim escondido.",
            seriesName = "Jardins Ocultos",
        )
        val firstEdition = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = work.title,
            author = work.author,
            isbn = "9780000000019",
        )
        val secondEdition = firstEdition.copy(
            source = MetadataSource.HARDCOVER,
            isbn = "9780000000026",
            publisher = "Editora Horizonte",
        )
        for (records in listOf(listOf(work, firstEdition, secondEdition), listOf(firstEdition, work, secondEdition))) {
            val aggregator = BookMetadataAggregator(
                records.map {
                    StubProvider(it.source, SourceSearchResult.Success(it.source, listOf(it)))
                },
            )
            val candidates = aggregator.search(BookMetadataQuery(title = work.title, author = work.author)).candidates
            assertEquals(setOf(firstEdition.isbn, secondEdition.isbn), candidates.map { it.value(MetadataField.ISBN) }.toSet())
            assertEquals(2, candidates.size)
            for (edition in candidates) {
                assertEquals(work.summary, edition.value(MetadataField.SUMMARY))
                assertEquals(work.source, edition.sourceOf(MetadataField.SUMMARY))
                assertEquals(work.seriesName, edition.displaySeries)
                assertNull(edition.displayYear)
                assertNull(edition.value(MetadataField.LANGUAGE))
            }
            assertNull(candidates.single { it.value(MetadataField.ISBN) == firstEdition.isbn }.displayPublisher)
            assertEquals(secondEdition.publisher, candidates.single { it.value(MetadataField.ISBN) == secondEdition.isbn }.displayPublisher)
        }
    }

    @Test
    fun mergesEquivalentIsbnFormatsAndRanksTheRequestedEditionFirst() = runBlocking {
        val isbn10 = SourceBookCandidate(source = MetadataSource.OPEN_LIBRARY, title = "O Jardim de Vidro", isbn = "0-00000001-9")
        val isbn13 = SourceBookCandidate(source = MetadataSource.HARDCOVER, isbn = "9780000000019", publisher = "Editora Cedro")
        val other = SourceBookCandidate(source = MetadataSource.WIKIDATA, title = isbn10.title, isbn = "9780000000026")
        val aggregator = BookMetadataAggregator(
            listOf(other, isbn10, isbn13).map {
                StubProvider(it.source, SourceSearchResult.Success(it.source, listOf(it)))
            },
        )

        val candidates = aggregator.search(BookMetadataQuery(isbn = other.isbn)).candidates
        assertEquals(2, candidates.size)
        assertEquals(other.isbn, candidates.first().value(MetadataField.ISBN))
        val merged = candidates.last()
        assertEquals(setOf(isbn10.source, isbn13.source), merged.sources)
        assertEquals(isbn13.publisher, merged.displayPublisher)
        assertFalse(merged.fields.getValue(MetadataField.ISBN).hasConflict)
        assertEquals(merged, aggregator.search(BookMetadataQuery(isbn = isbn13.isbn)).candidates.first())
    }

    @Test
    fun mergesIsbn10WithXCheckDigitAndRanksRequestedEditionAboveMultiSourceCompetitor() = runBlocking {
        val isbn10WithX = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "Livro Alfa",
            isbn = "0-439-42089-x",
        )
        val matchingIsbn13 = SourceBookCandidate(
            source = MetadataSource.HARDCOVER,
            isbn = "9780439420891",
            publisher = "Editora Alfa",
        )
        val competitorOl = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "Livro Alfa",
            isbn = "9780000000026",
            publisher = "Editora Beta",
        )
        val competitorWd = SourceBookCandidate(
            source = MetadataSource.WIKIDATA,
            title = "Livro Alfa",
            isbn = "9780000000026",
            summary = "Sinopse da edição Beta.",
        )
        val competitorHc = SourceBookCandidate(
            source = MetadataSource.HARDCOVER,
            title = "Livro Alfa",
            isbn = "9780000000026",
            seriesName = "Série Alfa",
        )

        // First verify 0-439-42089-x and 9780439420891 merge cleanly without conflict
        val mergeResp = BookMetadataAggregator(
            listOf(isbn10WithX, matchingIsbn13).map {
                StubProvider(it.source, SourceSearchResult.Success(it.source, listOf(it)))
            },
        ).search(BookMetadataQuery(isbn = "9780439420891"))
        assertEquals(1, mergeResp.candidates.size)
        assertEquals(setOf(MetadataSource.OPEN_LIBRARY, MetadataSource.HARDCOVER), mergeResp.candidates.single().sources)
        assertFalse(mergeResp.candidates.single().fields.getValue(MetadataField.ISBN).hasConflict)

        // Querying by ISBN-10 (with 'x') must rank the 1-source ISBN-13 edition above a 3-source competing edition
        val singleSourceIsbn13 = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "Livro Alfa",
            isbn = "9780439420891",
            publisher = "Editora Alfa",
        )
        val ranked = BookMetadataAggregator(
            listOf(
                StubProvider(MetadataSource.WIKIDATA, SourceSearchResult.Success(MetadataSource.WIKIDATA, listOf(competitorWd))),
                StubProvider(MetadataSource.HARDCOVER, SourceSearchResult.Success(MetadataSource.HARDCOVER, listOf(competitorHc))),
                StubProvider(MetadataSource.OPEN_LIBRARY, SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, listOf(competitorOl, singleSourceIsbn13))),
            ),
        ).search(BookMetadataQuery(isbn = "0-439-42089-x")).candidates

        assertEquals(2, ranked.size)
        assertEquals("9780439420891", ranked.first().value(MetadataField.ISBN))
        assertEquals("9780000000026", ranked.last().value(MetadataField.ISBN))
    }

    @Test
    fun isbnlessAndInvalidIsbnRecordsOnlyContributeWorkLevelFields() = runBlocking {
        val edition = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            isbn = "9780000000019",
            openLibraryKey = "/works/OL1W",
        )
        val invalidIsbnWork = SourceBookCandidate(
            source = MetadataSource.WIKIDATA,
            title = "Título da Obra",
            author = "Autora da Obra",
            isbn = "1234567890", // invalid check digit -> treated as non-edition record
            publisher = "Editora da Obra",
            publishedDate = "1985",
            language = "pt",
            summary = "Sinopse compartilhada da obra.",
            seriesName = "Ciclo da Obra",
            seriesPosition = "2",
            seriesSummary = "Resumo da série compartilhada.",
            openLibraryKey = "/works/OL1W",
            wikidataQid = "Q101",
            seriesWikidataQid = "Q202",
            characters = listOf(MetadataNamedItem("Clara", source = MetadataSource.WIKIDATA)),
            places = listOf(MetadataNamedItem("Porto Alto", source = MetadataSource.WIKIDATA)),
        )

        val candidates = BookMetadataAggregator(
            listOf(edition, invalidIsbnWork).map {
                StubProvider(it.source, SourceSearchResult.Success(it.source, listOf(it)))
            },
        ).search(BookMetadataQuery(isbn = edition.isbn)).candidates

        assertEquals(1, candidates.size)
        val result = candidates.single()
        assertEquals("9780000000019", result.value(MetadataField.ISBN))
        assertFalse(result.fields.getValue(MetadataField.ISBN).hasConflict)
        assertNull(result.value(MetadataField.TITLE))
        assertNull(result.value(MetadataField.AUTHOR))
        assertNull(result.value(MetadataField.PUBLISHER))
        assertNull(result.value(MetadataField.PUBLISHED_DATE))
        assertNull(result.value(MetadataField.LANGUAGE))
        assertEquals(invalidIsbnWork.summary, result.value(MetadataField.SUMMARY))
        assertEquals(invalidIsbnWork.seriesName, result.displaySeries)
        assertEquals("2", result.displayPosition)
        assertEquals(invalidIsbnWork.seriesSummary, result.value(MetadataField.SERIES_SUMMARY))
        assertEquals("Q202", result.seriesWikidataQid)
        assertEquals(listOf("Clara"), result.characters.map { it.name })
        assertEquals(listOf("Porto Alto"), result.places.map { it.name })

        // When no record has a valid ISBN, title/author search still merges editionless work records
        val olNoIsbn = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "Obra Sem ISBN",
            author = "Autora",
            publisher = "Editora Local",
            publishedDate = "2001",
        )
        val wdNoIsbn = SourceBookCandidate(
            source = MetadataSource.WIKIDATA,
            title = "Obra Sem ISBN",
            author = "Autora",
            seriesName = "Trilogia",
            seriesPosition = "1",
        )
        val mergedNoIsbn = BookMetadataAggregator.mergeCandidates(listOf(olNoIsbn, wdNoIsbn))
        assertEquals(1, mergedNoIsbn.size)
        assertEquals(setOf(MetadataSource.OPEN_LIBRARY, MetadataSource.WIKIDATA), mergedNoIsbn.single().sources)
        assertEquals("Editora Local", mergedNoIsbn.single().displayPublisher)
        assertEquals("Trilogia", mergedNoIsbn.single().displaySeries)
    }

    @Test
    fun sharesWorkFieldsAcrossDistinctIsbnEditionsWithoutLeakingEditionFields() = runBlocking {
        val openLibraryEdition = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "Duna",
            author = "Frank Herbert",
            isbn = "9780441172719",
            publisher = "Ace",
            publishedDate = "1990",
            language = "en",
            places = listOf(MetadataNamedItem("Arrakis", source = MetadataSource.OPEN_LIBRARY, fromFreeText = true)),
        )
        val hardcoverEdition = SourceBookCandidate(
            source = MetadataSource.HARDCOVER,
            title = "Duna",
            author = "Frank Herbert",
            isbn = "9780593099322",
            publisher = "Gollancz",
            publishedDate = "2015",
            language = "pt",
            summary = "Paul Atreides lidera os Fremen no planeta desértico Arrakis.",
            seriesName = "Duna",
            seriesPosition = "1",
            seriesSummary = "Saga épica de ficção científica no deserto.",
            hardcoverId = "1001",
            seriesHardcoverId = "55",
            characters = listOf(
                MetadataNamedItem("Paul Atreides", source = MetadataSource.HARDCOVER, fromFreeText = false),
            ),
        )

        val candidates = BookMetadataAggregator(
            listOf(openLibraryEdition, hardcoverEdition).map {
                StubProvider(it.source, SourceSearchResult.Success(it.source, listOf(it)))
            },
        ).search(BookMetadataQuery(title = "Duna", author = "Frank Herbert")).candidates

        assertEquals(2, candidates.size)

        val aceEdition = candidates.single { it.value(MetadataField.ISBN) == "9780441172719" }
        assertEquals("Ace", aceEdition.displayPublisher)
        assertEquals("1990", aceEdition.displayYear)
        assertEquals("en", aceEdition.value(MetadataField.LANGUAGE))
        assertFalse(aceEdition.fields.getValue(MetadataField.PUBLISHER).hasConflict)
        assertFalse(aceEdition.fields.getValue(MetadataField.PUBLISHED_DATE).hasConflict)
        assertFalse(aceEdition.fields.getValue(MetadataField.LANGUAGE).hasConflict)
        assertEquals("Duna", aceEdition.displaySeries)
        assertEquals("1", aceEdition.displayPosition)
        assertEquals(hardcoverEdition.summary, aceEdition.value(MetadataField.SUMMARY))
        assertEquals(hardcoverEdition.seriesSummary, aceEdition.value(MetadataField.SERIES_SUMMARY))
        assertEquals("55", aceEdition.seriesHardcoverId)
        assertEquals(listOf("Paul Atreides"), aceEdition.characters.map { it.name })
        assertEquals(listOf("Arrakis"), aceEdition.places.map { it.name })

        val gollanczEdition = candidates.single { it.value(MetadataField.ISBN) == "9780593099322" }
        assertEquals("Gollancz", gollanczEdition.displayPublisher)
        assertEquals("2015", gollanczEdition.displayYear)
        assertEquals("pt", gollanczEdition.value(MetadataField.LANGUAGE))
        assertFalse(gollanczEdition.fields.getValue(MetadataField.PUBLISHER).hasConflict)
        assertFalse(gollanczEdition.fields.getValue(MetadataField.PUBLISHED_DATE).hasConflict)
        assertFalse(gollanczEdition.fields.getValue(MetadataField.LANGUAGE).hasConflict)
        assertEquals("Duna", gollanczEdition.displaySeries)
        assertEquals("1", gollanczEdition.displayPosition)
        assertEquals(listOf("Paul Atreides"), gollanczEdition.characters.map { it.name })
        assertEquals(listOf("Arrakis"), gollanczEdition.places.map { it.name })
    }

    @Test
    fun mergesSourcesPrioritizesWikidataHardcoverForPositionAndDeduplicatesCharactersAndPlaces() = runBlocking {
        val ol = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "Dune",
            author = "Frank Herbert",
            isbn = "9780441172719",
            publisher = "Ace Books",
            publishedDate = "1990",
            language = "en",
            summary = "Set on the desert planet Arrakis, Dune tells the story of Paul Atreides, heir to a noble family tasked with ruling an inhospitable world.",
            seriesPosition = "99", // Even if injected, Open Library must never be trusted for series position
            openLibraryKey = "/works/OL893415W",
            characters = listOf(
                MetadataNamedItem(name = "paul atreides", source = MetadataSource.OPEN_LIBRARY, fromFreeText = true),
                MetadataNamedItem(name = "Lady Jéssica", source = MetadataSource.OPEN_LIBRARY, fromFreeText = true),
                MetadataNamedItem(name = "Duncan Idaho", source = MetadataSource.OPEN_LIBRARY, fromFreeText = true),
            ),
            places = listOf(
                MetadataNamedItem(name = "Árrakis", source = MetadataSource.OPEN_LIBRARY, fromFreeText = true),
                MetadataNamedItem(name = "Giedi Prime", source = MetadataSource.OPEN_LIBRARY, fromFreeText = true),
            ),
        )
        val wd = SourceBookCandidate(
            source = MetadataSource.WIKIDATA,
            title = "Dune",
            author = "Frank Herbert",
            isbn = "9780441172719",
            publisher = "Chilton Books",
            publishedDate = "1965-08-01",
            language = "en",
            summary = "Romance de ficção científica.",
            seriesName = "Dune",
            seriesPosition = "1",
            seriesSummary = "Série de livros de ficção científica criada por Frank Herbert.",
            openLibraryKey = "/works/OL893415W",
            wikidataQid = "Q190192",
            seriesWikidataQid = "Q837705",
            characters = listOf(
                MetadataNamedItem(
                    name = "Paul Atreides",
                    description = "Protagonista da série Duna.",
                    aliases = listOf("Muad'Dib"),
                    source = MetadataSource.WIKIDATA,
                    fromFreeText = false,
                ),
                MetadataNamedItem(
                    name = "Lady Jessica",
                    description = "Concubina Bene Gesserit.",
                    source = MetadataSource.WIKIDATA,
                    fromFreeText = false,
                ),
            ),
            places = listOf(
                MetadataNamedItem(
                    name = "Arrakis",
                    description = "Planeta desértico fictício.",
                    aliases = listOf("Duna"),
                    source = MetadataSource.WIKIDATA,
                    fromFreeText = false,
                ),
            ),
        )
        val hc = SourceBookCandidate(
            source = MetadataSource.HARDCOVER,
            title = "Dune",
            author = "Frank Herbert",
            isbn = "9780441172719",
            publisher = "Ace",
            publishedDate = "1990",
            language = "en",
            summary = "Paul Atreides leads nomadic tribes in a battle to control the desert planet Arrakis and its vital spice melange.",
            seriesName = "Dune Chronicles",
            seriesPosition = "1",
            seriesSummary = "Epic science fiction saga spanning thousands of years on Arrakis.",
            hardcoverId = "1001",
            seriesHardcoverId = "55",
            characters = listOf(
                MetadataNamedItem(
                    name = "PAUL ATREIDES",
                    description = "Heir to House Atreides.",
                    source = MetadataSource.HARDCOVER,
                    fromFreeText = false,
                ),
                MetadataNamedItem(
                    name = "Chani",
                    description = "Fremen warrior.",
                    source = MetadataSource.HARDCOVER,
                    fromFreeText = false,
                ),
            ),
        )

        val aggregator = BookMetadataAggregator(
            listOf(
                StubProvider(MetadataSource.OPEN_LIBRARY, SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, listOf(ol))),
                StubProvider(MetadataSource.WIKIDATA, SourceSearchResult.Success(MetadataSource.WIKIDATA, listOf(wd))),
                StubProvider(MetadataSource.HARDCOVER, SourceSearchResult.Success(MetadataSource.HARDCOVER, listOf(hc))),
            ),
        )

        val response = aggregator.search(BookMetadataQuery(isbn = "9780441172719"))
        assertEquals(1, response.candidates.size)
        val merged = response.candidates.single()

        assertEquals(setOf(MetadataSource.OPEN_LIBRARY, MetadataSource.WIKIDATA, MetadataSource.HARDCOVER), merged.sources)
        assertEquals("/works/OL893415W", merged.openLibraryKey)
        assertEquals("Q190192", merged.wikidataQid)
        assertEquals("1001", merged.hardcoverId)
        assertEquals("Q837705", merged.seriesWikidataQid)
        assertEquals("55", merged.seriesHardcoverId)

        // Series position ignores Open Library (99) and agrees on "1" (Wikidata prioritized)
        val posProposal = merged.fields[MetadataField.SERIES_POSITION]!!
        assertEquals("1", posProposal.selectedValue)
        assertEquals(MetadataSource.WIKIDATA, posProposal.selectedSource)
        assertFalse("Equal position 1 from Wikidata & Hardcover is not a conflict", posProposal.hasConflict)

        // Series name conflicts between Wikidata ("Dune") and Hardcover ("Dune Chronicles") -> both exposed!
        val seriesProposal = merged.fields[MetadataField.SERIES_NAME]!!
        assertTrue(seriesProposal.hasConflict)
        assertEquals(listOf("Dune", "Dune Chronicles"), seriesProposal.options.map { it.value })
        assertEquals(listOf(MetadataSource.WIKIDATA, MetadataSource.HARDCOVER), seriesProposal.options.map { it.source })

        // Publisher conflicts across sources -> all distinct options preserved
        val pubProposal = merged.fields[MetadataField.PUBLISHER]!!
        assertTrue(pubProposal.hasConflict)
        assertEquals(3, pubProposal.options.size)

        // Informative synopsis (> 80 chars) beats short 1-line Wikidata description
        val summaryProposal = merged.fields[MetadataField.SUMMARY]!!
        assertEquals(MetadataSource.HARDCOVER, summaryProposal.selectedSource)
        assertTrue(summaryProposal.selectedValue.length <= 400)

        // Characters deduplicated accent- and case-insensitively across all 3 sources
        assertEquals(listOf("Paul Atreides", "Lady Jessica", "Chani", "Duncan Idaho"), merged.characters.map { it.name })
        val paul = merged.characters[0]
        assertEquals(MetadataSource.WIKIDATA, paul.source)
        assertEquals(setOf(MetadataSource.HARDCOVER, MetadataSource.OPEN_LIBRARY), paul.additionalSources)
        assertFalse(paul.fromFreeText)
        assertEquals(listOf("Muad'Dib"), paul.aliases)

        val jessica = merged.characters[1]
        assertEquals(MetadataSource.WIKIDATA, jessica.source)
        assertEquals(setOf(MetadataSource.OPEN_LIBRARY), jessica.additionalSources)
        assertFalse(jessica.fromFreeText)

        val chani = merged.characters[2]
        assertEquals(MetadataSource.HARDCOVER, chani.source)
        assertFalse(chani.fromFreeText)

        val duncan = merged.characters[3]
        assertEquals(MetadataSource.OPEN_LIBRARY, duncan.source)
        assertTrue("Open Library-only item must stay marked as free text", duncan.fromFreeText)

        // Places deduplicated accent-insensitively ("Árrakis" vs "Arrakis")
        assertEquals(listOf("Arrakis", "Giedi Prime"), merged.places.map { it.name })
        assertEquals(MetadataSource.WIKIDATA, merged.places[0].source)
        assertEquals(setOf(MetadataSource.OPEN_LIBRARY), merged.places[0].additionalSources)
        assertFalse(merged.places[0].fromFreeText)
        assertEquals(MetadataSource.OPEN_LIBRARY, merged.places[1].source)
        assertTrue(merged.places[1].fromFreeText)
    }

    @Test
    fun openLibraryFreeTextNormalizerCleansNoisyCatalogEntries() {
        assertEquals("Paul Atreides", normalizeOpenLibraryFreeTextEntity("Atreides, Paul (Fictitious character)", isPerson = true))
        assertEquals("Lady Jessica", normalizeOpenLibraryFreeTextEntity("  Lady Jessica -- Juvenile fiction ", isPerson = true))
        assertEquals("Arrakis", normalizeOpenLibraryFreeTextEntity("Arrakis (Imaginary place) -- Fiction", isPerson = false))
        assertEquals("Frank Herbert", normalizeOpenLibraryFreeTextEntity("Herbert, Frank, 1920-1986", isPerson = true))
        assertNull(normalizeOpenLibraryFreeTextEntity("Fictitious characters", isPerson = true))
        assertNull(normalizeOpenLibraryFreeTextEntity("Imaginary places", isPerson = false))
        assertNull(normalizeOpenLibraryFreeTextEntity("1965", isPerson = false))
    }

    @Test
    fun namedItemsRoundTripSerialization() {
        val items = listOf(
            MetadataNamedItem(
                name = "Paul Atreides",
                description = "Protagonista",
                aliases = listOf("Muad'Dib"),
                source = MetadataSource.WIKIDATA,
                additionalSources = setOf(MetadataSource.HARDCOVER),
                fromFreeText = false,
            ),
            MetadataNamedItem(
                name = "Duncan Idaho",
                source = MetadataSource.OPEN_LIBRARY,
                fromFreeText = true,
            ),
        )
        val json = serializeNamedItems(items)
        assertEquals(items, parseNamedItems(json))
        assertNull(serializeNamedItems(emptyList()))
        assertTrue(parseNamedItems("not-json").isEmpty())
    }

    @Test
    fun matchesPortugueseAndEnglishLabelsViaAlternateTitleAndDoesNotMergeAuthorlessNonBook() {
        val ol = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "Dune",
            author = "Frank Herbert",
            openLibraryKey = "/works/OL893415W",
        )
        val wdBook = SourceBookCandidate(
            source = MetadataSource.WIKIDATA,
            title = "Duna",
            alternateTitle = "Dune",
            author = "Frank Herbert",
            wikidataQid = "Q190192",
        )
        val wdAuthorless = SourceBookCandidate(
            source = MetadataSource.WIKIDATA,
            title = "Dune",
            author = null,
            wikidataQid = "Q999999",
        )
        val merged = BookMetadataAggregator.mergeCandidates(listOf(ol, wdBook, wdAuthorless))
        assertEquals(2, merged.size)
        val bookCand = merged.first { it.wikidataQid == "Q190192" }
        assertEquals(setOf(MetadataSource.OPEN_LIBRARY, MetadataSource.WIKIDATA), bookCand.sources)
    }

    @Test
    fun failedOrSkippedProviderDoesNotBreakOtherSources() = runBlocking {
        val ol = SourceBookCandidate(
            source = MetadataSource.OPEN_LIBRARY,
            title = "The Hobbit",
            author = "J.R.R. Tolkien",
            openLibraryKey = "/works/OL262758W",
        )
        val aggregator = BookMetadataAggregator(
            listOf(
                StubProvider(MetadataSource.OPEN_LIBRARY, SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, listOf(ol))),
                StubProvider(MetadataSource.WIKIDATA, SourceSearchResult.Failed(MetadataSource.WIKIDATA, "Sem conexão com Wikidata.")),
                StubProvider(MetadataSource.HARDCOVER, SourceSearchResult.Skipped(MetadataSource.HARDCOVER, "Token ausente.")),
            ),
        )

        val resp = aggregator.search(BookMetadataQuery(title = "The Hobbit"))
        assertEquals(1, resp.candidates.size)
        assertEquals("The Hobbit", resp.candidates.single().displayTitle)
        assertEquals(1, resp.failedSources.size)
        assertEquals(1, resp.skippedSources.size)
    }

    @Test
    fun trimToBriefSummaryCutsAtCleanSentenceWithin400Chars() {
        val longHtml = "<p>First sentence introduces the world and the hero cleanly in plain prose. " +
            "Second sentence develops the central conflict with plenty of narrative detail for readers to understand the premise. " +
            "Third sentence adds even more context about the kingdom and its factions across the continent. " +
            "Fourth sentence goes well past the four hundred character limit so it must be trimmed cleanly without breaking words or sentences.</p>"

        val trimmed = trimToBriefSummary(longHtml, maxChars = 400)!!
        assertFalse(trimmed.contains("<p>"))
        assertTrue("Expected <= 400 chars, got ${trimmed.length}", trimmed.length <= 400)
        assertTrue("Expected clean sentence ending, got: $trimmed", trimmed.endsWith("."))
    }

    @Test
    fun metadataSourcesRoundTripSerialization() {
        val map = mapOf(
            MetadataField.ISBN to MetadataSource.OPEN_LIBRARY,
            MetadataField.SERIES_POSITION to MetadataSource.WIKIDATA,
            MetadataField.SUMMARY to MetadataSource.HARDCOVER,
        )
        val json = serializeMetadataSources(map)
        assertEquals(map, parseMetadataSources(json))
        assertNull(serializeMetadataSources(emptyMap()))
        assertTrue(parseMetadataSources("not-json").isEmpty())
    }
}
