package io.github.playertwo1.bookconverter.core.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Entities
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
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
    ): HtmlReplaceResult {
        val doc = Jsoup.parseBodyFragment(html)
        doc.outputSettings()
            .prettyPrint(false)
            .escapeMode(Entities.EscapeMode.xhtml)
        val body = doc.body()
        val beforePlain = body.text()

        val safeReplacement = if (useRegexReplacement) {
            replacement
        } else {
            Regex.escapeReplacement(replacement)
        }

        var totalMatches = 0

        fun visit(node: Node) {
            if (node is TextNode) {
                val originalText = node.wholeText
                val matches = regex.findAll(originalText).count()
                if (matches > 0) {
                    totalMatches += matches
                    val updated = try {
                        regex.replace(originalText, safeReplacement)
                    } catch (_: RuntimeException) {
                        // Fall back to literal replacement if a regex group reference ($1, etc.) is invalid.
                        regex.replace(originalText, Regex.escapeReplacement(replacement))
                    }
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
                updatedHtml = html,
                matchCount = 0,
                beforePlainText = beforePlain,
                afterPlainText = beforePlain,
            )
        }

        return HtmlReplaceResult(
            updatedHtml = body.html(),
            matchCount = totalMatches,
            beforePlainText = beforePlain,
            afterPlainText = body.text(),
        )
    }
}
