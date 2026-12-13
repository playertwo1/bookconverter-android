package io.github.playertwo1.bookconverter.core.epub

import io.github.playertwo1.bookconverter.core.translate.Prompt
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Report of structural validation performed on an exported EPUB (AC13). */
data class ExportValidationReport(
    val valid: Boolean,
    val spineCountOriginal: Int,
    val spineCountExported: Int,
    val totalBlocks: Int,
    val translatedBlocks: Int,
    val untranslatedBlocks: Int,
    val issues: List<String>,
    val warnings: List<String> = emptyList(),
)

/** Minimal input model representing a translation chunk for EPUB block mapping. */
data class ChunkTranslationInput(
    val spineIndex: Int,
    val startBlockIndex: Int,
    val endBlockIndex: Int,
    val blockCount: Int,
    val translatedText: String?,
)

typealias EpubBook = Epub

object EpubExporter {

    /**
     * Splits a chunk's translated text into individual block strings.
     * Uses [Prompt.decode] for standard marker-based text (⟦1⟧...⟦n⟧).
     * If [blockCount] is 1 and the manually-edited text does not contain marker ⟦1⟧,
     * accepts the trimmed text directly.
     * Returns null if [translatedText] is null/blank, [blockCount] <= 0, or decoding fails.
     */
    fun decodeChunkBlocks(translatedText: String?, blockCount: Int): List<String>? {
        if (translatedText.isNullOrBlank() || blockCount <= 0) return null
        if (blockCount == 1 && !translatedText.contains("⟦1⟧")) {
            return listOf(translatedText.trim())
        }
        return try {
            Prompt.decode(translatedText, blockCount)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Re-encodes a list of edited blocks into the marker-based format (⟦1⟧...\n\n⟦2⟧...)
     * compatible with [Prompt.decode].
     */
    fun encodeEditedBlocks(blocks: List<String>): String {
        if (blocks.isEmpty()) return ""
        return blocks.mapIndexed { index, block ->
            "⟦${index + 1}⟧\n$block"
        }.joinToString("\n\n")
    }

    /**
     * Converts a list of [ChunkTranslationInput]s into a map of blockId (`spineIndex:blockIndex`)
     * to translated inner HTML. Blocks belonging to pending or unparsable chunks are omitted,
     * so they naturally fall back to their original text during export.
     */
    fun buildBlockMapFromChunks(
        originalBook: EpubBook,
        chunkTranslations: List<ChunkTranslationInput>,
    ): Map<String, String> {
        val validBlockIds = originalBook.blocks().map { it.id }.toSet()
        val result = LinkedHashMap<String, String>()
        for (chunk in chunkTranslations) {
            val blocks = decodeChunkBlocks(chunk.translatedText, chunk.blockCount) ?: continue
            if (blocks.size == chunk.blockCount) {
                for (offset in 0 until chunk.blockCount) {
                    val blockId = "${chunk.spineIndex}:${chunk.startBlockIndex + offset}"
                    if (blockId in validBlockIds) {
                        result[blockId] = blocks[offset]
                    }
                }
            }
        }
        return result
    }

    private data class OriginalStructureSnapshot(
        val spine: List<String>,
        val declaredSpine: List<DeclaredSpineItem>,
        val tocWarnings: List<String>,
        val blockCountsBySpine: IntArray,
        val totalBlocks: Int,
    )

    fun buildBlockMapFromChunks(
        originalFile: File,
        chunkTranslations: List<ChunkTranslationInput>,
    ): Map<String, String> {
        return Epub.open(originalFile).use { book ->
            buildBlockMapFromChunks(book, chunkTranslations)
        }
    }

    /**
     * Exports a pt-BR EPUB by replacing blocks in [originalFile] with translations from
     * [translatedByBlockId], writing the result to [outputFile] and running structural
     * validation (AC13) to ensure 100% integrity.
     *
     * Rules:
     * - [originalFile] is NEVER modified.
     * - Untranslated blocks fall back to original HTML.
     * - Images, CSS, OPF, NCX/NAV, and uncompressed first-entry mimetype are preserved.
     * - Structural validation verifies spine count, block count, order, and non-empty chapters.
     */
    fun exportPtBr(
        originalFile: File,
        outputFile: File,
        translatedByBlockId: Map<String, String>,
    ): ExportValidationReport {
        require(originalFile.canonicalPath != outputFile.canonicalPath) {
            "originalFile e outputFile não podem ser o mesmo arquivo: originalFile não deve ser modificado"
        }
        require(originalFile.exists()) {
            "originalFile não existe: ${originalFile.absolutePath}"
        }

        val outputDir = outputFile.absoluteFile.parentFile ?: error("Diretório de saída inválido")
        if (!outputDir.exists() && !outputDir.mkdirs()) error("Não foi possível criar o diretório de exportação")
        val staged = File.createTempFile(".epub-export-", ".tmp", outputDir)
        try {
            val snapshot: OriginalStructureSnapshot
            val translatedBlocks: Int
            val untranslatedBlocks: Int
            val rewriteWarnings: List<String>

            Epub.open(originalFile).use { originalBook ->
                val blockCountsBySpine = IntArray(originalBook.spine.size)
                var totalBlocks = 0
                var translated = 0
                val originalBlocks = originalBook.blocks()
                for (block in originalBlocks) {
                    totalBlocks++
                    if (block.spineIndex in blockCountsBySpine.indices) {
                        blockCountsBySpine[block.spineIndex]++
                    }
                    if (translatedByBlockId[block.id]?.isNotBlank() == true) {
                        translated++
                    }
                }
                snapshot = OriginalStructureSnapshot(
                    spine = originalBook.spine,
                    declaredSpine = originalBook.declaredSpine,
                    tocWarnings = originalBook.tocWarnings,
                    blockCountsBySpine = blockCountsBySpine,
                    totalBlocks = totalBlocks,
                )
                translatedBlocks = translated
                untranslatedBlocks = totalBlocks - translated

                rewriteWarnings = originalBook.rewriteToFile(staged) { block ->
                    translatedByBlockId[block.id]?.takeIf { it.isNotBlank() }
                }.warnings
            }

            val report = try {
                Epub.open(staged).use { exportedBook ->
                    validateAgainstSnapshot(
                        original = snapshot,
                        exportedBook = exportedBook,
                        translatedBlocks = translatedBlocks,
                        untranslatedBlocks = untranslatedBlocks,
                    ).copy(warnings = (snapshot.tocWarnings + rewriteWarnings + exportedBook.tocWarnings).distinct())
                }
            } catch (e: Exception) {
                return ExportValidationReport(
                    valid = false,
                    spineCountOriginal = snapshot.spine.size,
                    spineCountExported = 0,
                    totalBlocks = snapshot.totalBlocks,
                    translatedBlocks = translatedBlocks,
                    untranslatedBlocks = untranslatedBlocks,
                    issues = listOf("Falha ao ler EPUB exportado: ${e.message}"),
                )
            }

            if (report.valid) {
                try {
                    Files.move(staged.toPath(), outputFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(staged.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
            return report
        } finally {
            staged.delete()
        }
    }

    /**
     * Validates structural equivalence between original and exported books.
     */
    fun validate(
        originalBook: Epub,
        exportedBook: Epub,
        translatedBlocks: Int = -1,
        untranslatedBlocks: Int = -1,
    ): ExportValidationReport {
        val originalBlocks = originalBook.blocks()
        val blockCountsBySpine = IntArray(originalBook.spine.size)
        for (block in originalBlocks) {
            if (block.spineIndex in blockCountsBySpine.indices) {
                blockCountsBySpine[block.spineIndex]++
            }
        }
        val snapshot = OriginalStructureSnapshot(
            spine = originalBook.spine,
            declaredSpine = originalBook.declaredSpine,
            tocWarnings = originalBook.tocWarnings,
            blockCountsBySpine = blockCountsBySpine,
            totalBlocks = originalBlocks.size,
        )
        return validateAgainstSnapshot(
            original = snapshot,
            exportedBook = exportedBook,
            translatedBlocks = translatedBlocks,
            untranslatedBlocks = untranslatedBlocks,
        )
    }

    private fun validateAgainstSnapshot(
        original: OriginalStructureSnapshot,
        exportedBook: Epub,
        translatedBlocks: Int = -1,
        untranslatedBlocks: Int = -1,
    ): ExportValidationReport {
        val exportedBlocks = exportedBook.blocks()
        val spineCountOriginal = original.spine.size
        val spineCountExported = exportedBook.spine.size
        val totalBlocks = original.totalBlocks

        val issues = mutableListOf<String>()

        if (spineCountExported != spineCountOriginal) {
            issues.add("Contagem de capítulos divergente: original=$spineCountOriginal, exportado=$spineCountExported")
        }

        if (exportedBook.spine != original.spine) {
            issues.add("Spine divergente do original: caminhos ou ordem alterados")
        }

        if (exportedBook.declaredSpine != original.declaredSpine) {
            issues.add("Spine declarada no OPF divergente do original (referências, ordem ou itens não lineares)")
        }

        fun tocTargets(items: List<TocEntry>): List<TocEntry> =
            items.flatMap { listOf(it) + tocTargets(it.children) }
        val anchorCache = HashMap<String, Set<String>>()
        for (entry in tocTargets(exportedBook.toc)) {
            if (!exportedBook.hasEntry(entry.path)) {
                issues.add("Link do índice aponta para arquivo ausente: ${entry.path}")
            } else if (entry.fragment != null) {
                if (!exportedBook.hasAnchor(entry.path, entry.fragment, anchorCache)) {
                    issues.add("Link do índice aponta para âncora ausente em ${entry.path}")
                }
            }
        }

        if (exportedBlocks.size != totalBlocks) {
            issues.add("Contagem total de blocos divergente: original=$totalBlocks, exportado=${exportedBlocks.size}")
        }

        val exportedBlockCountsBySpine = IntArray(original.spine.size)
        for (block in exportedBlocks) {
            if (block.spineIndex in exportedBlockCountsBySpine.indices) {
                exportedBlockCountsBySpine[block.spineIndex]++
            }
        }

        for (i in original.spine.indices) {
            val origCount = original.blockCountsBySpine[i]
            val expCount = exportedBlockCountsBySpine[i]
            val path = original.spine.getOrNull(i).orEmpty()
            if (origCount > 0 && expCount == 0) {
                issues.add("Capítulo $i ($path) ficou inesperadamente vazio após exportação")
            } else if (origCount != expCount) {
                issues.add("Capítulo $i ($path) divergiu na contagem de blocos: original=$origCount, exportado=$expCount")
            }
        }

        val actualTranslated = if (translatedBlocks >= 0) translatedBlocks else exportedBlocks.size
        val actualUntranslated = if (untranslatedBlocks >= 0) untranslatedBlocks else (totalBlocks - actualTranslated)

        return ExportValidationReport(
            valid = issues.isEmpty(),
            spineCountOriginal = spineCountOriginal,
            spineCountExported = spineCountExported,
            totalBlocks = totalBlocks,
            translatedBlocks = actualTranslated,
            untranslatedBlocks = actualUntranslated,
            issues = issues,
            warnings = original.tocWarnings + exportedBook.tocWarnings,
        )
    }
}
