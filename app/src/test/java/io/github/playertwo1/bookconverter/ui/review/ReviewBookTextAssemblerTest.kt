package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.TextExporter
import io.github.playertwo1.bookconverter.core.translate.chunk
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ReviewBookTextAssemblerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun buildFilteredEpub(file: File) {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                <metadata>
                    <dc:title xmlns:dc="http://purl.org/dc/elements/1.1/">Kotlin In Practice</dc:title>
                    <dc:language xmlns:dc="http://purl.org/dc/elements/1.1/">en</dc:language>
                </metadata>
                <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c0" href="text/c0.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine toc="ncx">
                    <itemref idref="c0"/>
                </spine>
            </package>
        """.trimIndent()
        val ncx = """
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
                <navMap>
                    <navPoint id="p0"><navLabel><text>Chapter One</text></navLabel><content src="text/c0.xhtml"/></navPoint>
                </navMap>
            </ncx>
        """.trimIndent()
        val chapter = """
            <html xmlns="http://www.w3.org/1999/xhtml">
                <head><title>C0</title></head>
                <body>
                    <h1>Introduction</h1>
                    <p>Before code.</p>
                    <div><pre><code>println("hello")</code></pre></div>
                    <p>After code.</p>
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
            put("OEBPS/text/c0.xhtml", chapter.toByteArray())
        }
        file.writeBytes(bos.toByteArray())
    }

    private fun extractDocxXml(docxBytes: ByteArray): String {
        ZipInputStream(ByteArrayInputStream(docxBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == "word/document.xml") {
                    return zis.readBytes().toString(Charsets.UTF_8)
                }
            }
        }
        error("word/document.xml not found in generated DOCX")
    }

    @Test
    fun assembleFullBookTextInterleavesCodeBlocksAndExcludesSentinelsWithLoadedOrEmptyReviewBlocks() {
        val epubFile = tmp.newFile("filtered.epub")
        buildFilteredEpub(epubFile)

        val coreChunks = Epub.open(epubFile).use { book ->
            chunk(book.extractBlocks(ContentFilterRules.DEFAULT).blocks)
        }
        val dbChunks = mutableListOf(
            TranslationChunk(
                id = 1L,
                jobId = 10L,
                chunkIndex = 0,
                spineIndex = Epub.METADATA_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "Kotlin In Practice",
                translatedText = "Kotlin na Prática",
                status = ChunkStatus.COMPLETED,
                updatedAt = 1L,
            ),
            TranslationChunk(
                id = 2L,
                jobId = 10L,
                chunkIndex = 1,
                spineIndex = Epub.TOC_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "Chapter One",
                translatedText = "Capítulo Um",
                status = ChunkStatus.COMPLETED,
                updatedAt = 1L,
            ),
        )
        coreChunks.forEachIndexed { idx, c ->
            dbChunks += TranslationChunk(
                id = (idx + 3).toLong(),
                jobId = 10L,
                chunkIndex = idx + 2,
                spineIndex = c.blocks.first().spineIndex,
                startBlockIndex = c.blocks.first().index,
                endBlockIndex = c.blocks.last().index,
                blockCount = c.blocks.size,
                sourceText = Prompt.encode(c),
                translatedText = EpubExporter.encodeEditedBlocks(c.blocks.map { "PT: ${it.text}" }),
                status = ChunkStatus.COMPLETED,
                updatedAt = 1L,
            )
        }

        val loadedBlocks = listOf(
            ReviewBlockItem(
                chunkId = 3L,
                chunkIndex = 2,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = 1,
                originalText = "Introduction",
                translatedText = "PT: Introduction",
                status = ChunkStatus.COMPLETED,
            ),
        )

        val expected = listOf(
            "PT: Introduction",
            "PT: Before code.",
            "println(\"hello\")",
            "PT: After code.",
        ).joinToString("\n\n")

        // Works both when review blocks are loaded and when they are empty
        assertEquals(expected, assembleFullBookText(epubFile, dbChunks, loadedBlocks))
        assertEquals(expected, assembleFullBookText(epubFile, dbChunks, emptyList()))

        val docxXml = extractDocxXml(TextExporter.toDocx(expected, "Kotlin na Prática"))
        assertTrue(docxXml.contains("PT: Before code."))
        assertTrue(docxXml.contains("println(&quot;hello&quot;)"))
        assertTrue(docxXml.contains("PT: After code."))
        assertFalse(docxXml.contains("Capítulo Um"))
    }

    @Test
    fun assembleFullBookTextFallsBackToChunksWithoutMetadataOrTocWhenSourceEpubMissingOrUnreadable() {
        val missingFile = File(tmp.root, "missing.epub")
        val corruptFile = tmp.newFile("corrupt.epub").apply { writeText("not a valid epub zip") }

        val chunks = listOf(
            TranslationChunk(
                id = 1L,
                jobId = 20L,
                chunkIndex = 0,
                spineIndex = Epub.METADATA_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "Original Book Title",
                translatedText = "Título do Livro",
                status = ChunkStatus.COMPLETED,
                updatedAt = 1L,
            ),
            TranslationChunk(
                id = 2L,
                jobId = 20L,
                chunkIndex = 1,
                spineIndex = Epub.TOC_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "Prologue",
                translatedText = "Prólogo",
                status = ChunkStatus.COMPLETED,
                updatedAt = 1L,
            ),
            TranslationChunk(
                id = 3L,
                jobId = 20L,
                chunkIndex = 2,
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                sourceText = EpubExporter.encodeEditedBlocks(listOf("First line.", "Second line.")),
                translatedText = EpubExporter.encodeEditedBlocks(listOf("Primeira linha.", "   ")),
                status = ChunkStatus.COMPLETED,
                updatedAt = 1L,
            ),
            TranslationChunk(
                id = 4L,
                jobId = 20L,
                chunkIndex = 3,
                spineIndex = 1,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                sourceText = "Untranslated chapter.",
                translatedText = null,
                status = ChunkStatus.PENDING,
                updatedAt = 1L,
            ),
        )

        val expected = listOf(
            "Primeira linha.",
            "Second line.",
            "Untranslated chapter.",
        ).joinToString("\n\n")

        assertEquals(expected, assembleFullBookText(missingFile, chunks, emptyList()))
        assertEquals(expected, assembleFullBookText(corruptFile, chunks, emptyList()))
        assertEquals(expected, assembleFullBookText(null, chunks, emptyList()))
    }

    @Test
    fun assembleFullBookTextFallsBackToLoadedBlocksExcludingSentinelsWhenEpubMissing() {
        val missingFile = File(tmp.root, "does-not-exist.epub")
        val loadedBlocks = listOf(
            ReviewBlockItem(
                chunkId = 1L,
                chunkIndex = 0,
                spineIndex = Epub.METADATA_SPINE_INDEX,
                blockInChunkIndex = 0,
                globalIndex = 1,
                originalText = "Meta Title",
                translatedText = "Título Meta",
                status = ChunkStatus.COMPLETED,
            ),
            ReviewBlockItem(
                chunkId = 2L,
                chunkIndex = 1,
                spineIndex = Epub.TOC_SPINE_INDEX,
                blockInChunkIndex = 0,
                globalIndex = 2,
                originalText = "TOC Entry",
                translatedText = "Entrada Sumário",
                status = ChunkStatus.COMPLETED,
            ),
            ReviewBlockItem(
                chunkId = 3L,
                chunkIndex = 2,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = 3,
                originalText = "Body original",
                translatedText = "Corpo traduzido",
                status = ChunkStatus.COMPLETED,
            ),
        )

        val result = assembleFullBookText(missingFile, emptyList(), loadedBlocks)
        assertEquals("Corpo traduzido", result)
    }

    @Test
    fun fallbackAssemblersStripInlineHtmlDecodeEntitiesAndHandleMarkupOnlyBlocks() {
        val missingFile = File(tmp.root, "missing-html.epub")
        val chunks = listOf(
            TranslationChunk(
                id = 10L,
                jobId = 30L,
                chunkIndex = 0,
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                sourceText = EpubExporter.encodeEditedBlocks(
                    listOf(
                        "Source <i>one</i> &amp; more",
                        "Fallback <b>source</b>",
                        "Untranslated <em>source</em><br/>line 2",
                    ),
                ),
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf(
                        "Texto <i>um</i> &amp; <a href=\"#ref\">mais</a>",
                        "<br/><span class=\"blank\"> </span>",
                        "   ",
                    ),
                ),
                status = ChunkStatus.COMPLETED,
                updatedAt = 1L,
            ),
        )

        val expectedFromChunks = listOf(
            "Texto um & mais",
            "Fallback source",
            "Untranslated source\nline 2",
        ).joinToString("\n\n")
        assertEquals(expectedFromChunks, assembleFullBookText(missingFile, chunks, emptyList()))

        val loadedBlocks = listOf(
            ReviewBlockItem(
                chunkId = 10L,
                chunkIndex = 0,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = 1,
                originalText = "Original <i>text</i>",
                translatedText = "Traduzido <em>com</em><br/>quebra &amp; entidade",
                status = ChunkStatus.COMPLETED,
            ),
            ReviewBlockItem(
                chunkId = 10L,
                chunkIndex = 0,
                spineIndex = 0,
                blockInChunkIndex = 1,
                globalIndex = 2,
                originalText = "<span></span>",
                translatedText = "<br/>",
                status = ChunkStatus.COMPLETED,
            ),
            ReviewBlockItem(
                chunkId = 10L,
                chunkIndex = 0,
                spineIndex = 0,
                blockInChunkIndex = 2,
                globalIndex = 3,
                originalText = "Mantém <span class=\"x\">fonte</span>",
                translatedText = "<span></span>",
                status = ChunkStatus.COMPLETED,
            ),
        )

        val expectedFromLoaded = listOf(
            "Traduzido com\nquebra & entidade",
            "Mantém fonte",
        ).joinToString("\n\n")
        assertEquals(expectedFromLoaded, assembleFullBookText(missingFile, emptyList(), loadedBlocks))

        val docxXml = extractDocxXml(TextExporter.toDocx(expectedFromLoaded, "Teste HTML"))
        assertFalse(docxXml.contains("&lt;em&gt;"))
        assertFalse(docxXml.contains("&lt;br"))
        assertTrue(docxXml.contains("quebra &amp; entidade"))
    }
}
