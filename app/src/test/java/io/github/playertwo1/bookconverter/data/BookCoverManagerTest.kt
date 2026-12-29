package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.metadata.AggregatedBookCandidate
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentDecision
import io.github.playertwo1.bookconverter.core.metadata.FieldOption
import io.github.playertwo1.bookconverter.core.metadata.FieldProposal
import io.github.playertwo1.bookconverter.core.metadata.FieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.FieldProvenanceEntry
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.core.metadata.serializeFieldProvenance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BookCoverManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleBook(
        id: Long = 1L,
        sha256: String = "abc123",
        isbn: String? = "9780441172719",
        summary: String? = null,
        coverPath: String? = null,
        coverSource: String? = null,
        fieldSourcesJson: String? = null,
    ): Book = Book(
        id = id,
        title = "Duna",
        author = "Frank Herbert",
        language = "pt",
        format = "EPUB",
        sha256 = sha256,
        privatePath = "/tmp/duna.epub",
        sourceName = "duna.epub",
        sizeBytes = 1024L,
        importedAt = 1000L,
        isbn = isbn,
        summary = summary,
        coverPath = coverPath,
        coverSource = coverSource,
        fieldSourcesJson = fieldSourcesJson,
    )

    @Test
    fun prefersLocalEmbeddedCoverAndNeverOverwritesIt() {
        val coversDir = tempFolder.newFolder("covers")
        val localFile = File(coversDir, "local_cover.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val savedPath = BookCoverManager.saveRemoteCover(
            rawBytes = byteArrayOf(9, 8, 7),
            extension = "jpg",
            bookSha256 = "abc123",
            coversDir = coversDir,
            oldCoverPath = localFile.absolutePath,
            oldCoverSource = BookCoverManager.COVER_SOURCE_LOCAL,
            processor = { bytes, ext, _, _ -> ProcessedCoverBytes(bytes, ext) },
        )

        assertEquals(localFile.absolutePath, savedPath)
        assertTrue(localFile.exists())
        assertEquals(3, localFile.readBytes().size)
        assertFalse(BookCoverManager.invalidateRemoteCover(localFile.absolutePath, BookCoverManager.COVER_SOURCE_LOCAL, coversDir))
        assertTrue(localFile.exists())
    }

    @Test
    fun savesRemoteCoverAtomicallyAndReplacesOldRemoteCover() {
        val coversDir = tempFolder.newFolder("covers")
        val oldRemote = File(coversDir, "old_remote.jpg").apply { writeBytes(byteArrayOf(1, 2)) }

        val savedPath = BookCoverManager.saveRemoteCover(
            rawBytes = byteArrayOf(4, 5, 6),
            extension = "jpg",
            bookSha256 = "sha999",
            coversDir = coversDir,
            oldCoverPath = oldRemote.absolutePath,
            oldCoverSource = BookCoverManager.COVER_SOURCE_OPEN_LIBRARY,
            processor = { bytes, ext, maxPixels, maxDim ->
                assertEquals(BookCoverManager.MAX_PIXEL_COUNT, maxPixels)
                assertEquals(BookCoverManager.MAX_THUMBNAIL_PX, maxDim)
                ProcessedCoverBytes(bytes, ext)
            },
        )

        assertNotNull(savedPath)
        val savedFile = File(savedPath!!)
        assertTrue(savedFile.exists())
        assertTrue(savedFile.canonicalPath.startsWith(coversDir.canonicalPath))
        assertFalse(oldRemote.exists())
    }

    @Test
    fun rejectsRemoteCoverWhenProcessorReturnsNull() {
        val coversDir = tempFolder.newFolder("covers")
        val savedPath = BookCoverManager.saveRemoteCover(
            rawBytes = byteArrayOf(4, 5, 6),
            extension = "jpg",
            bookSha256 = "sha999",
            coversDir = coversDir,
            processor = { _, _, _, _ -> null },
        )
        assertNull(savedPath)
        assertEquals(0, coversDir.listFiles()?.size ?: 0)
    }

    @Test
    fun invalidatesOldRemoteCoverWhenEditionIsbnChanges() {
        val existing = sampleBook(
            isbn = "9780441172719",
            coverPath = "/covers/old_remote.jpg",
            coverSource = BookCoverManager.COVER_SOURCE_OPEN_LIBRARY,
            fieldSourcesJson = serializeFieldProvenance(
                mapOf(
                    MetadataField.ISBN to FieldProvenanceEntry(
                        provenance = FieldProvenance.EXTERNAL_CONFIRMED,
                        source = MetadataSource.OPEN_LIBRARY,
                    ),
                ),
            ),
        )
        val candidate = AggregatedBookCandidate(
            id = "cand-1",
            sources = setOf(MetadataSource.OPEN_LIBRARY),
            fields = mapOf(
                MetadataField.ISBN to FieldProposal(
                    field = MetadataField.ISBN,
                    selectedValue = "9780441013593",
                    selectedSource = MetadataSource.OPEN_LIBRARY,
                    options = listOf(FieldOption("9780441013593", MetadataSource.OPEN_LIBRARY)),
                ),
            ),
        )
        val decision = EnrichmentDecision.EditionConfirmed(
            candidate = candidate,
            fieldsToApply = mapOf(
                MetadataField.ISBN to FieldOption("9780441013593", MetadataSource.OPEN_LIBRARY),
            ),
            openLibraryKey = "/works/OL1W",
            wikidataQid = null,
            hardcoverId = null,
            seriesOpenLibraryKey = null,
            seriesWikidataQid = null,
            seriesHardcoverId = null,
            coverId = 555L,
        )

        val updated = applyEnrichmentDecisionToBook(existing, decision)
        assertEquals("9780441013593", updated.isbn)
        assertNull(updated.coverPath)
        assertNull(updated.coverSource)
    }

    @Test
    fun pruneOrphanCoversRemovesOnlyOrphansInsideCoversDir() {
        val coversDir = tempFolder.newFolder("covers")
        val outsideDir = tempFolder.newFolder("outside")
        val active = File(coversDir, "active.jpg").apply { writeBytes(byteArrayOf(1)) }
        val orphan = File(coversDir, "orphan.jpg").apply { writeBytes(byteArrayOf(2)) }
        val outsideFile = File(outsideDir, "keep.jpg").apply { writeBytes(byteArrayOf(3)) }

        val deletedCount = BookCoverManager.pruneOrphanCovers(
            coversDir = coversDir,
            activeCoverPaths = setOf(active.absolutePath),
        )

        assertEquals(1, deletedCount)
        assertTrue(active.exists())
        assertFalse(orphan.exists())
        assertTrue(outsideFile.exists())
    }

    @Test
    fun resolvesSummaryFallbackAndSourceLabels() {
        val missingSummaryBook = sampleBook(summary = null)
        assertEquals("Resumo indisponível", BookCoverManager.resolveSummaryText(missingSummaryBook))
        assertNull(BookCoverManager.resolveSummarySourceLabel(missingSummaryBook))

        val localBook = sampleBook(
            summary = "Sinopse local.",
            coverSource = BookCoverManager.COVER_SOURCE_LOCAL,
            fieldSourcesJson = serializeFieldProvenance(
                mapOf(MetadataField.SUMMARY to FieldProvenanceEntry(FieldProvenance.LOCAL_RELIABLE)),
            ),
        )
        assertEquals("Sinopse local.", BookCoverManager.resolveSummaryText(localBook))
        assertEquals("Arquivo local", BookCoverManager.resolveSummarySourceLabel(localBook))
        assertEquals("Arquivo local", BookCoverManager.resolveCoverSourceLabel(localBook))

        val enrichedBook = sampleBook(
            summary = "Sinopse da Open Library.",
            coverSource = BookCoverManager.COVER_SOURCE_OPEN_LIBRARY,
            fieldSourcesJson = serializeFieldProvenance(
                mapOf(
                    MetadataField.SUMMARY to FieldProvenanceEntry(FieldProvenance.EXTERNAL_CONFIRMED, MetadataSource.OPEN_LIBRARY),
                    MetadataField.SERIES_POSITION to FieldProvenanceEntry(FieldProvenance.EXTERNAL_CONFIRMED, MetadataSource.WIKIDATA),
                    MetadataField.TITLE to FieldProvenanceEntry(FieldProvenance.MANUAL_PROTECTED),
                    MetadataField.PUBLISHER to FieldProvenanceEntry(FieldProvenance.EXTERNAL_CONFIRMED, MetadataSource.HARDCOVER),
                ),
            ),
        )
        assertEquals("Open Library", BookCoverManager.resolveSummarySourceLabel(enrichedBook))
        assertEquals("Open Library", BookCoverManager.resolveCoverSourceLabel(enrichedBook))
        val allLabels = BookCoverManager.resolveMetadataSourceLabels(enrichedBook)
        assertTrue(allLabels.containsAll(listOf("Arquivo local", "Open Library", "Wikidata", "Hardcover", "Editado manualmente")))
    }
}
