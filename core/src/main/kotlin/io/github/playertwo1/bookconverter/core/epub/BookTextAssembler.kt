package io.github.playertwo1.bookconverter.core.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode
import java.io.File

/**
 * Assembles full-book body text for plain-text export formats (such as DOCX and PDF) by
 * interleaving translated chunk blocks over all unfiltered source EPUB spine blocks in original
 * reading order.
 */
object BookTextAssembler {
    private val INLINE_SPACES_REGEX = Regex("[ \\t\\u00A0]+")

    /**
     * Converts an inline HTML fragment (such as `<i>`, `<em>`, `<span>`, `<a>`, `<br>`, and HTML
     * entities) into clean plain text while preserving `<br>` line breaks.
     */
    fun htmlToPlainText(raw: String): String {
        if (raw.indexOf('<') < 0 && raw.indexOf('&') < 0) {
            return raw.trim()
        }
        val doc = Jsoup.parseBodyFragment(raw)
        val body = doc.body()
        val breakMarker = uniqueBreakMarker(raw)
        for (br in body.select("br")) {
            br.replaceWith(TextNode(breakMarker))
        }
        val extracted = body.text()
        if (extracted.isBlank()) return ""
        val lines = extracted.split(breakMarker).map { line ->
            line.replace(INLINE_SPACES_REGEX, " ").trim()
        }
        val firstNonEmpty = lines.indexOfFirst { it.isNotEmpty() }
        if (firstNonEmpty < 0) return ""
        val lastNonEmpty = lines.indexOfLast { it.isNotEmpty() }
        return lines.subList(firstNonEmpty, lastNonEmpty + 1).joinToString("\n")
    }

    private fun uniqueBreakMarker(raw: String): String {
        var marker = "\uE000"
        while (raw.contains(marker)) {
            marker += "\uE001"
        }
        return marker
    }

    /**
     * Opens [originalFile] as an EPUB (without modifying it on disk), reads all unfiltered spine
     * blocks via [Epub.blocks] with [ContentFilterRules.NONE], and replaces each block with its
     * mapped non-blank translation from [chunkTranslations] when present.
     *
     * Chunks with negative sentinel spine indices ([Epub.METADATA_SPINE_INDEX],
     * [Epub.TOC_SPINE_INDEX]) are ignored so metadata and TOC labels never leak into body text.
     */
    fun assembleFromEpub(
        originalFile: File,
        chunkTranslations: List<ChunkTranslationInput>,
    ): String = Epub.open(originalFile).use { book ->
        assembleFromEpub(book, chunkTranslations)
    }

    /**
     * Assembles full-book body text from an already-opened [book] and [chunkTranslations],
     * preserving every unfiltered source spine block verbatim when no non-blank translation is
     * mapped to `(block.spineIndex, block.index)`.
     */
    fun assembleFromEpub(
        book: EpubBook,
        chunkTranslations: List<ChunkTranslationInput>,
    ): String {
        val decodedBySpine = indexBodyTranslations(chunkTranslations)
        val sourceBlocks = book.blocks(ContentFilterRules.NONE)
        val assembled = ArrayList<String>(sourceBlocks.size)
        for (block in sourceBlocks) {
            val translated = decodedBySpine[block.spineIndex]
                ?.get(block.index)
                ?.let(::htmlToPlainText)
                ?.takeIf { it.isNotBlank() }
            val text = (translated ?: block.text).trim()
            if (text.isNotEmpty()) {
                assembled.add(text)
            }
        }
        return assembled.joinToString("\n\n")
    }

    private fun indexBodyTranslations(
        chunkTranslations: List<ChunkTranslationInput>,
    ): Map<Int, Map<Int, String>> {
        val decodedBySpine = HashMap<Int, HashMap<Int, String>>()
        for (chunk in chunkTranslations) {
            if (chunk.spineIndex < 0) continue
            val blocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, chunk.blockCount)
            if (blocks != null && blocks.size == chunk.blockCount) {
                val spineMap = decodedBySpine.getOrPut(chunk.spineIndex) { HashMap() }
                for (offset in 0 until chunk.blockCount) {
                    val blockText = blocks[offset]
                    if (blockText.isNotBlank()) {
                        spineMap[chunk.startBlockIndex + offset] = blockText
                    }
                }
            }
        }
        return decodedBySpine
    }
}
