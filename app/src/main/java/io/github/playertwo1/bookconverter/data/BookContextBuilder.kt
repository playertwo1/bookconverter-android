package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.metadata.MetadataNamedItem
import io.github.playertwo1.bookconverter.core.metadata.parseNamedItems
import io.github.playertwo1.bookconverter.core.translate.BookContext
import io.github.playertwo1.bookconverter.core.translate.BookContextItem
import java.util.Locale

object BookContextBuilder {

    fun build(book: Book?, series: Series? = null): BookContext? {
        if (book == null && series == null) return null

        val title = book?.title?.trim()?.takeIf { it.isNotEmpty() }
        val author = book?.author?.trim()?.takeIf { it.isNotEmpty() }
        val seriesName = series?.name?.trim()?.takeIf { it.isNotEmpty() }
        val seriesPosition = book?.seriesPosition?.trim()?.takeIf { it.isNotEmpty() }
        val summary = book?.summary?.trim()?.takeIf { it.isNotEmpty() }
            ?: series?.summary?.trim()?.takeIf { it.isNotEmpty() }

        val characters = mergeDistinctItems(
            parseNamedItems(book?.charactersJson),
            parseNamedItems(series?.charactersJson),
        )
        val locations = mergeDistinctItems(
            parseNamedItems(book?.locationsJson),
            parseNamedItems(series?.locationsJson),
        )

        val context = BookContext(
            title = title,
            author = author,
            seriesName = seriesName,
            seriesPosition = seriesPosition,
            summary = summary,
            characters = characters,
            locations = locations,
        )
        return context.takeUnless { it.isEmpty }
    }

    private fun mergeDistinctItems(
        primary: List<MetadataNamedItem>,
        secondary: List<MetadataNamedItem>,
    ): List<BookContextItem> {
        if (primary.isEmpty() && secondary.isEmpty()) return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<BookContextItem>(primary.size + secondary.size)
        for (item in primary + secondary) {
            val cleanName = item.name.trim()
            if (cleanName.isEmpty()) continue
            val key = cleanName.lowercase(Locale.ROOT)
            if (seen.add(key)) {
                result += BookContextItem(
                    name = cleanName,
                    note = item.description?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        }
        return result
    }
}
