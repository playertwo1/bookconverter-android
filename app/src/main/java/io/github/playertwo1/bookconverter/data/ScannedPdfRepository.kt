package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

data class StagedScannedPdf(
    val docHash: String,
    val displayName: String,
    val pageCount: Int,
    val byteSize: Long,
    val stagedFile: File,
)

internal data class SourcePdfMetadata(
    val displayName: String?,
    val sizeBytes: Long?,
)

internal data class StagedCopyResult(
    val docHash: String,
    val byteSize: Long,
)

internal interface PdfPageRenderBackend<T> : Closeable {
    val pageCount: Int
    fun renderPage(pageNumber: Int, maxDimensionPx: Int): T
}

internal class SerializedRenderSession<T>(
    private val backend: PdfPageRenderBackend<T>,
) : Closeable {
    private val renderMutex = Mutex()
    private val nativeLock = Any()
    private val closed = AtomicBoolean(false)

    suspend fun renderPage(pageNumber: Int, maxDimensionPx: Int): T = renderMutex.withLock {
        synchronized(nativeLock) {
            check(!closed.get()) { "Sessão de renderização já encerrada" }
            require(pageNumber in 1..backend.pageCount) { "Página $pageNumber fora do documento" }
            backend.renderPage(pageNumber, maxDimensionPx)
        }
    }

    suspend fun renderPageEncoded(
        pageNumber: Int,
        maxDimensionPx: Int,
        encode: (T, Int) -> ByteArray,
        recycle: (T) -> Unit = {},
    ): ByteArray {
        val page = renderPage(pageNumber, maxDimensionPx)
        try {
            return encode(page, pageNumber)
        } finally {
            recycle(page)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(nativeLock) {
            backend.close()
        }
    }
}

class PdfRenderSession internal constructor(
    private val session: SerializedRenderSession<Bitmap>,
    private val compressJpeg: (Bitmap, Int) -> ByteArray = ::compressBitmapToJpeg,
) : Closeable {
    suspend fun renderPageBitmap(
        pageNumber: Int,
        maxDimensionPx: Int = ScannedPdfRepository.PREVIEW_DIMENSION_PX,
    ): Bitmap = session.renderPage(pageNumber, maxDimensionPx)

    suspend fun renderPageJpeg(pageNumber: Int): ByteArray = session.renderPageEncoded(
        pageNumber = pageNumber,
        maxDimensionPx = ScannedPdfRepository.MAX_RENDER_DIMENSION_PX,
        encode = compressJpeg,
        recycle = { it.recycle() },
    )

    override fun close() {
        session.close()
    }
}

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
        const val DISK_SPACE_CHECK_INTERVAL_BYTES = 4L * 1024 * 1024
        const val MAX_RENDER_DIMENSION_PX = 1600
        const val PREVIEW_DIMENSION_PX = 900
        const val STALE_CACHE_TTL_MILLIS = 24L * 60 * 60 * 1000
    }

    fun stageAndInspect(uri: Uri): StagedScannedPdf {
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw IOException("Não foi possível preparar pasta temporária")
        }

        val metadata = resolveSourceMetadata(uri)
        val displayName = metadata.displayName ?: "documento.pdf"
        val (tempStage, copied) = stageStreamWithLimits(
            workDir = workDir,
            reportedSizeBytes = metadata.sizeBytes,
            usableSpaceProvider = { workDir.usableSpace },
            openInput = {
                appContext.contentResolver.openInputStream(uri)
                    ?: throw IOException("Não foi possível abrir o PDF selecionado")
            },
        )

        try {
            val pageCount = inspectPageCount(tempStage)
            val finalStage = File(workDir, "${copied.docHash}.pdf")
            commitTempStageToFinal(tempStage = tempStage, finalStage = finalStage)
            return StagedScannedPdf(
                docHash = copied.docHash,
                displayName = displayName,
                pageCount = pageCount,
                byteSize = copied.byteSize,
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

    fun openRenderSession(stagedFile: File): PdfRenderSession {
        val descriptor = ParcelFileDescriptor.open(stagedFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (error: Throwable) {
            runCatching { descriptor.close() }
            throw error
        }
        return PdfRenderSession(
            session = SerializedRenderSession(AndroidPdfRenderBackend(descriptor, renderer)),
        )
    }

    fun renderPageJpeg(stagedFile: File, pageNumber: Int): ByteArray {
        val bitmap = renderPageBitmap(stagedFile, pageNumber, MAX_RENDER_DIMENSION_PX)
        try {
            return compressBitmapToJpeg(bitmap, pageNumber)
        } finally {
            bitmap.recycle()
        }
    }

    fun renderPageBitmap(stagedFile: File, pageNumber: Int, maxDimensionPx: Int = PREVIEW_DIMENSION_PX): Bitmap {
        val descriptor = ParcelFileDescriptor.open(stagedFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            return PdfRenderer(descriptor).use { renderer ->
                renderPageFromRenderer(renderer, pageNumber, maxDimensionPx)
            }
        } finally {
            runCatching { descriptor.close() }
        }
    }

    fun cleanupStaged(docHash: String?) {
        if (docHash.isNullOrBlank()) return
        File(workDir, "$docHash.pdf").delete()
    }

    fun sweepStaleWorkFiles(
        activeDocHash: String? = null,
        cutoffMillis: Long = System.currentTimeMillis() - STALE_CACHE_TTL_MILLIS,
    ) {
        sweepStaleScannedPdfWorkDir(
            workDir = workDir,
            cutoffMillis = cutoffMillis,
            activeDocHash = activeDocHash,
        )
    }

    private fun resolveSourceMetadata(uri: Uri): SourcePdfMetadata = runCatching {
        appContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use SourcePdfMetadata(null, null)
            val nameCol = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameCol >= 0 && !cursor.isNull(nameCol)) {
                cursor.getString(nameCol)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                cursor.getLong(sizeCol).takeIf { it >= 0L }
            } else {
                null
            }
            SourcePdfMetadata(displayName = name, sizeBytes = size)
        }
    }.getOrNull() ?: SourcePdfMetadata(null, null)
}

private class AndroidPdfRenderBackend(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) : PdfPageRenderBackend<Bitmap> {
    override val pageCount: Int
        get() = renderer.pageCount

    override fun renderPage(pageNumber: Int, maxDimensionPx: Int): Bitmap = renderPageFromRenderer(renderer, pageNumber, maxDimensionPx)

    override fun close() {
        try {
            renderer.close()
        } finally {
            runCatching { descriptor.close() }
        }
    }
}

private fun renderPageFromRenderer(
    renderer: PdfRenderer,
    pageNumber: Int,
    maxDimensionPx: Int,
): Bitmap {
    require(pageNumber in 1..renderer.pageCount) { "Página $pageNumber fora do documento" }
    return renderer.openPage(pageNumber - 1).use { page ->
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

private fun compressBitmapToJpeg(bitmap: Bitmap, pageNumber: Int): ByteArray {
    for (quality in listOf(85, 72, 58, 42)) {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        val bytes = baos.toByteArray()
        if (bytes.size <= PdfTranscriptionWorkflow.MAX_PAGE_IMAGE_BYTES) {
            return bytes
        }
    }
    throw IOException("A imagem renderizada da página $pageNumber excede o limite de 5 MiB")
}

internal fun validateUpfrontStagingLimits(
    reportedSizeBytes: Long?,
    usableSpaceBytes: Long,
    maxSourceBytes: Long = ScannedPdfRepository.MAX_SOURCE_PDF_BYTES,
    minFreeBytes: Long = ScannedPdfRepository.MIN_FREE_BYTES,
) {
    if (reportedSizeBytes != null && reportedSizeBytes > maxSourceBytes) {
        throw IOException("O PDF ultrapassa o limite de 100 MiB")
    }
    val requiredFreeBytes = minFreeBytes + (reportedSizeBytes?.coerceAtLeast(0L) ?: 0L)
    if (usableSpaceBytes in 1 until requiredFreeBytes) {
        throw IOException("Espaço livre insuficiente no aparelho para processar o PDF")
    }
}

internal fun copyStreamToStage(
    input: InputStream,
    tempStage: File,
    usableSpaceProvider: () -> Long,
    maxSourceBytes: Long = ScannedPdfRepository.MAX_SOURCE_PDF_BYTES,
    minFreeBytes: Long = ScannedPdfRepository.MIN_FREE_BYTES,
    spaceCheckIntervalBytes: Long = ScannedPdfRepository.DISK_SPACE_CHECK_INTERVAL_BYTES,
): StagedCopyResult {
    var totalBytes = 0L
    var bytesSinceSpaceCheck = 0L
    val digest = MessageDigest.getInstance("SHA-256")
    tempStage.outputStream().use { out ->
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            totalBytes += read
            if (totalBytes > maxSourceBytes) {
                throw IOException("O PDF ultrapassa o limite de 100 MiB")
            }
            bytesSinceSpaceCheck += read
            if (bytesSinceSpaceCheck >= spaceCheckIntervalBytes) {
                bytesSinceSpaceCheck = 0L
                if (usableSpaceProvider() in 1 until minFreeBytes) {
                    throw IOException("Espaço insuficiente durante a leitura do PDF")
                }
            }
            digest.update(buffer, 0, read)
            out.write(buffer, 0, read)
        }
    }
    if (totalBytes == 0L) throw IOException("O arquivo selecionado está vazio")
    val docHash = digest.digest().joinToString("") { "%02x".format(it) }
    return StagedCopyResult(docHash = docHash, byteSize = totalBytes)
}

internal fun stageStreamWithLimits(
    workDir: File,
    reportedSizeBytes: Long?,
    usableSpaceProvider: () -> Long,
    openInput: () -> InputStream,
    maxSourceBytes: Long = ScannedPdfRepository.MAX_SOURCE_PDF_BYTES,
    minFreeBytes: Long = ScannedPdfRepository.MIN_FREE_BYTES,
    spaceCheckIntervalBytes: Long = ScannedPdfRepository.DISK_SPACE_CHECK_INTERVAL_BYTES,
): Pair<File, StagedCopyResult> {
    validateUpfrontStagingLimits(
        reportedSizeBytes = reportedSizeBytes,
        usableSpaceBytes = usableSpaceProvider(),
        maxSourceBytes = maxSourceBytes,
        minFreeBytes = minFreeBytes,
    )
    val tempStage = File.createTempFile("stage-", ".pdf", workDir)
    try {
        val result = openInput().use { stream ->
            copyStreamToStage(
                input = stream,
                tempStage = tempStage,
                usableSpaceProvider = usableSpaceProvider,
                maxSourceBytes = maxSourceBytes,
                minFreeBytes = minFreeBytes,
                spaceCheckIntervalBytes = spaceCheckIntervalBytes,
            )
        }
        return tempStage to result
    } catch (error: Throwable) {
        tempStage.delete()
        throw error
    }
}

internal fun commitTempStageToFinal(
    tempStage: File,
    finalStage: File,
    nowMillis: Long = System.currentTimeMillis(),
) {
    if (finalStage.exists()) {
        finalStage.setLastModified(nowMillis)
        tempStage.delete()
    } else if (!tempStage.renameTo(finalStage)) {
        tempStage.copyTo(finalStage, overwrite = true)
        tempStage.delete()
    }
}

internal fun sweepStaleScannedPdfWorkDir(
    workDir: File,
    cutoffMillis: Long,
    activeDocHash: String? = null,
) {
    if (!workDir.isDirectory) return
    val activeFileName = activeDocHash?.takeIf { it.isNotBlank() }?.let { "$it.pdf" }
    workDir.listFiles()?.forEach { entry ->
        if (!entry.isFile || !entry.name.endsWith(".pdf")) return@forEach
        if (activeFileName != null && entry.name == activeFileName) return@forEach
        if (entry.lastModified() < cutoffMillis) {
            runCatching { entry.delete() }
        }
    }
}
