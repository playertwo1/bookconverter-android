package io.github.playertwo1.bookconverter.core.epub

import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.chunk
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ContentFilterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun buildEpub(file: File, chapters: List<Pair<String, String>>) {
        val manifestItems = chapters.mapIndexed { i, _ ->
            """<item id="c$i" href="text/c$i.xhtml" media-type="application/xhtml+xml"/>"""
        }.joinToString("\n")
        val spineItems = chapters.mapIndexed { i, _ ->
            """<itemref idref="c$i"/>"""
        }.joinToString("\n")
        val navPoints = chapters.mapIndexed { i, (title, _) ->
            """<navPoint id="p$i"><navLabel><text>$title</text></navLabel><content src="text/c$i.xhtml"/></navPoint>"""
        }.joinToString("\n")

        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                <metadata>
                    <dc:title xmlns:dc="http://purl.org/dc/elements/1.1/">Technical Book</dc:title>
                    <dc:language xmlns:dc="http://purl.org/dc/elements/1.1/">en</dc:language>
                </metadata>
                <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    $manifestItems
                </manifest>
                <spine toc="ncx">
                    $spineItems
                </spine>
            </package>
        """.trimIndent()

        val ncx = """
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
                <navMap>
                    $navPoints
                </navMap>
            </ncx>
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
            chapters.forEachIndexed { i, (_, bodyHtml) ->
                val xhtml = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>C$i</title></head><body>$bodyHtml</body></html>"""
                put("OEBPS/text/c$i.xhtml", xhtml.toByteArray())
            }
        }
        file.writeBytes(bos.toByteArray())
    }

    @Test
    fun defaultRulesExcludeCodePreKbdSampAndPreserveMixedProse() {
        val epubFile = tmp.newFile("tech.epub")
        buildEpub(
            epubFile,
            listOf(
                "Chapter 1" to """
                    <h1>Getting Started</h1>
                    <p>Introductory paragraph.</p>
                    <div><pre><code>fun main() { println("hi") }</code></pre></div>
                    <pre><p>val x = 42</p></pre>
                    <p><code>onlyCode()</code></p>
                    <p>  <kbd>Ctrl+C</kbd>  </p>
                    <p><samp>Exit status 0</samp></p>
                    <p>Run <code>git status</code> to check changes.</p>
                    <p>Closing paragraph.</p>
                """.trimIndent(),
            ),
        )

        Epub.open(epubFile).use { book ->
            // Unfiltered verify() must report all 9 leaf blocks
            assertEquals(9, book.verify().blocks)
            assertEquals(9, book.blocks(ContentFilterRules.NONE).size)

            val extracted = book.extractBlocks(ContentFilterRules.DEFAULT)
            assertEquals(9, extracted.stats.totalBlocks)
            assertEquals(4, extracted.stats.retainedBlocks)
            assertEquals(5, extracted.stats.excludedBlocks)
            assertTrue(extracted.stats.excludedChars > 0)
            assertEquals(
                extracted.stats.totalChars,
                extracted.stats.retainedChars + extracted.stats.excludedChars,
            )

            // Original unfiltered leaf indices are preserved: 0, 1, 7, 8
            assertEquals(listOf(0, 1, 7, 8), extracted.blocks.map { it.index })
            assertEquals(
                listOf(
                    "Getting Started",
                    "Introductory paragraph.",
                    "Run git status to check changes.",
                    "Closing paragraph.",
                ),
                extracted.blocks.map { it.text },
            )

            // Chunks split cleanly at the index gap (0..1 and 7..8)
            val chunks = chunk(extracted.blocks)
            assertEquals(2, chunks.size)
            assertEquals(listOf(0, 1), chunks[0].blocks.map { it.index })
            assertEquals(listOf(7, 8), chunks[1].blocks.map { it.index })
        }
    }

    @Test
    fun footnotesTablesCustomTagsSelectorsAndRegexesExcludeExpectedBlocks() {
        val epubFile = tmp.newFile("nonfiction.epub")
        buildEpub(
            epubFile,
            listOf(
                "Chapter 1" to """
                    <p>Main prose one.</p>
                    <aside epub:type="footnote"><p>Footnote via epub:type.</p></aside>
                    <div role="doc-footnote"><p>Footnote via ARIA role.</p></div>
                    <p class="footnote">Footnote via class.</p>
                    <table><tr><th>Key</th><td>Value</td></tr></table>
                    <figure><figcaption>Diagram caption</figcaption></figure>
                    <div class="copyright"><p>All rights reserved 2026.</p></div>
                    <p>https://example.com/docs/reference</p>
                    <p>Main prose two.</p>
                """.trimIndent(),
            ),
        )

        val rules = ContentFilterRules(
            excludeCodeBlocks = true,
            excludeFootnotes = true,
            excludeTables = true,
            customExcludedTags = listOf("figcaption"),
            customIgnoreSelectors = listOf(".copyright"),
            customRegexPatterns = listOf("^https?://\\S+$"),
        )
        assertTrue(ContentFilterEvaluator.validate(rules).isValid)

        Epub.open(epubFile).use { book ->
            assertEquals(10, book.verify().blocks)
            val extracted = book.extractBlocks(rules)
            assertEquals(listOf("Main prose one.", "Main prose two."), extracted.blocks.map { it.text })
            assertEquals(listOf(0, 9), extracted.blocks.map { it.index })
            assertEquals(8, extracted.stats.excludedBlocks)

            val chunks = chunk(extracted.blocks)
            assertEquals(2, chunks.size)
            assertEquals(0, chunks[0].blocks.first().index)
            assertEquals(9, chunks[1].blocks.first().index)
        }
    }

    @Test
    fun validationRejectsMalformedSelectorsInvalidRegexAndEmptyMatchingRegex() {
        val invalidRules = ContentFilterRules(
            customExcludedTags = listOf("valid-tag", "bad tag!", "123invalid"),
            customIgnoreSelectors = listOf(".ok", "div[unclosed", "..bad"),
            customRegexPatterns = listOf("^https?://", "[unclosed", ".*", "a*", "^"),
        )

        val validation = ContentFilterEvaluator.validate(invalidRules)
        assertFalse(validation.isValid)
        assertEquals(listOf("bad tag!", "123invalid"), validation.invalidTags.map { it.rule })
        assertEquals(listOf("div[unclosed", "..bad"), validation.invalidSelectors.map { it.rule })
        assertEquals(listOf("[unclosed", ".*", "a*", "^"), validation.invalidRegexes.map { it.rule })

        // Lenient compilation skips invalid entries without crashing or excluding everything
        val evaluator = ContentFilterEvaluator.compile(invalidRules)
        val doc = Jsoup.parseBodyFragment("<p>Ordinary prose paragraph.</p>")
        assertFalse(evaluator.shouldExclude(doc.selectFirst("p")!!, "Ordinary prose paragraph."))
    }

    @Test
    fun filteredExportPreservesExcludedBlocksVerbatimInMonolingualAndBilingualModes() {
        val originalFile = tmp.newFile("filtered_export.epub")
        buildEpub(
            originalFile,
            listOf(
                "Chapter 1" to """
                    <h1>Guide</h1>
                    <p>First sentence.</p>
                    <div><pre><code>val answer = 42</code></pre></div>
                    <p><code>npm install</code></p>
                    <p>Final sentence.</p>
                """.trimIndent(),
            ),
        )

        val chunks = Epub.open(originalFile).use { book ->
            val extracted = book.extractBlocks(ContentFilterRules.DEFAULT)
            assertEquals(listOf(0, 1, 4), extracted.blocks.map { it.index })
            chunk(extracted.blocks)
        }
        assertEquals(2, chunks.size)

        val translations = chunks.map { c ->
            val translatedHtml = c.blocks.map { b -> "PT: ${b.text}" }
            ChunkTranslationInput(
                spineIndex = c.blocks.first().spineIndex,
                startBlockIndex = c.blocks.first().index,
                endBlockIndex = c.blocks.last().index,
                blockCount = c.blocks.size,
                translatedText = Prompt.encode(
                    c.copy(
                        blocks = c.blocks.mapIndexed { idx, block ->
                            block.copy(html = translatedHtml[idx], text = translatedHtml[idx])
                        },
                    ),
                ),
            )
        }

        // 1. Monolingual export
        val monoOut = tmp.newFile("mono_out.epub")
        val monoReport = EpubExporter.exportPtBrFromChunks(
            originalFile = originalFile,
            outputFile = monoOut,
            chunkTranslations = translations,
            mode = EpubExportMode.MONOLINGUAL,
        )
        assertTrue("Monolingual export should be valid: ${monoReport.issues}", monoReport.valid)
        Epub.open(monoOut).use { exported ->
            val blocks = exported.blocks(ContentFilterRules.NONE)
            assertEquals(5, blocks.size)
            assertEquals("PT: Guide", blocks[0].text)
            assertEquals("PT: First sentence.", blocks[1].text)
            assertEquals("val answer = 42", blocks[2].text)
            assertTrue(blocks[2].html.contains("<pre><code>val answer = 42</code></pre>"))
            assertEquals("npm install", blocks[3].text)
            assertTrue(blocks[3].html.contains("<code>npm install</code>"))
            assertEquals("PT: Final sentence.", blocks[4].text)
        }

        // 2. Bilingual export
        val biOut = tmp.newFile("bi_out.epub")
        val biReport = EpubExporter.exportPtBrFromChunks(
            originalFile = originalFile,
            outputFile = biOut,
            chunkTranslations = translations,
            mode = EpubExportMode.BILINGUAL,
        )
        assertTrue("Bilingual export should be valid: ${biReport.issues}", biReport.valid)
        Epub.open(biOut).use { exported ->
            val doc = Jsoup.parse(
                String(exported.readEntry("OEBPS/text/c0.xhtml")!!, Charsets.UTF_8),
                "",
                Parser.xmlParser(),
            )
            // 3 translated blocks -> 3 bilingual sibling blocks added; 2 excluded blocks untouched
            assertEquals(3, doc.select(".${Epub.BILINGUAL_CLASS}").size)
            val allBlocks = exported.blocks(ContentFilterRules.NONE)
            assertEquals(8, allBlocks.size)
            assertEquals(1, allBlocks.count { it.text == "val answer = 42" })
            assertEquals(1, allBlocks.count { it.text == "npm install" })
        }
    }

    @Test
    fun previewFilterStatsMatchesExtractBlocksStatsAcrossRuleSets() {
        val epubFile = tmp.newFile("preview_stats.epub")
        buildEpub(
            epubFile,
            listOf(
                "Chapter 1" to """
                    <h1>Chapter 1</h1>
                    <p>Regular paragraph one.</p>
                    <pre><code>fun demo() = 42</code></pre>
                    <aside epub:type="footnote"><p>Footnote text here.</p></aside>
                    <table><tr><td>Cell A</td><td>Cell B</td></tr></table>
                    <div class="copyright"><p>All rights reserved 2026.</p></div>
                    <p>Regular paragraph two.</p>
                """.trimIndent(),
            ),
        )

        val ruleSets = listOf(
            ContentFilterRules.NONE,
            ContentFilterRules.DEFAULT,
            ContentFilterRules(
                excludeCodeBlocks = true,
                excludeFootnotes = true,
                excludeTables = true,
                customIgnoreSelectors = listOf(".copyright"),
            ),
        )

        Epub.open(epubFile).use { epub ->
            for (rules in ruleSets) {
                assertEquals(
                    "previewFilterStats must match extractBlocks stats for $rules",
                    epub.extractBlocks(rules).stats,
                    epub.previewFilterStats(rules),
                )
            }
        }
    }

    @Test
    fun filterSessionMatchesEpubPreviewAndExtractAcrossRuleSetsAndParsesSpineOnce() {
        val epubFile = tmp.newFile("filter_session.epub")
        buildEpub(
            epubFile,
            listOf(
                "Chapter 1" to """
                    <h1>Chapter 1</h1>
                    <p>Regular paragraph one.</p>
                    <pre><code>fun demo() = 42</code></pre>
                    <aside epub:type="footnote"><p>Footnote text here.</p></aside>
                """.trimIndent(),
                "Chapter 2" to """
                    <table><tr><td>Cell A</td><td>Cell B</td></tr></table>
                    <div class="copyright"><p>All rights reserved 2026.</p></div>
                    <p>Regular paragraph two.</p>
                """.trimIndent(),
            ),
        )

        val ruleSets = listOf(
            ContentFilterRules.NONE,
            ContentFilterRules.DEFAULT,
            ContentFilterRules(
                excludeCodeBlocks = true,
                excludeFootnotes = true,
                excludeTables = true,
                customIgnoreSelectors = listOf(".copyright"),
            ),
        )

        var spineParses = 0
        Epub.spineParseHook = { spineParses++ }
        val session = try {
            Epub.open(epubFile).use { epub ->
                epub.buildFilterSession()
            }
        } finally {
            Epub.spineParseHook = null
        }

        // Exactly 2 spine documents parsed once during buildFilterSession()
        assertEquals(2, spineParses)

        // Evaluating multiple rule sets against the session performs zero additional parses
        Epub.spineParseHook = { spineParses++ }
        try {
            for (rules in ruleSets) {
                val expected = Epub.open(epubFile).use { it.extractBlocks(rules) }
                val expectedParseCount = spineParses
                val sessionPreview = session.previewFilterStats(rules)
                val sessionExtract = session.extractBlocks(rules)
                assertEquals("Session evaluation must not parse spine again", expectedParseCount, spineParses)
                assertEquals(expected.stats, sessionPreview)
                assertEquals(expected.stats, sessionExtract.stats)
                assertEquals(expected.blocks, sessionExtract.blocks)
            }
        } finally {
            Epub.spineParseHook = null
        }
    }
}
