package io.github.playertwo1.bookconverter.core.epub

internal data class MarkdownMetadata(
    val title: String? = null,
    val author: String? = null,
    val language: String? = null,
)

internal data class MarkdownBlock(
    val html: String,
    val plainLength: Int,
    val headingLevel: Int? = null,
    val headingText: String? = null,
)

internal data class MarkdownDocument(
    val metadata: MarkdownMetadata,
    val blocks: List<MarkdownBlock>,
)

/**
 * Pure-Kotlin Markdown-to-XHTML converter targeting EPUB 3 / XHTML 1.1 compliance.
 * Produces well-formed XML blocks with `<pre><code>` for fenced code blocks so
 * [Epub] and [ContentFilterRules.DEFAULT] keep code untranslated while prose,
 * headings, lists, blockquotes, and table cells remain translatable.
 */
internal object MarkdownToXhtmlConverter {
    private val ATX_HEADING_REGEX = Regex("^ {0,3}(#{1,6})(?:[ \\t]+(.*?))?[ \\t]*#*[ \\t]*$")
    private val FENCE_OPEN_REGEX = Regex("^ {0,3}(`{3,}|~{3,})[ \\t]*([^`~]*?)[ \\t]*$")
    private val HR_REGEX = Regex("^ {0,3}(?:(\\*[ \\t]*){3,}|(-[ \\t]*){3,}|(_[ \\t]*){3,})$")
    private val UNORDERED_ITEM_REGEX = Regex("^ {0,3}[-*+][ \\t]+(.*)$")
    private val ORDERED_ITEM_REGEX = Regex("^ {0,3}\\d{1,9}[.)][ \\t]+(.*)$")
    private val BLOCKQUOTE_REGEX = Regex("^ {0,3}> ?(.*)$")
    private val TABLE_SEP_CELL_REGEX = Regex("^:?-{3,}:?$")
    private val YAML_KEY_VALUE_REGEX = Regex("^([A-Za-z0-9_-]+)[ \\t]*:[ \\t]*(.*)$")
    private val YAML_LIST_ITEM_REGEX = Regex("^[ \\t]+-[ \\t]+(.*)$")
    private val SAFE_LANG_CLASS_REGEX = Regex("^[A-Za-z0-9_+-]+$")
    private val SAFE_URL_SCHEME_REGEX = Regex("^(?:https?://|mailto:)[^\\s<>\"']+$", RegexOption.IGNORE_CASE)

    fun parse(normalizedMarkdown: String): MarkdownDocument {
        val lines = normalizedMarkdown.split('\n')
        val (metadata, startLine) = extractFrontmatter(lines)
        val blocks = parseBlocks(lines, startLine)
        return MarkdownDocument(metadata = metadata, blocks = blocks)
    }

    private fun extractFrontmatter(lines: List<String>): Pair<MarkdownMetadata, Int> {
        if (lines.isEmpty() || lines[0].trim() != "---") {
            return MarkdownMetadata() to 0
        }
        val closeIndex = findFrontmatterEnd(lines) ?: return MarkdownMetadata() to 0
        val fields = parseYamlFields(lines.subList(1, closeIndex)) ?: return MarkdownMetadata() to 0
        val metadata = MarkdownMetadata(
            title = fields["title"],
            author = fields["author"] ?: fields["authors"],
            language = fields["language"] ?: fields["lang"],
        )
        return metadata to (closeIndex + 1)
    }

    private fun findFrontmatterEnd(lines: List<String>): Int? {
        for (i in 1 until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed == "---" || trimmed == "...") {
                return if (i > 1) i else null
            }
        }
        return null
    }

    private fun parseYamlFields(frontmatterLines: List<String>): Map<String, String>? {
        val values = LinkedHashMap<String, String>()
        var currentKey: String? = null
        for (line in frontmatterLines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                // ignore blank lines and comments
            } else {
                val listMatch = YAML_LIST_ITEM_REGEX.matchEntire(line)
                if (listMatch != null && currentKey != null) {
                    val item = unquoteYaml(listMatch.groupValues[1])
                    if (item.isNotEmpty() && currentKey !in values) {
                        values[currentKey] = item
                    }
                } else {
                    val kvMatch = YAML_KEY_VALUE_REGEX.matchEntire(line) ?: return null
                    val key = kvMatch.groupValues[1].lowercase()
                    val rawValue = unquoteYaml(kvMatch.groupValues[2])
                    currentKey = key
                    if (rawValue.isNotEmpty()) {
                        values[key] = rawValue
                    }
                }
            }
        }
        return values
    }

    private fun unquoteYaml(raw: String): String {
        val trimmed = raw.trim()
        if (isWrappedInMatchingQuotes(trimmed)) {
            return sanitizeXml10(trimmed.substring(1, trimmed.length - 1)).trim()
        }
        return sanitizeXml10(trimmed).trim()
    }

    private fun isWrappedInMatchingQuotes(trimmed: String): Boolean {
        if (trimmed.length < 2) return false
        val first = trimmed.first()
        val last = trimmed.last()
        return (first == '"' && last == '"') || (first == '\'' && last == '\'')
    }

    private fun parseBlocks(lines: List<String>, startIndex: Int): List<MarkdownBlock> {
        val blocks = mutableListOf<MarkdownBlock>()
        var i = startIndex
        while (i < lines.size) {
            val (block, next) = parseNextBlock(lines, i)
            if (block != null) {
                blocks.add(block)
            }
            i = next
        }
        return blocks
    }

    private fun parseNextBlock(lines: List<String>, i: Int): Pair<MarkdownBlock?, Int> {
        val line = lines[i]
        val fenceMatch = FENCE_OPEN_REGEX.matchEntire(line)
        val headingMatch = ATX_HEADING_REGEX.matchEntire(line)
        return when {
            line.isBlank() -> null to (i + 1)
            fenceMatch != null -> parseFencedCode(lines, i, fenceMatch)
            headingMatch != null -> buildHeadingBlock(headingMatch) to (i + 1)
            HR_REGEX.matches(line) -> MarkdownBlock(html = "<hr/>", plainLength = 1) to (i + 1)
            else -> parseStructuredOrParagraphBlock(lines, i, line)
        }
    }

    private fun parseStructuredOrParagraphBlock(lines: List<String>, i: Int, line: String): Pair<MarkdownBlock, Int> = when {
        isTableStart(lines, i) -> parseTable(lines, i)
        BLOCKQUOTE_REGEX.matches(line) -> parseBlockquote(lines, i)
        UNORDERED_ITEM_REGEX.matches(line) -> parseList(lines, i, ordered = false)
        ORDERED_ITEM_REGEX.matches(line) -> parseList(lines, i, ordered = true)
        else -> parseParagraph(lines, i)
    }

    private fun parseFencedCode(
        lines: List<String>,
        start: Int,
        openMatch: MatchResult,
    ): Pair<MarkdownBlock, Int> {
        val fence = openMatch.groupValues[1]
        val fenceChar = fence[0]
        val fenceLen = fence.length
        val infoLang = openMatch.groupValues[2].trim().substringBefore(' ')
        val codeLines = mutableListOf<String>()
        var i = start + 1
        while (i < lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.length >= fenceLen && trimmed.all { it == fenceChar }) {
                i++
                break
            }
            codeLines.add(lines[i])
            i++
        }
        val rawCode = codeLines.joinToString("\n")
        val escapedCode = escape(rawCode)
        val classAttr = if (infoLang.isNotEmpty() && SAFE_LANG_CLASS_REGEX.matches(infoLang)) {
            " class=\"language-${escape(infoLang)}\""
        } else {
            ""
        }
        val html = "<pre><code$classAttr>$escapedCode</code></pre>"
        return MarkdownBlock(html = html, plainLength = rawCode.length) to i
    }

    private fun buildHeadingBlock(match: MatchResult): MarkdownBlock {
        val level = match.groupValues[1].length.coerceIn(1, 6)
        val rawText = match.groupValues[2].trim()
        val rendered = renderInline(rawText)
        val plain = stripInlineMarkers(rawText)
        return MarkdownBlock(
            html = "<h$level>$rendered</h$level>",
            plainLength = plain.length,
            headingLevel = level,
            headingText = plain,
        )
    }

    private fun parseBlockquote(lines: List<String>, start: Int): Pair<MarkdownBlock, Int> {
        val quoteLines = mutableListOf<String>()
        var i = start
        while (i < lines.size) {
            val match = BLOCKQUOTE_REGEX.matchEntire(lines[i]) ?: break
            quoteLines.add(match.groupValues[1])
            i++
        }
        val paragraphs = quoteLines.joinToString("\n")
            .split(Regex("\\n[ \\t]*\\n+"))
            .map { it.replace('\n', ' ').trim() }
            .filter { it.isNotEmpty() }
        val inner = if (paragraphs.isEmpty()) {
            "<p></p>"
        } else {
            paragraphs.joinToString("") { "<p>${renderInline(it)}</p>" }
        }
        val plainLen = paragraphs.sumOf { it.length }
        return MarkdownBlock(html = "<blockquote>$inner</blockquote>", plainLength = plainLen) to i
    }

    private fun parseList(lines: List<String>, start: Int, ordered: Boolean): Pair<MarkdownBlock, Int> {
        val itemRegex = if (ordered) ORDERED_ITEM_REGEX else UNORDERED_ITEM_REGEX
        val items = mutableListOf<String>()
        var i = start
        while (i < lines.size) {
            val match = itemRegex.matchEntire(lines[i]) ?: break
            val itemText = StringBuilder(match.groupValues[1].trim())
            i++
            while (i < lines.size && isListContinuationLine(lines[i])) {
                itemText.append(' ').append(lines[i].trim())
                i++
            }
            items.add(itemText.toString())
        }
        val tag = if (ordered) "ol" else "ul"
        val html = buildString {
            append('<').append(tag).append('>')
            for (item in items) {
                append("<li>").append(renderInline(item)).append("</li>")
            }
            append("</").append(tag).append('>')
        }
        return MarkdownBlock(html = html, plainLength = items.sumOf { it.length }) to i
    }

    private fun isListContinuationLine(line: String): Boolean {
        if (line.isBlank()) return false
        if (!line.startsWith("  ") && !line.startsWith("\t")) return false
        return !UNORDERED_ITEM_REGEX.matches(line) &&
            !ORDERED_ITEM_REGEX.matches(line) &&
            !FENCE_OPEN_REGEX.matches(line) &&
            !ATX_HEADING_REGEX.matches(line)
    }

    private fun isTableStart(lines: List<String>, index: Int): Boolean {
        if (index + 1 >= lines.size) return false
        val header = lines[index]
        val separator = lines[index + 1]
        if ('|' !in header || '|' !in separator) return false
        val headerCells = splitTableRow(header)
        val sepCells = splitTableRow(separator)
        if (headerCells.isEmpty() || sepCells.size != headerCells.size) return false
        return sepCells.all { TABLE_SEP_CELL_REGEX.matches(it) }
    }

    private fun parseTable(lines: List<String>, start: Int): Pair<MarkdownBlock, Int> {
        val headerCells = splitTableRow(lines[start])
        val columnCount = headerCells.size
        val bodyRows = mutableListOf<List<String>>()
        var i = start + 2
        while (i < lines.size && isTableBodyRow(lines[i])) {
            val cells = splitTableRow(lines[i])
            val normalized = List(columnCount) { idx -> cells.getOrElse(idx) { "" } }
            bodyRows.add(normalized)
            i++
        }
        var plainLen = 0
        val html = buildString {
            append("<table><thead><tr>")
            for (cell in headerCells) {
                plainLen += cell.length
                append("<th>").append(renderInline(cell)).append("</th>")
            }
            append("</tr></thead>")
            if (bodyRows.isNotEmpty()) {
                append("<tbody>")
                for (row in bodyRows) {
                    append("<tr>")
                    for (cell in row) {
                        plainLen += cell.length
                        append("<td>").append(renderInline(cell)).append("</td>")
                    }
                    append("</tr>")
                }
                append("</tbody>")
            }
            append("</table>")
        }
        return MarkdownBlock(html = html, plainLength = plainLen) to i
    }

    private fun isTableBodyRow(line: String): Boolean = line.isNotBlank() && '|' in line && !isBlockBoundary(line)

    private fun splitTableRow(line: String): List<String> {
        val trimmed = line.trim().removePrefix("|").removeSuffix("|")
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var escaped = false
        for (ch in trimmed) {
            when {
                escaped -> {
                    current.append(ch)
                    escaped = false
                }
                ch == '\\' -> escaped = true
                ch == '|' -> {
                    cells.add(current.toString().trim())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
        }
        cells.add(current.toString().trim())
        return cells
    }

    private fun parseParagraph(lines: List<String>, start: Int): Pair<MarkdownBlock, Int> {
        val parts = mutableListOf<String>()
        var i = start
        while (i < lines.size && lines[i].isNotBlank()) {
            if (i > start && (isBlockBoundary(lines[i]) || isTableStart(lines, i))) break
            parts.add(lines[i].trim())
            i++
        }
        val text = parts.joinToString(" ")
        val html = "<p>${renderInline(text)}</p>"
        return MarkdownBlock(html = html, plainLength = text.length) to i
    }

    private fun isBlockBoundary(line: String): Boolean = FENCE_OPEN_REGEX.matches(line) ||
        ATX_HEADING_REGEX.matches(line) ||
        HR_REGEX.matches(line) ||
        BLOCKQUOTE_REGEX.matches(line) ||
        UNORDERED_ITEM_REGEX.matches(line) ||
        ORDERED_ITEM_REGEX.matches(line)

    internal fun renderInline(raw: String): String {
        val text = sanitizeXml10(raw)
        val out = StringBuilder(text.length + 16)
        var i = 0
        while (i < text.length) {
            val next = tryRenderInlineToken(text, i, out)
            if (next > i) {
                i = next
            } else {
                appendEscapedChar(out, text[i])
                i++
            }
        }
        return out.toString()
    }

    private fun tryRenderInlineToken(text: String, i: Int, out: StringBuilder): Int {
        val ch = text[i]
        return when (ch) {
            '\\' -> renderBackslashEscape(text, i, out)
            '`' -> renderInlineCode(text, i, out)
            '!' -> renderImageAsText(text, i, out)
            '[' -> renderLink(text, i, out)
            '*', '_' -> renderEmphasis(text, i, out)
            '~' -> renderStrikethrough(text, i, out)
            else -> i
        }
    }

    private fun renderBackslashEscape(text: String, i: Int, out: StringBuilder): Int {
        if (i + 1 >= text.length) return i
        val next = text[i + 1]
        if (next in "\\`*_{}[]()#+-.!|~") {
            appendEscapedChar(out, next)
            return i + 2
        }
        return i
    }

    private fun renderInlineCode(text: String, i: Int, out: StringBuilder): Int {
        var tickCount = 0
        while (i + tickCount < text.length && text[i + tickCount] == '`') {
            tickCount++
        }
        val delimiter = "`".repeat(tickCount)
        val closeIdx = text.indexOf(delimiter, startIndex = i + tickCount)
        if (closeIdx < 0) return i
        val content = text.substring(i + tickCount, closeIdx).trim()
        out.append("<code>").append(escapeXml(content)).append("</code>")
        return closeIdx + tickCount
    }

    private fun renderImageAsText(text: String, i: Int, out: StringBuilder): Int {
        if (i + 1 >= text.length || text[i + 1] != '[') return i
        val closeBracket = findClosingBracket(text, i + 1)
        if (closeBracket < 0 || closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') return i
        val closeParen = text.indexOf(')', startIndex = closeBracket + 2)
        if (closeParen < 0) return i
        val alt = text.substring(i + 2, closeBracket).trim()
        if (alt.isNotEmpty()) {
            out.append(escapeXml(alt))
        }
        return closeParen + 1
    }

    private fun renderLink(text: String, i: Int, out: StringBuilder): Int {
        val closeBracket = findClosingBracket(text, i)
        if (closeBracket < 0 || closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') return i
        val closeParen = text.indexOf(')', startIndex = closeBracket + 2)
        if (closeParen < 0) return i
        val label = text.substring(i + 1, closeBracket)
        val rawUrl = text.substring(closeBracket + 2, closeParen).trim()
        val url = rawUrl.removePrefix("<").removeSuffix(">").substringBefore(' ').trim()
        val renderedLabel = renderInline(label)
        if (SAFE_URL_SCHEME_REGEX.matches(url)) {
            out.append("<a href=\"").append(escapeXml(url)).append("\">").append(renderedLabel).append("</a>")
        } else {
            out.append(renderedLabel)
        }
        return closeParen + 1
    }

    private fun renderEmphasis(text: String, i: Int, out: StringBuilder): Int {
        val marker = text[i]
        if (marker == '_' && i > 0 && text[i - 1].isLetterOrDigit()) return i
        val specs = listOf(
            Triple("$marker$marker$marker", "<strong><em>", "</em></strong>"),
            Triple("$marker$marker", "<strong>", "</strong>"),
            Triple(marker.toString(), "<em>", "</em>"),
        )
        for ((delimiter, openTag, closeTag) in specs) {
            val consumed = tryWrapEmphasis(text, i, delimiter, marker, openTag, closeTag, out)
            if (consumed > i) return consumed
        }
        return i
    }

    @Suppress("LongParameterList")
    private fun tryWrapEmphasis(
        text: String,
        i: Int,
        delimiter: String,
        marker: Char,
        openTag: String,
        closeTag: String,
        out: StringBuilder,
    ): Int {
        if (!text.startsWith(delimiter, i)) return i
        val start = i + delimiter.length
        if (start >= text.length || (delimiter.length == 1 && text[start].isWhitespace())) return i
        val end = findClosingDelimiter(text, delimiter, start, marker)
        if (end <= start) return i
        out.append(openTag).append(renderInline(text.substring(start, end))).append(closeTag)
        return end + delimiter.length
    }

    private fun renderStrikethrough(text: String, i: Int, out: StringBuilder): Int {
        if (!text.startsWith("~~", i)) return i
        val end = text.indexOf("~~", startIndex = i + 2)
        if (end <= i + 2) return i
        out.append("<del>").append(renderInline(text.substring(i + 2, end))).append("</del>")
        return end + 2
    }

    private fun findClosingBracket(text: String, openIndex: Int): Int {
        var depth = 0
        var i = openIndex
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                '[' -> {
                    depth++
                    i++
                }
                ']' -> {
                    depth--
                    if (depth == 0) return i
                    i++
                }
                else -> i++
            }
        }
        return -1
    }

    private fun findClosingDelimiter(text: String, delimiter: String, fromIndex: Int, marker: Char): Int {
        var pos = fromIndex
        while (pos < text.length) {
            val idx = text.indexOf(delimiter, startIndex = pos)
            if (idx < 0) return -1
            val prevEscaped = idx > 0 && text[idx - 1] == '\\'
            val afterIdx = idx + delimiter.length
            val intraWordUnderscore = marker == '_' && afterIdx < text.length && text[afterIdx].isLetterOrDigit()
            if (!prevEscaped && !intraWordUnderscore && !text[idx - 1].isWhitespace()) {
                return idx
            }
            pos = idx + 1
        }
        return -1
    }

    private fun stripInlineMarkers(raw: String): String = sanitizeXml10(raw)
        .replace(Regex("!\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
        .replace(Regex("[`*_~]"), "")
        .trim()

    private fun appendEscapedChar(out: StringBuilder, ch: Char) {
        when (ch) {
            '&' -> out.append("&amp;")
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            '"' -> out.append("&quot;")
            '\'' -> out.append("&apos;")
            else -> out.append(ch)
        }
    }

    private fun escape(value: String): String = escapeXml(sanitizeXml10(value))
}
