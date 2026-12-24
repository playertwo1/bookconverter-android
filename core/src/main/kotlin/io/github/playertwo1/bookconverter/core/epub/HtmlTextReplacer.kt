package io.github.playertwo1.bookconverter.core.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.util.regex.Matcher
import java.util.regex.PatternSyntaxException

data class TextReplaceOptions(
    val useRegex: Boolean = false,
    val matchCase: Boolean = false,
    val wholeWord: Boolean = false,
)

sealed interface PatternValidationResult {
    data object Empty : PatternValidationResult
    data class Valid(val regex: Regex) : PatternValidationResult
    data class Invalid(val errorMessage: String) : PatternValidationResult
}

data class HtmlReplaceResult(
    val updatedHtml: String,
    val matchCount: Int,
    val beforePlainText: String,
    val afterPlainText: String,
)

/**
 * HTML-safe find-and-replace engine that operates strictly on DOM [TextNode]s via Jsoup.
 * Inline tags, attributes, and structural markup are never modified.
 */
object HtmlTextReplacer {

    private val xhtmlOutputSettings: Document.OutputSettings = Document.OutputSettings()
        .prettyPrint(false)
        .escapeMode(Entities.EscapeMode.xhtml)

    private val whitespaceRegex = Regex("\\s+")

    fun compilePattern(
        pattern: String,
        options: TextReplaceOptions = TextReplaceOptions(),
    ): PatternValidationResult {
        if (pattern.isEmpty()) return PatternValidationResult.Empty

        val rawBody = if (options.useRegex) pattern else Regex.escape(pattern)
        val fullPattern = if (options.wholeWord) {
            "(?<![\\p{L}\\p{N}_])(?:$rawBody)(?![\\p{L}\\p{N}_])"
        } else {
            rawBody
        }

        val regexOptions = if (options.matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
        val compiled = try {
            Regex(fullPattern, regexOptions)
        } catch (e: PatternSyntaxException) {
            val detail = e.description?.takeIf { it.isNotBlank() } ?: e.message ?: "Expressão regular inválida."
            return PatternValidationResult.Invalid(detail)
        } catch (e: IllegalArgumentException) {
            return PatternValidationResult.Invalid(e.message ?: "Expressão regular inválida.")
        }

        if (compiled.containsMatchIn("")) {
            return PatternValidationResult.Invalid("O padrão corresponde a texto vazio.")
        }

        return PatternValidationResult.Valid(compiled)
    }

    fun replaceInHtml(
        html: String,
        regex: Regex,
        replacement: String,
        useRegexReplacement: Boolean = false,
        includeUpdatedHtml: Boolean = true,
    ): HtmlReplaceResult {
        if (html.indexOf('<') < 0 && html.indexOf('&') < 0) {
            return replacePlainTextFastPath(
                text = html,
                regex = regex,
                replacement = replacement,
                useRegexReplacement = useRegexReplacement,
                includeUpdatedHtml = includeUpdatedHtml,
            )
        }

        val doc = Jsoup.parseBodyFragment(html)
        doc.outputSettings()
            .prettyPrint(false)
            .escapeMode(Entities.EscapeMode.xhtml)
        val body = doc.body()
        val beforePlain = body.text()

        var totalMatches = 0

        fun visit(node: Node) {
            if (node is TextNode) {
                val originalText = node.wholeText
                val (updated, matches) = replaceSinglePass(
                    text = originalText,
                    regex = regex,
                    replacement = replacement,
                    useRegexReplacement = useRegexReplacement,
                )
                if (matches > 0) {
                    totalMatches += matches
                    node.text(updated)
                }
            } else {
                for (child in node.childNodes()) {
                    visit(child)
                }
            }
        }

        visit(body)

        if (totalMatches == 0) {
            return HtmlReplaceResult(
                updatedHtml = if (includeUpdatedHtml) html else "",
                matchCount = 0,
                beforePlainText = beforePlain,
                afterPlainText = beforePlain,
            )
        }

        return HtmlReplaceResult(
            updatedHtml = if (includeUpdatedHtml) body.html() else "",
            matchCount = totalMatches,
            beforePlainText = beforePlain,
            afterPlainText = body.text(),
        )
    }

    private fun replacePlainTextFastPath(
        text: String,
        regex: Regex,
        replacement: String,
        useRegexReplacement: Boolean,
        includeUpdatedHtml: Boolean,
    ): HtmlReplaceResult {
        val (updated, matches) = replaceSinglePass(
            text = text,
            regex = regex,
            replacement = replacement,
            useRegexReplacement = useRegexReplacement,
        )
        val beforePlain = normalizePlainWhitespace(text)
        if (matches == 0) {
            return HtmlReplaceResult(
                updatedHtml = if (includeUpdatedHtml) text else "",
                matchCount = 0,
                beforePlainText = beforePlain,
                afterPlainText = beforePlain,
            )
        }
        val updatedHtml = if (!includeUpdatedHtml) {
            ""
        } else if (updated.indexOf('<') >= 0 || updated.indexOf('>') >= 0 || updated.indexOf('&') >= 0) {
            Entities.escape(updated, xhtmlOutputSettings)
        } else {
            updated
        }
        return HtmlReplaceResult(
            updatedHtml = updatedHtml,
            matchCount = matches,
            beforePlainText = beforePlain,
            afterPlainText = normalizePlainWhitespace(updated),
        )
    }

    private fun replaceSinglePass(
        text: String,
        regex: Regex,
        replacement: String,
        useRegexReplacement: Boolean,
    ): Pair<String, Int> {
        val matcher = regex.toPattern().matcher(text)
        if (!matcher.find()) return text to 0

        val sb = StringBuffer(text.length)
        var count = 0
        val literalReplacement = Matcher.quoteReplacement(replacement)
        do {
            count++
            if (useRegexReplacement) {
                try {
                    matcher.appendReplacement(sb, replacement)
                } catch (_: RuntimeException) {
                    // Fall back to literal replacement if a regex group reference ($9, etc.) is invalid.
                    matcher.appendReplacement(sb, literalReplacement)
                }
            } else {
                matcher.appendReplacement(sb, literalReplacement)
            }
        } while (matcher.find())
        matcher.appendTail(sb)
        return sb.toString() to count
    }

    private fun normalizePlainWhitespace(text: String): String = whitespaceRegex.replace(text, " ").trim()
}
