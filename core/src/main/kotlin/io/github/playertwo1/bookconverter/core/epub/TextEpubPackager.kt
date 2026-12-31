package io.github.playertwo1.bookconverter.core.epub

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class TextInputFormat { TXT, MD }

data class TextPackagedMeta(
    val title: String?,
    val author: String?,
    val language: String?,
)

/**
 * Pure-Kotlin EPUB 3 packager for UTF-8 plain text (.txt) and Markdown (.md / .markdown) files.
 * Follows the same EPUB 3 structure as [PdfEpubPackager] so imported books work with
 * [Epub.open], [ContentFilterRules], background translation, and bilingual export.
 */
object TextEpubPackager {
    const val MAX_TEXT_BYTES = 20L * 1024 * 1024
    private const val CHAPTER_CHAR_LIMIT = 40_000
    private const val MAX_CONTROL_CHAR_RATIO = 0.01

    private val ATX_HEADING = Regex("""^(#{1,6})\s+(.+?)\s*#*\s*$""")
    private val UNORDERED_ITEM = Regex("""^\s*[-*+]\s+(.+)$""")
    private val ORDERED_ITEM = Regex("""^\s*\d+[.)]\s+(.+)$""")
    private val HORIZONTAL_RULE = Regex("""^\s*([-*_])(?:\s*\1){2,}\s*$""")
    private val FENCE_START = Regex("""^\s*(`{3,}|~{3,})""")
    private val TABLE_SEPARATOR = Regex("""^\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)+\|?$""")
    private val INLINE_TOKEN = Regex(
        """`([^`]+)`|\[([^\]]+)]\(([^)\s]+)\)|\*\*([^*]+)\*\*|__([^_]+)__|\*([^*]+)\*|_([^_]+)_""",
    )

    private data class ChapterDoc(
        val title: String,
        val bodyHtml: String,
    )

    /**
     * Quick heuristic on a leading byte sample to reject binary files (NUL bytes, invalid UTF-8,
     * or excessive non-whitespace control characters).
     */
    fun isLikelyUtf8Text(sample: ByteArray): Boolean {
        if (sample.isEmpty()) return false
        if (sample.any { it == 0.toByte() }) return false
        // Trim up to 3 trailing bytes if the fixed-size sample cut through a multi-byte UTF-8 sequence.
        val validLength = trimIncompleteTrailingUtf8(sample)
        if (validLength <= 0) return false
        val decoded = decodeUtf8Strict(sample, validLength) ?: return false
        var controlCount = 0
        for (ch in decoded) {
            if (isNonWhitespaceControlChar(ch)) {
                controlCount++
            }
        }
        return controlCount == 0 || controlCount.toDouble() / decoded.length <= MAX_CONTROL_CHAR_RATIO
    }

    private fun isNonWhitespaceControlChar(ch: Char): Boolean {
        val isWhitespaceControl = ch == '\t' || ch == '\n' || ch == '\r'
        return ch.code < 0x20 && !isWhitespaceControl
    }

    fun write(
        source: File,
        output: File,
        format: TextInputFormat,
        fallbackTitle: String,
    ): TextPackagedMeta {
        require(output.name.endsWith(".epub", ignoreCase = true)) { "O destino precisa terminar em .epub" }
        val decoded = readValidatedUtf8(source)
        val normalized = decoded
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        val (frontmatterMeta, bodyText) = if (format == TextInputFormat.MD) {
            extractYamlFrontmatter(normalized)
        } else {
            TextPackagedMeta(null, null, null) to normalized
        }

        val cleanFallbackTitle = sanitizeXml10(fallbackTitle).trim().ifEmpty { "Documento" }
        val chapters = when (format) {
            TextInputFormat.TXT -> buildPlainTextChapters(bodyText, cleanFallbackTitle)
            TextInputFormat.MD -> buildMarkdownChapters(bodyText, cleanFallbackTitle)
        }
        if (chapters.isEmpty()) {
            throw EpubException("Arquivo de texto vazio ou sem conteúdo legível")
        }

        val resolvedTitle = frontmatterMeta.title?.let { sanitizeXml10(it).trim() }?.takeIf { it.isNotEmpty() }
            ?: (if (format == TextInputFormat.MD) chapters.firstOrNull()?.title?.takeIf { it != cleanFallbackTitle } else null)
            ?: cleanFallbackTitle
        val resolvedAuthor = frontmatterMeta.author?.let { sanitizeXml10(it).trim() }?.takeIf { it.isNotEmpty() }
        val resolvedLanguage = frontmatterMeta.language?.let { sanitizeXml10(it).trim() }?.takeIf { it.isNotEmpty() } ?: "und"

        writeEpubArchive(
            output = output,
            title = resolvedTitle,
            author = resolvedAuthor,
            language = resolvedLanguage,
            chapters = chapters,
        )
        return TextPackagedMeta(
            title = resolvedTitle,
            author = resolvedAuthor,
            language = resolvedLanguage.takeIf { it != "und" },
        )
    }

    private fun readValidatedUtf8(source: File): String {
        val fileSize = source.length()
        val sizeError = when {
            fileSize <= 0L -> "Arquivo de texto vazio ou sem conteúdo legível"
            fileSize > MAX_TEXT_BYTES -> "Arquivo de texto grande demais (limite de 20 MiB)"
            else -> null
        }
        if (sizeError != null) throw EpubException(sizeError)
        val rawBytes = source.readBytes()
        val decoded = if (rawBytes.any { it == 0.toByte() }) null else decodeUtf8Strict(rawBytes, rawBytes.size)
        return decoded ?: throw EpubException(
            if (rawBytes.any { it == 0.toByte() }) {
                "Arquivo binário não suportado: importe texto UTF-8 válido"
            } else {
                "Arquivo não está em UTF-8 válido"
            },
        )
    }

    private fun trimIncompleteTrailingUtf8(bytes: ByteArray): Int {
        if (decodeUtf8Strict(bytes, bytes.size) != null) return bytes.size
        var end = bytes.size
        val minEnd = maxOf(0, bytes.size - 3)
        var scanning = true
        while (end > minEnd && scanning) {
            val last = bytes[end - 1].toInt() and 0xFF
            when {
                last < 0x80 -> scanning = false
                last and 0xC0 == 0xC0 -> {
                    end--
                    scanning = false
                }
                else -> end--
            }
        }
        return end
    }

    private fun decodeUtf8Strict(bytes: ByteArray, length: Int): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, 0, length))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun extractYamlFrontmatter(text: String): Pair<TextPackagedMeta, String> {
        val lines = text.split('\n')
        if (lines.isEmpty() || lines[0].trim() != "---") {
            return TextPackagedMeta(null, null, null) to text
        }
        var closingIdx = -1
        for (i in 1 until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed == "---" || trimmed == "...") {
                closingIdx = i
                break
            }
        }
        if (closingIdx < 0) {
            return TextPackagedMeta(null, null, null) to text
        }
        var title: String? = null
        var author: String? = null
        var language: String? = null
        for (i in 1 until closingIdx) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                val rawVal = line.substring(colon + 1).trim().trim('"', '\'').trim()
                if (rawVal.isNotEmpty()) {
                    when (key) {
                        "title" -> title = rawVal
                        "author" -> author = rawVal
                        "lang", "language" -> language = rawVal
                    }
                }
            }
        }
        val body = lines.subList(closingIdx + 1, lines.size).joinToString("\n")
        return TextPackagedMeta(title = title, author = author, language = language) to body
    }

    private fun buildPlainTextChapters(text: String, fallbackTitle: String): List<ChapterDoc> {
        val paragraphs = text.split(Regex("\\n{2,}"))
            .map { sanitizeXml10(it).trim() }
            .filter { it.isNotEmpty() }
        if (paragraphs.isEmpty()) return emptyList()

        val groups = mutableListOf<MutableList<String>>()
        var current = mutableListOf<String>()
        var currentChars = 0
        for (p in paragraphs) {
            if (current.isNotEmpty() && currentChars + p.length > CHAPTER_CHAR_LIMIT) {
                groups += current
                current = mutableListOf()
                currentChars = 0
            }
            current += p
            currentChars += p.length
        }
        if (current.isNotEmpty()) groups += current

        return groups.mapIndexed { idx, paras ->
            val chapterTitle = if (groups.size == 1) fallbackTitle else "Parte ${idx + 1}"
            val html = buildString {
                append("<h1>").append(escape(chapterTitle)).append("</h1>")
                for (p in paras) {
                    append("<p>").append(escape(p.replace('\n', ' '))).append("</p>")
                }
            }
            ChapterDoc(title = chapterTitle, bodyHtml = html)
        }
    }

    private fun buildMarkdownChapters(text: String, fallbackTitle: String): List<ChapterDoc> {
        val sections = splitMarkdownSections(text.split('\n'))
        if (sections.isEmpty()) return emptyList()
        return sections.mapIndexedNotNull { idx, (secTitle, secLines) ->
            val bodyHtml = renderMarkdownToXhtml(secLines)
            if (bodyHtml.isBlank()) {
                null
            } else {
                val title = secTitle?.takeIf { it.isNotEmpty() }
                    ?: if (sections.size == 1) fallbackTitle else "Seção ${idx + 1}"
                ChapterDoc(title = title, bodyHtml = bodyHtml)
            }
        }
    }

    private fun splitMarkdownSections(lines: List<String>): List<Pair<String?, List<String>>> {
        val sections = mutableListOf<Pair<String?, List<String>>>()
        var currentTitle: String? = null
        var currentLines = mutableListOf<String>()
        var fenceChar = ' '
        var fenceLen = 0

        for (line in lines) {
            val fenceMatch = FENCE_START.find(line)
            if (fenceMatch != null) {
                val marker = fenceMatch.groupValues[1]
                if (fenceLen == 0) {
                    fenceChar = marker[0]
                    fenceLen = marker.length
                } else if (marker[0] == fenceChar && marker.length >= fenceLen && line.trim().all { it == fenceChar }) {
                    fenceLen = 0
                }
                currentLines += line
            } else {
                val h1Title = if (fenceLen == 0) extractH1Title(line) else null
                if (h1Title != null && currentLines.any { it.isNotBlank() }) {
                    sections += currentTitle to currentLines
                    currentTitle = h1Title
                    currentLines = mutableListOf(line)
                } else {
                    if (h1Title != null && currentTitle == null) currentTitle = h1Title
                    currentLines += line
                }
            }
        }
        if (currentLines.any { it.isNotBlank() }) {
            sections += currentTitle to currentLines
        }
        return sections
    }

    private fun extractH1Title(line: String): String? {
        val heading = ATX_HEADING.matchEntire(line) ?: return null
        return if (heading.groupValues[1].length == 1) sanitizeXml10(heading.groupValues[2]).trim() else null
    }

    private fun renderMarkdownToXhtml(lines: List<String>): String {
        val sb = StringBuilder()
        var i = 0
        while (i < lines.size) {
            i = consumeMarkdownBlock(lines, i, sb)
        }
        return sb.toString()
    }

    private fun consumeMarkdownBlock(lines: List<String>, start: Int, sb: StringBuilder): Int {
        val line = lines[start]
        val fenceMatch = FENCE_START.find(line)
        val heading = ATX_HEADING.matchEntire(line)
        return when {
            line.isBlank() -> start + 1
            fenceMatch != null -> consumeFencedCode(lines, start, fenceMatch.groupValues[1], sb)
            heading != null -> {
                val level = heading.groupValues[1].length.coerceIn(1, 6)
                sb.append("<h").append(level).append(">")
                    .append(renderInlineMarkdown(heading.groupValues[2]))
                    .append("</h").append(level).append(">")
                start + 1
            }
            HORIZONTAL_RULE.matches(line) -> {
                sb.append("<hr/>")
                start + 1
            }
            isTableStart(lines, start) -> consumeTable(lines, start, sb)
            line.trimStart().startsWith(">") -> consumeBlockquote(lines, start, sb)
            UNORDERED_ITEM.matches(line) -> consumeList(lines, start, UNORDERED_ITEM, "ul", sb)
            ORDERED_ITEM.matches(line) -> consumeList(lines, start, ORDERED_ITEM, "ol", sb)
            else -> consumeParagraph(lines, start, sb)
        }
    }

    private fun consumeFencedCode(lines: List<String>, start: Int, marker: String, sb: StringBuilder): Int {
        val fenceChar = marker[0]
        val fenceLen = marker.length
        val codeLines = mutableListOf<String>()
        var i = start + 1
        while (i < lines.size) {
            val endTrimmed = lines[i].trim()
            if (endTrimmed.length >= fenceLen && endTrimmed.all { it == fenceChar }) {
                i++
                break
            }
            codeLines += lines[i]
            i++
        }
        sb.append("<pre><code>").append(escape(codeLines.joinToString("\n"))).append("</code></pre>")
        return i
    }

    private fun isTableStart(lines: List<String>, index: Int): Boolean = lines[index].contains('|') && index + 1 < lines.size && TABLE_SEPARATOR.matches(lines[index + 1].trim())

    private fun consumeTable(lines: List<String>, start: Int, sb: StringBuilder): Int {
        val headerCells = splitTableRow(lines[start])
        var i = start + 2
        val bodyRows = mutableListOf<List<String>>()
        while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
            bodyRows += splitTableRow(lines[i])
            i++
        }
        sb.append("<table><thead><tr>")
        for (cell in headerCells) {
            sb.append("<th>").append(renderInlineMarkdown(cell)).append("</th>")
        }
        sb.append("</tr></thead>")
        if (bodyRows.isNotEmpty()) {
            sb.append("<tbody>")
            for (row in bodyRows) {
                sb.append("<tr>")
                for (c in headerCells.indices) {
                    sb.append("<td>").append(renderInlineMarkdown(row.getOrElse(c) { "" })).append("</td>")
                }
                sb.append("</tr>")
            }
            sb.append("</tbody>")
        }
        sb.append("</table>")
        return i
    }

    private fun consumeBlockquote(lines: List<String>, start: Int, sb: StringBuilder): Int {
        val quoteLines = mutableListOf<String>()
        var i = start
        while (i < lines.size && lines[i].trimStart().startsWith(">")) {
            quoteLines += lines[i].trimStart().removePrefix(">").trimStart()
            i++
        }
        val quoteText = quoteLines.joinToString(" ").trim()
        if (quoteText.isNotEmpty()) {
            sb.append("<blockquote><p>").append(renderInlineMarkdown(quoteText)).append("</p></blockquote>")
        }
        return i
    }

    private fun consumeList(lines: List<String>, start: Int, pattern: Regex, tag: String, sb: StringBuilder): Int {
        sb.append('<').append(tag).append('>')
        var i = start
        while (i < lines.size) {
            val match = pattern.matchEntire(lines[i]) ?: break
            sb.append("<li>").append(renderInlineMarkdown(match.groupValues[1])).append("</li>")
            i++
        }
        sb.append("</").append(tag).append('>')
        return i
    }

    private fun consumeParagraph(lines: List<String>, start: Int, sb: StringBuilder): Int {
        val paraLines = mutableListOf<String>()
        var i = start
        while (i < lines.size && lines[i].isNotBlank() && !isBlockStart(lines, i)) {
            paraLines += lines[i].trim()
            i++
        }
        val paraText = paraLines.joinToString(" ").trim()
        if (paraText.isNotEmpty()) {
            sb.append("<p>").append(renderInlineMarkdown(paraText)).append("</p>")
        }
        return i
    }

    private fun isBlockStart(lines: List<String>, index: Int): Boolean {
        val line = lines[index]
        return FENCE_START.find(line) != null ||
            ATX_HEADING.matches(line) ||
            HORIZONTAL_RULE.matches(line) ||
            line.trimStart().startsWith(">") ||
            UNORDERED_ITEM.matches(line) ||
            ORDERED_ITEM.matches(line) ||
            (line.contains('|') && index + 1 < lines.size && TABLE_SEPARATOR.matches(lines[index + 1].trim()))
    }

    private fun splitTableRow(line: String): List<String> = line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    private fun renderInlineMarkdown(raw: String): String {
        val clean = sanitizeXml10(raw)
        val out = StringBuilder()
        var cursor = 0
        for (match in INLINE_TOKEN.findAll(clean)) {
            if (match.range.first > cursor) {
                out.append(escapeXml(clean.substring(cursor, match.range.first)))
            }
            when {
                match.groups[1] != null -> {
                    out.append("<code>").append(escapeXml(match.groupValues[1])).append("</code>")
                }
                match.groups[2] != null && match.groups[3] != null -> {
                    val label = escapeXml(match.groupValues[2])
                    val url = match.groupValues[3].trim()
                    if (isSafeHref(url)) {
                        out.append("<a href=\"").append(escapeXml(url)).append("\">").append(label).append("</a>")
                    } else {
                        out.append(label)
                    }
                }
                match.groups[4] != null || match.groups[5] != null -> {
                    val boldText = match.groups[4]?.value ?: match.groupValues[5]
                    out.append("<strong>").append(escapeXml(boldText)).append("</strong>")
                }
                match.groups[6] != null || match.groups[7] != null -> {
                    val emText = match.groups[6]?.value ?: match.groupValues[7]
                    out.append("<em>").append(escapeXml(emText)).append("</em>")
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < clean.length) {
            out.append(escapeXml(clean.substring(cursor)))
        }
        return out.toString()
    }

    private fun isSafeHref(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.startsWith("https://") ||
            lower.startsWith("http://") ||
            lower.startsWith("mailto:")
    }

    private fun writeEpubArchive(
        output: File,
        title: String,
        author: String?,
        language: String,
        chapters: List<ChapterDoc>,
    ) {
        val id = "urn:uuid:${UUID.randomUUID()}"
        val now = Instant.now().toString().substringBefore('.') + "Z"
        val manifest = buildString {
            append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>")
            append("<item id=\"css\" href=\"styles/book.css\" media-type=\"text/css\"/>")
            chapters.indices.forEach { idx ->
                append("<item id=\"chapter-").append(idx + 1).append("\" href=\"text/chapter-")
                    .append(idx + 1).append(".xhtml\" media-type=\"application/xhtml+xml\"/>")
            }
        }
        val nav = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>Sumário</title><link rel=\"stylesheet\" href=\"styles/book.css\"/></head><body><nav epub:type=\"toc\" id=\"toc\"><h1>Sumário</h1><ol>")
            chapters.forEachIndexed { idx, ch ->
                append("<li><a href=\"text/chapter-").append(idx + 1).append(".xhtml\">")
                    .append(escape(ch.title)).append("</a></li>")
            }
            append("</ol></nav></body></html>")
        }
        val opf = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?><package xmlns=\"http://www.idpf.org/2007/opf\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" version=\"3.0\" unique-identifier=\"book-id\"><metadata><dc:identifier id=\"book-id\">")
            append(escape(id)).append("</dc:identifier><dc:title>").append(escape(title)).append("</dc:title>")
            if (author != null) {
                append("<dc:creator>").append(escape(author)).append("</dc:creator>")
            }
            append("<dc:language>").append(escape(language)).append("</dc:language>")
            append("<meta property=\"dcterms:modified\">").append(now).append("</meta></metadata><manifest>")
                .append(manifest).append("</manifest><spine>")
            chapters.indices.forEach { idx ->
                append("<itemref idref=\"chapter-").append(idx + 1).append("\"/>")
            }
            append("</spine></package>")
        }

        output.parentFile?.let { parent ->
            require(parent.exists() || parent.mkdirs()) { "Não foi possível criar a pasta de saída" }
        }
        try {
            ZipOutputStream(FileOutputStream(output)).use { zip ->
                putStored(zip, "mimetype", "application/epub+zip".toByteArray(Charsets.US_ASCII))
                put(
                    zip,
                    "META-INF/container.xml",
                    """<?xml version="1.0" encoding="UTF-8"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(Charsets.UTF_8),
                )
                put(zip, "OEBPS/content.opf", opf.toByteArray(Charsets.UTF_8))
                put(zip, "OEBPS/nav.xhtml", nav.toByteArray(Charsets.UTF_8))
                put(
                    zip,
                    "OEBPS/styles/book.css",
                    "body{font-family:serif;line-height:1.55;margin:5%;}h1{font-size:1.35em;}pre{white-space:pre-wrap;font-family:monospace;padding:0.75em;background:#f4f4f4;}code{font-family:monospace;}blockquote{border-left:3px solid #999;margin-left:0;padding-left:1em;}table{border-collapse:collapse;width:100%;}th,td{border:1px solid #ccc;padding:0.4em;text-align:left;}".toByteArray(Charsets.UTF_8),
                )
                chapters.forEachIndexed { idx, ch ->
                    val xhtml = buildString {
                        append("<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>")
                        append(escape(ch.title))
                        append("</title><link rel=\"stylesheet\" href=\"../styles/book.css\"/></head><body>")
                        append(ch.bodyHtml)
                        append("</body></html>")
                    }
                    put(zip, "OEBPS/text/chapter-${idx + 1}.xhtml", xhtml.toByteArray(Charsets.UTF_8))
                }
            }
        } catch (error: java.io.IOException) {
            output.delete()
            throw error
        } catch (error: IllegalArgumentException) {
            output.delete()
            throw error
        }
    }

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
}
