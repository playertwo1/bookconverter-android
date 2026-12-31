package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookAuthor
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.effectiveAuthorNames
import io.github.playertwo1.bookconverter.data.normalizeAuthorName
import java.math.BigDecimal
import java.text.CollationKey
import java.text.Collator
import java.util.Locale

enum class LibraryViewMode(val label: String) {
    RECENTES("Recentes"),
    AUTORES("Autores"),
    SERIES("Séries"),
}

data class AuthorGroup(
    val key: String,
    val displayName: String,
    val books: List<LibraryBookItem>,
    val isUnknown: Boolean,
) {
    val bookCount: Int get() = books.size
}

data class SeriesGroup(
    val key: String,
    val seriesId: Long?,
    val name: String,
    val author: String?,
    val books: List<LibraryBookItem>,
    val coverPath: String?,
    val isUnassigned: Boolean,
) {
    val volumeCount: Int get() = books.size
}

internal const val UNKNOWN_AUTHOR_KEY = "__unknown_author__"
internal const val UNKNOWN_AUTHOR_LABEL = "Autor desconhecido"
internal const val UNASSIGNED_SERIES_KEY = "__no_series__"
internal const val UNASSIGNED_SERIES_LABEL = "Sem série"

private val WHITESPACE_RUN = Regex("\\s+")
private val NON_NEGATIVE_DECIMAL = Regex("^\\d+(?:\\.\\d+)?$")

private val ptBrCollatorThreadLocal: ThreadLocal<Collator> = ThreadLocal.withInitial {
    createPtBrCollator()
}

private fun createPtBrCollator(): Collator = Collator.getInstance(Locale.forLanguageTag("pt-BR")).apply {
    strength = Collator.TERTIARY
}

private fun ptBrCollator(): Collator = ptBrCollatorThreadLocal.get() ?: createPtBrCollator()

private fun normalizeTitleForTieBreak(title: String): String = title.trim().replace(WHITESPACE_RUN, " ").lowercase(Locale.ROOT)

fun parseSeriesPosition(raw: String?): BigDecimal? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val normalized = trimmed.replace(',', '.')
    if (!NON_NEGATIVE_DECIMAL.matches(normalized)) return null
    return normalized.toBigDecimalOrNull()
}

object SeriesVolumeComparator : Comparator<Book> {
    override fun compare(a: Book, b: Book): Int {
        val posA = parseSeriesPosition(a.seriesPosition)
        val posB = parseSeriesPosition(b.seriesPosition)
        val positionCmp = when {
            posA != null && posB != null -> posA.compareTo(posB)
            posA != null -> -1
            posB != null -> 1
            else -> 0
        }
        if (positionCmp != 0) return positionCmp

        val titleA = normalizeTitleForTieBreak(a.title)
        val titleB = normalizeTitleForTieBreak(b.title)
        val collatorCmp = ptBrCollator().compare(titleA, titleB)
        if (collatorCmp != 0) return collatorCmp

        val rawTitleCmp = titleA.compareTo(titleB)
        return if (rawTitleCmp != 0) rawTitleCmp else a.id.compareTo(b.id)
    }
}

private class SeriesVolumeSortKey(
    val position: BigDecimal?,
    val normalizedTitle: String,
    val titleCollationKey: CollationKey,
    val id: Long,
) : Comparable<SeriesVolumeSortKey> {
    override fun compareTo(other: SeriesVolumeSortKey): Int {
        val positionCmp = when {
            position != null && other.position != null -> position.compareTo(other.position)
            position != null -> -1
            other.position != null -> 1
            else -> 0
        }
        if (positionCmp != 0) return positionCmp

        val collatorCmp = titleCollationKey.compareTo(other.titleCollationKey)
        if (collatorCmp != 0) return collatorCmp

        val rawTitleCmp = normalizedTitle.compareTo(other.normalizedTitle)
        return if (rawTitleCmp != 0) rawTitleCmp else id.compareTo(other.id)
    }
}

private fun buildSeriesVolumeSortKey(book: Book, collator: Collator): SeriesVolumeSortKey {
    val normalizedTitle = normalizeTitleForTieBreak(book.title)
    return SeriesVolumeSortKey(
        position = parseSeriesPosition(book.seriesPosition),
        normalizedTitle = normalizedTitle,
        titleCollationKey = collator.getCollationKey(normalizedTitle),
        id = book.id,
    )
}

fun sortBooksBySeriesVolume(books: List<Book>): List<Book> {
    if (books.size <= 1) return books.toList()
    val collator = ptBrCollator()
    return books
        .map { book -> book to buildSeriesVolumeSortKey(book, collator) }
        .sortedBy { it.second }
        .map { it.first }
}

fun sortBookItemsBySeriesVolume(items: List<LibraryBookItem>): List<LibraryBookItem> {
    if (items.size <= 1) return items.toList()
    val collator = ptBrCollator()
    return items
        .map { item -> item to buildSeriesVolumeSortKey(item.book, collator) }
        .sortedBy { it.second }
        .map { it.first }
}

fun groupBooksByAuthor(
    books: List<LibraryBookItem>,
    authorsByBookId: Map<Long, List<BookAuthor>>,
): List<AuthorGroup> {
    if (books.isEmpty()) return emptyList()

    val grouped = LinkedHashMap<String, MutableList<LibraryBookItem>>()
    val displayNames = HashMap<String, String>()
    val unknownBooks = mutableListOf<LibraryBookItem>()

    for (item in books) {
        val effectiveAuthors = effectiveAuthorNames(item.book.author, authorsByBookId[item.book.id].orEmpty())

        if (effectiveAuthors.isEmpty()) {
            unknownBooks += item
            continue
        }

        val seenKeysForBook = HashSet<String>(effectiveAuthors.size)
        for (rawName in effectiveAuthors) {
            val normalizedKey = normalizeAuthorName(rawName)
            if (normalizedKey.isEmpty() || !seenKeysForBook.add(normalizedKey)) continue
            displayNames.putIfAbsent(normalizedKey, rawName)
            grouped.getOrPut(normalizedKey) { mutableListOf() }.add(item)
        }
    }

    val collator = ptBrCollator()
    val knownGroups = grouped.entries.map { (key, items) ->
        AuthorGroup(
            key = key,
            displayName = displayNames.getValue(key),
            books = items,
            isUnknown = false,
        )
    }.sortedWith { a, b ->
        val cmp = collator.compare(a.displayName, b.displayName)
        if (cmp != 0) cmp else a.key.compareTo(b.key)
    }

    return if (unknownBooks.isEmpty()) {
        knownGroups
    } else {
        knownGroups + AuthorGroup(
            key = UNKNOWN_AUTHOR_KEY,
            displayName = UNKNOWN_AUTHOR_LABEL,
            books = unknownBooks,
            isUnknown = true,
        )
    }
}

fun groupBooksBySeries(
    books: List<LibraryBookItem>,
    seriesById: Map<Long, Series>,
): List<SeriesGroup> {
    if (books.isEmpty()) return emptyList()

    val bySeriesId = LinkedHashMap<Long, MutableList<LibraryBookItem>>()
    val unassignedBooks = mutableListOf<LibraryBookItem>()

    for (item in books) {
        val seriesId = item.book.seriesId
        if (seriesId != null && seriesById.containsKey(seriesId)) {
            bySeriesId.getOrPut(seriesId) { mutableListOf() }.add(item)
        } else {
            unassignedBooks += item
        }
    }

    val collator = ptBrCollator()
    val assignedGroups = bySeriesId.entries.map { (seriesId, items) ->
        val series = seriesById.getValue(seriesId)
        val sortedBooks = sortBookItemsBySeriesVolume(items)
        val coverPath = sortedBooks.firstNotNullOfOrNull { it.book.coverPath?.takeIf { path -> path.isNotBlank() } }
        SeriesGroup(
            key = "series:$seriesId",
            seriesId = seriesId,
            name = series.name,
            author = series.author?.trim()?.takeIf { it.isNotEmpty() },
            books = sortedBooks,
            coverPath = coverPath,
            isUnassigned = false,
        )
    }.sortedWith { a, b ->
        val nameCmp = collator.compare(a.name, b.name)
        if (nameCmp != 0) return@sortedWith nameCmp
        val authorA = a.author.orEmpty()
        val authorB = b.author.orEmpty()
        val authorCmp = collator.compare(authorA, authorB)
        if (authorCmp != 0) return@sortedWith authorCmp
        (a.seriesId ?: 0L).compareTo(b.seriesId ?: 0L)
    }

    return if (unassignedBooks.isEmpty()) {
        assignedGroups
    } else {
        val coverPath = unassignedBooks.firstNotNullOfOrNull { it.book.coverPath?.takeIf { path -> path.isNotBlank() } }
        assignedGroups + SeriesGroup(
            key = UNASSIGNED_SERIES_KEY,
            seriesId = null,
            name = UNASSIGNED_SERIES_LABEL,
            author = null,
            books = unassignedBooks,
            coverPath = coverPath,
            isUnassigned = true,
        )
    }
}
