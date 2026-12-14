package io.github.playertwo1.bookconverter.data

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import java.io.File
import java.io.IOException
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

    fun write(sourcePageCount: Int, pages: List<ReviewedPdfPage>, title: String, output: File): EditablePdfReport {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) < 13) {
            throw IOException("PDF editável indisponível: esta instalação não consegue verificar texto PDF (API 35 necessária)")
        }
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

        output.parentFile?.let { parent -> if (!parent.exists() && !parent.mkdirs()) throw IOException("Não foi possível criar a pasta de saída") }
        val staged = File.createTempFile(".editable-pdf-", ".pdf", output.absoluteFile.parentFile)
        try {
            staged.outputStream().use { outStream ->
                PdfExporter.writeTo(text, outStream, title.trim())
            }
            verifyTextLayer(staged, pages.flatMap { listOf(it.text, it.unreadableMarker.orEmpty()) }.filter { it.isNotBlank() })
            if (!staged.renameTo(output)) throw IOException("Não foi possível finalizar o PDF editável validado")
            return EditablePdfReport(output, pages.size, totalBytes, extractedTextVerified = true)
        } catch (error: Throwable) {
            staged.delete()
            throw error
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
        val normalized = normalize(extracted)
        if (expectedTexts.any { normalize(it).isNotEmpty() && !normalized.contains(normalize(it)) }) {
            throw IOException("A camada de texto do PDF reconstruído não contém toda a transcrição revisada")
        }
        if (extracted.isBlank()) throw IOException("O PDF não contém texto visível e extraível")
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).replace(Regex("\\s+"), " ").trim()
}
