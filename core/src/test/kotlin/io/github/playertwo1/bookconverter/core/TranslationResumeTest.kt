package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.Effort
import io.github.playertwo1.bookconverter.core.translate.JobOutcome
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.JobStatus
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Interrupting a job and running it again must continue from the persisted blocks. */
class TranslationResumeTest {

    /** In-memory stand-in for the Room store; like Room, its suspend calls refuse to run once cancelled. */
    private class PersistedStore(count: Int) : TranslationStore {
        val status = (1L..count).associateWith { "PENDING" }.toMutableMap()
        val translated = mutableMapOf<Long, String>()
        val attempts = (1L..count).associateWith { 0 }.toMutableMap()
        val errors = mutableMapOf<Long, String?>()

        private suspend fun alive() = currentCoroutineContext().ensureActive()

        fun resetFailedChunksToPending() {
            for ((id, current) in status) {
                if (current == "FAILED") {
                    status[id] = "PENDING"
                    errors[id] = null
                }
            }
        }

        override suspend fun reconcileInProgress(jobId: Long) {
            alive()
            status.replaceAll { _, s -> if (s == "IN_PROGRESS") "PENDING" else s }
        }

        override suspend fun nextPendingChunk(jobId: Long): StoredChunk? {
            alive()
            val id = status.entries.firstOrNull { it.value == "PENDING" }?.key ?: return null
            return StoredChunk(id, id.toInt() - 1, 1, "bloco $id", attempts[id] ?: 0)
        }

        override suspend fun markChunkInProgress(chunkId: Long) {
            alive()
            status[chunkId] = "IN_PROGRESS"
        }
        override suspend fun resetChunkToPending(chunkId: Long) {
            alive()
            status[chunkId] = "PENDING"
        }
        override suspend fun markChunkCompleted(jobId: Long, chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long) {
            alive()
            status[chunkId] = "COMPLETED"
            translated[chunkId] = translatedText
        }
        override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) {
            alive()
            status[chunkId] = "FAILED"
            attempts[chunkId] = attemptCount
            errors[chunkId] = errorMessage
        }
        override suspend fun failedChunkCount(jobId: Long): Int {
            alive()
            return status.values.count { it == "FAILED" }
        }
        override suspend fun currentProgress(jobId: Long): JobProgress {
            alive()
            return JobProgress(status.values.count { it == "COMPLETED" }, status.size, 0)
        }
        override suspend fun stopSignal(jobId: Long): JobStatus? = null
        override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) {}
    }

    private class FakeTranslator(private val onCall: (String) -> Unit = {}) : ProviderClient {
        val sent = mutableListOf<String>()
        override fun listModels() = listOf("fake")
        override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
            sent += text
            onCall(text)
            return Translation("⟦1⟧\ntraduzido", model, 1, 1)
        }
    }

    private suspend fun run(store: TranslationStore, client: ProviderClient) = TranslationEngine(delayFn = {}).runJob(jobId = 1, client = client, model = "fake", store = store, maxConcurrency = 1)

    @Test
    fun interruptedJobKeepsFinishedBlocksAndDoesNotSendThemAgain() = runBlocking {
        val store = PersistedStore(5)
        lateinit var job: Job
        // The system stops the executor while the third block is in flight; the blocking call still returns.
        val first = FakeTranslator { if (it == "bloco 3") job.cancel(CancellationException("stopped")) }
        job = launch { run(store, first) }
        job.join()

        assertEquals(listOf("COMPLETED", "COMPLETED", "COMPLETED", "PENDING", "PENDING"), store.status.values.toList())

        val second = FakeTranslator()
        assertEquals(JobOutcome.Completed, run(store, second))
        assertEquals(listOf("bloco 4", "bloco 5"), second.sent)
    }

    @Test
    fun blockInFlightWhenTheProcessDiedIsRetried() = runBlocking {
        val store = PersistedStore(3)
        store.status[1] = "COMPLETED"
        store.status[2] = "IN_PROGRESS"

        val client = FakeTranslator()
        assertEquals(JobOutcome.Completed, run(store, client))
        assertEquals(listOf("bloco 2", "bloco 3"), client.sent)
    }

    @Test
    fun runJobReturnsFailedInsteadOfCompletedWhenFailedChunksRemain() = runBlocking {
        val store = PersistedStore(3)
        store.status[1] = "COMPLETED"
        store.status[2] = "FAILED"
        store.attempts[2] = 3
        store.errors[2] = "Erro 500"
        store.status[3] = "COMPLETED"

        val client = FakeTranslator()
        val outcome = run(store, client)

        assertTrue("Expected JobOutcome.Failed when failed chunks remain, got $outcome", outcome is JobOutcome.Failed)
        assertEquals(emptyList<String>(), client.sent)
    }

    @Test
    fun resumingJobWithFailedChunkRetriesOnlyFailedChunkAndPreservesCompleted() = runBlocking {
        val store = PersistedStore(3)
        store.status[1] = "COMPLETED"
        store.translated[1] = "⟦1⟧\nbloco 1 traduzido"
        store.status[2] = "FAILED"
        store.attempts[2] = 3
        store.errors[2] = "Erro de formato"
        store.status[3] = "COMPLETED"
        store.translated[3] = "⟦1⟧\nbloco 3 traduzido"

        // Atomic resume resets only FAILED chunks to PENDING while keeping COMPLETED chunks and attemptCount.
        store.resetFailedChunksToPending()
        assertEquals(listOf("COMPLETED", "PENDING", "COMPLETED"), store.status.values.toList())
        assertEquals(3, store.attempts[2])
        assertEquals(null, store.errors[2])

        val client = FakeTranslator()
        val outcome = run(store, client)

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(listOf("bloco 2"), client.sent)
        assertEquals("⟦1⟧\nbloco 1 traduzido", store.translated[1])
        assertEquals("⟦1⟧\nbloco 3 traduzido", store.translated[3])
        assertEquals(listOf("COMPLETED", "COMPLETED", "COMPLETED"), store.status.values.toList())
    }
}
