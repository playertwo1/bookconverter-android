package io.github.playertwo1.bookconverter.core.translate

const val DEFAULT_SLIDING_WINDOW_ENABLED = true
const val DEFAULT_SLIDING_WINDOW_PARAGRAPHS = 3
const val MIN_SLIDING_WINDOW_PARAGRAPHS = 1
const val MAX_SLIDING_WINDOW_PARAGRAPHS = 6
const val MAX_SLIDING_WINDOW_CHARS = 1_200

private val SEGMENT_MARKER_REGEX = Regex("⟦\\d+⟧")
private val BR_TAG_REGEX = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
private val HTML_TAG_REGEX = Regex("<[^>]+>")
private val HORIZONTAL_WHITESPACE_REGEX = Regex("[ \\t\\r\\n]+")

fun clampSlidingWindowParagraphs(value: Int): Int = value.coerceIn(MIN_SLIDING_WINDOW_PARAGRAPHS, MAX_SLIDING_WINDOW_PARAGRAPHS)

/**
 * Strips inline HTML tags and segment markers so preceding context is clean plain-text prose
 * that can never confuse `⟦N⟧` marker decoding.
 */
internal fun sanitizeContextParagraph(raw: String): String {
    val noMarkers = SEGMENT_MARKER_REGEX.replace(raw, " ")
    val noBreaks = BR_TAG_REGEX.replace(noMarkers, " ")
    val noTags = HTML_TAG_REGEX.replace(noBreaks, "")
    val decoded = noTags
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
    return HORIZONTAL_WHITESPACE_REGEX.replace(decoded, " ").trim()
}

/**
 * Normalizes and bounds a raw preceding-context string to [maxChars], keeping the trailing
 * (most recent) text when truncation is required.
 */
fun normalizePrecedingContext(
    raw: String?,
    maxChars: Int = MAX_SLIDING_WINDOW_CHARS,
): String? {
    if (raw.isNullOrBlank() || maxChars <= 0) return null
    val paragraphs = raw
        .split(Regex("\\n\\s*\\n"))
        .map(::sanitizeContextParagraph)
        .filter { it.isNotEmpty() }
    if (paragraphs.isEmpty()) return null
    return joinBoundedTrailingParagraphs(paragraphs, maxChars)
}

/**
 * Extracts clean paragraphs from an encoded chunk `sourceText` (`⟦1⟧\n...`).
 */
fun extractParagraphsFromEncodedSource(encodedSource: String): List<String> {
    if (encodedSource.isBlank()) return emptyList()
    val marks = SEGMENT_MARKER_REGEX.findAll(encodedSource).toList()
    if (marks.isEmpty()) {
        return listOf(sanitizeContextParagraph(encodedSource)).filter { it.isNotEmpty() }
    }
    return marks.mapIndexedNotNull { index, match ->
        val end = if (index + 1 < marks.size) marks[index + 1].range.first else encodedSource.length
        sanitizeContextParagraph(encodedSource.substring(match.range.last + 1, end))
            .takeIf { it.isNotEmpty() }
    }
}

/**
 * Selects up to [paragraphLimit] trailing paragraphs (clamped to `1..6`) and caps the joined
 * result at [maxChars] characters, preserving the most recent prose at the end.
 */
fun extractPrecedingContextFromParagraphs(
    paragraphs: List<String>,
    paragraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    maxChars: Int = MAX_SLIDING_WINDOW_CHARS,
): String? {
    if (paragraphs.isEmpty() || maxChars <= 0) return null
    val limit = clampSlidingWindowParagraphs(paragraphLimit)
    val cleaned = paragraphs.map(::sanitizeContextParagraph).filter { it.isNotEmpty() }
    if (cleaned.isEmpty()) return null
    val selected = cleaned.takeLast(limit)
    return joinBoundedTrailingParagraphs(selected, maxChars)
}

private fun joinBoundedTrailingParagraphs(
    paragraphs: List<String>,
    maxChars: Int,
): String? {
    val joined = paragraphs.joinToString("\n\n")
    if (joined.length <= maxChars) return joined
    if (maxChars <= 1) return joined.takeLast(maxChars)

    val tailBudget = maxChars - 1
    val rawTail = joined.takeLast(tailBudget)
    val trimmedTail = rawTail.trimStart()
    val wordSafeTail = if (trimmedTail.length == rawTail.length) {
        val firstSpace = trimmedTail.indexOf(' ')
        if (firstSpace in 1 until (trimmedTail.length / 2)) {
            trimmedTail.substring(firstSpace + 1).trimStart()
        } else {
            trimmedTail
        }
    } else {
        trimmedTail
    }
    val finalTail = wordSafeTail.ifEmpty { rawTail.trim() }
    return if (finalTail.isEmpty()) null else "…$finalTail"
}

/**
 * Extracts bounded preceding source context from [previousChunk] for [currentChunk].
 * Never crosses a `spineIndex` boundary and never attaches context to metadata/TOC chunks (`spineIndex < 0`).
 */
fun extractPrecedingContext(
    previousChunk: Chunk?,
    currentChunk: Chunk,
    paragraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    maxChars: Int = MAX_SLIDING_WINDOW_CHARS,
): String? {
    if (previousChunk == null) return null
    val currentSpineIndex = currentChunk.blocks.first().spineIndex
    val previousSpineIndex = previousChunk.blocks.first().spineIndex
    if (currentSpineIndex < 0 || previousSpineIndex < 0) return null
    if (previousSpineIndex != currentSpineIndex) return null
    return extractPrecedingContextFromParagraphs(
        paragraphs = previousChunk.blocks.map { it.html },
        paragraphLimit = paragraphLimit,
        maxChars = maxChars,
    )
}

/**
 * Computes per-chunk preceding context for a list of [Chunk]s in order.
 * Resets whenever `spineIndex` changes and omits context for metadata/TOC chunks (`spineIndex < 0`).
 */
fun computePrecedingContextsForChunks(
    chunks: List<Chunk>,
    enabled: Boolean,
    paragraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    maxChars: Int = MAX_SLIDING_WINDOW_CHARS,
): List<String?> {
    if (!enabled || chunks.isEmpty()) return List(chunks.size) { null }
    val limit = clampSlidingWindowParagraphs(paragraphLimit)
    val result = ArrayList<String?>(chunks.size)
    var previousSpineIndex: Int? = null
    val rollingParagraphs = ArrayDeque<String>()

    for (chunk in chunks) {
        val spineIndex = chunk.blocks.first().spineIndex
        if (spineIndex < 0) {
            rollingParagraphs.clear()
            previousSpineIndex = null
            result.add(null)
            continue
        }
        if (previousSpineIndex != spineIndex) {
            rollingParagraphs.clear()
            previousSpineIndex = spineIndex
        }
        val context = if (rollingParagraphs.isEmpty()) {
            null
        } else {
            joinBoundedTrailingParagraphs(rollingParagraphs.toList(), maxChars)
        }
        result.add(context)

        for (block in chunk.blocks) {
            val cleaned = sanitizeContextParagraph(block.html)
            if (cleaned.isNotEmpty()) {
                rollingParagraphs.addLast(cleaned)
                while (rollingParagraphs.size > limit) {
                    rollingParagraphs.removeFirst()
                }
            }
        }
    }
    return result
}

data class IndexedSourceChunk(
    val id: Long,
    val chunkIndex: Int,
    val spineIndex: Int,
    val sourceText: String,
)

/**
 * Computes a map of `chunkId -> precedingContext` from stored/encoded chunks ordered by `chunkIndex`.
 * Never crosses `spineIndex` boundaries and never attaches context to `spineIndex < 0` chunks.
 */
fun computePrecedingContextsById(
    chunks: List<IndexedSourceChunk>,
    enabled: Boolean,
    paragraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    maxChars: Int = MAX_SLIDING_WINDOW_CHARS,
): Map<Long, String?> {
    if (!enabled || chunks.isEmpty()) return emptyMap()
    val limit = clampSlidingWindowParagraphs(paragraphLimit)
    val ordered = chunks.sortedBy { it.chunkIndex }
    val result = HashMap<Long, String?>(ordered.size)
    var previousSpineIndex: Int? = null
    val rollingParagraphs = ArrayDeque<String>()

    for (chunk in ordered) {
        if (chunk.spineIndex < 0) {
            rollingParagraphs.clear()
            previousSpineIndex = null
            result[chunk.id] = null
            continue
        }
        if (previousSpineIndex != chunk.spineIndex) {
            rollingParagraphs.clear()
            previousSpineIndex = chunk.spineIndex
        }
        result[chunk.id] = if (rollingParagraphs.isEmpty()) {
            null
        } else {
            joinBoundedTrailingParagraphs(rollingParagraphs.toList(), maxChars)
        }

        for (paragraph in extractParagraphsFromEncodedSource(chunk.sourceText)) {
            rollingParagraphs.addLast(paragraph)
            while (rollingParagraphs.size > limit) {
                rollingParagraphs.removeFirst()
            }
        }
    }
    return result
}

/**
 * Average preceding-context character overhead per chunk for token estimation.
 */
fun averagePrecedingContextChars(contexts: List<String?>): Int {
    if (contexts.isEmpty()) return 0
    val totalChars = contexts.sumOf { it?.length ?: 0 }
    return totalChars / contexts.size
}
