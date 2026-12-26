package io.github.playertwo1.bookconverter.data

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.Normalizer

data class ReviewedPdfPage(
    val stableId: String,
    val sourcePage: Int,
    val text: String,
    val unreadableMarker: String? = null,
)

data class EditablePdfReport(val output: File, val pages: Int, val textBytes: Long, val extractedTextVerified: Boolean)

/** Builds a new PDF from reviewed text only; it never embeds or overwrites the scanned source. */
object PdfEditableExporter {
    const val MAX_PAGES = 500
    const val MAX_REVIEWED_TEXT_BYTES = 4L * 1024 * 1024
    private const val REQUIRED_S_EXTENSION_VERSION = 13
    private val PDF_HEADER_BYTES = "%PDF-".toByteArray(Charsets.US_ASCII)
    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * Returns whether the current Android runtime supports automated PDF text-layer verification
     * via [PdfRenderer.Page.getTextContents] (Android 15 / API 35+ with S extension >= 13).
     */
    fun isTextLayerVerificationSupported(
        sdkInt: Int = Build.VERSION.SDK_INT,
        sExtensionVersionProvider: () -> Int = { SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) },
    ): Boolean = sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
        sExtensionVersionProvider() >= REQUIRED_S_EXTENSION_VERSION

    fun write(sourcePageCount: Int, pages: List<ReviewedPdfPage>, title: String, output: File): EditablePdfReport = writeInternal(
        sourcePageCount = sourcePageCount,
        pages = pages,
        title = title,
        output = output,
    )

    internal fun writeInternal(
        sourcePageCount: Int,
        pages: List<ReviewedPdfPage>,
        title: String,
        output: File,
        textLayerVerificationSupported: Boolean = isTextLayerVerificationSupported(),
        pdfWriter: (text: String, out: OutputStream, title: String?) -> Unit = { body, out, docTitle ->
            PdfExporter.writeTo(body, out, docTitle, maxPages = MAX_PAGES)
        },
        textLayerVerifier: (file: File, expectedTexts: List<String>) -> Unit = { file, expected ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= REQUIRED_S_EXTENSION_VERSION
            ) {
                verifyTextLayer(file, expected)
            } else {
                throw IOException("Verificação automática da camada de texto requer Android 15 (API 35)")
            }
        },
        structuralValidator: (file: File) -> Unit = ::validatePdfStructure,
    ): EditablePdfReport {
        require(sourcePageCount in 1..MAX_PAGES && pages.size == sourcePageCount) { "Informe as $sourcePageCount páginas revisadas (limite $MAX_PAGES)" }
        require(title.isNotBlank()) { "Informe um título" }
        require(output.name.endsWith(".pdf", ignoreCase = true)) { "O destino precisa terminar em .pdf" }
        require(pages.map { it.stableId }.distinct().size == pages.size && pages.all { it.stableId.isNotBlank() }) {
            "IDs de página ausentes ou duplicados"
        }
        require(pages.map { it.sourcePage } == (1..sourcePageCount).toList()) {
            "Há página ausente, duplicada ou fora de ordem"
        }
        require(!output.exists()) { "O destino já existe; escolha outro nome para preservar o arquivo existente" }

        val (text, totalBytes) = assembleReviewedText(pages)
        ensureOutputDirectory(output)
        val staged = File.createTempFile(".editable-pdf-", ".pdf", output.absoluteFile.parentFile)
        try {
            staged.outputStream().use { outStream ->
                pdfWriter(text, outStream, title.trim())
            }
            val verified = if (textLayerVerificationSupported) {
                textLayerVerifier(staged, pages.flatMap { listOf(it.text, it.unreadableMarker.orEmpty()) }.filter { it.isNotBlank() })
                true
            } else {
                structuralValidator(staged)
                false
            }
            if (!staged.renameTo(output)) throw IOException("Não foi possível finalizar o PDF editável validado")
            return EditablePdfReport(output, pages.size, totalBytes, extractedTextVerified = verified)
        } catch (error: Throwable) {
            staged.delete()
            throw error
        }
    }

    private fun assembleReviewedText(pages: List<ReviewedPdfPage>): Pair<String, Long> {
        var totalBytes = 0L
        val text = buildString {
            pages.forEach { page ->
                val content = page.text.trim()
                val marker = page.unreadableMarker?.trim().orEmpty()
                require(content.isNotEmpty() || marker.isNotEmpty()) { "Página ${page.sourcePage} sem texto ou marcador de trecho ilegível" }
                totalBytes += content.toByteArray(Charsets.UTF_8).size + marker.toByteArray(Charsets.UTF_8).size
                require(totalBytes <= MAX_REVIEWED_TEXT_BYTES) { "Transcrição revisada ultrapassa 4 MiB" }
                if (isNotEmpty()) append("\n\n")
                append("Página ").append(page.sourcePage).append('\n')
                if (content.isNotEmpty()) append(content)
                if (marker.isNotEmpty()) append("\n[").append(marker).append(']')
            }
        }
        if (text.isBlank()) throw IOException("Nenhum texto revisado foi informado")
        return text to totalBytes
    }

    private fun ensureOutputDirectory(output: File) {
        output.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Não foi possível criar a pasta de saída")
            }
        }
    }

    internal fun validatePdfHeaderAndNonEmpty(file: File) {
        if (!file.exists() || file.length() <= 0L) {
            throw IOException("O PDF gerado está vazio")
        }
        val header = ByteArray(PDF_HEADER_BYTES.size)
        val read = file.inputStream().use { it.read(header) }
        if (read < PDF_HEADER_BYTES.size || !header.contentEquals(PDF_HEADER_BYTES)) {
            throw IOException("O arquivo gerado não possui cabeçalho PDF válido")
        }
    }

    private fun validatePdfStructure(file: File) {
        validatePdfHeaderAndNonEmpty(file)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            PdfRenderer(descriptor).use { renderer ->
                if (renderer.pageCount !in 1..MAX_PAGES) {
                    throw IOException("PDF reconstruído possui contagem de páginas inválida (limite $MAX_PAGES)")
                }
            }
        } finally {
            runCatching { descriptor.close() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
    private fun verifyTextLayer(file: File, expectedTexts: List<String>) {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val extracted = try {
            PdfRenderer(descriptor).use { renderer ->
                if (renderer.pageCount !in 1..MAX_PAGES) throw IOException("PDF reconstruído ultrapassa o limite de $MAX_PAGES páginas")
                buildString {
                    for (index in 0 until renderer.pageCount) {
                        renderer.openPage(index).use { page -> page.textContents.forEach { append(it.text).append('\n') } }
                    }
                }
            }
        } finally {
            runCatching { descriptor.close() }
        }
        verifyExtractedTextContainsAll(extracted = extracted, expectedTexts = expectedTexts)
    }

    internal fun verifyExtractedTextContainsAll(extracted: String, expectedTexts: List<String>) {
        val normalized = normalize(extracted)
        var searchCursor = 0
        for (expected in expectedTexts) {
            val needle = normalize(expected)
            if (needle.isEmpty()) continue
            val found = normalized.indexOf(needle, startIndex = searchCursor)
            if (found >= 0) {
                searchCursor = found + needle.length
            } else if (searchCursor > 0 && normalized.indexOf(needle) >= 0) {
                // Out-of-order text run fallback: keep searchCursor monotonic.
            } else {
                throw IOException("A camada de texto do PDF reconstruído não contém toda a transcrição revisada")
            }
        }
        if (extracted.isBlank()) throw IOException("O PDF não contém texto visível e extraível")
    }

    private fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC).replace(WHITESPACE_REGEX, " ").trim()
}
