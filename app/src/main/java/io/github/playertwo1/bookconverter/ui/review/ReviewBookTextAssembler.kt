package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.BookTextAssembler
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.data.EpubExportPipeline
import io.github.playertwo1.bookconverter.data.TranslationChunk
import java.io.File

/**
 * Assembles full-book body text for DOCX and PDF exports.
 *
 * When [sourceEpubFile] exists and can be opened as an EPUB, translated blocks from [chunks] are
 * interleaved over all unfiltered source spine blocks so content-filtered blocks (such as code
 * blocks) are preserved verbatim in their exact reading positions.
 *
 * When [sourceEpubFile] is missing or unreadable, falls back to [loadedBlocks] (when available) or
 * [chunks] while strictly excluding negative sentinel spine indices (`-2` metadata, `-1` TOC).
 */
internal fun assembleFullBookText(
    sourceEpubFile: File?,
    chunks: List<TranslationChunk>,
    loadedBlocks: List<ReviewBlockItem>,
): String {
    if (sourceEpubFile != null && sourceEpubFile.isFile) {
        val assembled = runCatching {
            BookTextAssembler.assembleFromEpub(
                originalFile = sourceEpubFile,
                chunkTranslations = EpubExportPipeline.toChunkInputs(chunks),
            )
        }.getOrNull()
        if (assembled != null) {
            return assembled
        }
    }
    return if (loadedBlocks.isNotEmpty()) {
        buildFullBookText(loadedBlocks)
    } else {
        buildFullBookTextFromChunks(chunks)
    }
}

internal fun buildFullBookTextFromChunks(chunks: List<TranslationChunk>): String {
    val parts = ArrayList<String>()
    for (chunk in chunks) {
        if (chunk.spineIndex < 0) continue
        val sourceBlocks = EpubExporter.decodeChunkBlocks(chunk.sourceText, chunk.blockCount)
        val translatedBlocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, chunk.blockCount)
        val count = maxOf(1, chunk.blockCount)
        for (blockIndex in 0 until count) {
            val original = BookTextAssembler.htmlToPlainText(
                sourceBlocks?.getOrNull(blockIndex) ?: chunk.sourceText,
            )
            val translated = translatedBlocks?.getOrNull(blockIndex)
                ?.let(BookTextAssembler::htmlToPlainText)
                ?.takeIf { it.isNotBlank() }
            val text = translated ?: original
            if (text.isNotEmpty()) {
                parts.add(text)
            }
        }
    }
    return parts.joinToString("\n\n")
}
