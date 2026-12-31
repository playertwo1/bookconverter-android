package io.github.playertwo1.bookconverter.core.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

class TextEpubPackagerTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun packagesPlainTextStrippingBomNormalizingNewlinesAndPartitioningChapters() {
        val output = tmp.newFile("novel.epub")
        val content = "\uFEFFFirst paragraph line one\r\ncontinued here.\r\n\r\nSecond paragraph with <tags> & \"quotes\" and control\u0007char.\r\n\r\nThird paragraph for next chapter."

        val meta = TextEpubPackager.write(
            input = ByteArrayInputStream(content.toByteArray(Charsets.UTF_8)),
            output = output,
            format = TextInputFormat.TXT,
            fallbackTitle = "Web Novel",
            maxChapterChars = 90,
        )

        assertEquals("Web Novel", meta.title)
        assertTrue(meta.chapterCount >= 2)

        Epub.open(output).use { epub ->
            assertEquals("Web Novel", epub.title)
            assertEquals(meta.chapterCount, epub.spine.size)
            val blocks = epub.extractBlocks(ContentFilterRules.DEFAULT).blocks
            val texts = blocks.map { it.text }
            assertTrue(texts.any { it.contains("First paragraph line one continued here.") })
            assertTrue(texts.any { it.contains("Second paragraph with <tags> & \"quotes\" and controlchar.") })
            assertTrue(texts.any { it.contains("Third paragraph for next chapter.") })
            assertFalse(texts.any { it.contains('\uFEFF') })
            assertTrue(epub.verify().blocks >= 3)
        }
    }

    @Test
    fun packagesMarkdownWithFrontmatterStructureAndExcludesFencedCodeFromDefaultFilter() {
        val output = tmp.newFile("guide.epub")
        val markdown = """
            ---
            title: "Kotlin Translation Guide"
            author: "Ada Lovelace"
            language: en
            ---

            # Introduction

            This guide explains **bold**, *italic*, `inlineCode()`, and [documentation](https://kotlinlang.org?a=1&b=2).

            > A blockquote worth translating.

            - First unordered item
            - Second unordered item

            1. First ordered step
            2. Second ordered step

            | Feature | Status |
            | --- | --- |
            | Frontmatter | Supported |
            | Fenced Code | Excluded |

            ```kotlin
            fun secretCodeBlock(): String {
                return "DO_NOT_TRANSLATE_ME"
            }
            ```

            # Second Chapter

            Closing prose paragraph with my_var_name preserved.
        """.trimIndent()

        val meta = TextEpubPackager.write(
            input = ByteArrayInputStream(markdown.toByteArray(Charsets.UTF_8)),
            output = output,
            format = TextInputFormat.MARKDOWN,
            fallbackTitle = "fallback",
        )

        assertEquals("Kotlin Translation Guide", meta.title)
        assertEquals("Ada Lovelace", meta.author)
        assertEquals("en", meta.language)
        assertEquals(2, meta.chapterCount)

        val translations = Epub.open(output).use { epub ->
            assertEquals("Kotlin Translation Guide", epub.title)
            assertEquals(listOf("Ada Lovelace"), epub.authors)
            assertEquals("en", epub.language)
            assertEquals(2, epub.spine.size)

            val extracted = epub.extractBlocks(ContentFilterRules.DEFAULT).blocks
            val allPlainText = extracted.joinToString("\n") { it.text }
            assertFalse("Frontmatter must not appear in body", "author:" in allPlainText)
            assertFalse("Fenced code must be excluded under default rules", "DO_NOT_TRANSLATE_ME" in allPlainText)
            assertFalse("Fenced code function signature must be excluded", "secretCodeBlock" in allPlainText)

            val expectedSnippets = listOf(
                "Introduction",
                "Second Chapter",
                "This guide explains",
                "A blockquote worth translating.",
                "First unordered item",
                "Second ordered step",
                "Feature",
                "Supported",
                "my_var_name",
            )
            for (snippet in expectedSnippets) {
                assertTrue("Expected retained snippet: $snippet", extracted.any { snippet in it.text })
            }
            extracted.associate { it.id to "[PT] ${it.text}" }
        }

        val monoReport = EpubExporter.exportPtBr(output, tmp.newFile("guide-mono.epub"), translations, mode = EpubExportMode.MONOLINGUAL)
        assertTrue("Monolingual export issues: ${monoReport.issues}", monoReport.valid)
        val bilingualReport = EpubExporter.exportPtBr(output, tmp.newFile("guide-bilingual.epub"), translations, mode = EpubExportMode.BILINGUAL)
        assertTrue("Bilingual export issues: ${bilingualReport.issues}", bilingualReport.valid)
    }

    @Test
    fun rejectsEmptyWhitespaceBinaryAndInvalidUtf8Inputs() {
        val cases = listOf(
            "empty" to ByteArray(0),
            "whitespace" to "   \r\n\t  ".toByteArray(Charsets.UTF_8),
            "nul-byte" to byteArrayOf('H'.code.toByte(), 'i'.code.toByte(), 0x00, '!'.code.toByte()),
            "control-bytes" to byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06),
            "invalid-utf8" to byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xFD.toByte()),
        )
        for ((name, bytes) in cases) {
            val out = tmp.newFile("$name.epub")
            try {
                TextEpubPackager.write(
                    input = ByteArrayInputStream(bytes),
                    output = out,
                    format = TextInputFormat.TXT,
                    fallbackTitle = name,
                )
                fail("Expected EpubException for $name")
            } catch (_: EpubException) {
                // expected
            }
        }
    }

    @Test
    fun rejectsOversizedTextStreamAboveMaxLimit() {
        val oversized = ByteArray(1024) { 'a'.code.toByte() }
        try {
            TextEpubPackager.readValidatedUtf8(ByteArrayInputStream(oversized), maxBytes = 512)
            fail("Expected EpubException for oversized stream")
        } catch (e: EpubException) {
            assertTrue(e.message.orEmpty().contains("20 MiB"))
        }
    }
}
