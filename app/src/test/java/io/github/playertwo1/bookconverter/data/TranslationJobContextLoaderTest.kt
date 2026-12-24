package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.metadata.MetadataNamedItem
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.core.metadata.serializeNamedItems
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationJobContextLoaderTest {

    private fun sampleJob(seriesId: Long? = 10L) = TranslationJob(
        id = 7L,
        bookId = 1L,
        status = JobStatus.COMPLETED,
        provider = Provider.OPENAI.name,
        modelId = "gpt-4o",
        effort = "medium",
        blockTotal = 5,
        blockDone = 5,
        createdAt = 100L,
        updatedAt = 200L,
        seriesId = seriesId,
        glossarySnapshot = "Spice → Especiaria\nOrnithopter → Ornitóptero",
        styleNotesSnapshot = "Tom épico.",
        customInstructionsSnapshot = "Manter itálicos.",
    )

    private fun sampleBook() = Book(
        id = 1L,
        title = "Dune",
        author = "Frank Herbert",
        language = "en",
        format = "EPUB",
        sha256 = "sha_dune",
        privatePath = "/tmp/dune.epub",
        sourceName = "dune.epub",
        sizeBytes = 2048L,
        importedAt = 100L,
        summary = "Desert planet Arrakis.",
        seriesPosition = "1",
        charactersJson = serializeNamedItems(
            listOf(MetadataNamedItem("Paul Atreides", "Protagonist", source = MetadataSource.WIKIDATA)),
        ),
        locationsJson = serializeNamedItems(
            listOf(MetadataNamedItem("Arrakis", "Desert planet", source = MetadataSource.WIKIDATA)),
        ),
    )

    private fun sampleSeries() = Series(
        id = 10L,
        name = "Dune Chronicles",
        author = "Frank Herbert",
        styleNotes = "Tom épico.",
        createdAt = 100L,
        updatedAt = 100L,
    )

    @Test
    fun loadsBookSeriesBookContextGlossaryAndApprovedCharactersAndPairs() = runBlocking {
        val memory = listOf(
            SeriesMemoryEntry(
                id = 1L,
                seriesId = 10L,
                category = MemoryCategory.CHARACTER,
                sourceTerm = "Paul Atreides",
                targetTerm = "Paul Atreides",
                notes = "Duque jovem",
                excerpt = "Paul Atreides stepped forward.",
                sourceBookTitle = "Dune",
                status = MemoryStatus.APPROVED,
                createdAt = 10L,
                updatedAt = 10L,
            ),
            SeriesMemoryEntry(
                id = 2L,
                seriesId = 10L,
                category = MemoryCategory.PAIR,
                sourceTerm = "The spice must flow.",
                targetTerm = "A especiaria deve fluir.",
                notes = "Refrão clássico",
                excerpt = "The spice must flow.",
                sourceBookTitle = "Dune",
                status = MemoryStatus.APPROVED,
                createdAt = 10L,
                updatedAt = 10L,
            ),
            SeriesMemoryEntry(
                id = 3L,
                seriesId = 10L,
                category = MemoryCategory.TERM,
                sourceTerm = "formal",
                targetTerm = "formal",
                excerpt = "ignored category",
                sourceBookTitle = "Dune",
                status = MemoryStatus.APPROVED,
                createdAt = 10L,
                updatedAt = 10L,
            ),
        )

        val loaded = TranslationJobContextLoader.load(
            job = sampleJob(seriesId = 10L),
            loadBook = { sampleBook() },
            loadSeries = { sampleSeries() },
            loadApprovedMemory = { memory },
        )

        assertEquals("Dune", loaded.book?.title)
        assertEquals("Dune Chronicles", loaded.series?.name)
        assertNotNull(loaded.bookContext)
        assertEquals("Dune", loaded.bookContext?.title)
        assertEquals("Dune Chronicles", loaded.bookContext?.seriesName)
        assertEquals("1", loaded.bookContext?.seriesPosition)
        assertEquals(
            listOf(
                GlossaryTerm("Spice", "Especiaria"),
                GlossaryTerm("Ornithopter", "Ornitóptero"),
            ),
            loaded.glossary,
        )
        assertEquals(
            listOf(GlossaryTerm("Paul Atreides", "Paul Atreides", "Duque jovem")),
            loaded.characters,
        )
        assertEquals(
            listOf(GlossaryTerm("The spice must flow.", "A especiaria deve fluir.", "Refrão clássico")),
            loaded.examplePairs,
        )
    }

    @Test
    fun skipsSeriesAndMemoryLookupsWhenJobHasNoSeriesId() = runBlocking {
        var seriesLoaded = false
        var memoryLoaded = false

        val loaded = TranslationJobContextLoader.load(
            job = sampleJob(seriesId = null),
            loadBook = { sampleBook() },
            loadSeries = {
                seriesLoaded = true
                sampleSeries()
            },
            loadApprovedMemory = {
                memoryLoaded = true
                emptyList()
            },
        )

        assertEquals(false, seriesLoaded)
        assertEquals(false, memoryLoaded)
        assertNull(loaded.series)
        assertEquals(emptyList<GlossaryTerm>(), loaded.characters)
        assertEquals(emptyList<GlossaryTerm>(), loaded.examplePairs)
        assertEquals("Dune", loaded.bookContext?.title)
    }

    @Test
    fun toCacheContextUsesExecutionProviderAndModelWhilePreservingV1Fingerprint() = runBlocking {
        val job = sampleJob(seriesId = 10L)
        val book = sampleBook()
        val series = sampleSeries()
        val loaded = TranslationJobContextLoader.load(
            job = job,
            loadBook = { book },
            loadSeries = { series },
            loadApprovedMemory = { emptyList() },
        )

        val defaultCacheContext = loaded.toCacheContext()
        val legacyFromJob = TranslationCacheContext.fromJob(job, book, series)
        assertEquals(legacyFromJob.contextFingerprint, defaultCacheContext.contextFingerprint)

        val fallbackCacheContext = loaded.toCacheContext(
            provider = Provider.ANTHROPIC.name,
            modelId = "claude-3-5-sonnet-20241022",
        )
        assertEquals(Provider.ANTHROPIC.name, fallbackCacheContext.provider)
        assertEquals("claude-3-5-sonnet-20241022", fallbackCacheContext.modelId)
        assertEquals(loaded.bookContext, fallbackCacheContext.bookContext)
        assertNotEquals(defaultCacheContext.contextFingerprint, fallbackCacheContext.contextFingerprint)
    }
}
