package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.ChunkTranslationInput
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.epub.ExportValidationReport
import java.io.File

internal object EpubExportPipeline {
    private val UNSAFE_TITLE_CHARS = Regex("[^a-zA-Z0-9._-]")
    private const val MAX_SAFE_TITLE_LENGTH = 50
    private const val DEFAULT_SAFE_TITLE = "livro"

    fun sanitizeTitle(title: String?): String = (title ?: DEFAULT_SAFE_TITLE)
        .replace(UNSAFE_TITLE_CHARS, "_")
        .trim('_')
        .take(MAX_SAFE_TITLE_LENGTH)
        .ifBlank { DEFAULT_SAFE_TITLE }

    fun epubFileName(
        safeTitle: String,
        mode: EpubExportMode = EpubExportMode.MONOLINGUAL,
    ): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "$safeTitle-pt-BR.epub"
        EpubExportMode.BILINGUAL -> "$safeTitle-bilingual.epub"
    }

    fun toChunkInputs(chunks: List<TranslationChunk>): List<ChunkTranslationInput> =
        chunks.map { chunk ->
            ChunkTranslationInput(
                spineIndex = chunk.spineIndex,
                startBlockIndex = chunk.startBlockIndex,
                endBlockIndex = chunk.endBlockIndex,
                blockCount = chunk.blockCount,
                translatedText = chunk.translatedText,
            )
        }

    inline fun <T> withTempExport(
        originalFile: File,
        exportsDir: File,
        tempFileName: String,
        chunks: List<TranslationChunk>,
        mode: EpubExportMode = EpubExportMode.MONOLINGUAL,
        bilingualStyle: BilingualStyleConfig = BilingualStyleConfig(),
        noinline onInvalidReport: ((ExportValidationReport) -> Unit)? = null,
        noinline exporter: (File, File, List<ChunkTranslationInput>, EpubExportMode, BilingualStyleConfig) -> ExportValidationReport =
            EpubExporter::exportPtBrFromChunks,
        block: (tempFile: File, report: ExportValidationReport) -> T,
    ): T {
        if (!originalFile.exists()) {
            error("Arquivo original não encontrado: ${originalFile.path}")
        }
        val chunkInputs = toChunkInputs(chunks)
        exportsDir.mkdirs()
        val tempOut = File(exportsDir, tempFileName)
        return try {
            val report = exporter(originalFile, tempOut, chunkInputs, mode, bilingualStyle)
            if (!report.valid) {
                onInvalidReport?.invoke(report)
                error("EPUB não aprovado na validação: ${report.issues.joinToString("; ")}")
            }
            block(tempOut, report)
        } finally {
            tempOut.delete()
        }
    }

    fun exportToFile(
        originalFile: File,
        outputFile: File,
        chunks: List<TranslationChunk>,
        mode: EpubExportMode = EpubExportMode.MONOLINGUAL,
        bilingualStyle: BilingualStyleConfig = BilingualStyleConfig(),
        exporter: (File, File, List<ChunkTranslationInput>, EpubExportMode, BilingualStyleConfig) -> ExportValidationReport =
            EpubExporter::exportPtBrFromChunks,
    ): ExportValidationReport {
        if (!originalFile.exists()) {
            error("Arquivo original não encontrado: ${originalFile.path}")
        }
        val chunkInputs = toChunkInputs(chunks)
        outputFile.parentFile?.mkdirs()
        val report = exporter(originalFile, outputFile, chunkInputs, mode, bilingualStyle)
        if (!report.valid) {
            outputFile.delete()
        }
        return report
    }
}
