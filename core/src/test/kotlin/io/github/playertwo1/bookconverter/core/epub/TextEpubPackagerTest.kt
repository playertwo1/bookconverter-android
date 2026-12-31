package io.github.playertwo1.bookconverter.core.epub

import com.adobe.epubcheck.api.EpubCheck
import com.adobe.epubcheck.util.DefaultReportImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TextEpubPackagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun epubCheckErrors(epub: File): Int {
        val report = DefaultReportImpl(epub.name)
        EpubCheck(epub, report).doValidate()
        return report.errorCount + report.fatalErrorCount
    }

    @Test
    fun plainTextPackagerStripsBomSplitsChaptersAndPassesEpubCheck() {
        val src = tmp.newFile("novel.txt")
        val bigParagraph = "Esta é uma frase de teste para verificar o particionamento de capítulos. ".repeat(700)
        src.writeText("\uFEFFPrimeiro parágrafo com acentos: café, coração.\r\n\r\n$bigParagraph\r\n\r\nÚltimo parágrafo.")

        val out = File(tmp.root, "novel.epub")
        val meta = TextEpubPackager.write(
            source = src,
            output = out,
            format = TextInputFormat.TXT,
            fallbackTitle = "Romance de Teste",
        )

        assertEquals("Romance de Teste", meta.title)
        assertEquals(0, epubCheckErrors(out))

        Epub.open(out).use { epub ->
            assertEquals("Romance de Teste", epub.title)
            val verification = epub.verify()
            assertTrue("Expected extracted blocks, got ${verification.blocks}", verification.blocks >= 3)
            assertTrue("Expected multiple spine chapters for large TXT", epub.spine.size >= 2)
        }
    }

    @Test
    fun markdownPackagerParsesFrontmatterSkipsFencedCodeAndPassesEpubCheck() {
        val src = tmp.newFile("guide.md")
        src.writeText(
            """
            ---
            title: "Guia Técnico de Kotlin"
            author: "Ada Lovelace"
            language: "pt-BR"
            ---

            # Introdução

            Este é um **guia** com *ênfase*, `código inline` e um [link](https://example.com/docs).

            > Uma citação importante para traduzir.

            - Item um
            - Item dois

            1. Passo primeiro
            2. Passo segundo

            | Recurso | Suporte |
            | --- | --- |
            | EPUB 3 | Completo |

            ```kotlin
            fun doNotTranslateThisCode(): String {
                return "UNTRANSLATED_CODE_SENTINEL"
            }
            ```

            # Capítulo Dois

            Texto final do segundo capítulo com caracteres especiais: 1 < 2 & 3 > 0.
            """.trimIndent(),
        )

        val out = File(tmp.root, "guide.epub")
        val meta = TextEpubPackager.write(
            source = src,
            output = out,
            format = TextInputFormat.MD,
            fallbackTitle = "fallback",
        )

        assertEquals("Guia Técnico de Kotlin", meta.title)
        assertEquals("Ada Lovelace", meta.author)
        assertEquals("pt-BR", meta.language)
        assertEquals(0, epubCheckErrors(out))

        Epub.open(out).use { epub ->
            assertEquals("Guia Técnico de Kotlin", epub.title)
            assertEquals(listOf("Ada Lovelace"), epub.authors)
            assertEquals("pt-BR", epub.language)
            assertEquals(2, epub.spine.size)

            val blocks = epub.extractBlocks(ContentFilterRules.DEFAULT)
            val allText = blocks.blocks.joinToString("\n") { it.text }
            assertFalse("Frontmatter must not appear in translatable blocks", allText.contains("Ada Lovelace"))
            assertFalse("Fenced code block must be excluded by default filter", allText.contains("UNTRANSLATED_CODE_SENTINEL"))
            assertTrue("Heading must be translatable", allText.contains("Introdução"))
            assertTrue("Paragraph must be translatable", allText.contains("guia"))
            assertTrue("Blockquote must be translatable", allText.contains("citação importante"))
            assertTrue("List item must be translatable", allText.contains("Item um"))
            assertTrue("Table cell must be translatable", allText.contains("Completo"))
            assertTrue("Second chapter must be translatable", allText.contains("Capítulo Dois"))
        }
    }

    @Test
    fun rejectsEmptyWhitespaceOnlyAndBinaryInputs() {
        val empty = tmp.newFile("empty.txt").apply { writeText("   \n\t\n  ") }
        val binary = tmp.newFile("bin.txt").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01)) }

        for (file in listOf(empty, binary)) {
            val out = File(tmp.root, "${file.name}.epub")
            try {
                TextEpubPackager.write(file, out, TextInputFormat.TXT, "Fallback")
                fail("Expected EpubException for ${file.name}")
            } catch (_: EpubException) {
                assertFalse("Output EPUB must be cleaned up on error", out.exists())
            }
        }
    }
}
