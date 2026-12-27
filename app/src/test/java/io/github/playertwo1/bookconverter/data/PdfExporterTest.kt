package io.github.playertwo1.bookconverter.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PdfExporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun withTempPdfWritesFileRunsBlockAndDeletesOnSuccess() {
        val exportsDir = File(tmp.root, "nested/exports")
        assertFalse(exportsDir.exists())

        var capturedFile: File? = null
        var capturedContent: String? = null

        val result = PdfExporter.withTempPdf(
            exportsDir = exportsDir,
            text = "Texto traduzido",
            title = "Livro Teste",
            writer = { text, out, title ->
                out.write("$title|$text".toByteArray(Charsets.UTF_8))
            },
        ) { file ->
            capturedFile = file
            assertTrue("Temp PDF should exist inside block", file.exists())
            assertTrue("Temp PDF should be created in exportsDir", file.parentFile == exportsDir)
            assertTrue("Temp PDF should match expected prefix/suffix", file.name.startsWith("tmp_drive_") && file.name.endsWith(".pdf"))
            capturedContent = file.readText(Charsets.UTF_8)
            "ok"
        }

        assertEquals("ok", result)
        assertEquals("Livro Teste|Texto traduzido", capturedContent)
        assertNotNull(capturedFile)
        assertFalse("Temp PDF must be deleted after success", capturedFile!!.exists())
    }

    @Test
    fun withTempPdfDeletesTempFileWhenWriterThrows() {
        val exportsDir = File(tmp.root, "writer-fail")
        try {
            PdfExporter.withTempPdf(
                exportsDir = exportsDir,
                text = "Texto",
                title = null,
                writer = { _, out, _ ->
                    out.write("partial".toByteArray())
                    throw IOException("write boom")
                },
            ) {
                error("block should not run when writer fails")
            }
        } catch (e: IOException) {
            assertEquals("write boom", e.message)
        }

        val remaining = exportsDir.listFiles().orEmpty()
        assertTrue("No temp PDF files should remain after writer failure: ${remaining.toList()}", remaining.isEmpty())
    }

    @Test
    fun withTempPdfDeletesTempFileWhenBlockThrows() {
        val exportsDir = File(tmp.root, "block-fail")
        var capturedFile: File? = null

        try {
            PdfExporter.withTempPdf(
                exportsDir = exportsDir,
                text = "Texto",
                title = "Título",
                writer = { text, out, _ -> out.write(text.toByteArray()) },
            ) { file ->
                capturedFile = file
                assertTrue(file.exists())
                throw IllegalStateException("upload boom")
            }
        } catch (e: IllegalStateException) {
            assertEquals("upload boom", e.message)
        }

        assertNotNull(capturedFile)
        assertFalse("Temp PDF must be deleted when block fails", capturedFile!!.exists())
    }

    @Test
    fun splitTextIntoParagraphChunksSplitsParagraphsAndCapsOversizedParagraphsAtWordBoundaries() {
        val multiPara = "Primeiro parágrafo.\n\nSegundo parágrafo.\r\nTerceiro parágrafo."
        assertEquals(
            listOf("Primeiro parágrafo.", "", "Segundo parágrafo.", "Terceiro parágrafo."),
            PdfExporter.splitTextIntoParagraphChunks(multiPara, maxChunkChars = 100),
        )

        val longParagraph = "palavra ".repeat(40).trim()
        val chunks = PdfExporter.splitTextIntoParagraphChunks(longParagraph, maxChunkChars = 50)
        assertTrue("Oversized paragraph must be split into multiple chunks", chunks.size > 1)
        assertTrue("Every chunk must respect maxChunkChars", chunks.all { it.length <= 50 })
        assertEquals(longParagraph, chunks.joinToString(" "))

        val unbrokenToken = "a".repeat(120)
        val hardChunks = PdfExporter.splitTextIntoParagraphChunks(unbrokenToken, maxChunkChars = 50)
        assertEquals(listOf("a".repeat(50), "a".repeat(50), "a".repeat(20)), hardChunks)
    }

    @Test
    fun paginateTextSplitsParagraphsAcrossPagesAndNeverBuildsSingleLayoutForWholeInput() {
        val laidOutChunks = mutableListOf<String>()
        val startedPages = mutableListOf<Int>()
        val drawnSlices = mutableListOf<Triple<Int, Int, Int>>() // (pageNumber, startLine, endLine)
        var currentPage = 0

        val text = (1..4).joinToString("\n") { "Parágrafo $it" }
        val pageCount = PdfExporter.paginateText(
            text = text,
            titleHeight = 20f,
            hasTitle = true,
            maxPages = null,
            layoutFactory = { chunk ->
                laidOutChunks.add(chunk)
                // 30 lines of 20pt each = 600pt per paragraph (> half an A4 usable height of 746pt)
                FakeChunkLayout(lineCount = 30, lineHeight = 20)
            },
            pageSink = object : PdfExporter.PdfPageSink {
                override fun startPage(pageNumber: Int, drawTitle: Boolean) {
                    currentPage = pageNumber
                    startedPages.add(pageNumber)
                }

                override fun drawSlice(layout: PdfExporter.ChunkLayout, startLine: Int, endLine: Int, topY: Float) {
                    drawnSlices.add(Triple(currentPage, startLine, endLine))
                }

                override fun finishPage() = Unit
            },
        )

        assertEquals(4, laidOutChunks.size)
        assertTrue("Multi-paragraph input must span multiple pages", pageCount >= 3)
        assertEquals((1..pageCount).toList(), startedPages)
        val totalRenderedLines = drawnSlices.sumOf { (_, start, end) -> end - start }
        assertEquals(4 * 30, totalRenderedLines)
    }

    @Test
    fun paginateTextAbortsBeforeCreatingPageAboveMaxPages() {
        val startedPages = mutableListOf<Int>()
        val text = (1..5).joinToString("\n") { "Parágrafo $it" }
        var caught: IOException? = null

        try {
            PdfExporter.paginateText(
                text = text,
                titleHeight = 0f,
                hasTitle = false,
                maxPages = 2,
                layoutFactory = { FakeChunkLayout(lineCount = 40, lineHeight = 20) },
                pageSink = object : PdfExporter.PdfPageSink {
                    override fun startPage(pageNumber: Int, drawTitle: Boolean) {
                        startedPages.add(pageNumber)
                    }

                    override fun drawSlice(layout: PdfExporter.ChunkLayout, startLine: Int, endLine: Int, topY: Float) = Unit

                    override fun finishPage() = Unit
                },
            )
        } catch (e: IOException) {
            caught = e
        }

        assertNotNull("Expected IOException when exceeding maxPages", caught)
        assertTrue(caught!!.message.orEmpty().contains("2"))
        assertEquals(listOf(1, 2), startedPages)
    }

    private class FakeChunkLayout(
        override val lineCount: Int,
        private val lineHeight: Int,
    ) : PdfExporter.ChunkLayout {
        override fun lineTop(line: Int): Int = line * lineHeight
        override fun lineBottom(line: Int): Int = (line + 1) * lineHeight
    }
}
