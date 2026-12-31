package io.github.playertwo1.bookconverter.core.epub

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class TextInputFormat {
    TXT,
    MARKDOWN,
}

data class PackagedTextMeta(
    val title: String?,
    val author: String?,
    val language: String?,
    val chapterCount: Int,
)

/**
 * Pure-Kotlin EPUB 3 packager that converts UTF-8 plain text and Markdown streams
 * into valid EPUB 3 archives with bounded chapters and a matching `nav.xhtml` TOC.
 */
object TextEpubPackager {
    const val MAX_EXTRACTED_BYTES: Long = PdfEpubPackager.MAX_EXTRACTED_BYTES
    const val DEFAULT_MAX_CHAPTER_CHARS: Int = 30_000
    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private const val MAX_CONTROL_CHAR_RATIO = 0.02
    private val BCP47_LANGUAGE_REGEX = Regex("^[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8})*$")
    private val BLANK_LINE_SPLIT_REGEX = Regex("\\n[ \\t]*\\n+")

    private data class ChapterContent(
        val title: String,
        val bodyHtml: String,
    )

    /**
     * Reads [input] up to [maxBytes], validates strict UTF-8 and rejects binary content
     * (NUL bytes or excessive control characters). Returns the normalized UTF-8 text.
     */
    fun readValidatedUtf8(
        input: InputStream,
        maxBytes: Long = MAX_EXTRACTED_BYTES,
    ): String {
        val rawBytes = readBoundedBytes(input, maxBytes)
        if (rawBytes.isEmpty()) {
            throw EpubException("Arquivo de texto vazio: nenhum conteúdo extraível")
        }
        return decodeAndValidateUtf8(rawBytes)
    }

    /**
     * Validates a file as UTF-8 text without NUL bytes or excessive control characters,
     * respecting [maxBytes]. Throws [EpubException] on binary, invalid UTF-8, empty, or oversized input.
     */
    fun validateUtf8TextFile(
        file: File,
        maxBytes: Long = MAX_EXTRACTED_BYTES,
    ) {
        if (file.length() == 0L) {
            throw EpubException("Arquivo de texto vazio: nenhum conteúdo extraível")
        }
        if (file.length() > maxBytes) {
            throw EpubException("Arquivo de texto grande demais (limite de 20 MiB)")
        }
        file.inputStream().buffered().use { readValidatedUtf8(it, maxBytes) }
    }

    /**
     * Packages a UTF-8 plain text or Markdown stream into a valid EPUB 3 file at [output].
     */
    fun write(
        input: InputStream,
        output: File,
        format: TextInputFormat,
        fallbackTitle: String,
        fallbackAuthor: String? = null,
        fallbackLanguage: String? = null,
        maxChapterChars: Int = DEFAULT_MAX_CHAPTER_CHARS,
    ): PackagedTextMeta {
        require(maxChapterChars > 0) { "maxChapterChars deve ser positivo" }
        require(output.name.endsWith(".epub", ignoreCase = true)) { "O destino precisa terminar em .epub" }

        val rawText = readValidatedUtf8(input, MAX_EXTRACTED_BYTES)
        val normalized = normalizeText(rawText)
        if (normalized.isBlank()) {
            throw EpubException("Arquivo de texto vazio: nenhum conteúdo extraível")
        }

        val cleanFallbackTitle = sanitizeXml10(fallbackTitle).trim().ifEmpty { "Livro" }
        val (meta, chapters) = when (format) {
            TextInputFormat.TXT -> buildPlainTextBook(normalized, cleanFallbackTitle, fallbackAuthor, fallbackLanguage, maxChapterChars)
            TextInputFormat.MARKDOWN -> buildMarkdownBook(normalized, cleanFallbackTitle, fallbackAuthor, fallbackLanguage, maxChapterChars)
        }

        writeEpubArchive(
            output = output,
            bookTitle = meta.title ?: cleanFallbackTitle,
            author = meta.author,
            language = meta.language,
            chapters = chapters,
        )
        return meta
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw EpubException("Arquivo de texto grande demais (limite de 20 MiB)")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun decodeAndValidateUtf8(bytes: ByteArray): String {
        if (hasBinaryBytes(bytes)) {
            throw EpubException(UNSUPPORTED_FORMAT_MESSAGE)
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw EpubException(UNSUPPORTED_FORMAT_MESSAGE)
        }
    }

    private fun hasBinaryBytes(bytes: ByteArray): Boolean {
        var controlCount = 0
        for (b in bytes) {
            val unsigned = b.toInt() and 0xFF
            if (unsigned == 0) return true
            if (isDisallowedControlByte(unsigned)) {
                controlCount++
            }
        }
        return controlCount.toDouble() / bytes.size > MAX_CONTROL_CHAR_RATIO
    }

    private fun isDisallowedControlByte(unsigned: Int): Boolean {
        if (unsigned == 0x7F) return true
        if (unsigned >= 0x20) return false
        return unsigned != 0x09 && unsigned != 0x0A && unsigned != 0x0D
    }

    private fun normalizeText(text: String): String {
        val withoutBom = if (text.startsWith('\uFEFF')) text.substring(1) else text
        return withoutBom.replace("\r\n", "\n").replace('\r', '\n')
    }

    private fun buildPlainTextBook(
        normalized: String,
        fallbackTitle: String,
        fallbackAuthor: String?,
        fallbackLanguage: String?,
        maxChapterChars: Int,
    ): Pair<PackagedTextMeta, List<ChapterContent>> {
        val paragraphs = normalized
            .split(BLANK_LINE_SPLIT_REGEX)
            .map { sanitizeXml10(it).replace('\n', ' ').trim() }
            .filter { it.isNotEmpty() }
        if (paragraphs.isEmpty()) {
            throw EpubException("Arquivo de texto vazio: nenhum conteúdo extraível")
        }

        val groups = partitionParagraphs(paragraphs, maxChapterChars)
        val chapters = groups.mapIndexed { idx, group ->
            val chapterTitle = if (groups.size == 1) fallbackTitle else "Parte ${idx + 1}"
            val body = buildString {
                append("<h1>").append(escape(chapterTitle)).append("</h1>")
                for (paragraph in group) {
                    append("<p>").append(escape(paragraph)).append("</p>")
                }
            }
            ChapterContent(title = chapterTitle, bodyHtml = body)
        }

        val meta = PackagedTextMeta(
            title = fallbackTitle,
            author = cleanOptional(fallbackAuthor),
            language = cleanOptional(fallbackLanguage),
            chapterCount = chapters.size,
        )
        return meta to chapters
    }

    private fun partitionParagraphs(paragraphs: List<String>, maxChapterChars: Int): List<List<String>> {
        val groups = mutableListOf<MutableList<String>>()
        var current = mutableListOf<String>()
        var currentChars = 0
        for (p in paragraphs) {
            if (current.isNotEmpty() && currentChars + p.length > maxChapterChars) {
                groups.add(current)
                current = mutableListOf()
                currentChars = 0
            }
            current.add(p)
            currentChars += p.length
        }
        if (current.isNotEmpty()) {
            groups.add(current)
        }
        return groups
    }

    private fun buildMarkdownBook(
        normalized: String,
        fallbackTitle: String,
        fallbackAuthor: String?,
        fallbackLanguage: String?,
        maxChapterChars: Int,
    ): Pair<PackagedTextMeta, List<ChapterContent>> {
        val doc = MarkdownToXhtmlConverter.parse(normalized)
        if (doc.blocks.isEmpty()) {
            throw EpubException("Arquivo Markdown vazio: nenhum conteúdo extraível")
        }

        val firstH1 = doc.blocks.firstOrNull { it.headingLevel == 1 && !it.headingText.isNullOrBlank() }?.headingText
        val resolvedTitle = cleanOptional(doc.metadata.title) ?: cleanOptional(firstH1) ?: fallbackTitle
        val resolvedAuthor = cleanOptional(doc.metadata.author) ?: cleanOptional(fallbackAuthor)
        val resolvedLanguage = cleanOptional(doc.metadata.language) ?: cleanOptional(fallbackLanguage)

        val chapters = partitionMarkdownBlocks(doc.blocks, resolvedTitle, maxChapterChars)
        val meta = PackagedTextMeta(
            title = resolvedTitle,
            author = resolvedAuthor,
            language = resolvedLanguage,
            chapterCount = chapters.size,
        )
        return meta to chapters
    }

    private fun partitionMarkdownBlocks(
        blocks: List<MarkdownBlock>,
        bookTitle: String,
        maxChapterChars: Int,
    ): List<ChapterContent> {
        val chapters = mutableListOf<ChapterContent>()
        val currentHtml = StringBuilder()
        var currentChars = 0
        var currentTitle: String? = null

        fun flush() {
            if (currentHtml.isEmpty()) return
            val index = chapters.size + 1
            val title = currentTitle?.takeIf { it.isNotBlank() }
                ?: if (index == 1 && chapters.isEmpty()) bookTitle else "Seção $index"
            chapters.add(ChapterContent(title = title, bodyHtml = currentHtml.toString()))
            currentHtml.setLength(0)
            currentChars = 0
            currentTitle = null
        }

        for (block in blocks) {
            val startsNewHeading = block.headingLevel == 1 && currentHtml.isNotEmpty()
            val exceedsBudget = currentHtml.isNotEmpty() && currentChars + block.plainLength > maxChapterChars
            if (startsNewHeading || exceedsBudget) {
                flush()
            }
            if (currentTitle == null && !block.headingText.isNullOrBlank()) {
                currentTitle = block.headingText
            }
            currentHtml.append(block.html)
            currentChars += block.plainLength
        }
        flush()
        return chapters
    }

    private fun writeEpubArchive(
        output: File,
        bookTitle: String,
        author: String?,
        language: String?,
        chapters: List<ChapterContent>,
    ) {
        val id = "urn:uuid:${UUID.randomUUID()}"
        val modified = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()
        val resolvedLanguage = resolveOpfLanguage(language)
        val opf = buildOpf(id, bookTitle, author, resolvedLanguage, modified, chapters.size)
        val nav = buildNav(chapters)

        output.parentFile?.let { parent ->
            require(parent.exists() || parent.mkdirs()) { "Não foi possível criar a pasta de saída" }
        }
        runCatching {
            ZipOutputStream(FileOutputStream(output).buffered()).use { zip ->
                putStored(zip, "mimetype", "application/epub+zip".toByteArray(Charsets.US_ASCII))
                put(zip, "META-INF/container.xml", CONTAINER_XML.toByteArray(Charsets.UTF_8))
                put(zip, "OEBPS/content.opf", opf.toByteArray(Charsets.UTF_8))
                put(zip, "OEBPS/nav.xhtml", nav.toByteArray(Charsets.UTF_8))
                put(zip, "OEBPS/styles/book.css", BOOK_CSS.toByteArray(Charsets.UTF_8))
                chapters.forEachIndexed { idx, chapter ->
                    val xhtml = buildChapterXhtml(chapter)
                    put(zip, "OEBPS/text/chapter-${idx + 1}.xhtml", xhtml.toByteArray(Charsets.UTF_8))
                }
            }
        }.onFailure {
            output.delete()
        }.getOrThrow()
    }

    private fun buildOpf(
        id: String,
        title: String,
        author: String?,
        language: String,
        modified: String,
        chapterCount: Int,
    ): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<package xmlns=\"http://www.idpf.org/2007/opf\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" version=\"3.0\" unique-identifier=\"book-id\">")
        append("<metadata>")
        append("<dc:identifier id=\"book-id\">").append(escape(id)).append("</dc:identifier>")
        append("<dc:title>").append(escape(title)).append("</dc:title>")
        if (!author.isNullOrBlank()) {
            append("<dc:creator>").append(escape(author)).append("</dc:creator>")
        }
        append("<dc:language>").append(escape(language)).append("</dc:language>")
        append("<meta property=\"dcterms:modified\">").append(modified).append("</meta>")
        append("</metadata><manifest>")
        append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>")
        append("<item id=\"css\" href=\"styles/book.css\" media-type=\"text/css\"/>")
        repeat(chapterCount) { idx ->
            append("<item id=\"chapter-").append(idx + 1)
                .append("\" href=\"text/chapter-").append(idx + 1)
                .append(".xhtml\" media-type=\"application/xhtml+xml\"/>")
        }
        append("</manifest><spine>")
        repeat(chapterCount) { idx ->
            append("<itemref idref=\"chapter-").append(idx + 1).append("\"/>")
        }
        append("</spine></package>")
    }

    private fun buildNav(chapters: List<ChapterContent>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\">")
        append("<head><title>Sumário</title><link rel=\"stylesheet\" href=\"styles/book.css\"/></head>")
        append("<body><nav epub:type=\"toc\" id=\"toc\"><h1>Sumário</h1><ol>")
        chapters.forEachIndexed { idx, chapter ->
            append("<li><a href=\"text/chapter-").append(idx + 1).append(".xhtml\">")
                .append(escape(chapter.title)).append("</a></li>")
        }
        append("</ol></nav></body></html>")
    }

    private fun buildChapterXhtml(chapter: ChapterContent): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<html xmlns=\"http://www.w3.org/1999/xhtml\">")
        append("<head><title>").append(escape(chapter.title)).append("</title>")
        append("<link rel=\"stylesheet\" href=\"../styles/book.css\"/></head>")
        append("<body>").append(chapter.bodyHtml).append("</body></html>")
    }

    private fun resolveOpfLanguage(language: String?): String {
        val clean = cleanOptional(language) ?: return "und"
        return if (BCP47_LANGUAGE_REGEX.matches(clean)) clean else "und"
    }

    private fun cleanOptional(value: String?): String? = value?.let { sanitizeXml10(it).trim() }?.takeIf { it.isNotEmpty() }

    private fun put(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun putStored(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = size
            crc = CRC32().apply { update(bytes) }.value
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun escape(value: String): String = escapeXml(sanitizeXml10(value))

    private const val UNSUPPORTED_FORMAT_MESSAGE =
        "Formato não suportado: o app lê EPUB, MOBI, AZW3, TXT e Markdown"

    private const val CONTAINER_XML =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" version=\"1.0\">" +
            "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles>" +
            "</container>"

    private const val BOOK_CSS =
        "body{font-family:serif;line-height:1.55;margin:5%;}" +
            "h1,h2,h3,h4,h5,h6{line-height:1.25;}" +
            "pre{background:#f4f4f4;padding:0.75em;overflow-x:auto;white-space:pre-wrap;}" +
            "code{font-family:monospace;}" +
            "blockquote{border-left:3px solid #ccc;margin-left:0;padding-left:1em;}" +
            "table{border-collapse:collapse;width:100%;}" +
            "th,td{border:1px solid #ccc;padding:0.35em 0.5em;text-align:left;}"
}
