package io.github.playertwo1.bookconverter.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.util.Locale

private val AUTHOR_WHITESPACE_RUN = Regex("\\s+")

fun normalizeAuthorName(name: String): String = name.trim().replace(AUTHOR_WHITESPACE_RUN, " ").lowercase(Locale.ROOT)

/**
 * Authors to show for a book. [Book.author] is what the user edits, so when it no longer matches the
 * imported [structured] names, that list is stale and the edited value wins.
 */
fun effectiveAuthorNames(author: String?, structured: List<BookAuthor>): List<String> = resolveAuthorNames(author, structured.sortedBy { it.authorOrder }.map { it.displayName })

internal fun resolveAuthorNames(author: String?, importedNames: List<String>): List<String> {
    val current = author?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    val names = importedNames.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
    val key = normalizeAuthorName(current)
    val stillMatches = names.any { normalizeAuthorName(it) == key } || normalizeAuthorName(names.joinToString(", ")) == key
    return if (stillMatches) names else listOf(current)
}

@Entity(
    primaryKeys = ["bookId", "authorOrder"],
    foreignKeys = [
        ForeignKey(
            entity = Book::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["normalizedName"]),
        Index(value = ["bookId"]),
    ],
)
data class BookAuthor(
    val bookId: Long,
    val authorOrder: Int,
    val displayName: String,
    val normalizedName: String = normalizeAuthorName(displayName),
)

@Dao
interface BookAuthorDao {
    @Query("SELECT * FROM BookAuthor WHERE bookId = :bookId ORDER BY authorOrder ASC")
    suspend fun byBookId(bookId: Long): List<BookAuthor>

    @Query("SELECT * FROM BookAuthor ORDER BY bookId ASC, authorOrder ASC")
    fun observeAll(): Flow<List<BookAuthor>>

    @Query("SELECT * FROM BookAuthor WHERE bookId = :bookId ORDER BY authorOrder ASC")
    fun observeForBook(bookId: Long): Flow<List<BookAuthor>>

    @Query("DELETE FROM BookAuthor WHERE bookId = :bookId")
    suspend fun deleteForBook(bookId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(authors: List<BookAuthor>)

    @Transaction
    suspend fun replaceForBook(bookId: Long, authors: List<BookAuthor>) {
        deleteForBook(bookId)
        if (authors.isNotEmpty()) {
            insertAll(
                authors.mapIndexed { idx, author ->
                    author.copy(
                        bookId = bookId,
                        authorOrder = idx,
                        displayName = author.displayName.trim(),
                        normalizedName = normalizeAuthorName(author.displayName),
                    )
                },
            )
        }
    }
}
