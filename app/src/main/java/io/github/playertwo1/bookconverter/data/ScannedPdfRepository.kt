package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.roundToInt

data class StagedScannedPdf(
    val docHash: String,
    val displayName: String,
    val pageCount: Int,
    val byteSize: Long,
    val stagedFile: File,
)

/**
 * Reads a user-chosen PDF via SAF into a private staged file, validates limits/protection,
 * computes its SHA-256 (leaving the original untouched), and renders selected pages on demand.
 */
class ScannedPdfRepository(context: Context) {
    private val appContext = context.applicationContext
    private val workDir = File(appContext.cacheDir, "scanned-pdf-work")

    companion object {
        const val MAX_SOURCE_PDF_BYTES = 100L * 1024 * 1024
        const val MIN_FREE_BYTES = 20L * 1024 * 1024
        const val MAX_RENDER_DIMENSION_PX = 1600
        const val PREVIEW_DIMENSION_PX = 900
    }

    fun stageAndInspect(uri: Uri): StagedScannedPdf {
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw IOException("Não foi possível preparar pasta temporária")
        }
        val usableSpace = workDir.usableSpace
        if (usableSpace in 1 until MIN_FREE_BYTES) {
            throw IOException("Espaço livre insuficiente no aparelho para processar o PDF")
        }

        val displayName = resolveDisplayName(uri) ?: "documento.pdf"
        val tempStage = File.createTempFile("stage-", ".pdf", workDir)
        var totalBytes = 0L
        val digest = MessageDigest.getInstance("SHA-256")

        try {
            val input = appContext.contentResolver.openInputStream(uri)
                ?: throw IOException("Não foi possível abrir o PDF selecionado")
            input.use { stream ->
                tempStage.outputStream().use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        totalBytes += read
                        if (totalBytes > MAX_SOURCE_PDF_BYTES) {
                            throw IOException("O PDF ultrapassa o limite de 100 MiB")
                        }
                        if (workDir.usableSpace in 1 until MIN_FREE_BYTES) {
                            throw IOException("Espaço insuficiente durante a leitura do PDF")
                        }
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                    }
                }
            }
            if (totalBytes == 0L) throw IOException("O arquivo selecionado está vazio")

            val docHash = digest.digest().joinToString("") { "%02x".format(it) }
            val pageCount = inspectPageCount(tempStage)
            val finalStage = File(workDir, "$docHash.pdf")
            if (finalStage.exists()) {
                tempStage.delete()
            } else if (!tempStage.renameTo(finalStage)) {
                tempStage.copyTo(finalStage, overwrite = true)
                tempStage.delete()
            }
            return StagedScannedPdf(
                docHash = docHash,
                displayName = displayName,
                pageCount = pageCount,
                byteSize = totalBytes,
                stagedFile = finalStage,
            )
        } catch (error: Throwable) {
            tempStage.delete()
            throw error
        }
    }

    private fun inspectPageCount(file: File): Int {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return try {
            PdfRenderer(descriptor).use { renderer ->
                val count = renderer.pageCount
                if (count !in 1..PdfEditableExporter.MAX_PAGES) {
                    throw IOException("O documento tem $count páginas (limite de ${PdfEditableExporter.MAX_PAGES})")
                }
                count
            }
        } catch (sec: SecurityException) {
            throw IOException("PDF protegido por senha ou restrição não é suportado", sec)
        } catch (io: IOException) {
            throw io
        } catch (other: Exception) {
            throw IOException("Não foi possível ler o PDF: arquivo inválido ou corrompido", other)
        } finally {
            runCatching { descriptor.close() }
        }
    }

    fun renderPageJpeg(stagedFile: File, pageNumber: Int): ByteArray {
        val bitmap = renderPageBitmap(stagedFile, pageNumber, MAX_RENDER_DIMENSION_PX)
        try {
            for (quality in listOf(85, 72, 58, 42)) {
                val baos = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                val bytes = baos.toByteArray()
                if (bytes.size <= PdfTranscriptionWorkflow.MAX_PAGE_IMAGE_BYTES) {
                    return bytes
                }
            }
            throw IOException("A imagem renderizada da página $pageNumber excede o limite de 5 MiB")
        } finally {
            bitmap.recycle()
        }
    }

    fun renderPageBitmap(stagedFile: File, pageNumber: Int, maxDimensionPx: Int = PREVIEW_DIMENSION_PX): Bitmap {
        val descriptor = ParcelFileDescriptor.open(stagedFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            return PdfRenderer(descriptor).use { renderer ->
                require(pageNumber in 1..renderer.pageCount) { "Página $pageNumber fora do documento" }
                renderer.openPage(pageNumber - 1).use { page ->
                    val w = page.width.coerceAtLeast(1)
                    val h = page.height.coerceAtLeast(1)
                    val scale = maxDimensionPx.toFloat() / maxOf(w, h).toFloat()
                    val targetW = (w * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (h * scale).roundToInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    canvas.drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        } finally {
            runCatching { descriptor.close() }
        }
    }

    fun cleanupStaged(docHash: String?) {
        if (docHash.isNullOrBlank()) return
        File(workDir, "$docHash.pdf").delete()
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}
