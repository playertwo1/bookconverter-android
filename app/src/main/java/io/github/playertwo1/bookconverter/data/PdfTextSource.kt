package io.github.playertwo1.bookconverter.data

import android.content.ContentResolver
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.content.PdfPageTextContent
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.os.ext.SdkExtensions
import android.provider.OpenableColumns
import java.io.Closeable
import java.io.File
import java.io.IOException

data class PdfSourceInfo(val name: String, val sizeBytes: Long?)

/** Text extraction is deliberately API 35+, backed only by PdfRenderer's PDF text layer. */
interface PdfTextSource : Closeable {
    val pageCount: Int
    fun textForPage(index: Int): String
}

object PdfTextSourceFactory {
    const val MIN_SUPPORTED_SDK = 35
    const val MAX_FILE_BYTES = 100L * 1024 * 1024
    const val MAX_PAGES = 500

    fun isSupportedApi(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= MIN_SUPPORTED_SDK

    fun validateApi(sdkInt: Int = Build.VERSION.SDK_INT) {
        if (!isSupportedApi(sdkInt)) {
            throw IOException("Extração de texto PDF requer Android 15 (API 35) nesta versão")
        }
    }

    fun validateSizeLimit(sizeBytes: Long?) {
        if (sizeBytes != null && sizeBytes > MAX_FILE_BYTES) {
            throw IOException("PDF excede o limite de 100 MiB")
        }
    }

    fun validatePdfHeader(head: ByteArray, length: Int = head.size) {
        if (length < 5 || String(head, 0, 5, Charsets.US_ASCII) != "%PDF-") {
            throw IOException("O arquivo selecionado não é um PDF válido")
        }
    }

    fun validatePageCount(pageCount: Int) {
        if (pageCount !in 1..MAX_PAGES) {
            throw IOException("PDF deve conter de 1 a $MAX_PAGES páginas")
        }
    }

    fun info(resolver: ContentResolver, uri: Uri): PdfSourceInfo {
        var name = "documento.pdf"
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameColumn >= 0) name = cursor.getString(nameColumn)?.takeIf { it.isNotBlank() } ?: name
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn)
            }
        }
        validateSizeLimit(size)
        return PdfSourceInfo(name, size)
    }

    fun stage(resolver: ContentResolver, uri: Uri, cacheDir: File): File {
        validateApi()
        val sourceSize = info(resolver, uri).sizeBytes ?: 0L
        val minimumFree = sourceSize + 8L * 1024 * 1024
        if (StatFs(cacheDir.absolutePath).availableBytes < minimumFree) throw IOException("Espaço livre insuficiente para processar o PDF com segurança")
        val privateCopy = File.createTempFile("pdf-source-", ".pdf", cacheDir)
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("Não foi possível abrir o PDF selecionado")
            input.use { source ->
                val head = ByteArray(5)
                var headSize = 0
                while (headSize < head.size) {
                    val count = source.read(head, headSize, head.size - headSize)
                    if (count < 0) break
                    headSize += count
                }
                validatePdfHeader(head, headSize)
                var total = headSize.toLong()
                privateCopy.outputStream().use { output ->
                    output.write(head, 0, headSize)
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        validateSizeLimit(total)
                        output.write(buffer, 0, count)
                    }
                }
            }
            openPrivateCopy(privateCopy).close()
            return privateCopy
        } catch (error: Throwable) {
            privateCopy.delete()
            if (error is IOException) throw error
            throw IOException("Falha ao abrir o PDF: ${error.message ?: error.javaClass.simpleName}", error)
        }
    }

    fun open(resolver: ContentResolver, uri: Uri, cacheDir: File): PdfTextSource = openPrivateCopy(stage(resolver, uri, cacheDir), deleteWhenClosed = true)

    fun openPrivateCopy(privateCopy: File, deleteWhenClosed: Boolean = false): PdfTextSource {
        if (!privateCopy.isFile || privateCopy.length() !in 5..MAX_FILE_BYTES) throw IOException("Cópia privada do PDF ausente ou inválida")
        val descriptor = ParcelFileDescriptor.open(privateCopy, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (error: Exception) {
            descriptor.close()
            throw IOException("PDF protegido por senha, corrompido ou ilegível", error)
        }
        try {
            validatePageCount(renderer.pageCount)
        } catch (error: IOException) {
            renderer.close()
            throw error
        }
        return AndroidPdfTextSource(renderer, privateCopy, deleteWhenClosed)
    }
}

private class AndroidPdfTextSource(
    private val renderer: PdfRenderer,
    private val privateCopy: File,
    private val deleteWhenClosed: Boolean,
) : PdfTextSource {
    override val pageCount: Int get() = renderer.pageCount

    override fun textForPage(index: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) < 13) {
            throw IOException("Extração de texto PDF requer Android 15 (API 35) nesta versão")
        }
        require(index in 0 until pageCount) { "Página fora do PDF" }
        val page = renderer.openPage(index)
        return try {
            val content: List<PdfPageTextContent> = page.textContents
            content.withIndex()
                .sortedWith(compareBy({ it.value.bounds.minOfOrNull { bound -> bound.top } ?: Float.MAX_VALUE }, { it.value.bounds.minOfOrNull { bound -> bound.left } ?: Float.MAX_VALUE }, { it.index }))
                .map { content -> sanitizeXml10(content.value.text).trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n\n")
        } finally {
            page.close()
        }
    }

    override fun close() {
        try {
            renderer.close()
        } finally {
            if (deleteWhenClosed) privateCopy.delete()
        }
    }
}

private fun sanitizeXml10(value: String): String = buildString {
    value.codePoints().forEach { codePoint ->
        if (codePoint == 0x9 ||
            codePoint == 0xA ||
            codePoint == 0xD ||
            codePoint in 0x20..0xD7FF ||
            codePoint in 0xE000..0xFFFD ||
            codePoint in 0x10000..0x10FFFF
        ) {
            appendCodePoint(codePoint)
        }
    }
}
