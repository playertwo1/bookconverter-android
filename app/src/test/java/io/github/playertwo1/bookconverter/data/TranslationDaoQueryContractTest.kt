package io.github.playertwo1.bookconverter.data

import kotlinx.coroutines.flow.Flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TranslationDaoQueryContractTest {

    private fun resolveDaoSource(): String {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/data/TranslationDao.kt"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/data/TranslationDao.kt"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("TranslationDao.kt not found from working directory ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun observeJobsForBookFiltersByBookIdAndOrdersByUpdatedAtDesc() {
        val method = TranslationDao::class.java.getDeclaredMethod("observeJobsForBook", Long::class.javaPrimitiveType)
        assertEquals(Flow::class.java, method.returnType)

        val src = resolveDaoSource()
        val pattern = Regex(
            """@Query\s*\(\s*"([^"]+)"\s*\)\s*fun\s+observeJobsForBook\s*\(\s*bookId\s*:\s*Long\s*\)\s*:\s*Flow<\s*List<\s*TranslationJob\s*>\s*>""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )
        val match = pattern.find(src)
        assertTrue(
            "Expected @Query-annotated observeJobsForBook(bookId: Long): Flow<List<TranslationJob>> in TranslationDao.kt",
            match != null,
        )
        val normalizedSql = match!!.groupValues[1].replace(Regex("\\s+"), " ").trim()
        assertTrue(
            "Expected query to filter by bookId = :bookId, got: $normalizedSql",
            normalizedSql.contains("WHERE bookId = :bookId", ignoreCase = true),
        )
        assertTrue(
            "Expected query to order by updatedAt DESC, got: $normalizedSql",
            normalizedSql.contains("ORDER BY updatedAt DESC", ignoreCase = true),
        )
    }
}
