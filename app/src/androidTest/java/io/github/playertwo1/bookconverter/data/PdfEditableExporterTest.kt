package io.github.playertwo1.bookconverter.data

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfEditableExporterTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun generatedPdfHasVisibleExtractableTextAndOrderedReviewedPages() {
        assumeTrue("Verificação de texto requer Android 15 / API 35", Build.VERSION.SDK_INT >= 35)
        val output = File(context.cacheDir, "editable-${System.nanoTime()}.pdf")
        try {
            val report = PdfEditableExporter.write(
                sourcePageCount = 2,
                title = "Reconstrução revisada",
                output = output,
                pages = listOf(
                    ReviewedPdfPage("page-1", 1, "A reunião começa às 9h."),
                    ReviewedPdfPage("page-2", 2, "Texto conferido", "Trecho ilegível na imagem"),
                ),
            )
            assertTrue(report.extractedTextVerified)
            assertEquals(2, report.pages)
            val descriptor = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY)
            val extracted = try {
                PdfRenderer(descriptor).use { renderer ->
                    buildString {
                        for (index in 0 until renderer.pageCount) {
                            renderer.openPage(index).use { page -> page.textContents.forEach { append(it.text).append('\n') } }
                        }
                    }
                }
            } finally {
                descriptor.close()
            }
            assertTrue(extracted.contains("A reunião começa às 9h."))
            assertTrue(extracted.contains("Trecho ilegível na imagem"))
        } finally {
            output.delete()
        }
    }

    @Test
    fun pdfExporterAbortsBeforeExceedingMaxPagesAndWritesZeroBytes() {
        val output = File(context.cacheDir, "max-pages-abort-${System.nanoTime()}.pdf")
        val multiPageText = (1..200).joinToString("\n\n") { idx ->
            "Parágrafo $idx com texto em português acentuado para ultrapassar facilmente o limite de duas páginas A4."
        }
        try {
            var caught: java.io.IOException? = null
            try {
                output.outputStream().use { out ->
                    PdfExporter.writeTo(multiPageText, out, title = "Limite de Páginas", maxPages = 2)
                }
            } catch (e: java.io.IOException) {
                caught = e
            }
            assertTrue("Expected IOException when exceeding maxPages", caught != null)
            assertEquals("Stream must receive zero bytes on early abort", 0L, output.length())
        } finally {
            output.delete()
        }
    }
}
