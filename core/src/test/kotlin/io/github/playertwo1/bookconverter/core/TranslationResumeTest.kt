package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.ProviderClient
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
import org.junit.Test

/** Interrupting a job and running it again must continue from the persisted blocks. */
class TranslationResumeTest {

  /** In-memory stand-in for the Room store; like Room, its suspend calls refuse to run once cancelled. */
  private class PersistedStore(count: Int) : TranslationStore {
    val status = (1L..count).associateWith { "PENDING" }.toMutableMap()

    private suspend fun alive() = currentCoroutineContext().ensureActive()

    override suspend fun reconcileInProgress(jobId: Long) {
      alive()
      status.replaceAll { _, s -> if (s == "IN_PROGRESS") "PENDING" else s }
    }

    override suspend fun nextPendingChunk(jobId: Long): StoredChunk? {
      alive()
      val id = status.entries.firstOrNull { it.value == "PENDING" }?.key ?: return null
      return StoredChunk(id, id.toInt() - 1, 1, "bloco $id", 0)
    }

    override suspend fun markChunkInProgress(chunkId: Long) { alive(); status[chunkId] = "IN_PROGRESS" }
    override suspend fun resetChunkToPending(chunkId: Long) { alive(); status[chunkId] = "PENDING" }
    override suspend fun markChunkCompleted(jobId: Long, chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long) {
      alive()
      status[chunkId] = "COMPLETED"
    }
    override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) { alive(); status[chunkId] = "FAILED" }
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
    override fun translate(model: String, system: String, text: String, effort: String?): Translation {
      sent += text
      onCall(text)
      return Translation("⟦1⟧\ntraduzido", model, 1, 1)
    }
  }

  private suspend fun run(store: TranslationStore, client: ProviderClient) =
    TranslationEngine(delayFn = {}).runJob(jobId = 1, client = client, model = "fake", store = store, maxConcurrency = 1)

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
}
