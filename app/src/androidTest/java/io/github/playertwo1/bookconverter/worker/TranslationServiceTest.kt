package io.github.playertwo1.bookconverter.worker

import android.accessibilityservice.AccessibilityService
import android.os.PowerManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import io.github.playertwo1.bookconverter.MainActivity
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Real service, real database, fake translator: no network call and no paid provider. */
@RunWith(AndroidJUnit4::class)
class TranslationServiceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val sent = Collections.synchronizedList(mutableListOf<String>())

    @After
    fun tearDown() {
        TranslationRunner.clientForTests = null
        QueueManager.cancelWork(context)
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
    }

    private fun activeUniqueWork(): List<WorkInfo> = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(QueueManager.UNIQUE_WORK_NAME)
        .get()
        .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

    private suspend fun insertJob(blockCount: Int): Long {
        val db = AppDatabase.get(context)
        val dao = db.translations()
        val now = System.currentTimeMillis()
        val bookId = db.books().insert(
            Book(
                title = "Livro fictício", author = null, language = "en", format = "EPUB",
                sha256 = "test-$now-${System.nanoTime()}", privatePath = "/none", sourceName = "ficticio.epub",
                sizeBytes = 1, importedAt = now,
            ),
        )
        return dao.createJobWithChunks(
            TranslationJob(
                bookId = bookId,
                status = JobStatus.QUEUED,
                provider = "OPENAI",
                modelId = "fake",
                blockTotal = blockCount,
                createdAt = now,
                updatedAt = now,
            ),
            List(blockCount) {
                TranslationChunk(
                    chunkIndex = it,
                    spineIndex = 0,
                    startBlockIndex = it,
                    endBlockIndex = it,
                    blockCount = 1,
                    sourceText = "⟦1⟧\nblock $it",
                    updatedAt = now,
                )
            },
        )
    }

    private suspend fun until(timeoutMs: Long = 60_000, condition: suspend () -> Boolean) = withTimeout(timeoutMs) {
        while (!condition()) delay(150)
    }

    @Test
    fun translatesWithScreenLockedAndResumesWithoutResendingBlocks() = runBlocking {
        TranslationRunner.clientForTests = {
            object : ProviderClient {
                override fun listModels() = listOf("fake")
                override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                    Thread.sleep(1_000)
                    sent += text
                    return Translation("⟦1⟧\ntraduzido", model, 1, 1)
                }
            }
        }
        val db = AppDatabase.get(context)
        val dao = db.translations()
        val total = 12
        val jobId = insertJob(total)

        // Opening the app picks the queued job up and starts the service.
        ActivityScenario.launch(MainActivity::class.java).use {
            until { dao.jobById(jobId)!!.blockDone >= 2 }
            assertTrue(activeUniqueWork().isEmpty())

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

        until { activeUniqueWork().isEmpty() }
        assertEquals(total, dao.jobById(jobId)!!.blockDone)
        assertEquals(total, sent.size)
        assertEquals(total, sent.toSet().size)
        dao.deleteJob(jobId)
    }

    @Test
    fun exclusiveExecutionSkipsWorkerForegroundAndCancelsStaleWorkOnCompletion() = runBlocking {
        val startedBlock = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        TranslationRunner.clientForTests = {
            object : ProviderClient {
                override fun listModels() = listOf("fake")
                override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                    startedBlock.countDown()
                    allowFinish.await(30, TimeUnit.SECONDS)
                    return Translation("⟦1⟧\ntraduzido", model, 1, 1)
                }
            }
        }

        val dao = AppDatabase.get(context).translations()
        val jobId = insertJob(blockCount = 1)

        // Seed a stale WorkManager request before the foreground service starts.
        QueueManager.scheduleWork(context, 300L, ExistingWorkPolicy.REPLACE)
        until { activeUniqueWork().isNotEmpty() }

        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(startedBlock.await(30, TimeUnit.SECONDS))
            // Foreground service promotion must cancel the stale WorkManager request.
            until { activeUniqueWork().isEmpty() }

            // Invoking TranslationWorker while TranslationRunner.lock is held must skip setForeground and return success.
            val foregroundCalled = AtomicBoolean(false)
            val worker = TestListenableWorkerBuilder<TranslationWorker>(context)
                .setForegroundUpdater { _, _, _ ->
                    foregroundCalled.set(true)
                    object : com.google.common.util.concurrent.ListenableFuture<Void> {
                        override fun cancel(mayInterruptIfRunning: Boolean) = false
                        override fun isCancelled() = false
                        override fun isDone() = true
                        override fun get(): Void? = null
                        override fun get(timeout: Long, unit: TimeUnit): Void? = null
                        override fun addListener(listener: Runnable, executor: java.util.concurrent.Executor) {
                            executor.execute(listener)
                        }
                    }
                }
                .build()
            val workerResult = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), workerResult)
            assertFalse(foregroundCalled.get())

            allowFinish.countDown()
            until { dao.jobById(jobId)!!.status == JobStatus.COMPLETED }
        }

        until { activeUniqueWork().isEmpty() }
        dao.deleteJob(jobId)
    }

    @Test
    fun networkOutageHandsOffImmediatelyToWorkManagerAndCancelsWhenDeleted() = runBlocking {
        val failed = CompletableDeferred<Unit>()
        TranslationRunner.clientForTests = {
            object : ProviderClient {
                override fun listModels() = listOf("fake")
                override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                    failed.complete(Unit)
                    throw ProviderError(null, "Sem conexão", ErrorKind.NETWORK)
                }
            }
        }

        val dao = AppDatabase.get(context).translations()
        val jobId = insertJob(blockCount = 1)

        ActivityScenario.launch(MainActivity::class.java).use {
            failed.await()
            until { dao.jobById(jobId)!!.status == JobStatus.WAITING_NETWORK }
            until {
                activeUniqueWork().any { info ->
                    info.state == WorkInfo.State.ENQUEUED &&
                        info.constraints.requiredNetworkType == NetworkType.CONNECTED
                }
            }
        }

        QueueManager.deleteJob(context, jobId)
        until { activeUniqueWork().isEmpty() }
    }

    @Test
    fun rateLimitHandsOffImmediatelyToWorkManagerAndCancelsWhenPaused() = runBlocking {
        val failed = CompletableDeferred<Unit>()
        TranslationRunner.clientForTests = {
            object : ProviderClient {
                override fun listModels() = listOf("fake")
                override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                    failed.complete(Unit)
                    throw ProviderError(429, "Rate limit exceeded", ErrorKind.RATE_LIMIT)
                }
            }
        }

        val dao = AppDatabase.get(context).translations()
        val jobId = insertJob(blockCount = 1)

        ActivityScenario.launch(MainActivity::class.java).use {
            failed.await()
            until { dao.jobById(jobId)!!.status == JobStatus.WAITING_RATE_LIMIT }
            until {
                activeUniqueWork().any { info ->
                    info.state == WorkInfo.State.ENQUEUED &&
                        info.constraints.requiredNetworkType == NetworkType.CONNECTED
                }
            }
        }

        QueueManager.pauseJob(context, jobId)
        until { activeUniqueWork().isEmpty() }
        dao.deleteJob(jobId)
    }
}
