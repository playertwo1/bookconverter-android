package io.github.playertwo1.bookconverter.worker

import android.accessibilityservice.AccessibilityService
import android.os.PowerManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.MainActivity
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/** Real service, real database, fake translator: no network call and no paid provider. */
@RunWith(AndroidJUnit4::class)
class TranslationServiceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val sent = Collections.synchronizedList(mutableListOf<String>())

    @After
    fun tearDown() {
        TranslationRunner.clientForTests = null
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
    }

    @Test
    fun translatesWithScreenLockedAndResumesWithoutResendingBlocks() = runBlocking {
        TranslationRunner.clientForTests = {
            object : ProviderClient {
                override fun listModels() = listOf("fake")
                override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                    Thread.sleep(1_000)
                    sent += text
                    return Translation("⟦1⟧\ntraduzido", model, 1, 1)
                }
            }
        }
        val db = AppDatabase.get(context)
        val dao = db.translations()
        val now = System.currentTimeMillis()
        val bookId = db.books().insert(
            Book(
                title = "Livro fictício", author = null, language = "en", format = "EPUB",
                sha256 = "test-$now", privatePath = "/none", sourceName = "ficticio.epub",
                sizeBytes = 1, importedAt = now,
            )
        )
        val total = 12
        val jobId = dao.createJobWithChunks(
            TranslationJob(
                bookId = bookId, status = JobStatus.QUEUED, provider = "OPENAI", modelId = "fake",
                blockTotal = total, createdAt = now, updatedAt = now,
            ),
            List(total) {
                TranslationChunk(
                    chunkIndex = it, spineIndex = 0, startBlockIndex = it, endBlockIndex = it,
                    blockCount = 1, sourceText = "⟦1⟧\nblock $it", updatedAt = now,
                )
            },
        )
        suspend fun until(condition: suspend () -> Boolean) = withTimeout(60_000) {
            while (!condition()) delay(200)
        }

        // Opening the app picks the queued job up and starts the service.
        ActivityScenario.launch(MainActivity::class.java).use {
            until { dao.jobById(jobId)!!.blockDone >= 2 }

            QueueManager.pauseJob(context, jobId)
            delay(3_000)
            val pausedAt = dao.jobById(jobId)!!.blockDone
            assertEquals(JobStatus.PAUSED, dao.jobById(jobId)!!.status)
            QueueManager.resumeJob(context, jobId)
            until { dao.jobById(jobId)!!.blockDone > pausedAt }

            instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            val power = context.getSystemService(PowerManager::class.java)
            until { !power.isInteractive }
            val lockedAt = dao.jobById(jobId)!!.blockDone
            until { dao.jobById(jobId)!!.status == JobStatus.COMPLETED }
            assertFalse(power.isInteractive)
            println("blocks done when locked: $lockedAt of $total")
        }

        assertEquals(total, dao.jobById(jobId)!!.blockDone)
        assertEquals(total, sent.size)
        assertEquals(total, sent.toSet().size)
        dao.deleteJob(jobId)
    }
}
