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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TranslationEngineProgressLockTest {

    @Test
    fun liveCompletionReturnsProgressWithoutRedundantCurrentProgressCall() = runBlocking {
        val totalChunks = 8
        val chunks = (0 until totalChunks).map { i ->
            StoredChunk(
                id = (i + 1).toLong(),
                chunkIndex = i,
                blockCount = 1,
                sourceText = "⟦1⟧\nChunk $i",
                attemptCount = 0,
            )
        }.toMutableList()
        var nextIdx = 0
        var done = 0
        var tokensUsed = 0L

        val currentProgressCalls = AtomicInteger(0)
        val combinedCompleteCalls = AtomicInteger(0)
        val separateCompleteCalls = AtomicInteger(0)

        val store = object : TranslationStore {
            override suspend fun reconcileInProgress(jobId: Long) = Unit

            override suspend fun nextPendingChunk(jobId: Long): StoredChunk? = if (nextIdx < chunks.size) chunks[nextIdx++] else null

            override suspend fun markChunkInProgress(chunkId: Long) = Unit
            override suspend fun resetChunkToPending(chunkId: Long) = Unit

            override suspend fun markChunkCompleted(
                jobId: Long,
                chunkId: Long,
                translatedText: String,
                inputTokens: Long,
                outputTokens: Long,
            ) {
                separateCompleteCalls.incrementAndGet()
                done++
                tokensUsed += inputTokens + outputTokens
            }

            override suspend fun markChunkCompletedAndProgress(
                jobId: Long,
                chunkId: Long,
                translatedText: String,
                inputTokens: Long,
                outputTokens: Long,
            ): JobProgress {
                combinedCompleteCalls.incrementAndGet()
                done++
                tokensUsed += inputTokens + outputTokens
                return JobProgress(done = done, total = totalChunks, tokensUsed = tokensUsed)
            }

            override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) = Unit

            override suspend fun currentProgress(jobId: Long): JobProgress {
                currentProgressCalls.incrementAndGet()
                return JobProgress(done = done, total = totalChunks, tokensUsed = tokensUsed)
            }

            override suspend fun stopSignal(jobId: Long): JobStatus? = null
            override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) = Unit
        }

        val client = object : ProviderClient {
            override fun listModels(): List<String> = listOf("test-model")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation = Translation("⟦1⟧\nTraduzido", model, 15L, 25L)
        }

        val reported = mutableListOf<JobProgress>()
        val outcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 1L,
            client = client,
            model = "test-model",
            tokenBudget = null,
            store = store,
            onProgress = { reported.add(it) },
            maxConcurrency = 4,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(totalChunks, combinedCompleteCalls.get())
        assertEquals(0, separateCompleteCalls.get())
        assertEquals(
            "Engine should not call currentProgress() after completion when tokenBudget is null",
            0,
            currentProgressCalls.get(),
        )
        assertEquals(totalChunks, reported.last().done)
        assertEquals(totalChunks * 40L, reported.last().tokensUsed)
    }
}
