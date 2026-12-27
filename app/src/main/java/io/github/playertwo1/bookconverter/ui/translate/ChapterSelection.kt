package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.TocEntry
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import java.net.URLDecoder

data class TranslationChapter(
    val spineIndex: Int,
    val title: String,
    val chunkCount: Int,
    val charCount: Int,
)

/**
 * Builds the selectable chapter list in reading order from [spine], matching each spine entry path
 * against [toc] (including nested children) and falling back to a readable section/filename label.
 * Spine documents with zero translatable chunks are omitted so users cannot queue empty jobs.
 */
fun buildTranslationChapters(
    spine: List<String>,
    toc: List<TocEntry>,
    chunks: List<Chunk>,
): List<TranslationChapter> {
    if (chunks.isEmpty()) return emptyList()
    val chunksBySpine = chunks
        .filter { it.blocks.first().spineIndex >= 0 }
        .groupBy { it.blocks.first().spineIndex }
    if (chunksBySpine.isEmpty()) return emptyList()
    val tocTitlesByPath = indexTocTitles(toc)

    val orderedIndices = LinkedHashSet<Int>()
    for (index in spine.indices) {
        if (!chunksBySpine[index].isNullOrEmpty()) {
            orderedIndices += index
        }
    }
    for (index in chunksBySpine.keys.sorted()) {
        orderedIndices += index
    }

    return orderedIndices.map { spineIndex ->
        val spineChunks = chunksBySpine[spineIndex].orEmpty()
        val path = spine.getOrNull(spineIndex)
        val matchedTitle = path?.let { resolveTocTitle(it, tocTitlesByPath) }
        val title = matchedTitle ?: fallbackChapterTitle(spineIndex, path)
        TranslationChapter(
            spineIndex = spineIndex,
            title = title,
            chunkCount = spineChunks.size,
            charCount = spineChunks.sumOf { it.htmlChars },
        )
    }
}

/**
 * Resolves a 1-based inclusive contiguous chapter range into the corresponding set of spine indices.
 * Swapped bounds (e.g., 5..2) are normalized, and bounds are clamped to [1..chapters.size].
 */
fun resolveChapterRange(
    chapters: List<TranslationChapter>,
    fromOneBased: Int,
    toOneBased: Int,
): Set<Int> {
    if (chapters.isEmpty()) return emptySet()
    val start = minOf(fromOneBased, toOneBased).coerceIn(1, chapters.size) - 1
    val end = maxOf(fromOneBased, toOneBased).coerceIn(1, chapters.size) - 1
    return chapters.subList(start, end + 1).mapTo(linkedSetOf()) { it.spineIndex }
}

/**
 * Builds sequential [TranslationChunk] rows in reading order for the selected [chunks].
 * When [cachedTranslationsBySource] contains a non-blank entry for a chunk's encoded source text,
 * that chunk is pre-filled as [ChunkStatus.COMPLETED] with zero token usage.
 */
fun buildTranslationChunkEntities(
    chunks: List<Chunk>,
    now: Long,
    cachedTranslationsBySource: Map<String, String> = emptyMap(),
    cachedTranslationsByIndex: Map<Int, String> = emptyMap(),
): List<TranslationChunk> = chunks.mapIndexed { index, chunk ->
    val sourceText = Prompt.encode(chunk)
    val cachedTranslation = (cachedTranslationsByIndex[index] ?: cachedTranslationsBySource[sourceText])
        ?.takeIf { it.isNotBlank() }
    TranslationChunk(
        jobId = 0,
        chunkIndex = index,
        spineIndex = chunk.blocks.first().spineIndex,
        startBlockIndex = chunk.blocks.first().index,
        endBlockIndex = chunk.blocks.last().index,
        blockCount = chunk.blocks.size,
        sourceText = sourceText,
        translatedText = cachedTranslation,
        status = if (cachedTranslation != null) ChunkStatus.COMPLETED else ChunkStatus.PENDING,
        attemptCount = 0,
        inputTokens = 0,
        outputTokens = 0,
        errorMessage = null,
        updatedAt = now,
    )
}

private fun indexTocTitles(toc: List<TocEntry>): Map<String, String> {
    val fragmentless = LinkedHashMap<String, String>()
    val fallback = LinkedHashMap<String, String>()

    fun visit(entries: List<TocEntry>) {
        for (entry in entries) {
            val title = entry.title.trim()
            if (title.isNotEmpty()) {
                val keys = pathLookupKeys(entry.path)
                for (key in keys) {
                    if (entry.fragment.isNullOrBlank()) {
                        fragmentless.putIfAbsent(key, title)
                    } else {
                        fallback.putIfAbsent(key, title)
                    }
                }
            }
            if (entry.children.isNotEmpty()) {
                visit(entry.children)
            }
        }
    }

    visit(toc)
    val merged = LinkedHashMap<String, String>(fallback)
    merged.putAll(fragmentless)
    return merged
}

private fun resolveTocTitle(path: String, tocTitlesByPath: Map<String, String>): String? {
    for (key in pathLookupKeys(path)) {
        val found = tocTitlesByPath[key]
        if (!found.isNullOrBlank()) return found
    }
    return null
}

private fun pathLookupKeys(rawPath: String): List<String> {
    val cleaned = rawPath
        .substringBefore('#')
        .replace('\\', '/')
        .trim()
        .removePrefix("./")
        .trimStart('/')
    if (cleaned.isEmpty()) return emptyList()
    val decoded = runCatching { URLDecoder.decode(cleaned, "UTF-8") }.getOrDefault(cleaned)
    return if (decoded != cleaned) listOf(cleaned, decoded) else listOf(cleaned)
}

private fun fallbackChapterTitle(spineIndex: Int, path: String?): String {
    val sectionLabel = "Seção ${spineIndex + 1}"
    if (path.isNullOrBlank()) return sectionLabel
    val fileName = path
        .substringBefore('#')
        .replace('\\', '/')
        .substringAfterLast('/')
    val stem = fileName
        .substringBeforeLast('.')
        .replace(Regex("[_\\-]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
    return if (stem.isNotEmpty()) "$sectionLabel · $stem" else sectionLabel
}
