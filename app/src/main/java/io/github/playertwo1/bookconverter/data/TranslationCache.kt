package io.github.playertwo1.bookconverter.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.playertwo1.bookconverter.core.translate.BookContext
import java.security.MessageDigest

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
)

data class CachedBookSummary(
    val bookId: Long,
    val bookTitle: String,
    val entryCount: Int,
)

data class TranslationCacheContext(
    val bookId: Long,
    val provider: String,
    val modelId: String,
    val glossarySnapshot: String?,
    val styleNotesSnapshot: String?,
    val customInstructionsSnapshot: String?,
    val bookContext: BookContext?,
) {
    val contextFingerprint: String by lazy {
        TranslationCacheKey.computeContextFingerprint(
            provider = provider,
            modelId = modelId,
            glossarySnapshot = glossarySnapshot,
            styleNotesSnapshot = styleNotesSnapshot,
            customInstructionsSnapshot = customInstructionsSnapshot,
            bookContext = bookContext,
        )
    }

    fun buildKeyParts(sourceText: String): TranslationCacheKeyParts =
        TranslationCacheKey.build(sourceText = sourceText, contextFingerprint = contextFingerprint)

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
        return sha256Hex(sb.toString())
    }

    fun build(sourceText: String, contextFingerprint: String): TranslationCacheKeyParts {
        val sourceHash = sha256Hex(sourceText)
        val cacheKey = sha256Hex("$KEY_VERSION|$sourceHash|$contextFingerprint")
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
