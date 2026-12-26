package io.github.playertwo1.bookconverter.data

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Native Android PDF exporter for translated text and quick translations.
 * Uses [PdfDocument] and [StaticLayout] for clean multi-page pagination
 * with zero external dependencies.
 */
object PdfExporter {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 48f
    private const val TITLE_SIZE_PT = 16f
    private const val BODY_SIZE_PT = 11f
    private const val TITLE_BOTTOM_SPACING = 16f
    private const val LINE_SPACING_MULTIPLIER = 1.15f
    internal const val MAX_PARAGRAPH_CHUNK_CHARS = 4_000

    /**
     * Converts the given [text] into PDF bytes formatted as A4 pages (595 x 842 pt).
     *
     * @param text The body text to format and export into PDF.
     * @param title Optional title rendered in bold 16pt at the top of the first page.
     * @return The raw PDF bytes.
     */
    fun toPdfBytes(text: String, title: String? = null): ByteArray {
        val outputStream = ByteArrayOutputStream()
        writeTo(text, outputStream, title)
        return outputStream.toByteArray()
    }

    /**
     * Writes [text] (with optional [title]) into a temporary PDF file under [exportsDir],
     * invokes [block] with that file, and guarantees deletion of the temporary file in `finally`.
     */
    inline fun <T> withTempPdf(
        exportsDir: File,
        text: String,
        title: String? = null,
        noinline writer: (String, OutputStream, String?) -> Unit = { body, out, docTitle ->
            writeTo(body, out, docTitle)
        },
        block: (File) -> T,
    ): T {
        exportsDir.mkdirs()
        val tempOut = File.createTempFile("tmp_drive_", ".pdf", exportsDir)
        return try {
            tempOut.outputStream().use { outStream ->
                writer(text, outStream, title)
            }
            block(tempOut)
        } finally {
            tempOut.delete()
        }
    }

    /**
     * Streams the given [text] as an A4 PDF (595 x 842 pt) directly into [outputStream].
     *
     * @param text The body text to format and export into PDF.
     * @param outputStream Destination stream to receive the PDF bytes.
     * @param title Optional title rendered in bold 16pt at the top of the first page.
     * @param maxPages Optional maximum page count. When exceeded, aborts before creating page
     * `maxPages + 1` and throws [IOException] without writing to [outputStream].
     */
    fun writeTo(
        text: String,
        outputStream: OutputStream,
        title: String? = null,
        maxPages: Int? = null,
    ) {
        val document = PdfDocument()

        try {
            val contentWidth = (PAGE_WIDTH - 2 * MARGIN).toInt().coerceAtLeast(1)

            val titlePaint = TextPaint().apply {
                isAntiAlias = true
                color = Color.BLACK
                textSize = TITLE_SIZE_PT
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }

            val bodyPaint = TextPaint().apply {
                isAntiAlias = true
                color = Color.BLACK
                textSize = BODY_SIZE_PT
                typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
            }

            val titleLayout = if (!title.isNullOrBlank()) {
                StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, contentWidth)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false)
                    .build()
            } else {
                null
            }

            val sink = AndroidPdfPageSink(
                document = document,
                contentWidth = contentWidth,
                titleLayout = titleLayout,
            )

            paginateText(
                text = text,
                titleHeight = titleLayout?.height?.toFloat() ?: 0f,
                hasTitle = titleLayout != null,
                maxPages = maxPages,
                layoutFactory = { chunk ->
                    AndroidChunkLayout(
                        StaticLayout.Builder.obtain(chunk, 0, chunk.length, bodyPaint, contentWidth)
                            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                            .setLineSpacing(0f, LINE_SPACING_MULTIPLIER)
                            .setIncludePad(false)
                            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
                            .build(),
                    )
                },
                pageSink = sink,
            )

            document.writeTo(outputStream)
        } finally {
            document.close()
        }
    }

    /**
     * Splits [text] into paragraph chunks (preserving blank lines) and caps any oversized single
     * paragraph at [maxChunkChars] on word or surrogate-safe character boundaries.
     */
    internal fun splitTextIntoParagraphChunks(
        text: String,
        maxChunkChars: Int = MAX_PARAGRAPH_CHUNK_CHARS,
    ): List<String> {
        require(maxChunkChars > 0) { "maxChunkChars must be positive" }
        if (text.isEmpty()) return emptyList()

        val chunks = ArrayList<String>()
        val normalized = if (text.indexOf('\r') >= 0) {
            text.replace("\r\n", "\n").replace('\r', '\n')
        } else {
            text
        }
        val paragraphs = normalized.split('\n')
        for (paragraph in paragraphs) {
            if (paragraph.length <= maxChunkChars) {
                chunks.add(paragraph)
            } else {
                splitOversizedParagraph(paragraph, maxChunkChars, chunks)
            }
        }
        return chunks
    }

    private fun splitOversizedParagraph(
        paragraph: String,
        maxChunkChars: Int,
        out: MutableList<String>,
    ) {
        var start = 0
        val length = paragraph.length
        while (start < length) {
            val remaining = length - start
            if (remaining <= maxChunkChars) {
                out.add(paragraph.substring(start, length))
                break
            }
            val hardEnd = adjustSurrogateBoundary(paragraph, start, start + maxChunkChars)
            val breakAt = findWordBreak(paragraph, start, hardEnd)
            if (breakAt > start) {
                out.add(paragraph.substring(start, breakAt).trimEnd())
                start = breakAt
                while (start < length && paragraph[start].isWhitespace()) {
                    start++
                }
            } else {
                out.add(paragraph.substring(start, hardEnd))
                start = hardEnd
            }
        }
    }

    private fun findWordBreak(text: String, start: Int, hardEnd: Int): Int {
        var idx = hardEnd
        while (idx > start) {
            if (text[idx - 1].isWhitespace()) {
                return idx
            }
            idx--
        }
        return -1
    }

    private fun adjustSurrogateBoundary(text: String, start: Int, end: Int): Int = if (end > start + 1 && Character.isHighSurrogate(text[end - 1])) {
        end - 1
    } else {
        end
    }

    internal interface ChunkLayout {
        val lineCount: Int
        fun lineTop(line: Int): Int
        fun lineBottom(line: Int): Int
    }

    internal interface PdfPageSink {
        fun startPage(pageNumber: Int, drawTitle: Boolean)
        fun drawSlice(layout: ChunkLayout, startLine: Int, endLine: Int, topY: Float)
        fun finishPage()
    }

    internal fun paginateText(
        text: String,
        titleHeight: Float,
        hasTitle: Boolean,
        maxPages: Int?,
        layoutFactory: (String) -> ChunkLayout,
        pageSink: PdfPageSink,
        maxChunkChars: Int = MAX_PARAGRAPH_CHUNK_CHARS,
    ): Int {
        val pageBottom = PAGE_HEIGHT - MARGIN
        var pageNumber = 0
        var pageOpen = false
        var cursorY = MARGIN

        fun ensureNewPage() {
            if (pageOpen) {
                pageSink.finishPage()
                pageOpen = false
            }
            val nextPageNumber = pageNumber + 1
            if (maxPages != null && nextPageNumber > maxPages) {
                throw IOException("PDF ultrapassa o limite de $maxPages páginas")
            }
            pageNumber = nextPageNumber
            val drawTitle = pageNumber == 1 && hasTitle
            pageSink.startPage(pageNumber, drawTitle)
            pageOpen = true
            cursorY = if (drawTitle) {
                MARGIN + titleHeight + TITLE_BOTTOM_SPACING
            } else {
                MARGIN
            }
        }

        if (text.isEmpty()) {
            ensureNewPage()
            pageSink.finishPage()
            return pageNumber
        }

        val chunks = splitTextIntoParagraphChunks(text, maxChunkChars)
        for (chunk in chunks) {
            val layout = layoutFactory(chunk)
            val totalLines = layout.lineCount
            var currentLine = 0

            while (currentLine < totalLines) {
                if (!pageOpen) {
                    ensureNewPage()
                }
                val remainingHeight = pageBottom - cursorY
                val firstLineTop = layout.lineTop(currentLine)
                var endLine = currentLine

                while (endLine < totalLines) {
                    val sliceHeight = (layout.lineBottom(endLine) - firstLineTop).toFloat()
                    if (sliceHeight > remainingHeight) {
                        break
                    }
                    endLine++
                }

                if (endLine == currentLine) {
                    if (cursorY > MARGIN) {
                        ensureNewPage()
                        continue
                    }
                    // Guarantee forward progress on an empty page even if a single line is taller than usable height.
                    endLine = currentLine + 1
                }

                val sliceHeight = (layout.lineBottom(endLine - 1) - firstLineTop).toFloat()
                pageSink.drawSlice(layout, currentLine, endLine, cursorY)
                cursorY += sliceHeight
                currentLine = endLine
            }
        }

        if (pageOpen) {
            pageSink.finishPage()
        }
        return pageNumber
    }

    private class AndroidChunkLayout(val staticLayout: StaticLayout) : ChunkLayout {
        override val lineCount: Int get() = staticLayout.lineCount
        override fun lineTop(line: Int): Int = staticLayout.getLineTop(line)
        override fun lineBottom(line: Int): Int = staticLayout.getLineBottom(line)
    }

    private class AndroidPdfPageSink(
        private val document: PdfDocument,
        private val contentWidth: Int,
        private val titleLayout: StaticLayout?,
    ) : PdfPageSink {
        private var currentPage: PdfDocument.Page? = null

        override fun startPage(pageNumber: Int, drawTitle: Boolean) {
            val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            val page = document.startPage(pageInfo)
            val canvas: Canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            if (drawTitle && titleLayout != null) {
                canvas.save()
                canvas.translate(MARGIN, MARGIN)
                titleLayout.draw(canvas)
                canvas.restore()
            }
            currentPage = page
        }

        override fun drawSlice(layout: ChunkLayout, startLine: Int, endLine: Int, topY: Float) {
            val page = checkNotNull(currentPage) { "No active PDF page" }
            val staticLayout = (layout as AndroidChunkLayout).staticLayout
            val clipTop = staticLayout.getLineTop(startLine)
            val clipBottom = staticLayout.getLineBottom(endLine - 1)
            val canvas = page.canvas

            canvas.save()
            canvas.clipRect(MARGIN, topY, MARGIN + contentWidth, topY + (clipBottom - clipTop))
            canvas.translate(MARGIN, topY - clipTop)
            staticLayout.draw(canvas)
            canvas.restore()
        }

        override fun finishPage() {
            currentPage?.let { page ->
                document.finishPage(page)
                currentPage = null
            }
        }
    }
}
