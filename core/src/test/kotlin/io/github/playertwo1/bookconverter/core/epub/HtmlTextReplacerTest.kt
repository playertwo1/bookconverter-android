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

    @Test
    fun invalidRegexGroupReferenceFallsBackToLiteralReplacement() {
        val html = "<p>Item 1 e Item 2</p>"
        val compiled = HtmlTextReplacer.compilePattern("""Item (\d+)""", TextReplaceOptions(useRegex = true))
            as PatternValidationResult.Valid

        val result = HtmlTextReplacer.replaceInHtml(
            html = html,
            regex = compiled.regex,
            replacement = "Grupo $9",
            useRegexReplacement = true,
        )

        assertEquals(2, result.matchCount)
        assertEquals("Grupo $9 e Grupo $9", result.afterPlainText)
        assertEquals("<p>Grupo $9 e Grupo $9</p>", result.updatedHtml)
    }

    @Test
    fun plainTextFastPathEscapesSpecialHtmlCharactersAndMatchesJsoupSemantics() {
        val plain = "Alfa   beta   alfa"
        val compiled = HtmlTextReplacer.compilePattern("alfa", TextReplaceOptions(matchCase = false))
            as PatternValidationResult.Valid

        val result = HtmlTextReplacer.replaceInHtml(
            html = plain,
            regex = compiled.regex,
            replacement = "<A & B>",
            useRegexReplacement = false,
            includeUpdatedHtml = true,
        )

        assertEquals(2, result.matchCount)
        assertEquals("Alfa beta alfa", result.beforePlainText)
        assertEquals("<A & B> beta <A & B>", result.afterPlainText)
        assertEquals("&lt;A &amp; B&gt;   beta   &lt;A &amp; B&gt;", result.updatedHtml)
    }

    @Test
    fun includeUpdatedHtmlFalseSkipsHtmlSerializationWhilePreservingCountsAndSnippets() {
        val html = "<p>Um <b>teste</b> e outro teste</p>"
        val compiled = HtmlTextReplacer.compilePattern("teste") as PatternValidationResult.Valid

        val result = HtmlTextReplacer.replaceInHtml(
            html = html,
            regex = compiled.regex,
            replacement = "ensaio",
            includeUpdatedHtml = false,
        )

        assertEquals(2, result.matchCount)
        assertEquals("", result.updatedHtml)
        assertEquals("Um teste e outro teste", result.beforePlainText)
        assertEquals("Um ensaio e outro ensaio", result.afterPlainText)
    }
}
