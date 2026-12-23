package io.github.playertwo1.bookconverter.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PdfExporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun withTempPdfWritesFileRunsBlockAndDeletesOnSuccess() {
        val exportsDir = File(tmp.root, "nested/exports")
        assertFalse(exportsDir.exists())

        var capturedFile: File? = null
        var capturedContent: String? = null

        val result = PdfExporter.withTempPdf(
            exportsDir = exportsDir,
            text = "Texto traduzido",
            title = "Livro Teste",
            writer = { text, out, title ->
                out.write("$title|$text".toByteArray(Charsets.UTF_8))
            },
        ) { file ->
            capturedFile = file
            assertTrue("Temp PDF should exist inside block", file.exists())
            assertTrue("Temp PDF should be created in exportsDir", file.parentFile == exportsDir)
            assertTrue("Temp PDF should match expected prefix/suffix", file.name.startsWith("tmp_drive_") && file.name.endsWith(".pdf"))
            capturedContent = file.readText(Charsets.UTF_8)
            "ok"
        }

        assertEquals("ok", result)
        assertEquals("Livro Teste|Texto traduzido", capturedContent)
        assertNotNull(capturedFile)
        assertFalse("Temp PDF must be deleted after success", capturedFile!!.exists())
    }

    @Test
    fun withTempPdfDeletesTempFileWhenWriterThrows() {
        val exportsDir = File(tmp.root, "writer-fail")
        try {
            PdfExporter.withTempPdf(
                exportsDir = exportsDir,
                text = "Texto",
                title = null,
                writer = { _, out, _ ->
                    out.write("partial".toByteArray())
                    throw IOException("write boom")
                },
            ) {
                error("block should not run when writer fails")
            }
        } catch (e: IOException) {
            assertEquals("write boom", e.message)
        }

        val remaining = exportsDir.listFiles().orEmpty()
        assertTrue("No temp PDF files should remain after writer failure: ${remaining.toList()}", remaining.isEmpty())
    }

    @Test
    fun withTempPdfDeletesTempFileWhenBlockThrows() {
        val exportsDir = File(tmp.root, "block-fail")
        var capturedFile: File? = null

        try {
            PdfExporter.withTempPdf(
                exportsDir = exportsDir,
                text = "Texto",
                title = "Título",
                writer = { text, out, _ -> out.write(text.toByteArray()) },
            ) { file ->
                capturedFile = file
                assertTrue(file.exists())
                throw IllegalStateException("upload boom")
            }
        } catch (e: IllegalStateException) {
            assertEquals("upload boom", e.message)
        }

        assertNotNull(capturedFile)
        assertFalse("Temp PDF must be deleted when block fails", capturedFile!!.exists())
    }
}
