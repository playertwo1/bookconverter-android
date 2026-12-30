package io.github.playertwo1.bookconverter.core.epub

import io.github.playertwo1.bookconverter.core.translate.Prompt
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Export layout mode for EPUB output. */
enum class EpubExportMode {
    MONOLINGUAL,
    BILINGUAL,
}

/** Placement of the translated text relative to the original paragraph in bilingual EPUBs. */
enum class BilingualPlacement {
    BELOW,
    ABOVE,
    RIGHT,
    LEFT,
    ;

    val isSideBySide: Boolean
        get() = this == LEFT || this == RIGHT
}

/** Curated visual style presets for translated blocks in bilingual EPUBs. */
enum class BilingualStylePreset {
    CLASSIC_BORDER,
    ITALIC_SUBTLE,
    INDENTED_CARD,
    MINIMAL,
}

/**
 * Structured layout and visual style configuration for bilingual EPUB exports.
 * Default values reproduce the legacy below-original layout and border-left styling.
 */
data class BilingualStyleConfig(
    val placement: BilingualPlacement = BilingualPlacement.BELOW,
    val preset: BilingualStylePreset = BilingualStylePreset.CLASSIC_BORDER,
    val originalColorHex: String? = null,
    val translatedColorHex: String? = null,
    val customCss: String = "",
    val columnGapPercent: Int = DEFAULT_COLUMN_GAP_PERCENT,
) {
    companion object {
        const val DEFAULT_COLUMN_GAP_PERCENT = 4
        const val MIN_COLUMN_GAP_PERCENT = 0
        const val MAX_COLUMN_GAP_PERCENT = 20

        fun clampColumnGapPercent(value: Int): Int = value.coerceIn(MIN_COLUMN_GAP_PERCENT, MAX_COLUMN_GAP_PERCENT)
    }
}

/**
 * Builds and sanitizes CSS rules for bilingual EPUB exports.
 * All generated rules are strictly scoped to `.bc-bilingual-trans`, `p.bc-bilingual-trans`,
 * and `.bc-bilingual-orig` so book-wide typography and margins remain untouched.
 */
object BilingualStyleCss {
    private val HEX_COLOR_REGEX = Regex("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$")
    private val HTML_TAG_REGEX = Regex("<[^>]*>")
    private val CSS_COMMENT_REGEX = Regex("/\\*[\\s\\S]*?\\*/")
    private val CSS_PROP_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9-]{0,39}$")
    private val UNSAFE_PROPERTY_NAMES = setOf("behavior", "-moz-binding")
    private val UNSAFE_TOKENS = listOf(
        "url(",
        "expression(",
        "javascript:",
        "vbscript:",
        "@import",
        "@charset",
        "@namespace",
        "/*",
        "*/",
        "]]>",
        "<",
        ">",
        "&",
        "{",
        "}",
        "\\",
    )

    fun sanitizeHexColor(hex: String?): String? {
        val trimmed = hex?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (HEX_COLOR_REGEX.matches(trimmed)) trimmed.uppercase() else null
    }

    /**
     * Parses semicolon-separated CSS declarations (`property: value;`), stripping HTML tags and
     * rejecting selector breakouts (`{`/`}`) or unsafe constructs so the injected stylesheet
     * remains well-formed XML and valid CSS.
     */
    fun sanitizeCustomCss(raw: String): String {
        if (raw.isBlank()) return ""
        val withoutComments = raw.replace(CSS_COMMENT_REGEX, " ")
        val withoutTags = withoutComments.replace(HTML_TAG_REGEX, ";")
        val kept = mutableListOf<String>()
        for (segment in withoutTags.split(';')) {
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) continue
            val lower = trimmed.lowercase()
            if (UNSAFE_TOKENS.any { token -> lower.contains(token) }) continue
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx <= 0 || colonIdx == trimmed.lastIndex) continue
            val prop = trimmed.substring(0, colonIdx).trim().lowercase()
            val value = trimmed.substring(colonIdx + 1).trim()
            if (!CSS_PROP_NAME_REGEX.matches(prop)) continue
            if (prop in UNSAFE_PROPERTY_NAMES) continue
            if (value.isEmpty() || value.length > 160) continue
            if (value.any { it == '\r' || it == '\n' }) continue
            kept.add("$prop: $value;")
        }
        return kept.joinToString(" ")
    }

    /**
     * Returns a user-facing warning message if [raw] contains unsupported or unsafe CSS constructs
     * that will be ignored during export, or null if all declarations are valid and safe.
     */
    fun validateCustomCss(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (trimmed.contains('<') || trimmed.contains('>') || trimmed.contains("]]>")) {
            return "Tags HTML/XML serão removidas automaticamente para manter o EPUB válido."
        }
        if (trimmed.contains('{') || trimmed.contains('}')) {
            return "Informe apenas declarações CSS (ex.: font-style: italic;), sem chaves { }."
        }
        if (listOf("url(", "expression(", "javascript:", "@import", "behavior").any { lower.contains(it) }) {
            return "Constructos CSS inseguros serão ignorados na exportação."
        }
        val sanitized = sanitizeCustomCss(trimmed)
        if (sanitized.isEmpty()) {
            return "Nenhuma declaração CSS válida reconhecida. Use o formato propriedade: valor;."
        }
        val rawDeclCount = trimmed.split(';').count { it.isNotBlank() }
        val keptDeclCount = sanitized.split(';').count { it.isNotBlank() }
        if (keptDeclCount < rawDeclCount) {
            return "Algumas declarações inválidas serão ignoradas na exportação."
        }
        return null
    }

    fun buildCss(config: BilingualStyleConfig): String {
        val origColor = sanitizeHexColor(config.originalColorHex)
        val transColor = sanitizeHexColor(config.translatedColorHex)
        val safeCustom = sanitizeCustomCss(config.customCss)
        val (marginTop, marginBottom) = when (config.placement) {
            BilingualPlacement.BELOW -> "0.25em" to "0.85em"
            BilingualPlacement.ABOVE -> "0.85em" to "0.25em"
            BilingualPlacement.RIGHT,
            BilingualPlacement.LEFT,
            -> "0" to "0"
        }

        val transDecls = mutableListOf<String>()
        transDecls += "color: ${transColor ?: "inherit"};"
        when (config.preset) {
            BilingualStylePreset.CLASSIC_BORDER -> {
                transDecls += "opacity: 0.82;"
            }
            BilingualStylePreset.ITALIC_SUBTLE -> {
                transDecls += "font-style: italic;"
                transDecls += "opacity: 0.88;"
            }
            BilingualStylePreset.INDENTED_CARD -> {
                transDecls += "opacity: 0.92;"
            }
            BilingualStylePreset.MINIMAL -> {
                transDecls += "opacity: 0.9;"
            }
        }
        if (safeCustom.isNotEmpty()) {
            transDecls += safeCustom
        }

        val blockDecls = mutableListOf<String>()
        blockDecls += "margin-top: $marginTop;"
        blockDecls += "margin-bottom: $marginBottom;"
        when (config.preset) {
            BilingualStylePreset.CLASSIC_BORDER -> {
                blockDecls += "padding-left: 0.65em;"
                blockDecls += "border-left: 2px solid #888888;"
            }
            BilingualStylePreset.ITALIC_SUBTLE -> Unit
            BilingualStylePreset.INDENTED_CARD -> {
                blockDecls += "padding: 0.45em 0.7em;"
                blockDecls += "border: 1px solid #888888;"
                blockDecls += "border-left: 3px solid #666666;"
            }
            BilingualStylePreset.MINIMAL -> Unit
        }

        val rules = mutableListOf<String>()
        if (origColor != null) {
            rules += ".${Epub.BILINGUAL_ORIGINAL_CLASS} { color: $origColor; }"
        }
        rules += ".${Epub.BILINGUAL_CLASS} { ${transDecls.joinToString(" ")} }"
        rules += "p.${Epub.BILINGUAL_CLASS} { ${blockDecls.joinToString(" ")} }"
        if (config.placement.isSideBySide) {
            val gap = BilingualStyleConfig.clampColumnGapPercent(config.columnGapPercent)
            val colWidth = formatColumnWidthPercent(gap)
            rules += ".${Epub.BILINGUAL_TABLE_CLASS} { width: 100%; table-layout: fixed; border-collapse: collapse; margin-top: 0.4em; margin-bottom: 0.85em; }"
            rules += ".${Epub.BILINGUAL_COL_CLASS} { width: $colWidth; vertical-align: top; padding: 0; }"
            rules += ".${Epub.BILINGUAL_COL_CLASS} > * { margin-top: 0; margin-bottom: 0; }"
            rules += ".${Epub.BILINGUAL_GAP_CLASS} { width: $gap%; padding: 0; }"
        }
        return rules.joinToString(" ")
    }

    private fun formatColumnWidthPercent(gapPercent: Int): String {
        val remaining = 100 - gapPercent
        return if (remaining % 2 == 0) {
            "${remaining / 2}%"
        } else {
            "${remaining / 2}.5%"
        }
    }
}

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
        val blockCountsBySpine = originalBook.countBlocksBySpine()
        var metadataCount: Int? = null
        var tocCount: Int? = null
        val result = LinkedHashMap<String, String>()
        for (chunk in chunkTranslations) {
            val blocks = decodeChunkBlocks(chunk.translatedText, chunk.blockCount) ?: continue
            if (blocks.size == chunk.blockCount) {
                val spineBlockCount = when (chunk.spineIndex) {
                    Epub.METADATA_SPINE_INDEX -> metadataCount ?: originalBook.metadataBlocks().size.also { metadataCount = it }
                    Epub.TOC_SPINE_INDEX -> tocCount ?: originalBook.tocBlocks().size.also { tocCount = it }
                    else -> blockCountsBySpine.getOrNull(chunk.spineIndex)
                } ?: continue
                for (offset in 0 until chunk.blockCount) {
                    val blockText = blocks[offset]
                    if (blockText.isBlank()) continue
                    val blockIndex = chunk.startBlockIndex + offset
                    if (blockIndex in 0 until spineBlockCount) {
                        result["${chunk.spineIndex}:$blockIndex"] = blockText
                    }
                }
            }
        }
        return result
    }

    private class PrecomputedExportValidation(
        val exportedBlockCountsBySpine: IntArray,
        val anchorsByPath: Map<String, Set<String>>,
    )

    private data class OriginalStructureSnapshot(
        val spine: List<String>,
        val declaredSpine: List<DeclaredSpineItem>,
        val tocWarnings: List<String>,
        val blockCountsBySpine: IntArray,
        val totalBlocks: Int,
        val expectedExportedBlockCountsBySpine: IntArray = blockCountsBySpine,
        val expectedExportedTotalBlocks: Int = totalBlocks,
    )

    fun buildBlockMapFromChunks(
        originalFile: File,
        chunkTranslations: List<ChunkTranslationInput>,
    ): Map<String, String> = Epub.open(originalFile).use { book ->
        buildBlockMapFromChunks(book, chunkTranslations)
    }

    /**
     * Exports a pt-BR EPUB directly from [chunkTranslations] in a single streaming pass over
     * [originalFile], avoiding opening the archive twice or pre-materializing all blocks.
     */
    fun exportPtBrFromChunks(
        originalFile: File,
        outputFile: File,
        chunkTranslations: List<ChunkTranslationInput>,
        mode: EpubExportMode = EpubExportMode.MONOLINGUAL,
        bilingualStyle: BilingualStyleConfig = BilingualStyleConfig(),
    ): ExportValidationReport {
        val decodedBySpine = HashMap<Int, HashMap<Int, String>>()
        for (chunk in chunkTranslations) {
            val blocks = decodeChunkBlocks(chunk.translatedText, chunk.blockCount) ?: continue
            if (blocks.size == chunk.blockCount) {
                val spineMap = decodedBySpine.getOrPut(chunk.spineIndex) { HashMap() }
                for (offset in 0 until chunk.blockCount) {
                    spineMap[chunk.startBlockIndex + offset] = blocks[offset]
                }
            }
        }
        return exportPtBrInternal(originalFile, outputFile, mode, bilingualStyle) { spineIndex, blockIndex ->
            decodedBySpine[spineIndex]?.get(blockIndex)?.takeIf { it.isNotBlank() }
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
     * - Images, CSS, manifest/spine structure, and uncompressed first-entry mimetype are preserved.
     * - OPF `dc:title`/`dc:description` and existing NCX/NAV TOC labels are rewritten when translations
     *   for [Epub.METADATA_SPINE_INDEX] / [Epub.TOC_SPINE_INDEX] are provided; `dc:language` is updated
     *   for the exported mode.
     * - Structural validation verifies spine count, block count, order, and non-empty chapters.
     */
    fun exportPtBr(
        originalFile: File,
        outputFile: File,
        translatedByBlockId: Map<String, String>,
        mode: EpubExportMode = EpubExportMode.MONOLINGUAL,
        bilingualStyle: BilingualStyleConfig = BilingualStyleConfig(),
    ): ExportValidationReport = exportPtBrInternal(originalFile, outputFile, mode, bilingualStyle) { spineIndex, blockIndex ->
        translatedByBlockId["$spineIndex:$blockIndex"]?.takeIf { it.isNotBlank() }
    }

    private fun exportPtBrInternal(
        originalFile: File,
        outputFile: File,
        mode: EpubExportMode = EpubExportMode.MONOLINGUAL,
        bilingualStyle: BilingualStyleConfig = BilingualStyleConfig(),
        replaceByIndex: (spineIndex: Int, blockIndex: Int) -> String?,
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
            val stats: RewritePassStats
            val translatedBlocks: Int
            val untranslatedBlocks: Int

            Epub.open(originalFile).use { originalBook ->
                stats = originalBook.rewriteToFileWithStats(staged, mode, bilingualStyle, replaceByIndex)
                snapshot = OriginalStructureSnapshot(
                    spine = originalBook.spine,
                    declaredSpine = originalBook.declaredSpine,
                    tocWarnings = originalBook.tocWarnings,
                    blockCountsBySpine = stats.blockCountsBySpine,
                    totalBlocks = stats.totalBlocks,
                    expectedExportedBlockCountsBySpine = stats.expectedExportedBlockCountsBySpine,
                    expectedExportedTotalBlocks = stats.expectedExportedBlockCountsBySpine.sum(),
                )
                translatedBlocks = stats.replacedBlocks
                untranslatedBlocks = stats.totalBlocks - stats.replacedBlocks
            }

            val report = try {
                Epub.openForValidation(staged, stats.anchorsByPath).use { exportedBook ->
                    validateAgainstSnapshot(
                        original = snapshot,
                        exportedBook = exportedBook,
                        translatedBlocks = translatedBlocks,
                        untranslatedBlocks = untranslatedBlocks,
                        modifiedSpineIndices = stats.modifiedSpineIndices,
                        precomputed = PrecomputedExportValidation(
                            exportedBlockCountsBySpine = stats.exportedBlockCountsBySpine,
                            anchorsByPath = stats.anchorsByPath,
                        ),
                    ).copy(warnings = (snapshot.tocWarnings + stats.warnings + exportedBook.tocWarnings).distinct())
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
        expectedExportedBlockCountsBySpine: IntArray? = null,
    ): ExportValidationReport {
        val blockCountsBySpine = originalBook.countBlocksBySpine()
        val expectedCounts = expectedExportedBlockCountsBySpine ?: blockCountsBySpine
        val snapshot = OriginalStructureSnapshot(
            spine = originalBook.spine,
            declaredSpine = originalBook.declaredSpine,
            tocWarnings = originalBook.tocWarnings,
            blockCountsBySpine = blockCountsBySpine,
            totalBlocks = blockCountsBySpine.sum(),
            expectedExportedBlockCountsBySpine = expectedCounts,
            expectedExportedTotalBlocks = expectedCounts.sum(),
        )
        return validateAgainstSnapshot(
            original = snapshot,
            exportedBook = exportedBook,
            translatedBlocks = translatedBlocks,
            untranslatedBlocks = untranslatedBlocks,
            modifiedSpineIndices = null,
        )
    }

    private fun validateAgainstSnapshot(
        original: OriginalStructureSnapshot,
        exportedBook: Epub,
        translatedBlocks: Int = -1,
        untranslatedBlocks: Int = -1,
        modifiedSpineIndices: BooleanArray? = null,
        precomputed: PrecomputedExportValidation? = null,
    ): ExportValidationReport {
        val spineCountOriginal = original.spine.size
        val spineCountExported = exportedBook.spine.size
        val totalBlocks = original.totalBlocks

        val issues = mutableListOf<String>()

        if (spineCountExported != spineCountOriginal) {
            issues.add("Contagem de capítulos divergente: original=$spineCountOriginal, exportado=$spineCountExported")
        }

        val sameSpine = exportedBook.spine == original.spine
        if (!sameSpine) {
            issues.add("Spine divergente do original: caminhos ou ordem alterados")
        }

        if (exportedBook.declaredSpine != original.declaredSpine) {
            issues.add("Spine declarada no OPF divergente do original (referências, ordem ou itens não lineares)")
        }

        validateTocTargets(exportedBook, precomputed?.anchorsByPath.orEmpty(), issues)

        val (exportedTotalBlocks, exportedBlockCountsBySpine) = resolveExportedBlockCounts(
            original = original,
            exportedBook = exportedBook,
            sameSpine = sameSpine,
            modifiedSpineIndices = modifiedSpineIndices,
            precomputed = precomputed,
        )

        val expectedTotalBlocks = original.expectedExportedTotalBlocks
        if (exportedTotalBlocks != expectedTotalBlocks) {
            issues.add("Contagem total de blocos divergente: esperado=$expectedTotalBlocks, exportado=$exportedTotalBlocks")
        }

        for (i in original.spine.indices) {
            val origCount = original.blockCountsBySpine[i]
            val expectedCount = original.expectedExportedBlockCountsBySpine[i]
            val expCount = exportedBlockCountsBySpine[i]
            val path = original.spine.getOrNull(i).orEmpty()
            if (origCount > 0 && expCount == 0) {
                issues.add("Capítulo $i ($path) ficou inesperadamente vazio após exportação")
            } else if (expectedCount != expCount) {
                issues.add("Capítulo $i ($path) divergiu na contagem de blocos: esperado=$expectedCount, exportado=$expCount")
            }
        }

        val actualTranslated = if (translatedBlocks >= 0) translatedBlocks else exportedTotalBlocks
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

    private fun validateTocTargets(
        exportedBook: Epub,
        precomputedAnchors: Map<String, Set<String>>,
        issues: MutableList<String>,
    ) {
        fun tocTargets(items: List<TocEntry>): List<TocEntry> = items.flatMap { listOf(it) + tocTargets(it.children) }
        val anchorCache = HashMap<String, Set<String>>(precomputedAnchors)
        for (entry in tocTargets(exportedBook.toc)) {
            if (!exportedBook.hasEntry(entry.path)) {
                issues.add("Link do índice aponta para arquivo ausente: ${entry.path}")
            } else if (entry.fragment != null) {
                if (!exportedBook.hasAnchor(entry.path, entry.fragment, anchorCache)) {
                    issues.add("Link do índice aponta para âncora ausente em ${entry.path}")
                }
            }
        }
    }

    private fun resolveExportedBlockCounts(
        original: OriginalStructureSnapshot,
        exportedBook: Epub,
        sameSpine: Boolean,
        modifiedSpineIndices: BooleanArray?,
        precomputed: PrecomputedExportValidation?,
    ): Pair<Int, IntArray> {
        val canReusePrecomputed = precomputed != null &&
            sameSpine &&
            precomputed.exportedBlockCountsBySpine.size == original.spine.size
        val canReuseUnmodified = modifiedSpineIndices != null &&
            sameSpine &&
            modifiedSpineIndices.size == original.spine.size

        var exportedTotalBlocks = 0
        val exportedBlockCountsBySpine = IntArray(original.spine.size)
        for (i in exportedBook.spine.indices) {
            val count = when {
                canReusePrecomputed -> precomputed!!.exportedBlockCountsBySpine[i]
                canReuseUnmodified && !modifiedSpineIndices!![i] -> original.blockCountsBySpine[i]
                else -> exportedBook.countBlocksInSpine(i)
            }
            exportedTotalBlocks += count
            if (i in exportedBlockCountsBySpine.indices) {
                exportedBlockCountsBySpine[i] = count
            }
        }
        return exportedTotalBlocks to exportedBlockCountsBySpine
    }
}
