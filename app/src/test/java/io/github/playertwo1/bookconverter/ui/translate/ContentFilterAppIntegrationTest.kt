package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.epub.ContentFilterStats
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.data.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ContentFilterAppIntegrationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun createTechnicalEpub(file: File) {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                <metadata>
                    <dc:title xmlns:dc="http://purl.org/dc/elements/1.1/">Kotlin Guide</dc:title>
                    <dc:language xmlns:dc="http://purl.org/dc/elements/1.1/">en</dc:language>
                </metadata>
                <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine toc="ncx">
                    <itemref idref="c1"/>
                </spine>
            </package>
        """.trimIndent()
        val ncx = """
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
                <navMap>
                    <navPoint id="p1"><navLabel><text>Chapter 1</text></navLabel><content src="text/c1.xhtml"/></navPoint>
                </navMap>
            </ncx>
        """.trimIndent()
        val c1 = """
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <head><title>Ch1</title></head>
                <body>
                    <p>Introductory prose.</p>
                    <div><pre><code>fun hello() = println("world")</code></pre></div>
                    <aside epub:type="footnote"><p>Reference note 1.</p></aside>
                    <p>Closing prose.</p>
                </body>
            </html>
        """.trimIndent()

        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }
            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put(
                "META-INF/container.xml",
                """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray(),
            )
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/toc.ncx", ncx.toByteArray())
            put("OEBPS/text/c1.xhtml", c1.toByteArray())
        }
        file.writeBytes(bos.toByteArray())
    }

    @Test
    fun loadAllChunksForBookAppliesDefaultAndCustomFilterRulesWithContiguousChunks() {
        val epubFile = tmp.newFile("batch_tech.epub")
        createTechnicalEpub(epubFile)
        val book = Book(
            id = 1L,
            title = "Kotlin Guide",
            author = "Author",
            language = "en",
            format = "EPUB",
            sha256 = "sha-tech",
            privatePath = epubFile.absolutePath,
            sourceName = "batch_tech.epub",
            sizeBytes = epubFile.length(),
            importedAt = 1_000L,
        )

        // Default rules skip the code block (index 1), leaving 0 and 2..3 in separate chunks
        val defaultChunks = TranslationJobPreparer.loadAllChunksForBook(book)
        val defaultSpineChunks = defaultChunks.filter { it.blocks.first().spineIndex >= 0 }
        assertEquals(2, defaultSpineChunks.size)
        assertEquals(listOf(0), defaultSpineChunks[0].blocks.map { it.index })
        assertEquals(listOf(2, 3), defaultSpineChunks[1].blocks.map { it.index })

        // Custom rules also skip the footnote (index 2), leaving 0 and 3 in separate chunks
        val customRules = ContentFilterRules(
            excludeCodeBlocks = true,
            excludeFootnotes = true,
        )
        val customChunks = TranslationJobPreparer.loadAllChunksForBook(book, customRules)
        val customSpineChunks = customChunks.filter { it.blocks.first().spineIndex >= 0 }
        assertEquals(2, customSpineChunks.size)
        assertEquals(listOf(0), customSpineChunks[0].blocks.map { it.index })
        assertEquals(listOf(3), customSpineChunks[1].blocks.map { it.index })
        assertTrue(customChunks.any { it.blocks.first().spineIndex == Epub.METADATA_SPINE_INDEX })
    }

    @Test
    fun uiSummaryHelpersFormatActiveRulesAndImpact() {
        assertEquals("Código", formatActiveFilterSummary(ContentFilterRules.DEFAULT))
        assertEquals("Nenhum filtro ativo", formatActiveFilterSummary(ContentFilterRules.NONE))
        assertEquals(
            "Código · Notas de rodapé · +2 regras",
            formatActiveFilterSummary(
                ContentFilterRules(
                    excludeCodeBlocks = true,
                    excludeFootnotes = true,
                    customIgnoreSelectors = listOf(".copyright"),
                    customRegexPatterns = listOf("^https?://"),
                ),
            ),
        )

        val stats = ContentFilterStats(
            totalBlocks = 10,
            retainedBlocks = 7,
            excludedBlocks = 3,
            totalChars = 500,
            retainedChars = 350,
            excludedChars = 150,
        )
        val impact = formatFilterImpactSummary(ContentFilterRules.DEFAULT, stats)
        assertTrue(impact.contains("3 blocos ignorados"))
        assertTrue(impact.contains("150 caracteres"))
    }
}
