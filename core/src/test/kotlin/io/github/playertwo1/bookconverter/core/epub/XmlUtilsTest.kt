package io.github.playertwo1.bookconverter.core.epub

import org.junit.Assert.assertEquals
import org.junit.Test

class XmlUtilsTest {

    @Test
    fun sanitizeXml10StripsInvalidControlCharsAndPreservesValidWhitespace() {
        val input = "a\u0000b\u0008c\td\ne\u000Bf\u000Cg\rh\u000Ei\u001Fj"
        assertEquals("abc\td\nefg\rhij", sanitizeXml10(input))
    }

    @Test
    fun sanitizeXml10StripsNonCharactersAndUnpairedSurrogates() {
        val unpairedHigh = "\uD800"
        val unpairedLow = "\uDFFF"
        val input = "ok\uFFFE\uFFFF${unpairedHigh}mid${unpairedLow}end"
        assertEquals("okmidend", sanitizeXml10(input))
    }

    @Test
    fun sanitizeXml10PreservesBoundaryBmpAndSupplementaryCodePoints() {
        val emoji = "\uD83D\uDCD6" // U+1F4D6 OPEN BOOK
        val maxSupplementary = String(Character.toChars(0x10FFFF))
        val minSupplementary = String(Character.toChars(0x10000))
        val input = " \uD7FF\uE000\uFFFD$minSupplementary$emoji$maxSupplementary"
        assertEquals(input, sanitizeXml10(input))
    }

    @Test
    fun escapeXmlEscapesAllFivePredefinedEntities() {
        assertEquals(
            "&amp;&lt;&gt;&quot;&apos;",
            escapeXml("&<>\"'"),
        )
        assertEquals(
            "A &amp; B &lt;tag attr=&quot;1&quot; alt=&apos;2&apos;&gt;",
            escapeXml("A & B <tag attr=\"1\" alt='2'>"),
        )
    }

    @Test
    fun escapeXmlHandlesEmptyPlainAlreadyEscapedAndSupplementaryUnicode() {
        assertEquals("", escapeXml(""))
        assertEquals("Texto simples 123", escapeXml("Texto simples 123"))
        assertEquals("&amp;amp;", escapeXml("&amp;"))
        val emoji = "\uD83D\uDCD6"
        assertEquals("$emoji &lt;ok&gt;", escapeXml("$emoji <ok>"))
    }
}
