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

    @Test
    fun translationCacheTouchAndEvictionQueriesUseUpdatedAtAndByteSize() {
        val daoSrc = resolveDaoSource()
        assertTrue(
            "Expected touchCacheEntries query updating updatedAt by cacheKey IN (:cacheKeys)",
            daoSrc.contains("UPDATE TranslationCacheEntry SET updatedAt = :updatedAt WHERE cacheKey IN (:cacheKeys)"),
        )
        assertTrue(
            "Expected deleteExpiredCacheEntries query filtering by updatedAt < :minUpdatedAt",
            daoSrc.contains("DELETE FROM TranslationCacheEntry WHERE updatedAt < :minUpdatedAt"),
        )
        assertTrue(
            "Expected cacheStats to sum UTF-8 byte lengths via LENGTH(CAST(translatedText AS BLOB))",
            daoSrc.contains("LENGTH(CAST(translatedText AS BLOB))"),
        )
        assertTrue(
            "Expected LRU ordering by updatedAt ASC, id ASC",
            daoSrc.contains("ORDER BY updatedAt ASC, id ASC"),
        )
        assertTrue(
            "Expected deleteCacheEntriesByIds query",
            daoSrc.contains("DELETE FROM TranslationCacheEntry WHERE id IN (:ids)"),
        )
    }

    @Test
    fun translationCacheEntityDeclaresUpdatedAtIndexAndMigration9To10Matches() {
        fun resolveFile(relPath: String): String {
            val candidates = listOf(File("src/main/java/$relPath"), File("app/src/main/java/$relPath"))
            return candidates.firstOrNull { it.isFile }?.readText()
                ?: error("$relPath not found")
        }

        val cacheSrc = resolveFile("io/github/playertwo1/bookconverter/data/TranslationCache.kt")
        assertTrue(
            "TranslationCacheEntry must declare Index(value = [\"updatedAt\"])",
            cacheSrc.contains("Index(value = [\"updatedAt\"])"),
        )

        val dbSrc = resolveFile("io/github/playertwo1/bookconverter/data/AppDatabase.kt")
        assertTrue(
            "AppDatabase must define MIGRATION_9_10 creating index_TranslationCacheEntry_updatedAt",
            dbSrc.contains("MIGRATION_9_10") &&
                dbSrc.contains("index_TranslationCacheEntry_updatedAt"),
        )

        val backupSrc = resolveFile("io/github/playertwo1/bookconverter/data/BackupManager.kt")
        assertTrue(
            "BackupManager must strip TranslationCacheEntry and VACUUM temporary snapshot",
            backupSrc.contains("DELETE FROM TranslationCacheEntry") &&
                backupSrc.contains("execSQL(\"VACUUM\")"),
        )
    }
}
