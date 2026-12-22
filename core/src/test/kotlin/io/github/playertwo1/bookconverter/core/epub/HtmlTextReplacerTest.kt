package io.github.playertwo1.bookconverter.core.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlTextReplacerTest {

    @Test
    fun literalReplacementPreservesInlineHtmlTagsAndAttributes() {
        val html = """<p class="em-note">The <em>emperor</em> visited <a href="emperor.xhtml" title="emperor">the palace</a>.</p>"""
        val compiled = HtmlTextReplacer.compilePattern("emperor", TextReplaceOptions(matchCase = false))
        assertTrue(compiled is PatternValidationResult.Valid)
        val regex = (compiled as PatternValidationResult.Valid).regex

        val result = HtmlTextReplacer.replaceInHtml(
            html = html,
            regex = regex,
            replacement = "imperador",
            useRegexReplacement = false,
        )

        assertEquals(1, result.matchCount)
        assertTrue(result.updatedHtml.contains("""<em>imperador</em>"""))
        assertTrue(result.updatedHtml.contains("""href="emperor.xhtml""""))
        assertTrue(result.updatedHtml.contains("""title="emperor""""))
        assertTrue(result.updatedHtml.contains("""class="em-note""""))
    }

    @Test
    fun wholeWordDoesNotMatchSubstringsAndHandlesAccents() {
        val html = "O coração do coraçãzinho e o coração bateram."
        val compiled = HtmlTextReplacer.compilePattern(
            "coração",
            TextReplaceOptions(wholeWord = true, matchCase = false),
        ) as PatternValidationResult.Valid

        val result = HtmlTextReplacer.replaceInHtml(html, compiled.regex, "peito")
        assertEquals(2, result.matchCount)
        assertEquals("O peito do coraçãzinho e o peito bateram.", result.afterPlainText)
    }

    @Test
    fun matchCaseFlagRespectsCapitalization() {
        val html = "Dune e dune e DUNE"
        val sensitive = HtmlTextReplacer.compilePattern("Dune", TextReplaceOptions(matchCase = true))
            as PatternValidationResult.Valid
        val result = HtmlTextReplacer.replaceInHtml(html, sensitive.regex, "Duna")
        assertEquals(1, result.matchCount)
        assertEquals("Duna e dune e DUNE", result.afterPlainText)
    }

    @Test
    fun regexModeSupportsCaptureGroupsAndLiteralModeEscapesDollarSigns() {
        val html = "Capítulo 12 e Capítulo 34"
        val regexCompiled = HtmlTextReplacer.compilePattern("""Capítulo (\d+)""", TextReplaceOptions(useRegex = true))
            as PatternValidationResult.Valid
        val regexResult = HtmlTextReplacer.replaceInHtml(
            html = html,
            regex = regexCompiled.regex,
            replacement = "Cap. $1",
            useRegexReplacement = true,
        )
        assertEquals(2, regexResult.matchCount)
        assertEquals("Cap. 12 e Cap. 34", regexResult.afterPlainText)

        val literalCompiled = HtmlTextReplacer.compilePattern("12", TextReplaceOptions(useRegex = false))
            as PatternValidationResult.Valid
        val literalResult = HtmlTextReplacer.replaceInHtml(
            html = html,
            regex = literalCompiled.regex,
            replacement = "$100",
            useRegexReplacement = false,
        )
        assertEquals(1, literalResult.matchCount)
        assertEquals("Capítulo $100 e Capítulo 34", literalResult.afterPlainText)
    }

    @Test
    fun invalidRegexAndZeroLengthMatchesReturnInvalid() {
        assertTrue(HtmlTextReplacer.compilePattern("") is PatternValidationResult.Empty)
        assertTrue(
            HtmlTextReplacer.compilePattern("[unclosed", TextReplaceOptions(useRegex = true))
                is PatternValidationResult.Invalid,
        )
        assertTrue(
            HtmlTextReplacer.compilePattern("a*", TextReplaceOptions(useRegex = true))
                is PatternValidationResult.Invalid,
        )
        assertTrue(
            HtmlTextReplacer.compilePattern("^", TextReplaceOptions(useRegex = true))
                is PatternValidationResult.Invalid,
        )
    }

    @Test
    fun zeroMatchesLeavesOriginalHtmlUntouched() {
        val html = """<span class="keep">Texto original</span>"""
        val compiled = HtmlTextReplacer.compilePattern("inexistente") as PatternValidationResult.Valid
        val result = HtmlTextReplacer.replaceInHtml(html, compiled.regex, "novo")
        assertEquals(0, result.matchCount)
        assertEquals(html, result.updatedHtml)
    }
}
