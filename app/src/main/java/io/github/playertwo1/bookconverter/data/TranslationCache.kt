package io.github.playertwo1.bookconverter.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.playertwo1.bookconverter.core.translate.BookContext
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_PARAGRAPHS
import io.github.playertwo1.bookconverter.core.translate.clampSlidingWindowParagraphs
import io.github.playertwo1.bookconverter.core.translate.normalizePrecedingContext
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

@Entity(
    foreignKeys = [
        ForeignKey(
            entity = Book::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["cacheKey"], unique = true),
        Index(value = ["bookId"]),
        Index(value = ["updatedAt", "id", "byteSize"]),
    ],
)
data class TranslationCacheEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val cacheKey: String,
    val bookId: Long,
    val sourceTextHash: String,
    val contextFingerprint: String,
    val translatedText: String,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "0") val byteSize: Long = 0L,
)

data class CachedBookSummary(
    val bookId: Long,
    val bookTitle: String,
    val entryCount: Int,
)

data class TranslationCacheStats(
    val entryCount: Int,
    val totalBytes: Long,
)

data class CacheEntrySize(
    val id: Long,
    val byteSize: Long,
)

object TranslationCachePolicy {
    const val DEFAULT_TTL_MS: Long = 30L * 24 * 60 * 60 * 1000 // 30 days
    const val DEFAULT_MAX_ENTRIES: Int = 10_000
    const val DEFAULT_MAX_TOTAL_BYTES: Long = 32L * 1024 * 1024 // 32 MiB
    const val SINGLE_WRITE_PRUNE_CADENCE: Int = 32
    internal const val EVICTION_SCAN_BATCH_SIZE: Int = 256
    internal const val MAX_EVICTION_BATCH_ITERATIONS: Int = 32
}

internal object TranslationCacheEvictionCadence {
    private val writeCounter = AtomicInteger(0)

    fun shouldPruneAfterSingleWrite(cadence: Int = TranslationCachePolicy.SINGLE_WRITE_PRUNE_CADENCE): Boolean {
        if (cadence <= 1) return true
        val count = writeCounter.incrementAndGet()
        return count % cadence == 0
    }

    fun resetForTest() {
        writeCounter.set(0)
    }
}

internal suspend fun upsertChunkCacheIfEligible(
    dao: TranslationDao,
    cacheContext: TranslationCacheContext?,
    sourceText: String,
    translatedText: String?,
    updatedAt: Long,
    precedingContext: String? = null,
): Boolean {
    if (cacheContext == null || translatedText.isNullOrBlank()) return false
    val parts = cacheContext.buildKeyParts(sourceText, precedingContext)
    dao.upsertCacheEntry(
        cacheKey = parts.cacheKey,
        bookId = cacheContext.bookId,
        sourceTextHash = parts.sourceTextHash,
        contextFingerprint = parts.contextFingerprint,
        translatedText = translatedText,
        updatedAt = updatedAt,
    )
    return true
}

internal suspend fun pruneTranslationCache(
    dao: TranslationDao,
    now: Long,
    ttlMs: Long,
    maxEntries: Int,
    maxTotalBytes: Long,
): Int {
    var deleted = 0
    if (ttlMs > 0L) {
        deleted += dao.deleteExpiredCacheEntries(now - ttlMs)
    }

    var stats = dao.cacheStats()
    if (maxEntries >= 0 && stats.entryCount > maxEntries) {
        deleted += dao.deleteOldestCacheEntries(stats.entryCount - maxEntries)
        if (maxTotalBytes >= 0L && stats.totalBytes > maxTotalBytes) {
            stats = dao.cacheStats()
        }
    }

    if (maxTotalBytes >= 0L && stats.totalBytes > maxTotalBytes) {
        var remainingBytes = stats.totalBytes
        var iterations = TranslationCachePolicy.MAX_EVICTION_BATCH_ITERATIONS
        while (remainingBytes > maxTotalBytes && iterations-- > 0) {
            val candidates = dao.oldestCacheEntrySizes(TranslationCachePolicy.EVICTION_SCAN_BATCH_SIZE)
            val (idsToDelete, evictedBytes) = selectOldestCacheIdsToEvict(candidates, remainingBytes, maxTotalBytes)
            if (idsToDelete.isEmpty()) break
            deleted += dao.deleteCacheEntriesByIds(idsToDelete)
            remainingBytes -= evictedBytes
        }
    }
    return deleted
}

private fun selectOldestCacheIdsToEvict(
    candidates: List<CacheEntrySize>,
    currentBytes: Long,
    maxTotalBytes: Long,
): Pair<List<Long>, Long> {
    var remainingBytes = currentBytes
    var evictedBytes = 0L
    val idsToDelete = ArrayList<Long>(candidates.size)
    for (candidate in candidates) {
        if (remainingBytes <= maxTotalBytes) break
        idsToDelete += candidate.id
        remainingBytes -= candidate.byteSize
        evictedBytes += candidate.byteSize
    }
    return idsToDelete to evictedBytes
}

data class TranslationCacheContext(
    val bookId: Long,
    val provider: String,
    val modelId: String,
    val glossarySnapshot: String?,
    val styleNotesSnapshot: String?,
    val customInstructionsSnapshot: String?,
    val bookContext: BookContext?,
    val useSlidingWindowContext: Boolean = false,
    val slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
) {
    val contextFingerprint: String by lazy {
        TranslationCacheKey.computeContextFingerprint(
            provider = provider,
            modelId = modelId,
            glossarySnapshot = glossarySnapshot,
            styleNotesSnapshot = styleNotesSnapshot,
            customInstructionsSnapshot = customInstructionsSnapshot,
            bookContext = bookContext,
            useSlidingWindowContext = useSlidingWindowContext,
            slidingWindowParagraphLimit = slidingWindowParagraphLimit,
        )
    }

    fun buildKeyParts(
        sourceText: String,
        precedingContext: String? = null,
    ): TranslationCacheKeyParts = TranslationCacheKey.build(
        sourceText = sourceText,
        contextFingerprint = contextFingerprint,
        precedingContext = if (useSlidingWindowContext) precedingContext else null,
    )

    companion object {
        fun fromJob(
            job: TranslationJob,
            book: Book?,
            series: Series?,
            provider: String = job.provider,
            modelId: String = job.modelId,
        ): TranslationCacheContext = fromJob(
            job = job,
            bookContext = BookContextBuilder.build(book, series),
            provider = provider,
            modelId = modelId,
        )

        fun fromJob(
            job: TranslationJob,
            bookContext: BookContext?,
            provider: String = job.provider,
            modelId: String = job.modelId,
        ): TranslationCacheContext = TranslationCacheContext(
            bookId = job.bookId,
            provider = provider,
            modelId = modelId,
            glossarySnapshot = job.glossarySnapshot,
            styleNotesSnapshot = job.styleNotesSnapshot,
            customInstructionsSnapshot = job.customInstructionsSnapshot,
            bookContext = bookContext,
            useSlidingWindowContext = job.useSlidingWindowContext,
            slidingWindowParagraphLimit = job.slidingWindowParagraphLimit,
        )
    }
}

data class TranslationCacheKeyParts(
    val cacheKey: String,
    val sourceTextHash: String,
    val contextFingerprint: String,
)

object TranslationCacheKey {
    private const val KEY_VERSION = "v1"

    fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    fun computeContextFingerprint(
        provider: String,
        modelId: String,
        glossarySnapshot: String?,
        styleNotesSnapshot: String?,
        customInstructionsSnapshot: String?,
        bookContext: BookContext?,
        useSlidingWindowContext: Boolean = false,
        slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    ): String {
        val sb = StringBuilder()
        appendField(sb, "version", KEY_VERSION)
        appendField(sb, "provider", provider.trim())
        appendField(sb, "modelId", modelId.trim())
        appendField(sb, "glossary", glossarySnapshot?.trim().orEmpty())
        appendField(sb, "styleNotes", styleNotesSnapshot?.trim().orEmpty())
        appendField(sb, "customInstructions", customInstructionsSnapshot?.trim().orEmpty())
        appendField(sb, "bookTitle", bookContext?.title.orEmpty())
        appendField(sb, "bookAuthor", bookContext?.author.orEmpty())
        appendField(sb, "seriesName", bookContext?.seriesName.orEmpty())
        appendField(sb, "seriesPosition", bookContext?.seriesPosition.orEmpty())
        appendField(sb, "bookSummary", bookContext?.summary.orEmpty())
        val characters = bookContext?.characters.orEmpty()
            .joinToString("\n") { "${it.name}\u001F${it.note.orEmpty()}" }
        appendField(sb, "bookCharacters", characters)
        val locations = bookContext?.locations.orEmpty()
            .joinToString("\n") { "${it.name}\u001F${it.note.orEmpty()}" }
        appendField(sb, "bookLocations", locations)
        if (useSlidingWindowContext) {
            appendField(sb, "slidingWindowEnabled", "1")
            appendField(sb, "slidingWindowParagraphs", clampSlidingWindowParagraphs(slidingWindowParagraphLimit).toString())
        }
        return sha256Hex(sb.toString())
    }

    fun build(
        sourceText: String,
        contextFingerprint: String,
        precedingContext: String? = null,
    ): TranslationCacheKeyParts {
        val sourceHash = sha256Hex(sourceText)
        val normalizedPreceding = normalizePrecedingContext(precedingContext)
        val cacheKey = if (normalizedPreceding != null) {
            val precedingHash = sha256Hex(normalizedPreceding)
            sha256Hex("$KEY_VERSION|$sourceHash|$contextFingerprint|prev:$precedingHash")
        } else {
            sha256Hex("$KEY_VERSION|$sourceHash|$contextFingerprint")
        }
        return TranslationCacheKeyParts(
            cacheKey = cacheKey,
            sourceTextHash = sourceHash,
            contextFingerprint = contextFingerprint,
        )
    }

    private fun appendField(sb: StringBuilder, name: String, value: String) {
        sb.append(name)
        sb.append('=')
        sb.append(value.length)
        sb.append(':')
        sb.append(value)
        sb.append('\u001E')
    }

    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
    )
}
