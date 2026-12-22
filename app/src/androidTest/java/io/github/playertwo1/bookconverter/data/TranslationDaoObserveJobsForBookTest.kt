package io.github.playertwo1.bookconverter.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.core.provider.Provider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationDaoObserveJobsForBookTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun openInMemoryDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    private suspend fun insertBook(db: AppDatabase, title: String): Long =
        db.books().insert(
            Book(
                title = title,
                author = "Autor",
                language = "en",
                format = "EPUB",
                sha256 = "sha_${title}_${System.nanoTime()}",
                privatePath = "/tmp/${title}_${System.nanoTime()}.epub",
                sourceName = "$title.epub",
                sizeBytes = 1024L,
                importedAt = System.currentTimeMillis(),
            )
        )

    @Test
    fun observeJobsForBookReturnsOnlyTargetBookJobsOrderedByUpdatedAtDesc() = runBlocking {
        val db = openInMemoryDb()
        try {
            val dao = db.translations()
            val bookA = insertBook(db, "BookA")
            val bookB = insertBook(db, "BookB")

            val olderCompleted = dao.insertJob(
                TranslationJob(
                    bookId = bookA,
                    status = JobStatus.COMPLETED,
                    provider = Provider.OPENAI.name,
                    modelId = "gpt-4o",
                    blockTotal = 20,
                    blockDone = 20,
                    createdAt = 1_000L,
                    updatedAt = 2_000L,
                )
            )
            val newerRunning = dao.insertJob(
                TranslationJob(
                    bookId = bookA,
                    status = JobStatus.RUNNING,
                    provider = Provider.ANTHROPIC.name,
                    modelId = "claude-3-5-sonnet",
                    blockTotal = 20,
                    blockDone = 5,
                    createdAt = 3_000L,
                    updatedAt = 4_000L,
                )
            )
            dao.insertJob(
                TranslationJob(
                    bookId = bookB,
                    status = JobStatus.COMPLETED,
                    provider = Provider.GEMINI.name,
                    modelId = "gemini-2.5-pro",
                    blockTotal = 10,
                    blockDone = 10,
                    createdAt = 5_000L,
                    updatedAt = 6_000L,
                )
            )

            val bookAJobs = dao.observeJobsForBook(bookA).first()
            assertEquals(listOf(newerRunning, olderCompleted), bookAJobs.map { it.id })

            dao.updateJobStatus(olderCompleted, JobStatus.COMPLETED, null, updatedAt = 9_000L)
            val reordered = dao.observeJobsForBook(bookA).first()
            assertEquals(listOf(olderCompleted, newerRunning), reordered.map { it.id })
        } finally {
            db.close()
        }
    }
}
