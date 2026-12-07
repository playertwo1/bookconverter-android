package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.PdfEpubPackager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class PdfEpubPackagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun writesOrderedEpubAndRejectsUnconfirmedMissingPages() {
        val output = tmp.newFile("pdf-text.epub")
        PdfEpubPackager.write(
            output = output,
            pageCount = 3,
            title = "Documento de teste",
            language = null,
        ) { page -> listOf("Primeira página", "Segunda parte 1\n\nSegunda parte 2", "Terceira página")[page] }

        val book = Epub.read(output.readBytes())
        assertEquals(3, book.spine.size)
        assertEquals("Documento de teste", book.title)
        assertEquals("Terceira página", book.blocks().last().text)
        assertEquals(listOf("Página 2", "Segunda parte 1", "Segunda parte 2"), book.blocks().filter { it.spineIndex == 1 }.map { it.text })
        assertEquals(listOf("Páginas 1–3"), book.toc.map { it.title })
        ZipInputStream(ByteArrayInputStream(output.readBytes())).use { zip ->
            assertEquals("mimetype", zip.nextEntry?.name)
        }

        val incomplete = tmp.newFile("pdf-incomplete.epub")
        try {
            PdfEpubPackager.write(incomplete, 2, "Incompleto", null) { if (it == 0) "Texto" else "" }
            fail("Página sem texto exige consentimento explícito")
        } catch (_: EpubException) {
            assertFalse("Saída parcial não deve permanecer", incomplete.exists() && incomplete.length() > 0)
        }
    }
}
