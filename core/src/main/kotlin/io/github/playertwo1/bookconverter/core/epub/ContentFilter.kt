package io.github.playertwo1.bookconverter.core.epub

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.Evaluator
import org.jsoup.select.QueryParser
import org.jsoup.select.Selector

/**
 * Configurable rules for excluding non-prose or verbatim HTML leaf blocks from EPUB translation
 * while preserving original unfiltered leaf indices for export.
 */
data class ContentFilterRules(
    val excludeCodeBlocks: Boolean = true,
    val excludeFootnotes: Boolean = false,
    val excludeTables: Boolean = false,
    val customExcludedTags: List<String> = emptyList(),
    val customIgnoreSelectors: List<String> = emptyList(),
    val customRegexPatterns: List<String> = emptyList(),
) {
    val isActive: Boolean
        get() = excludeCodeBlocks ||
            excludeFootnotes ||
            excludeTables ||
            customExcludedTags.isNotEmpty() ||
            customIgnoreSelectors.isNotEmpty() ||
            customRegexPatterns.isNotEmpty()

    fun normalized(): ContentFilterRules = copy(
        customExcludedTags = normalizeTags(customExcludedTags),
        customIgnoreSelectors = normalizeLines(customIgnoreSelectors),
        customRegexPatterns = normalizeLines(customRegexPatterns),
    )

    companion object {
        val DEFAULT = ContentFilterRules()
        val NONE = ContentFilterRules(excludeCodeBlocks = false)

        fun parseTagList(raw: String): List<String> = normalizeTags(raw.split(',', '\n', '\r'))

        fun parseLineList(raw: String): List<String> = normalizeLines(raw.split('\n', '\r'))

        private fun normalizeTags(tags: Iterable<String>): List<String> = tags
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()

        private fun normalizeLines(lines: Iterable<String>): List<String> = lines
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
}

/** Summary of blocks and HTML characters retained vs. excluded during EPUB extraction. */
data class ContentFilterStats(
    val totalBlocks: Int = 0,
    val retainedBlocks: Int = 0,
    val excludedBlocks: Int = 0,
    val totalChars: Int = 0,
    val retainedChars: Int = 0,
    val excludedChars: Int = 0,
)

/** Result of extracting EPUB blocks with a [ContentFilterRules] configuration. */
data class BlockExtractionResult(
    val blocks: List<Block>,
    val stats: ContentFilterStats,
)

data class ContentFilterRuleError(
    val rule: String,
    val message: String,
)

data class ContentFilterValidationResult(
    val invalidTags: List<ContentFilterRuleError> = emptyList(),
    val invalidSelectors: List<ContentFilterRuleError> = emptyList(),
    val invalidRegexes: List<ContentFilterRuleError> = emptyList(),
) {
    val isValid: Boolean
        get() = invalidTags.isEmpty() && invalidSelectors.isEmpty() && invalidRegexes.isEmpty()
}

/**
 * Compiles and evaluates [ContentFilterRules] against Jsoup DOM leaf blocks.
 */
class ContentFilterEvaluator private constructor(
    private val excludeCodeBlocks: Boolean,
    private val excludeFootnotes: Boolean,
    private val excludeTables: Boolean,
    private val customExcludedTags: Set<String>,
    private val compiledSelectors: List<Evaluator>,
    private val compiledRegexes: List<Regex>,
) {
    val isNoOp: Boolean
        get() = !excludeCodeBlocks &&
            !excludeFootnotes &&
            !excludeTables &&
            customExcludedTags.isEmpty() &&
            compiledSelectors.isEmpty() &&
            compiledRegexes.isEmpty()

    /**
     * Returns true when [element] (with its plain text [plainText]) should be skipped from
     * translation according to the compiled rules.
     */
    fun shouldExclude(element: Element, plainText: String): Boolean {
        if (isNoOp) return false
        if (matchesElementOrAncestor(element)) return true
        if (excludeCodeBlocks && isAllNonWhitespaceInsideTags(element, CODE_ONLY_INLINE_TAGS)) return true
        if (customExcludedTags.isNotEmpty() && isAllNonWhitespaceInsideTags(element, customExcludedTags)) return true
        if (compiledRegexes.any { it.containsMatchIn(plainText) }) return true
        return false
    }

    private fun matchesElementOrAncestor(element: Element): Boolean {
        var current: Element? = element
        while (current != null) {
            val tag = current.normalName()
            if (tag == "html" || tag == "#root") return false
            if (matchesSingleElement(current, tag)) return true
            current = if (tag == "body") null else current.parent()
        }
        return false
    }

    private fun matchesSingleElement(el: Element, tag: String): Boolean {
        if (excludeCodeBlocks && tag in CODE_ANCESTOR_TAGS) return true
        if (excludeTables && tag in TABLE_TAGS) return true
        if (excludeFootnotes && isFootnoteElement(el)) return true
        if (tag in customExcludedTags) return true
        if (compiledSelectors.isNotEmpty() && matchesAnySelector(el)) return true
        return false
    }

    private fun matchesAnySelector(el: Element): Boolean {
        for (selector in compiledSelectors) {
            if (el.`is`(selector)) return true
        }
        return false
    }

    private fun isFootnoteElement(el: Element): Boolean {
        val epubType = el.attr("epub:type")
        if (epubType.isNotBlank() && hasMatchingToken(epubType, FOOTNOTE_EPUB_TYPES)) return true
        val role = el.attr("role").trim().lowercase()
        if (role in FOOTNOTE_ROLES) return true
        val classAttr = el.attr("class")
        if (classAttr.isNotBlank() && hasMatchingToken(classAttr, FOOTNOTE_CLASSES)) return true
        return false
    }

    private fun hasMatchingToken(value: String, targets: Set<String>): Boolean {
        val tokens = value.split(WHITESPACE_REGEX)
        for (token in tokens) {
            if (token.isNotEmpty() && token.lowercase() in targets) return true
        }
        return false
    }

    private fun isAllNonWhitespaceInsideTags(root: Element, targetTags: Set<String>): Boolean {
        var foundNonWhitespace = false

        fun visit(node: Node, insideTarget: Boolean): Boolean {
            return when (node) {
                is TextNode -> {
                    val raw = node.wholeText
                    if (raw.any { !it.isWhitespace() }) {
                        foundNonWhitespace = true
                        insideTarget
                    } else {
                        true
                    }
                }
                is Element -> {
                    val nowInside = insideTarget || node.normalName() in targetTags
                    for (child in node.childNodes()) {
                        if (!visit(child, nowInside)) return false
                    }
                    true
                }
                else -> true
            }
        }

        val allInside = visit(root, insideTarget = root.normalName() in targetTags)
        return allInside && foundNonWhitespace
    }

    companion object {
        private val CODE_ANCESTOR_TAGS = setOf("pre", "code")
        private val CODE_ONLY_INLINE_TAGS = setOf("pre", "code", "kbd", "samp")
        private val TABLE_TAGS = setOf("table", "thead", "tbody", "tfoot", "tr", "td", "th", "caption")
        private val FOOTNOTE_EPUB_TYPES = setOf("footnote", "endnote", "rearnote", "note")
        private val FOOTNOTE_ROLES = setOf("doc-footnote", "doc-endnote", "note")
        private val FOOTNOTE_CLASSES = setOf("footnote", "footnotes", "endnote", "endnotes")
        private val TAG_NAME_REGEX = Regex("^[a-z][a-z0-9:-]*$")
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun validateTag(tag: String): String? {
            val trimmed = tag.trim().lowercase()
            if (trimmed.isEmpty()) return "Tag vazia."
            if (!TAG_NAME_REGEX.matches(trimmed)) {
                return "Nome de tag HTML inválido: \"$tag\"."
            }
            return null
        }

        fun validateSelector(selector: String): String? {
            val trimmed = selector.trim()
            if (trimmed.isEmpty()) return "Seletor CSS vazio."
            return try {
                QueryParser.parse(trimmed)
                null
            } catch (e: Selector.SelectorParseException) {
                e.message?.takeIf { it.isNotBlank() } ?: "Seletor CSS inválido."
            } catch (e: IllegalArgumentException) {
                e.message?.takeIf { it.isNotBlank() } ?: "Seletor CSS inválido."
            } catch (e: IllegalStateException) {
                e.message?.takeIf { it.isNotBlank() } ?: "Seletor CSS inválido."
            }
        }

        fun validateRegex(pattern: String): String? {
            val trimmed = pattern.trim()
            if (trimmed.isEmpty()) return "Expressão regular vazia."
            return when (
                val result = HtmlTextReplacer.compilePattern(
                    pattern = trimmed,
                    options = TextReplaceOptions(useRegex = true, matchCase = false),
                )
            ) {
                PatternValidationResult.Empty -> "Expressão regular vazia."
                is PatternValidationResult.Valid -> null
                is PatternValidationResult.Invalid -> result.errorMessage
            }
        }

        fun validate(rules: ContentFilterRules): ContentFilterValidationResult {
            val normalized = rules.normalized()
            val invalidTags = normalized.customExcludedTags.mapNotNull { tag ->
                validateTag(tag)?.let { ContentFilterRuleError(tag, it) }
            }
            val invalidSelectors = normalized.customIgnoreSelectors.mapNotNull { selector ->
                validateSelector(selector)?.let { ContentFilterRuleError(selector, it) }
            }
            val invalidRegexes = normalized.customRegexPatterns.mapNotNull { pattern ->
                validateRegex(pattern)?.let { ContentFilterRuleError(pattern, it) }
            }
            return ContentFilterValidationResult(
                invalidTags = invalidTags,
                invalidSelectors = invalidSelectors,
                invalidRegexes = invalidRegexes,
            )
        }

        /**
         * Compiles [rules] into an evaluator, ignoring any invalid custom entries so corrupted
         * persisted preferences never crash EPUB extraction.
         */
        fun compile(rules: ContentFilterRules): ContentFilterEvaluator {
            val normalized = rules.normalized()
            val validTags = normalized.customExcludedTags.filterTo(LinkedHashSet()) { validateTag(it) == null }
            val compiledSelectors = normalized.customIgnoreSelectors.mapNotNull { selector ->
                runCatching { QueryParser.parse(selector) }.getOrNull()
            }
            val compiledRegexes = normalized.customRegexPatterns.mapNotNull { pattern ->
                val result = HtmlTextReplacer.compilePattern(
                    pattern = pattern,
                    options = TextReplaceOptions(useRegex = true, matchCase = false),
                )
                (result as? PatternValidationResult.Valid)?.regex
            }
            return ContentFilterEvaluator(
                excludeCodeBlocks = normalized.excludeCodeBlocks,
                excludeFootnotes = normalized.excludeFootnotes,
                excludeTables = normalized.excludeTables,
                customExcludedTags = validTags,
                compiledSelectors = compiledSelectors,
                compiledRegexes = compiledRegexes,
            )
        }
    }
}
