package io.github.playertwo1.bookconverter.core.epub

import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.chunk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookTextAssemblerTest {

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
                    <dc:title xmlns:dc="http://purl.org/dc/elements/1.1/">Technical Guide</dc:title>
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
                val xhtml = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C$i</title></head><body>$bodyHtml</body></html>"""
                put("OEBPS/text/c$i.xhtml", xhtml.toByteArray())
            }
        }
        file.writeBytes(bos.toByteArray())
    }

    @Test
    fun assembleFromEpubInterleavesTranslatedProseAndVerbatimCodeBlocksAcrossChapters() {
        val epubFile = tmp.newFile("tech_guide.epub")
        buildEpub(
            epubFile,
            listOf(
                "Chapter 1" to """
                    <h1>Getting Started</h1>
                    <p>Introductory paragraph.</p>
                    <div><pre><code>fun main() { println("hi") }</code></pre></div>
                    <p><code>npm install</code></p>
                    <p>Closing paragraph.</p>
                """.trimIndent(),
                "Chapter 2" to """
                    <h1>Next Steps</h1>
                    <pre><p>val x = 42</p></pre>
                    <p>Final note.</p>
                """.trimIndent(),
            ),
        )
        val originalBytes = epubFile.readBytes()

        val chunks = Epub.open(epubFile).use { book ->
            val extracted = book.extractBlocks(ContentFilterRules.DEFAULT)
            chunk(extracted.blocks)
        }
        val translations = chunks.map { c ->
            ChunkTranslationInput(
                spineIndex = c.blocks.first().spineIndex,
                startBlockIndex = c.blocks.first().index,
                endBlockIndex = c.blocks.last().index,
                blockCount = c.blocks.size,
                translatedText = Prompt.encode(
                    c.copy(
                        blocks = c.blocks.map { block ->
                            val pt = "PT: ${block.text}"
                            block.copy(html = pt, text = pt)
                        },
                    ),
                ),
            )
        }

        val assembled = BookTextAssembler.assembleFromEpub(epubFile, translations)

        assertEquals(
            listOf(
                "PT: Getting Started",
                "PT: Introductory paragraph.",
                "fun main() { println(\"hi\") }",
                "npm install",
                "PT: Closing paragraph.",
                "PT: Next Steps",
                "val x = 42",
                "PT: Final note.",
            ).joinToString("\n\n"),
            assembled,
        )
        assertArrayEquals("Source EPUB must not be modified on disk", originalBytes, epubFile.readBytes())
    }

    @Test
    fun assembleFromEpubRetainsCustomFilteredBlocksVerbatim() {
        val epubFile = tmp.newFile("custom_filter.epub")
        buildEpub(
            epubFile,
            listOf(
                "Chapter 1" to """
                    <p>Main prose one.</p>
                    <div class="copyright"><p>All rights reserved 2026.</p></div>
                    <p>https://example.com/docs/reference</p>
                    <p>Main prose two.</p>
                """.trimIndent(),
            ),
        )
        val customRules = ContentFilterRules(
            excludeCodeBlocks = true,
            customIgnoreSelectors = listOf(".copyright"),
            customRegexPatterns = listOf("^https?://\\S+$"),
        )
        val chunks = Epub.open(epubFile).use { book ->
            chunk(book.extractBlocks(customRules).blocks)
        }
        val translations = chunks.map { c ->
            ChunkTranslationInput(
                spineIndex = c.blocks.first().spineIndex,
                startBlockIndex = c.blocks.first().index,
                endBlockIndex = c.blocks.last().index,
                blockCount = c.blocks.size,
                translatedText = Prompt.encode(
                    c.copy(
                        blocks = c.blocks.map { block ->
                            val pt = "PT: ${block.text}"
                            block.copy(html = pt, text = pt)
                        },
                    ),
                ),
            )
        }

        val assembled = BookTextAssembler.assembleFromEpub(epubFile, translations)

        assertEquals(
            listOf(
                "PT: Main prose one.",
                "All rights reserved 2026.",
                "https://example.com/docs/reference",
                "PT: Main prose two.",
            ).joinToString("\n\n"),
            assembled,
        )
    }

    @Test
    fun assembleFromEpubFallsBackToSourceTextForUntranslatedBlankAndMalformedChunksAndExcludesSentinels() {
        val epubFile = tmp.newFile("partial.epub")
        buildEpub(
            epubFile,
            listOf(
                "Chapter 1" to """
                    <p>First paragraph.</p>
                    <p>Second paragraph.</p>
                    <p>Third paragraph.</p>
                    <p>Fourth paragraph.</p>
                """.trimIndent(),
            ),
        )

        val translations = listOf(
            ChunkTranslationInput(
                spineIndex = Epub.METADATA_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                translatedText = "Guia Técnico",
            ),
            ChunkTranslationInput(
                spineIndex = Epub.TOC_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                translatedText = "Capítulo 1",
            ),
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                translatedText = EpubExporter.encodeEditedBlocks(listOf("Primeiro parágrafo.", "   ")),
            ),
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 2,
                endBlockIndex = 2,
                blockCount = 1,
                translatedText = null,
            ),
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 3,
                endBlockIndex = 4,
                blockCount = 2,
                translatedText = "malformed without markers",
            ),
        )

        val assembled = BookTextAssembler.assembleFromEpub(epubFile, translations)

        assertEquals(
            listOf(
                "Primeiro parágrafo.",
                "Second paragraph.",
                "Third paragraph.",
                "Fourth paragraph.",
            ).joinToString("\n\n"),
            assembled,
        )
        assertFalse(assembled.contains("Guia Técnico"))
        assertFalse(assembled.contains("Capítulo 1"))
    }

    @Test
    fun htmlToPlainTextStripsInlineTagsDecodesEntitiesAndPreservesLineBreaks() {
        assertEquals(
            "Texto simples sem marcação.",
            BookTextAssembler.htmlToPlainText("  Texto simples sem marcação.  "),
        )
        assertEquals(
            "Ele disse: “olá & bem-vindo” — em itálico e link.",
            BookTextAssembler.htmlToPlainText(
                "Ele disse: &ldquo;olá &amp; bem-vindo&rdquo; &mdash; em <i>itálico</i> e <a href=\"#n1\"><span class=\"ref\">link</span></a>.",
            ),
        )
        assertEquals(
            "Primeira linha\nSegunda linha com ênfase\nTerceira linha",
            BookTextAssembler.htmlToPlainText(
                "Primeira linha<br/>  Segunda   linha com <em>ênfase</em><br>Terceira&nbsp;&nbsp;linha",
            ),
        )
        assertEquals("", BookTextAssembler.htmlToPlainText("<br/>"))
        assertEquals("", BookTextAssembler.htmlToPlainText("<span class=\"empty\">  &nbsp; </span>"))
    }

    @Test
    fun assembleFromEpubStripsInlineHtmlInTranslationsAndPreservesCodeBlocksWithAngleBrackets() {
        val epubFile = tmp.newFile("inline_html.epub")
        buildEpub(
            epubFile,
            listOf(
                "Chapter 1" to """
                    <p>Hello <i>world</i> &amp; friends.</p>
                    <div><pre><code>if (a &lt; b &amp;&amp; c &gt; d) { run() }</code></pre></div>
                    <p>Line one<br/>Line two.</p>
                    <p>Markup only fallback.</p>
                """.trimIndent(),
            ),
        )

        val translations = listOf(
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Olá <em>mundo</em> &amp; <span class=\"hi\">amigos</span>."),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 2,
                endBlockIndex = 3,
                blockCount = 2,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Linha um<br/>Linha dois.", "<span class=\"empty\"></span><br/>"),
                ),
            ),
        )

        val assembled = BookTextAssembler.assembleFromEpub(epubFile, translations)

        assertEquals(
            listOf(
                "Olá mundo & amigos.",
                "if (a < b && c > d) { run() }",
                "Linha um\nLinha dois.",
                "Markup only fallback.",
            ).joinToString("\n\n"),
            assembled,
        )
    }
}
