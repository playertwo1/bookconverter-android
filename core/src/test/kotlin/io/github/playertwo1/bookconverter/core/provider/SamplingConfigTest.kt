package io.github.playertwo1.bookconverter.core.provider

import io.github.playertwo1.bookconverter.core.translate.Effort
import io.github.playertwo1.bookconverter.core.translate.JobOutcome
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.JobStatus
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SamplingConfigTest {

    @Test
    fun classifyRecognizesSamplingRejected400And422() {
        assertEquals(
            ErrorKind.SAMPLING_REJECTED,
            classify(400, """{"error":{"message":"Unsupported parameter: 'temperature' is not supported with this model."}}"""),
        )
        assertEquals(
            ErrorKind.SAMPLING_REJECTED,
            classify(422, """{"error":{"message":"Invalid parameter top_p for this model"}}"""),
        )
        assertEquals(
            ErrorKind.SAMPLING_REJECTED,
            classify(400, """{"error":{"message":"topP cannot be set with this model"}}"""),
        )
        assertEquals(
            ErrorKind.EFFORT_REJECTED,
            classify(400, """{"error":{"message":"reasoning_effort is not supported by this model"}}"""),
        )
    }

    @Test
    fun openAiSerializesSamplingWhenSetAndOmitsWhenDefault() {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """{"model":"gpt-4o","output":[{"type":"message","content":[{"type":"output_text","text":"Olá"}]}],"usage":{"input_tokens":5,"output_tokens":3}}""",
                ),
            )
            server.enqueue(
                MockResponse().setBody(
                    """{"model":"gpt-4o","output":[{"type":"message","content":[{"type":"output_text","text":"Olá"}]}],"usage":{"input_tokens":5,"output_tokens":3}}""",
                ),
            )
            server.start()
            val client = providerClient(Provider.OPENAI, "sk-test", server.url("/v1").toString().trimEnd('/'))

            client.translate("gpt-4o", "sys", "hi", null, SamplingConfig(temperature = 0.3, topP = 0.9))
            val withSampling = server.takeRequest().body.readUtf8()
            assertTrue("Expected temperature in body: $withSampling", withSampling.contains("\"temperature\":0.3"))
            assertTrue("Expected top_p in body: $withSampling", withSampling.contains("\"top_p\":0.9"))

            client.translate("gpt-4o", "sys", "hi", null, SamplingConfig())
            val withoutSampling = server.takeRequest().body.readUtf8()
            assertFalse(withoutSampling.contains("\"temperature\""))
            assertFalse(withoutSampling.contains("\"top_p\""))
        }
    }

    @Test
    fun geminiSerializesGenerationConfigSamplingWhenSet() {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """{"candidates":[{"content":{"parts":[{"text":"Olá"}]}}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":3}}""",
                ),
            )
            server.start()
            val client = providerClient(Provider.GEMINI, "gem-key", server.url("/v1beta").toString().trimEnd('/'))
            client.translate("gemini-2.5-flash", "sys", "hi", null, SamplingConfig(temperature = 0.4, topP = 0.85))
            val body = server.takeRequest().body.readUtf8()
            assertTrue("Expected generationConfig.temperature: $body", body.contains("\"temperature\":0.4"))
            assertTrue("Expected generationConfig.topP: $body", body.contains("\"topP\":0.85"))
        }
    }

    @Test
    fun anthropicClampsTemperaturePrefersTemperatureOverTopPAndOmitsWhenEffortSet() {
        MockWebServer().use { server ->
            repeat(3) {
                server.enqueue(
                    MockResponse().setBody(
                        """{"model":"claude-sonnet-4","content":[{"type":"text","text":"Olá"}],"usage":{"input_tokens":5,"output_tokens":3}}""",
                    ),
                )
            }
            server.start()
            val client = providerClient(Provider.ANTHROPIC, "ant-key", server.url("/").toString().trimEnd('/'))

            // Both set -> Anthropic prefers temperature (clamped to 1.0) and omits top_p.
            client.translate("claude-sonnet-4", "sys", "hi", null, SamplingConfig(temperature = 1.6, topP = 0.8))
            val body1 = server.takeRequest().body.readUtf8()
            assertTrue("Expected clamped temperature 1.0: $body1", body1.contains("\"temperature\":1.0"))
            assertFalse("Must not send top_p when temperature is set: $body1", body1.contains("\"top_p\""))

            // Only topP set -> sends top_p.
            client.translate("claude-sonnet-4", "sys", "hi", null, SamplingConfig(temperature = null, topP = 0.8))
            val body2 = server.takeRequest().body.readUtf8()
            assertFalse(body2.contains("\"temperature\""))
            assertTrue("Expected top_p: $body2", body2.contains("\"top_p\":0.8"))

            // Effort set -> omits both temperature and top_p.
            client.translate("claude-sonnet-4", "sys", "hi", "high", SamplingConfig(temperature = 0.5, topP = 0.8))
            val body3 = server.takeRequest().body.readUtf8()
            assertFalse("Must omit temperature when effort is active: $body3", body3.contains("\"temperature\""))
            assertFalse("Must omit top_p when effort is active: $body3", body3.contains("\"top_p\""))
        }
    }

    @Test
    fun rotatingProviderClientForwardsSamplingConfig() {
        val seen = mutableListOf<SamplingConfig>()
        val client = RotatingProviderClient(
            delegates = listOf(
                object : ProviderClient {
                    override fun listModels(): List<String> = emptyList()
                    override fun translate(
                        model: String,
                        system: String,
                        text: String,
                        effort: String?,
                        sampling: SamplingConfig,
                    ): Translation {
                        seen += sampling
                        return Translation("ok", model, 1, 1)
                    }
                },
            ),
        )
        val expected = SamplingConfig(temperature = 0.25, topP = 0.95)
        client.translate("m", "s", "t", null, expected)
        assertEquals(listOf(expected), seen)
    }

    @Test
    fun translationEngineFallsBackToModelDefaultsWhenSamplingRejected() = runBlocking {
        val calls = mutableListOf<SamplingConfig>()
        val client = object : ProviderClient {
            override fun listModels(): List<String> = listOf("o3-mini")
            override fun translate(
                model: String,
                system: String,
                text: String,
                effort: String?,
                sampling: SamplingConfig,
            ): Translation {
                calls += sampling
                if (!sampling.isEmpty) {
                    throw ProviderError(
                        400,
                        "Unsupported parameter: 'temperature' is not supported with this model.",
                        ErrorKind.SAMPLING_REJECTED,
                    )
                }
                return Translation("⟦1⟧\nOlá mundo", model, 10L, 12L)
            }
        }

        val pending = ArrayDeque(
            listOf(
                StoredChunk(id = 1L, chunkIndex = 0, blockCount = 1, sourceText = "⟦1⟧\nHello world", attemptCount = 0),
                StoredChunk(id = 2L, chunkIndex = 1, blockCount = 1, sourceText = "⟦1⟧\nSecond chunk", attemptCount = 0),
            ),
        )
        val completed = mutableListOf<Pair<Long, String>>()
        val store = object : TranslationStore {
            override suspend fun reconcileInProgress(jobId: Long) = Unit
            override suspend fun nextPendingChunk(jobId: Long): StoredChunk? = pending.removeFirstOrNull()
            override suspend fun markChunkInProgress(chunkId: Long) = Unit
            override suspend fun resetChunkToPending(chunkId: Long) {
                pending.addFirst(
                    StoredChunk(
                        id = chunkId,
                        chunkIndex = (chunkId - 1).toInt(),
                        blockCount = 1,
                        sourceText = if (chunkId == 1L) "⟦1⟧\nHello world" else "⟦1⟧\nSecond chunk",
                        attemptCount = 0,
                    ),
                )
            }

            override suspend fun markChunkCompleted(
                jobId: Long,
                chunkId: Long,
                translatedText: String,
                inputTokens: Long,
                outputTokens: Long,
            ) {
                completed += chunkId to translatedText
            }

            override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) = Unit
            override suspend fun currentProgress(jobId: Long): JobProgress = JobProgress(done = completed.size, total = 2, tokensUsed = completed.size * 22L)

            override suspend fun stopSignal(jobId: Long): JobStatus? = null
            override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) = Unit
        }

        val result = TranslationEngine(delayFn = {}).runJob(
            jobId = 1L,
            client = client,
            model = "o3-mini",
            effort = null,
            store = store,
            systemPrompt = "Translate.",
            maxConcurrency = 1,
            requestIntervalMs = 0L,
            sampling = SamplingConfig(temperature = 0.3, topP = 0.9),
        )

        assertTrue("Expected Completed, got $result", result is JobOutcome.Completed)
        assertEquals(2, completed.size)
        // First call had sampling -> rejected -> retried with empty sampling; second chunk reused empty sampling.
        assertEquals(
            listOf(
                SamplingConfig(temperature = 0.3, topP = 0.9),
                SamplingConfig(),
                SamplingConfig(),
            ),
            calls,
        )
    }
}
