package io.github.playertwo1.bookconverter.data

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class PdfTextSourceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun syntheticPdf(text: String?): File {
        val file = File(context.cacheDir, "synthetic-${System.nanoTime()}.pdf")
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
            if (text != null) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f }
                page.canvas.drawText(text, 48f, 72f, paint)
            }
            document.finishPage(page)
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }

    @Test
    fun extractsNativeTextAndLeavesImageOnlyPageUnrecognized() {
        assumeTrue("getTextContents requer API 35", Build.VERSION.SDK_INT >= 35)
        val textPdf = syntheticPdf("A reunião começa às 9h.")
        val scanPdf = syntheticPdf(null)
        try {
            PdfTextSourceFactory.open(context.contentResolver, Uri.fromFile(textPdf), context.cacheDir).use { source ->
                assertEquals(1, source.pageCount)
                assertTrue(source.textForPage(0).contains("A reunião começa às 9h."))
            }
            PdfTextSourceFactory.open(context.contentResolver, Uri.fromFile(scanPdf), context.cacheDir).use { source ->
                assertEquals("Imagem de página não vira texto extraído", "", source.textForPage(0))
            }
        } finally {
            textPdf.delete()
            scanPdf.delete()
        }
    }

    @Test
    fun api34GetsAnExplicitUnavailableMessage() {
        assumeTrue(Build.VERSION.SDK_INT == 34)
        try {
            PdfTextSourceFactory.open(context.contentResolver, Uri.parse("content://unused"), context.cacheDir)
            throw AssertionError("API 34 deve recusar extração até existir adaptador verificado")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("Android 15"))
        }
    }

}
