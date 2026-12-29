package io.github.playertwo1.bookconverter.core.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataEnrichmentPolicyTest {

    @Test
    fun `validates ISBN-10 and ISBN-13 check digits and equivalence`() {
        assertTrue(IsbnValidator.isValidIsbn10("0441172717"))
        assertTrue(IsbnValidator.isValidIsbn10("0-441-17271-7"))
        assertTrue(IsbnValidator.isValidIsbn10("080442957X"))
        assertFalse(IsbnValidator.isValidIsbn10("0441172718"))

        assertTrue(IsbnValidator.isValidIsbn13("9780441172719"))
        assertTrue(IsbnValidator.isValidIsbn13("978-0-441-17271-9"))
        assertFalse(IsbnValidator.isValidIsbn13("9780441172710"))

        assertEquals("9780441172719", IsbnValidator.toCanonicalIsbn13("0441172717"))
        assertTrue(IsbnValidator.areEquivalent("0441172717", "978-0-441-17271-9"))
        assertFalse(IsbnValidator.areEquivalent("0441172717", "9780441013593"))
    }

    @Test
    fun `confirmed edition applies empty edition and work fields when ISBN-10 and ISBN-13 are equivalent`() {
        val local = LocalBookSnapshot(
            title = "Duna",
            author = "Frank Herbert",
            language = "pt",
            isbn = "0441172717",
            publisher = null,
            publishedDate = null,
            summary = null,
            seriesName = null,
            seriesPosition = null,
        )
        val candidate = AggregatedBookCandidate(
            id = "cand-1",
            sources = setOf(MetadataSource.OPEN_LIBRARY, MetadataSource.WIKIDATA),
            fields = mapOf(
                MetadataField.TITLE to FieldProposal(MetadataField.TITLE, "Duna", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Duna", MetadataSource.OPEN_LIBRARY))),
                MetadataField.AUTHOR to FieldProposal(MetadataField.AUTHOR, "Frank Herbert", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Frank Herbert", MetadataSource.OPEN_LIBRARY))),
                MetadataField.ISBN to FieldProposal(MetadataField.ISBN, "9780441172719", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("9780441172719", MetadataSource.OPEN_LIBRARY))),
                MetadataField.PUBLISHER to FieldProposal(MetadataField.PUBLISHER, "Aleph", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Aleph", MetadataSource.OPEN_LIBRARY))),
                MetadataField.PUBLISHED_DATE to FieldProposal(MetadataField.PUBLISHED_DATE, "2017", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("2017", MetadataSource.OPEN_LIBRARY))),
                MetadataField.SUMMARY to FieldProposal(MetadataField.SUMMARY, "Uma sinopse épica em Arrakis.", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Uma sinopse épica em Arrakis.", MetadataSource.OPEN_LIBRARY))),
                MetadataField.SERIES_NAME to FieldProposal(MetadataField.SERIES_NAME, "Duna", MetadataSource.WIKIDATA, listOf(FieldOption("Duna", MetadataSource.WIKIDATA))),
                MetadataField.SERIES_POSITION to FieldProposal(MetadataField.SERIES_POSITION, "1", MetadataSource.WIKIDATA, listOf(FieldOption("1", MetadataSource.WIKIDATA))),
            ),
            openLibraryKey = "/works/OL893415W",
        )
        val response = AggregatedSearchResponse(
            candidates = listOf(candidate),
            sourceResults = listOf(SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, emptyList())),
        )

        val decision = MetadataEnrichmentPolicy.evaluate(local, response)
        assertTrue(decision is EnrichmentDecision.EditionConfirmed)
        val confirmed = decision as EnrichmentDecision.EditionConfirmed
        assertEquals("Aleph", confirmed.fieldsToApply[MetadataField.PUBLISHER]?.value)
        assertEquals("2017", confirmed.fieldsToApply[MetadataField.PUBLISHED_DATE]?.value)
        assertEquals("Uma sinopse épica em Arrakis.", confirmed.fieldsToApply[MetadataField.SUMMARY]?.value)
        assertEquals("Duna", confirmed.fieldsToApply[MetadataField.SERIES_NAME]?.value)
        assertEquals("1", confirmed.fieldsToApply[MetadataField.SERIES_POSITION]?.value)
        // Existing local values are not overwritten
        assertNull(confirmed.fieldsToApply[MetadataField.TITLE])
        assertNull(confirmed.fieldsToApply[MetadataField.AUTHOR])
    }

    @Test
    fun `work only match never leaks edition fields like ISBN publisher or publishedDate`() {
        val local = LocalBookSnapshot(
            title = "Duna",
            author = "Frank Herbert",
            language = null,
            isbn = null,
            publisher = null,
            publishedDate = null,
            summary = null,
            seriesName = null,
            seriesPosition = null,
        )
        val candidate = AggregatedBookCandidate(
            id = "cand-work",
            sources = setOf(MetadataSource.OPEN_LIBRARY, MetadataSource.WIKIDATA),
            fields = mapOf(
                MetadataField.TITLE to FieldProposal(MetadataField.TITLE, "Duna", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Duna", MetadataSource.OPEN_LIBRARY))),
                MetadataField.AUTHOR to FieldProposal(MetadataField.AUTHOR, "Frank Herbert", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Frank Herbert", MetadataSource.OPEN_LIBRARY))),
                MetadataField.ISBN to FieldProposal(MetadataField.ISBN, "9780441172719", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("9780441172719", MetadataSource.OPEN_LIBRARY))),
                MetadataField.PUBLISHER to FieldProposal(MetadataField.PUBLISHER, "Ace Books", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Ace Books", MetadataSource.OPEN_LIBRARY))),
                MetadataField.PUBLISHED_DATE to FieldProposal(MetadataField.PUBLISHED_DATE, "1990", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("1990", MetadataSource.OPEN_LIBRARY))),
                MetadataField.LANGUAGE to FieldProposal(MetadataField.LANGUAGE, "en", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("en", MetadataSource.OPEN_LIBRARY))),
                MetadataField.SUMMARY to FieldProposal(MetadataField.SUMMARY, "Sinopse da obra.", MetadataSource.WIKIDATA, listOf(FieldOption("Sinopse da obra.", MetadataSource.WIKIDATA))),
                MetadataField.SERIES_NAME to FieldProposal(MetadataField.SERIES_NAME, "Crônicas de Duna", MetadataSource.WIKIDATA, listOf(FieldOption("Crônicas de Duna", MetadataSource.WIKIDATA))),
                MetadataField.SERIES_POSITION to FieldProposal(MetadataField.SERIES_POSITION, "1", MetadataSource.WIKIDATA, listOf(FieldOption("1", MetadataSource.WIKIDATA))),
            ),
        )
        val response = AggregatedSearchResponse(
            candidates = listOf(candidate),
            sourceResults = listOf(SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, emptyList())),
        )

        val decision = MetadataEnrichmentPolicy.evaluate(local, response)
        assertTrue(decision is EnrichmentDecision.WorkOnly)
        val workOnly = decision as EnrichmentDecision.WorkOnly
        assertEquals("Sinopse da obra.", workOnly.fieldsToApply[MetadataField.SUMMARY]?.value)
        assertEquals("Crônicas de Duna", workOnly.fieldsToApply[MetadataField.SERIES_NAME]?.value)
        assertEquals("1", workOnly.fieldsToApply[MetadataField.SERIES_POSITION]?.value)
        // Edition fields must NEVER leak
        assertNull(workOnly.fieldsToApply[MetadataField.ISBN])
        assertNull(workOnly.fieldsToApply[MetadataField.PUBLISHER])
        assertNull(workOnly.fieldsToApply[MetadataField.PUBLISHED_DATE])
        assertNull(workOnly.fieldsToApply[MetadataField.LANGUAGE])
    }

    @Test
    fun `provisional title tie or divergent ISBN returns NeedsReview`() {
        val candidate = AggregatedBookCandidate(
            id = "cand-1",
            sources = setOf(MetadataSource.OPEN_LIBRARY),
            fields = mapOf(
                MetadataField.TITLE to FieldProposal(MetadataField.TITLE, "Duna", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Duna", MetadataSource.OPEN_LIBRARY))),
                MetadataField.AUTHOR to FieldProposal(MetadataField.AUTHOR, "Frank Herbert", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Frank Herbert", MetadataSource.OPEN_LIBRARY))),
                MetadataField.ISBN to FieldProposal(MetadataField.ISBN, "9780441172719", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("9780441172719", MetadataSource.OPEN_LIBRARY))),
            ),
        )
        val response = AggregatedSearchResponse(
            candidates = listOf(candidate),
            sourceResults = listOf(SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, emptyList())),
        )

        // Provisional title -> NeedsReview
        val provisionalLocal = LocalBookSnapshot(
            title = "duna_final_v2",
            author = "Frank Herbert",
            language = null,
            isbn = null,
            publisher = null,
            publishedDate = null,
            summary = null,
            seriesName = null,
            seriesPosition = null,
            titleIsProvisional = true,
        )
        assertTrue(MetadataEnrichmentPolicy.evaluate(provisionalLocal, response) is EnrichmentDecision.NeedsReview)

        // Divergent ISBN -> NeedsReview
        val divergentIsbnLocal = provisionalLocal.copy(
            title = "Duna",
            titleIsProvisional = false,
            isbn = "9780140449136",
        )
        assertTrue(MetadataEnrichmentPolicy.evaluate(divergentIsbnLocal, response) is EnrichmentDecision.NeedsReview)

        // Tie between two distinct works -> NeedsReview
        val secondCandidate = candidate.copy(id = "cand-2", openLibraryKey = "/works/OL999999W")
        val tieResponse = response.copy(candidates = listOf(candidate.copy(openLibraryKey = "/works/OL1W"), secondCandidate))
        val noIsbnLocal = divergentIsbnLocal.copy(isbn = null)
        assertTrue(MetadataEnrichmentPolicy.evaluate(noIsbnLocal, tieResponse) is EnrichmentDecision.NeedsReview)
    }

    @Test
    fun `MANUAL_PROTECTED prevents overwriting even when field is empty`() {
        val local = LocalBookSnapshot(
            title = "Duna",
            author = "Frank Herbert",
            language = null,
            isbn = "9780441172719",
            publisher = null, // Manually cleared by the user!
            publishedDate = null,
            summary = null,
            seriesName = null,
            seriesPosition = null,
            fieldProvenance = mapOf(
                MetadataField.PUBLISHER to FieldProvenanceEntry(provenance = FieldProvenance.MANUAL_PROTECTED),
            ),
        )
        assertFalse(MetadataEnrichmentPolicy.canApplyField(local, MetadataField.PUBLISHER))
        assertTrue(MetadataEnrichmentPolicy.canApplyField(local, MetadataField.SUMMARY))
    }

    @Test
    fun `distinguishes offline network failure from not found`() {
        val local = LocalBookSnapshot(
            title = "Livro Desconhecido",
            author = "Autor Desconhecido",
            language = null,
            isbn = null,
            publisher = null,
            publishedDate = null,
            summary = null,
            seriesName = null,
            seriesPosition = null,
        )

        val offlineResponse = AggregatedSearchResponse(
            candidates = emptyList(),
            sourceResults = listOf(
                SourceSearchResult.Failed(MetadataSource.OPEN_LIBRARY, "Sem conexão com Open Library."),
                SourceSearchResult.Failed(MetadataSource.WIKIDATA, "Tempo esgotado ao consultar Wikidata."),
            ),
        )
        assertTrue(MetadataEnrichmentPolicy.evaluate(local, offlineResponse) is EnrichmentDecision.WaitingNetwork)

        val notFoundResponse = AggregatedSearchResponse(
            candidates = emptyList(),
            sourceResults = listOf(
                SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, emptyList()),
            ),
        )
        assertTrue(MetadataEnrichmentPolicy.evaluate(local, notFoundResponse) is EnrichmentDecision.NotFound)
    }
}
