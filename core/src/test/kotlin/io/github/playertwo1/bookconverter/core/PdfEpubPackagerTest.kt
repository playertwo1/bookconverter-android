package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.PdfEpubPackager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

class PdfEpubPackagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun writesOrderedEpubAndVerifiesStructureAndLanguage() {
        val output = tmp.newFile("pdf-text.epub")
        PdfEpubPackager.write(
            output = output,
            pageCount = 3,
            title = "Documento de teste",
            language = null,
        ) { page -> listOf("Primeira página", "Segunda parte 1\n\nSegunda parte 2", "Terceira página")[page] }

        val bytes = output.readBytes()
        val book = Epub.read(bytes)
        val verification = book.verify()
        assertEquals("3.0", book.version)
        assertEquals(3, book.spine.size)
        assertEquals(listOf("OEBPS/text/page-1.xhtml", "OEBPS/text/page-2.xhtml", "OEBPS/text/page-3.xhtml"), book.spine)
        assertEquals("Documento de teste", book.title)
        assertEquals("und", book.language)
        assertEquals("Terceira página", book.blocks().last().text)
        assertEquals(listOf("Página 2", "Segunda parte 1", "Segunda parte 2"), book.blocks().filter { it.spineIndex == 1 }.map { it.text })
        assertEquals(listOf("Páginas 1–3"), book.toc.map { it.title })
        assertEquals(0, verification.tocBroken)
        assertEquals(1.0, verification.coverage, 0.001)
        assertTrue(verification.blocks > 0)

        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            val first = zip.nextEntry
            assertEquals("mimetype", first?.name)
            assertEquals(ZipEntry.STORED, first?.method)
        }
    }

    @Test
    fun preservesExplicitOriginalLanguageWithoutForcingPortuguese() {
        val output = tmp.newFile("pdf-en.epub")
        PdfEpubPackager.write(
            output = output,
            pageCount = 1,
            title = "English Manual",
            language = "en",
        ) { "Single page content." }

        val book = Epub.read(output.readBytes())
        assertEquals("en", book.language)
        assertEquals(listOf("Página 1"), book.toc.map { it.title })
    }

    @Test
    fun splitsUntitledMultiRangeAndSupportsReliableChapterTitles() {
        val untitled = tmp.newFile("pdf-25.epub")
        PdfEpubPackager.write(
            output = untitled,
            pageCount = 25,
            title = "Sem capítulos",
            language = null,
        ) { idx -> "Conteúdo da página ${idx + 1}" }
        val untitledBook = Epub.read(untitled.readBytes())
        assertEquals(listOf("Páginas 1–20", "Páginas 21–25"), untitledBook.toc.map { it.title })
        assertEquals(listOf("OEBPS/text/page-1.xhtml", "OEBPS/text/page-21.xhtml"), untitledBook.toc.map { it.path })
        assertEquals(0, untitledBook.verify().tocBroken)

        val titled = tmp.newFile("pdf-chapters.epub")
        PdfEpubPackager.write(
            output = titled,
            pageCount = 5,
            title = "Com capítulos",
            language = null,
            chapterTitles = mapOf(1 to "Capítulo 1: A & B", 3 to "Capítulo 2 <Final>"),
        ) { idx -> "Texto ${idx + 1}" }
        val titledBook = Epub.read(titled.readBytes())
        assertEquals(listOf("Página 1", "Capítulo 1: A & B", "Capítulo 2 <Final>"), titledBook.toc.map { it.title })
        assertEquals(listOf("OEBPS/text/page-1.xhtml", "OEBPS/text/page-2.xhtml", "OEBPS/text/page-4.xhtml"), titledBook.toc.map { it.path })
        assertEquals(0, titledBook.verify().tocBroken)
    }

    @Test
    fun escapesXmlEntitiesAndStripsInvalidControlChars() {
        val output = tmp.newFile("pdf-xml.epub")
        PdfEpubPackager.write(
            output = output,
            pageCount = 1,
            title = "Guia <A & B> \"1\" '2'\u0000",
            language = null,
        ) { "Expressão: 2 < 3 & 4 > 1 \"ok\" 'sim'\u000B fim" }

        val book = Epub.read(output.readBytes())
        assertEquals("Guia <A & B> \"1\" '2'", book.title)
        assertTrue(book.blocks().any { it.text == "Expressão: 2 < 3 & 4 > 1 \"ok\" 'sim' fim" })
        assertEquals(0, book.verify().tocBroken)
    }

    @Test
    fun handlesMixedPdfConsentAndRejectsEmptyOrUnconfirmedMissingPages() {
        val unconfirmed = tmp.newFile("pdf-unconfirmed.epub")
        try {
            PdfEpubPackager.write(unconfirmed, 2, "Misto", null) { if (it == 0) "Texto" else "" }
            fail("Página sem texto exige consentimento explícito")
        } catch (_: EpubException) {
            assertFalse("Saída parcial não deve permanecer", unconfirmed.exists() && unconfirmed.length() > 0)
        }

        val confirmed = tmp.newFile("pdf-mixed-ok.epub")
        PdfEpubPackager.write(
            output = confirmed,
            pageCount = 2,
            title = "Misto confirmado",
            language = null,
            incompletePages = setOf(1),
        ) { if (it == 0) "Página com texto" else "" }
        val mixedBook = Epub.read(confirmed.readBytes())
        assertEquals(2, mixedBook.spine.size)
        assertTrue(mixedBook.blocks().any { it.spineIndex == 1 && it.text.contains("sem texto extraível") })
        assertEquals(0, mixedBook.verify().tocBroken)

        val allBlank = tmp.newFile("pdf-blank.epub")
        try {
            PdfEpubPackager.write(allBlank, 2, "Vazio", null, incompletePages = setOf(0, 1)) { "" }
            fail("PDF sem texto extraível não pode gerar EPUB vazio")
        } catch (_: EpubException) {
            assertFalse("EPUB vazio não deve permanecer", allBlank.exists() && allBlank.length() > 0)
        }
    }

    @Test
    fun rollsBackOutputOnCancellationOrLimitExceeded() {
        val cancelled = tmp.newFile("pdf-cancel.epub")
        try {
            PdfEpubPackager.write(cancelled, 3, "Cancelado", null) { page ->
                if (page == 1) throw IllegalStateException("Cancelado pelo usuário")
                "Página $page"
            }
            fail("Exceção durante extração deve propagar")
        } catch (_: IllegalStateException) {
            assertFalse("Saída parcial deve ser removida no cancelamento", cancelled.exists() && cancelled.length() > 0)
        }

        val overPages = tmp.newFile("pdf-over-pages.epub")
        try {
            PdfEpubPackager.write(overPages, PdfEpubPackager.MAX_PAGES + 1, "Grande", null) { "x" }
            fail("Acima de MAX_PAGES deve ser rejeitado")
        } catch (_: IllegalArgumentException) {
            assertEquals(0L, overPages.length())
        }

        val overBytes = tmp.newFile("pdf-over-bytes.epub")
        val chunk = "A".repeat(1024 * 1024)
        try {
            PdfEpubPackager.write(overBytes, 21, "Pesado", null) { chunk }
            fail("Texto acima de MAX_EXTRACTED_BYTES deve ser rejeitado")
        } catch (_: IllegalArgumentException) {
            assertFalse("Saída parcial não deve permanecer ao estourar limite de bytes", overBytes.exists() && overBytes.length() > 0)
        }
    }
}
