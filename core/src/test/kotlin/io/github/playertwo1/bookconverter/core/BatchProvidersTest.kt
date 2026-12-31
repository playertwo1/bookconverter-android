package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.AnthropicBatchClient
import io.github.playertwo1.bookconverter.core.provider.BatchJobState
import io.github.playertwo1.bookconverter.core.provider.BatchRequestItem
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GeminiBatchClient
import io.github.playertwo1.bookconverter.core.provider.OpenAiBatchClient
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.batchProviderClient
import io.github.playertwo1.bookconverter.core.provider.readGeminiPollObject
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

class BatchProvidersTest {
    private val server = MockWebServer().apply { start() }
    private val base = server.url("/").toString().removeSuffix("/")
    private val testHttp = OkHttpClient.Builder()
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun reply(status: Int, body: String, contentType: String = "application/json") {
        server.enqueue(
            MockResponse()
                .setResponseCode(status)
                .setHeader("Content-Type", contentType)
                .setBody(body),
        )
    }

    // ==================== OpenAI Tests ====================

    @Test
    fun openAiSubmitBatchUploadsFileAndCreatesBatch() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "sk-test", baseUrl = "$base/v1", http = testHttp)

        // 1. POST /v1/files
        reply(200, """{"id":"file-999","purpose":"batch"}""")
        // 2. POST /v1/batches
        reply(200, """{"id":"batch-abc-123","status":"validating"}""")

        val items = listOf(
            BatchRequestItem(customId = "req-1", systemPrompt = "Translate sys", userText = "Chapter 1"),
            BatchRequestItem(customId = "req-2", systemPrompt = "Translate sys", userText = "Chapter 2"),
        )

        val batchId = client.submitBatch(model = "gpt-5-mini", effort = "low", items = items)
        assertEquals("batch-abc-123", batchId)

        // Verify file upload request
        val fileReq = server.takeRequest()
        assertEquals("/v1/files", fileReq.path)
        assertEquals("Bearer sk-test", fileReq.getHeader("Authorization"))
        val fileBody = fileReq.body.readUtf8()
        assertTrue(fileBody.contains(""""custom_id":"req-1""""))
        assertTrue(fileBody.contains(""""instructions":"Translate sys""""))
        assertTrue(fileBody.contains(""""reasoning":{"effort":"low"}"""))
        assertTrue(fileBody.contains(""""url":"/v1/responses""""))

        // Verify batch create request
        val batchReq = server.takeRequest()
        assertEquals("/v1/batches", batchReq.path)
        assertEquals("Bearer sk-test", batchReq.getHeader("Authorization"))
        val batchBody = batchReq.body.readUtf8()
        assertTrue(batchBody.contains(""""input_file_id":"file-999""""))
        assertTrue(batchBody.contains(""""endpoint":"/v1/responses""""))
        assertTrue(batchBody.contains(""""completion_window":"24h""""))
    }

    @Test
    fun openAiPollBatchMapsStatusesCorrectly() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)

        reply(
            200,
            """{"id":"batch-1","status":"in_progress","request_counts":{"total":10,"completed":4,"failed":0}}""",
        )
        val status1 = client.pollBatch("batch-1")
        assertEquals(BatchJobState.IN_PROGRESS, status1.state)
        assertEquals(4, status1.doneCount)
        assertEquals(10, status1.totalCount)

        reply(
            200,
            """{"id":"batch-1","status":"completed","request_counts":{"total":10,"completed":10,"failed":0}}""",
        )
        val status2 = client.pollBatch("batch-1")
        assertEquals(BatchJobState.COMPLETED, status2.state)
        assertEquals(10, status2.doneCount)

        reply(
            200,
            """{"id":"batch-1","status":"failed","errors":{"message":"Batch cancelled or expired"}}""",
        )
        val status3 = client.pollBatch("batch-1")
        assertEquals(BatchJobState.FAILED, status3.state)
        assertEquals("Batch cancelled or expired", status3.errorMessage)
    }

    @Test
    fun openAiPollBatchHandlesExplicitJsonNullFields() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)

        reply(
            200,
            """{"id":"batch-null","status":"in_progress","request_counts":null,"errors":null}""",
        )
        val status1 = client.pollBatch("batch-null")
        assertEquals(BatchJobState.IN_PROGRESS, status1.state)
        assertEquals(0, status1.doneCount)
        assertEquals(0, status1.totalCount)
        assertNull(status1.errorMessage)

        reply(
            200,
            """{"id":"batch-null","status":"in_progress","request_counts":{"total":5,"completed":2,"failed":0},"errors":null}""",
        )
        val status2 = client.pollBatch("batch-null")
        assertEquals(BatchJobState.IN_PROGRESS, status2.state)
        assertEquals(2, status2.doneCount)
        assertEquals(5, status2.totalCount)
        assertNull(status2.errorMessage)
    }

    @Test
    fun openAiFetchResultsParsesOutputJsonl() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)

        // 1. GET /batches/batch-1
        reply(200, """{"id":"batch-1","output_file_id":"file-out-777"}""")

        // 2. GET /files/file-out-777/content (JSONL lines)
        val jsonl = """
      {"id":"b1","custom_id":"c1","response":{"status_code":200,"body":{"model":"gpt-5-mini","output":[{"type":"message","content":[{"type":"output_text","text":"Capítulo 1 traduzido"}]}],"usage":{"input_tokens":120,"output_tokens":45}}}}
      {"id":"b2","custom_id":"c2","response":{"status_code":400,"body":{"error":{"message":"Trecho recusado"}}}}
        """.trimIndent()
        reply(200, jsonl, contentType = "application/jsonl")

        val results = client.fetchResults("batch-1")
        assertEquals(2, results.size)

        val r1 = results[0]
        assertEquals("c1", r1.customId)
        assertEquals("Capítulo 1 traduzido", r1.text)
        assertEquals(120L, r1.inputTokens)
        assertEquals(45L, r1.outputTokens)
        assertNull(r1.errorMessage)

        val r2 = results[1]
        assertEquals("c2", r2.customId)
        assertNull(r2.text)
        assertEquals("Trecho recusado", r2.errorMessage)
    }

    @Test
    fun openAiFetchResultsFetchesErrorFileAlongsideOutputFile() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)

        // 1. GET /batches/batch-partial
        reply(200, """{"id":"batch-partial","output_file_id":"file-out-1","error_file_id":"file-err-1"}""")

        // 2. GET /files/file-out-1/content (with explicit "error": null)
        val outputJsonl = """
      {"id":"b1","custom_id":"c1","response":{"status_code":200,"body":{"model":"gpt-5-mini","output":[{"type":"message","content":[{"type":"output_text","text":"Capítulo 1 traduzido"}]}],"usage":{"input_tokens":100,"output_tokens":40}}},"error":null}
        """.trimIndent()
        reply(200, outputJsonl, contentType = "application/jsonl")

        // 3. GET /files/file-err-1/content (both "response": null and non-2xx with "error": null)
        val errorJsonl = """
      {"id":"b2","custom_id":"c2","response":null,"error":{"code":"batch_expired","message":"Request expired"}}
      {"id":"b3","custom_id":"c3","response":{"status_code":429,"body":{"error":{"message":"Rate limit exceeded"}}},"error":null}
        """.trimIndent()
        reply(200, errorJsonl, contentType = "application/jsonl")

        val results = client.fetchResults("batch-partial")
        assertEquals(3, results.size)

        assertEquals("c1", results[0].customId)
        assertEquals("Capítulo 1 traduzido", results[0].text)
        assertEquals(100L, results[0].inputTokens)
        assertEquals(40L, results[0].outputTokens)
        assertNull(results[0].errorMessage)

        assertEquals("c2", results[1].customId)
        assertNull(results[1].text)
        assertEquals("Request expired", results[1].errorMessage)

        assertEquals("c3", results[2].customId)
        assertNull(results[2].text)
        assertEquals("Rate limit exceeded", results[2].errorMessage)

        assertEquals(3, server.requestCount)
        assertEquals("/batches/batch-partial", server.takeRequest().path)
        assertEquals("/files/file-out-1/content", server.takeRequest().path)
        assertEquals("/files/file-err-1/content", server.takeRequest().path)
    }

    @Test
    fun openAiFetchResultsIgnoresExplicitNullErrorFileId() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)

        // 1. GET /batches/batch-null-err
        reply(200, """{"id":"batch-null-err","output_file_id":"file-out-2","error_file_id":null}""")

        // 2. GET /files/file-out-2/content
        val outputJsonl = """
      {"id":"b1","custom_id":"c1","response":{"status_code":200,"body":{"model":"gpt-5-mini","output":[{"type":"message","content":[{"type":"output_text","text":"OK"}]}],"usage":{"input_tokens":10,"output_tokens":5}}},"error":null}
        """.trimIndent()
        reply(200, outputJsonl, contentType = "application/jsonl")

        val results = client.fetchResults("batch-null-err")
        assertEquals(1, results.size)
        assertEquals("c1", results[0].customId)
        assertEquals("OK", results[0].text)
        assertNull(results[0].errorMessage)

        assertEquals(2, server.requestCount)
        assertEquals("/batches/batch-null-err", server.takeRequest().path)
        assertEquals("/files/file-out-2/content", server.takeRequest().path)
    }

    @Test
    fun openAiFetchResultsHandlesErrorFileOnlyWithNullOutputFileId() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)

        // 1. GET /batches/batch-err-only
        reply(200, """{"id":"batch-err-only","output_file_id":null,"error_file_id":"file-err-only"}""")

        // 2. GET /files/file-err-only/content
        val errorJsonl = """
      {"id":"b1","custom_id":"c1","response":null,"error":{"code":"server_error","message":"Internal error"}}
        """.trimIndent()
        reply(200, errorJsonl, contentType = "application/jsonl")

        val results = client.fetchResults("batch-err-only")
        assertEquals(1, results.size)
        assertEquals("c1", results[0].customId)
        assertNull(results[0].text)
        assertEquals("Internal error", results[0].errorMessage)

        assertEquals(2, server.requestCount)
        assertEquals("/batches/batch-err-only", server.takeRequest().path)
        assertEquals("/files/file-err-only/content", server.takeRequest().path)
    }

    @Test
    fun openAiFetchResultsSkipsDuplicateDownloadWhenFileIdsMatch() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)

        reply(200, """{"id":"batch-same","output_file_id":"file-same","error_file_id":"file-same"}""")
        val jsonl = """
      {"id":"b1","custom_id":"c1","response":{"status_code":200,"body":{"model":"gpt-5-mini","output":[{"type":"message","content":[{"type":"output_text","text":"Texto"}]}],"usage":{"input_tokens":15,"output_tokens":7}}},"error":null}
        """.trimIndent()
        reply(200, jsonl, contentType = "application/jsonl")

        val results = client.fetchResults("batch-same")
        assertEquals(1, results.size)
        assertEquals("c1", results[0].customId)
        assertEquals("Texto", results[0].text)

        assertEquals(2, server.requestCount)
        assertEquals("/batches/batch-same", server.takeRequest().path)
        assertEquals("/files/file-same/content", server.takeRequest().path)
    }

    // ==================== Anthropic Tests ====================

    @Test
    fun anthropicSubmitBatchSendsMessageBatchRequest() = runBlocking {
        val client = AnthropicBatchClient(apiKey = "ant-key", baseUrl = base, http = testHttp)

        reply(200, """{"id":"msgbatch_001","processing_status":"in_progress"}""")

        val items = listOf(
            BatchRequestItem(customId = "c1", systemPrompt = "System instruction", userText = "Hello world"),
        )

        val batchId = client.submitBatch(model = "claude-sonnet-5-5", effort = "medium", items = items)
        assertEquals("msgbatch_001", batchId)

        val sent = server.takeRequest()
        assertEquals("/v1/messages/batches", sent.path)
        assertEquals("ant-key", sent.getHeader("x-api-key"))
        assertEquals("2023-06-01", sent.getHeader("anthropic-version"))
        assertEquals("message-batches-2024-09-24", sent.getHeader("anthropic-beta"))

        val body = sent.body.readUtf8()
        assertTrue(body.contains(""""custom_id":"c1""""))
        assertTrue(body.contains(""""model":"claude-sonnet-5-5""""))
        assertTrue(body.contains(""""max_tokens":16000"""))
        assertTrue(body.contains(""""system":"System instruction""""))
        assertTrue(body.contains(""""effort":"medium""""))
    }

    @Test
    fun anthropicPollBatchTracksProcessingCounts() = runBlocking {
        val client = AnthropicBatchClient(apiKey = "ant-key", baseUrl = base, http = testHttp)

        reply(
            200,
            """{"id":"msgbatch_001","processing_status":"in_progress","request_counts":{"processing":3,"succeeded":7,"errored":0,"canceled":0,"expired":0}}""",
        )
        val s1 = client.pollBatch("msgbatch_001")
        assertEquals(BatchJobState.IN_PROGRESS, s1.state)
        assertEquals(7, s1.doneCount)
        assertEquals(10, s1.totalCount)

        reply(
            200,
            """{"id":"msgbatch_001","processing_status":"ended","request_counts":{"processing":0,"succeeded":10,"errored":0,"canceled":0,"expired":0}}""",
        )
        val s2 = client.pollBatch("msgbatch_001")
        assertEquals(BatchJobState.COMPLETED, s2.state)
        assertEquals(10, s2.doneCount)
        assertEquals(10, s2.totalCount)
    }

    @Test
    fun anthropicFetchResultsParsesJsonl() = runBlocking {
        val client = AnthropicBatchClient(apiKey = "ant-key", baseUrl = base, http = testHttp)

        val jsonl = """
      {"custom_id":"c1","result":{"type":"succeeded","message":{"id":"msg_1","content":[{"type":"text","text":"Olá mundo"}],"usage":{"input_tokens":50,"output_tokens":25}}}}
      {"custom_id":"c2","result":{"type":"errored","error":{"type":"rate_limit_error","message":"Cota excedida"}}}
        """.trimIndent()
        reply(200, jsonl)

        val results = client.fetchResults("msgbatch_001")
        assertEquals(2, results.size)

        assertEquals("c1", results[0].customId)
        assertEquals("Olá mundo", results[0].text)
        assertEquals(50L, results[0].inputTokens)
        assertEquals(25L, results[0].outputTokens)
        assertNull(results[0].errorMessage)

        assertEquals("c2", results[1].customId)
        assertNull(results[1].text)
        assertEquals("Cota excedida", results[1].errorMessage)
    }

    @Test
    fun anthropicBatchPollAndFetchResultsHandleExplicitJsonNullFields() = runBlocking {
        val client = AnthropicBatchClient(apiKey = "ant-key", baseUrl = base, http = testHttp)

        reply(
            200,
            """{"id":"msgbatch_null","processing_status":"in_progress","request_counts":null,"error":null}""",
        )
        val status = client.pollBatch("msgbatch_null")
        assertEquals(BatchJobState.IN_PROGRESS, status.state)
        assertEquals(0, status.doneCount)
        assertEquals(0, status.totalCount)
        assertNull(status.errorMessage)

        val jsonl = """
      {"custom_id":"c1","result":{"type":"succeeded","message":{"id":"msg_1","content":[{"type":"text","text":"Texto seguro"}],"usage":null},"error":null}}
      {"custom_id":"c2","result":{"type":"errored","error":null}}
        """.trimIndent()
        reply(200, jsonl)

        val results = client.fetchResults("msgbatch_null")
        assertEquals(2, results.size)
        assertEquals("c1", results[0].customId)
        assertEquals("Texto seguro", results[0].text)
        assertEquals(0L, results[0].inputTokens)
        assertEquals(0L, results[0].outputTokens)
        assertNull(results[0].errorMessage)

        assertEquals("c2", results[1].customId)
        assertNull(results[1].text)
        assertEquals("Resultado: errored", results[1].errorMessage)
    }

    // ==================== Gemini Tests ====================

    @Test
    fun geminiSubmitBatchSendsInlinedRequests() = runBlocking {
        val client = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)

        reply(200, """{"name":"batches/gemini-job-888"}""")

        val items = listOf(
            BatchRequestItem(customId = "g1", systemPrompt = "Translate to pt-BR", userText = "The quick brown fox"),
        )

        val batchId = client.submitBatch(model = "gemini-2.5-flash", effort = "high", items = items)
        assertEquals("batches/gemini-job-888", batchId)

        val sent = server.takeRequest()
        assertEquals("/v1beta/models/gemini-2.5-flash:batchGenerateContent", sent.path)
        assertEquals("gem-key", sent.getHeader("x-goog-api-key"))

        val body = sent.body.readUtf8()
        assertTrue(body.contains(""""key":"g1""""))
        assertTrue(body.contains(""""text":"Translate to pt-BR""""))
        assertTrue(body.contains(""""text":"The quick brown fox""""))
        assertTrue(body.contains(""""thinkingLevel":"high""""))
    }

    @Test
    fun geminiPollBatchMapsStates() = runBlocking {
        val client = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)

        reply(
            200,
            """{"name":"batches/gemini-job-888","state":"BATCH_STATE_RUNNING","metadata":{"totalItemCount":20,"completedItemCount":5}}""",
        )
        val s1 = client.pollBatch("batches/gemini-job-888")
        assertEquals(BatchJobState.IN_PROGRESS, s1.state)
        assertEquals(5, s1.doneCount)
        assertEquals(20, s1.totalCount)

        reply(
            200,
            """{"name":"batches/gemini-job-888","state":"BATCH_STATE_SUCCEEDED","done":true,"metadata":{"totalItemCount":20,"completedItemCount":20}}""",
        )
        val s2 = client.pollBatch("batches/gemini-job-888")
        assertEquals(BatchJobState.COMPLETED, s2.state)
        assertEquals(20, s2.doneCount)
    }

    @Test
    fun geminiFetchResultsExtractsInlinedResponsesAndUsage() = runBlocking {
        val client = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)

        val json = """
      {
        "name": "batches/gemini-job-888",
        "response": {
          "inlinedResponses": {
            "inlinedResponses": [
              {
                "metadata": { "key": "g1" },
                "response": {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          { "text": "Pensamento interno...", "thought": "true" },
                          { "text": "A rápida raposa marrom" }
                        ]
                      },
                      "finishReason": "STOP"
                    }
                  ],
                  "usageMetadata": {
                    "promptTokenCount": 60,
                    "candidatesTokenCount": 20,
                    "thoughtsTokenCount": 15
                  }
                }
              },
              {
                "metadata": { "key": "g2" },
                "error": {
                  "code": 400,
                  "message": "Filtro de segurança ativado"
                }
              }
            ]
          }
        }
      }
        """.trimIndent()
        reply(200, json)

        val results = client.fetchResults("batches/gemini-job-888")
        assertEquals(2, results.size)

        val r1 = results[0]
        assertEquals("g1", r1.customId)
        assertEquals("A rápida raposa marrom", r1.text)
        assertEquals(60L, r1.inputTokens)
        // candidatesTokenCount (20) + thoughtsTokenCount (15) = 35
        assertEquals(35L, r1.outputTokens)
        assertNull(r1.errorMessage)

        val r2 = results[1]
        assertEquals("g2", r2.customId)
        assertNull(r2.text)
        assertEquals("Filtro de segurança ativado", r2.errorMessage)
    }

    @Test
    fun geminiBatchPollAndFetchResultsHandleExplicitJsonNullFields() = runBlocking {
        val client = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)

        reply(
            200,
            """{"name":"batches/gemini-null","state":"BATCH_STATE_RUNNING","done":false,"metadata":null,"error":null}""",
        )
        val status = client.pollBatch("batches/gemini-null")
        assertEquals(BatchJobState.IN_PROGRESS, status.state)
        assertEquals(0, status.doneCount)
        assertEquals(0, status.totalCount)
        assertNull(status.errorMessage)

        val json = """
      {
        "name": "batches/gemini-null",
        "error": null,
        "response": {
          "inlinedResponses": {
            "inlinedResponses": [
              {
                "metadata": { "key": "g1" },
                "error": null,
                "response": {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          { "text": "Texto traduzido", "thought": null }
                        ]
                      },
                      "finishReason": null
                    }
                  ],
                  "usageMetadata": null
                }
              },
              {
                "metadata": { "key": "g2" },
                "error": null,
                "response": null
              }
            ]
          }
        }
      }
        """.trimIndent()
        reply(200, json)

        val results = client.fetchResults("batches/gemini-null")
        assertEquals(2, results.size)

        assertEquals("g1", results[0].customId)
        assertEquals("Texto traduzido", results[0].text)
        assertEquals(0L, results[0].inputTokens)
        assertEquals(0L, results[0].outputTokens)
        assertNull(results[0].errorMessage)

        assertEquals("g2", results[1].customId)
        assertNull(results[1].text)
        assertEquals("Sem texto gerado", results[1].errorMessage)
    }

    // ==================== Factory & Error Classification ====================

    @Test
    fun factoryCreatesCorrectClients() {
        val openAi = batchProviderClient(Provider.OPENAI, "k1", base, testHttp)
        assertTrue(openAi is OpenAiBatchClient)

        val anthropic = batchProviderClient(Provider.ANTHROPIC, "k2", base, testHttp)
        assertTrue(anthropic is AnthropicBatchClient)

        val gemini = batchProviderClient(Provider.GEMINI, "k3", base, testHttp)
        assertTrue(gemini is GeminiBatchClient)

        try {
            batchProviderClient(Provider.CHATGPT, "token", base, testHttp)
            fail("Deveria falhar para CHATGPT")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.PLAN_UNAVAILABLE, e.kind)
        }
    }

    @Test
    fun errorClassificationOnHttpFailures() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "bad-key", baseUrl = base, http = testHttp)

        // 401 Invalid key
        reply(401, """{"error":{"message":"Invalid API key provided"}}""")
        try {
            client.pollBatch("b-1")
            fail("Esperava ProviderError")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.INVALID_KEY, e.kind)
        }

        // 429 Rate limit
        reply(429, """{"error":{"message":"Rate limit reached"}}""")
        try {
            client.pollBatch("b-2")
            fail("Esperava ProviderError")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.RATE_LIMIT, e.kind)
        }
    }

    @Test
    fun unreachableServerThrowsNetworkErrorKind() = runBlocking {
        val client = OpenAiBatchClient(apiKey = "k", baseUrl = "http://127.0.0.1:1", http = testHttp)
        try {
            client.pollBatch("b-1")
            fail("Esperava ProviderError de rede")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.NETWORK, e.kind)
        }
    }

    // ==================== Streaming & Memory Guardrail Tests ====================

    @Test
    fun streamingSubmitBatchEscapesSpecialCharactersAndRejectsEmptySequence() = runBlocking {
        val specialItem = BatchRequestItem(
            customId = "chunk-1",
            systemPrompt = "Line 1\n\"Quoted\" \\ backslash \t tab \u0007 bell — pt-BR ação",
            userText = "⟦1⟧\n\"Hello\\World\"\r\nSegunda linha",
        )

        // Empty sequence must fail before making any HTTP call
        val openAi = OpenAiBatchClient(apiKey = "sk-test", baseUrl = "$base/v1", http = testHttp)
        val anthropic = AnthropicBatchClient(apiKey = "ant-key", baseUrl = base, http = testHttp)
        val gemini = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)

        for (client in listOf(openAi, anthropic, gemini)) {
            try {
                client.submitBatch(model = "m", effort = null, items = emptySequence())
                fail("Esperava IllegalArgumentException para sequência vazia")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertEquals(0, server.requestCount)

        // OpenAI streaming submit with special characters
        reply(200, """{"id":"file-esc"}""")
        reply(200, """{"id":"batch-esc"}""")
        var produced = 0
        val openAiSeq = sequence {
            produced++
            yield(specialItem)
        }
        assertEquals("batch-esc", openAi.submitBatch("gpt-5-mini", null, openAiSeq))
        assertEquals(1, produced)
        val openAiMultipart = server.takeRequest().body.readUtf8()
        val openAiJsonLine = openAiMultipart.lineSequence().first { it.startsWith("{\"custom_id\":") }
        val openAiParsed = kotlinx.serialization.json.Json.parseToJsonElement(openAiJsonLine)
            as kotlinx.serialization.json.JsonObject
        val openAiBody = openAiParsed["body"] as kotlinx.serialization.json.JsonObject
        assertEquals(specialItem.systemPrompt, (openAiBody["instructions"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(specialItem.userText, (openAiBody["input"] as kotlinx.serialization.json.JsonPrimitive).content)
        server.takeRequest() // consume /v1/batches

        // Anthropic streaming submit with special characters
        reply(200, """{"id":"msgbatch_esc"}""")
        assertEquals("msgbatch_esc", anthropic.submitBatch("claude-sonnet-5-5", null, sequenceOf(specialItem)))
        val antBody = server.takeRequest().body.readUtf8()
        val antParsed = kotlinx.serialization.json.Json.parseToJsonElement(antBody) as kotlinx.serialization.json.JsonObject
        val antReq = (antParsed["requests"] as kotlinx.serialization.json.JsonArray).first() as kotlinx.serialization.json.JsonObject
        val antParams = antReq["params"] as kotlinx.serialization.json.JsonObject
        assertEquals(specialItem.systemPrompt, (antParams["system"] as kotlinx.serialization.json.JsonPrimitive).content)
        val antMsg = (antParams["messages"] as kotlinx.serialization.json.JsonArray).first() as kotlinx.serialization.json.JsonObject
        assertEquals(specialItem.userText, (antMsg["content"] as kotlinx.serialization.json.JsonPrimitive).content)

        // Gemini streaming submit with special characters
        reply(200, """{"name":"batches/gem-esc"}""")
        assertEquals("batches/gem-esc", gemini.submitBatch("gemini-2.5-flash", null, sequenceOf(specialItem)))
        val gemBody = server.takeRequest().body.readUtf8()
        val gemParsed = kotlinx.serialization.json.Json.parseToJsonElement(gemBody) as kotlinx.serialization.json.JsonObject
        val gemReqs = (
            (
                (gemParsed["batch"] as kotlinx.serialization.json.JsonObject)["inputConfig"]
                    as kotlinx.serialization.json.JsonObject
                )["requests"] as kotlinx.serialization.json.JsonObject
            )["requests"]
            as kotlinx.serialization.json.JsonArray
        val gemReq = (gemReqs.first() as kotlinx.serialization.json.JsonObject)["request"] as kotlinx.serialization.json.JsonObject
        val gemSysParts = (gemReq["systemInstruction"] as kotlinx.serialization.json.JsonObject)["parts"] as kotlinx.serialization.json.JsonArray
        assertEquals(specialItem.systemPrompt, ((gemSysParts.first() as kotlinx.serialization.json.JsonObject)["text"] as kotlinx.serialization.json.JsonPrimitive).content)
        val gemUserParts = ((gemReq["contents"] as kotlinx.serialization.json.JsonArray).first() as kotlinx.serialization.json.JsonObject)["parts"] as kotlinx.serialization.json.JsonArray
        assertEquals(specialItem.userText, ((gemUserParts.first() as kotlinx.serialization.json.JsonObject)["text"] as kotlinx.serialization.json.JsonPrimitive).content)
    }

    @Test
    fun geminiStreamingFetchResultsSupportsAllInlinedResponseShapes() = runBlocking {
        val client = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)
        val itemJson = """{"metadata":{"key":"k1"},"response":{"candidates":[{"content":{"parts":[{"text":"OK"}]}}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":3}}}"""

        val shapes = listOf(
            """{"output":{"inlinedResponses":{"inlinedResponses":[$itemJson]}}}""",
            """{"inlinedResponses":{"inlinedResponses":[$itemJson]}}""",
            """{"inlinedResponses":[$itemJson]}""",
        )

        for ((idx, body) in shapes.withIndex()) {
            reply(200, body)
            val seen = mutableListOf<String>()
            client.fetchResults("batches/shape-$idx") { item ->
                seen.add("${item.customId}:${item.text}:${item.inputTokens}:${item.outputTokens}")
            }
            assertEquals(listOf("k1:OK:5:3"), seen)
        }

        // Blank body returns 0 items
        reply(200, "   ")
        var blankCount = 0
        client.fetchResults("batches/blank") { blankCount++ }
        assertEquals(0, blankCount)
    }

    @Test
    fun geminiPollBatchHandlesBlankMalformedNonObjectAndNullFields() = runBlocking {
        val client = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)

        // Blank 200 body matches executeJson(allowBlank = true) -> IN_PROGRESS with zero counts
        reply(200, "   \n\t ")
        val blankStatus = client.pollBatch("batches/blank")
        assertEquals(BatchJobState.IN_PROGRESS, blankStatus.state)
        assertEquals(0, blankStatus.doneCount)
        assertEquals(0, blankStatus.totalCount)
        assertNull(blankStatus.errorMessage)

        // Explicit null fields alongside a skipped response payload
        val nullPayload =
            """{"response":{"inlinedResponses":{"inlinedResponses":[{"metadata":{"key":"1"}}]}},"state":null,"done":null,"metadata":null,"error":null}"""
        val parsedNullObj = readGeminiPollObject(okio.Buffer().writeUtf8(nullPayload), 200)
        assertEquals(JsonNull, parsedNullObj["metadata"])
        assertEquals(JsonNull, parsedNullObj["error"])
        assertNull(parsedNullObj["response"])

        reply(200, nullPayload)
        val nullStatus = client.pollBatch("batches/nulls")
        assertEquals(BatchJobState.IN_PROGRESS, nullStatus.state)
        assertEquals(0, nullStatus.doneCount)
        assertEquals(0, nullStatus.totalCount)
        assertNull(nullStatus.errorMessage)

        // Status/metadata/error fields appearing after skipped response/output/inlinedResponses payloads
        reply(
            200,
            """{"response":{"inlinedResponses":{"inlinedResponses":[{"metadata":{"key":"1"},"response":{"candidates":[{"content":{"parts":[{"text":"ignored"}]}}]}}]}},"output":{"ignored":[1,2,3]},"inlinedResponses":[{"ignored":true}],"state":"BATCH_STATE_FAILED","done":true,"metadata":{"totalItemCount":10,"completedItemCount":4},"error":{"code":500,"message":"Falha interna"}}""",
        )
        val failedAfterPayload = client.pollBatch("batches/after-payload")
        assertEquals(BatchJobState.FAILED, failedAfterPayload.state)
        assertEquals(4, failedAfterPayload.doneCount)
        assertEquals(10, failedAfterPayload.totalCount)
        assertEquals("Falha interna", failedAfterPayload.errorMessage)

        // Non-object JSON roots must throw BAD_OUTPUT
        for (nonObject in listOf("[1,2,3]", "\"texto\"", "123", "true", "null")) {
            reply(200, nonObject)
            try {
                client.pollBatch("batches/non-object")
                fail("Esperava ProviderError BAD_OUTPUT para raiz não-objeto: $nonObject")
            } catch (e: ProviderError) {
                assertEquals(ErrorKind.BAD_OUTPUT, e.kind)
            }
        }

        // Malformed JSON and trailing tokens must throw BAD_OUTPUT
        val malformedPayloads = listOf(
            """{"state":"BATCH_STATE_RUNNING"""",
            """{"state":"BATCH_STATE_RUNNING","response":{"broken": [1, 2, ]}}""",
            """{"state":"BATCH_STATE_RUNNING"} trailing""",
            """{"state":"BATCH_STATE_RUNNING"}{"extra":true}""",
        )
        for (malformed in malformedPayloads) {
            reply(200, malformed)
            try {
                client.pollBatch("batches/malformed")
                fail("Esperava ProviderError BAD_OUTPUT para JSON malformado: $malformed")
            } catch (e: ProviderError) {
                assertEquals(ErrorKind.BAD_OUTPUT, e.kind)
            }
        }
    }

    @Test
    fun synthetic500ChunkStreamingSubmissionAndIngestionKeepsHeapBounded() = runBlocking {
        val chunkCount = 500
        val payloadChunk = "Parágrafo de teste para validação de streaming em lote. ".repeat(40) // ~2.2 KB per chunk

        val openAi = OpenAiBatchClient(apiKey = "sk-test", baseUrl = "$base/v1", http = testHttp)
        val anthropic = AnthropicBatchClient(apiKey = "ant-key", baseUrl = base, http = testHttp)
        val gemini = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)

        // 1. Streaming submit for 500 chunks across all 3 providers
        reply(200, """{"id":"file-500"}""")
        reply(200, """{"id":"batch-openai-500"}""")
        var openAiConsumed = 0
        val openAiBatchId = openAi.submitBatch(
            model = "gpt-5-mini",
            effort = "low",
            items = (1..chunkCount).asSequence().map { i ->
                openAiConsumed++
                BatchRequestItem("$i", "System prompt", "⟦1⟧\n$payloadChunk #$i")
            },
        )
        assertEquals("batch-openai-500", openAiBatchId)
        assertEquals(chunkCount, openAiConsumed)
        server.takeRequest()
        server.takeRequest()

        reply(200, """{"id":"msgbatch_500"}""")
        var antConsumed = 0
        val antBatchId = anthropic.submitBatch(
            model = "claude-sonnet-5-5",
            effort = "medium",
            items = (1..chunkCount).asSequence().map { i ->
                antConsumed++
                BatchRequestItem("$i", "System prompt", "⟦1⟧\n$payloadChunk #$i")
            },
        )
        assertEquals("msgbatch_500", antBatchId)
        assertEquals(chunkCount, antConsumed)
        server.takeRequest()

        reply(200, """{"name":"batches/gem-500"}""")
        var gemConsumed = 0
        val gemBatchId = gemini.submitBatch(
            model = "gemini-2.5-flash",
            effort = "high",
            items = (1..chunkCount).asSequence().map { i ->
                gemConsumed++
                BatchRequestItem("$i", "System prompt", "⟦1⟧\n$payloadChunk #$i")
            },
        )
        assertEquals("batches/gem-500", gemBatchId)
        assertEquals(chunkCount, gemConsumed)
        server.takeRequest()

        // 2. Streaming pollBatch for 500-chunk completed Gemini payload skips response body without heap spike
        val gemPollBuffer = okio.Buffer().apply {
            writeUtf8("""{"name":"batches/gem-500","state":"BATCH_STATE_SUCCEEDED","done":true,"metadata":{"totalItemCount":$chunkCount,"completedItemCount":$chunkCount},"response":{"inlinedResponses":{"inlinedResponses":[""")
            for (i in 1..chunkCount) {
                if (i > 1) writeByte(','.code)
                writeUtf8("""{"metadata":{"key":"$i"},"response":{"candidates":[{"content":{"parts":[{"text":"⟦1⟧\n$payloadChunk #$i"}]}}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":12}}}""")
            }
            writeUtf8("""]}}}""")
        }
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setChunkedBody(gemPollBuffer, 4096))

        System.gc()
        val pollHeapBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        val gemPollStatus = gemini.pollBatch("batches/gem-500")
        System.gc()
        val pollHeapAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        assertEquals(BatchJobState.COMPLETED, gemPollStatus.state)
        assertEquals(chunkCount, gemPollStatus.doneCount)
        assertEquals(chunkCount, gemPollStatus.totalCount)
        assertNull(gemPollStatus.errorMessage)
        val pollRetainedDeltaBytes = (pollHeapAfter - pollHeapBefore).coerceAtLeast(0L)
        assertTrue("Expected bounded heap retention during pollBatch, delta was $pollRetainedDeltaBytes bytes", pollRetainedDeltaBytes < 16L * 1024 * 1024)

        // 3. Streaming fetchResults for 500 chunks across all 3 providers with chunked transfer encoding
        val openAiOutputBuffer = okio.Buffer().apply {
            for (i in 1..chunkCount) {
                if (i > 1) writeByte('\n'.code)
                writeUtf8("""{"id":"b$i","custom_id":"$i","response":{"status_code":200,"body":{"output":[{"type":"message","content":[{"type":"output_text","text":"⟦1⟧\nTraduzido $i"}]}],"usage":{"input_tokens":10,"output_tokens":12}}}}""")
            }
        }
        reply(200, """{"id":"batch-openai-500","output_file_id":"file-out-500"}""")
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/jsonl").setChunkedBody(openAiOutputBuffer, 4096))

        var openAiFetched = 0
        openAi.fetchResults("batch-openai-500") { item ->
            openAiFetched++
            assertEquals("$openAiFetched", item.customId)
            assertEquals("⟦1⟧\nTraduzido $openAiFetched", item.text)
        }
        assertEquals(chunkCount, openAiFetched)

        val antOutputBuffer = okio.Buffer().apply {
            for (i in 1..chunkCount) {
                if (i > 1) writeByte('\n'.code)
                writeUtf8("""{"custom_id":"$i","result":{"type":"succeeded","message":{"id":"m$i","content":[{"type":"text","text":"⟦1⟧\nAnt $i"}],"usage":{"input_tokens":10,"output_tokens":12}}}}""")
            }
        }
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/jsonl").setChunkedBody(antOutputBuffer, 4096))

        var antFetched = 0
        anthropic.fetchResults("msgbatch_500") { item ->
            antFetched++
            assertEquals("$antFetched", item.customId)
            assertEquals("⟦1⟧\nAnt $antFetched", item.text)
        }
        assertEquals(chunkCount, antFetched)

        val gemOutputBuffer = okio.Buffer().apply {
            writeUtf8("""{"name":"batches/gem-500","response":{"inlinedResponses":{"inlinedResponses":[""")
            for (i in 1..chunkCount) {
                if (i > 1) writeByte(','.code)
                writeUtf8("""{"metadata":{"key":"$i"},"response":{"candidates":[{"content":{"parts":[{"text":"⟦1⟧\nGem $i"}]}}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":12}}}""")
            }
            writeUtf8("""]}}}""")
        }
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setChunkedBody(gemOutputBuffer, 4096))

        // Measure heap before and after streaming 500-chunk Gemini ingestion to verify flat/bounded retention
        System.gc()
        val heapBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        var gemFetched = 0
        gemini.fetchResults("batches/gem-500") { item ->
            gemFetched++
            assertEquals("$gemFetched", item.customId)
            assertEquals("⟦1⟧\nGem $gemFetched", item.text)
        }
        System.gc()
        val heapAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        assertEquals(chunkCount, gemFetched)
        // Heap retention delta after GC should remain well below a small constant ceiling (no retained DOM/list)
        val retainedDeltaBytes = (heapAfter - heapBefore).coerceAtLeast(0L)
        assertTrue("Expected bounded heap retention, delta was $retainedDeltaBytes bytes", retainedDeltaBytes < 16L * 1024 * 1024)
    }

    @Test
    fun batchClientsSerializeSamplingWithProviderGuards() = runBlocking {
        val items = listOf(BatchRequestItem(customId = "c1", systemPrompt = "sys", userText = "hi"))

        // OpenAI batch emits temperature and top_p when provided.
        val openAi = OpenAiBatchClient(apiKey = "sk-test", baseUrl = "$base/v1", http = testHttp)
        reply(200, """{"id":"file-1"}""")
        reply(200, """{"id":"batch-1"}""")
        openAi.submitBatch("gpt-4o", null, items, SamplingConfig(temperature = 0.5, topP = 0.9))
        val openAiFileBody = server.takeRequest().body.readUtf8()
        server.takeRequest()
        assertTrue(openAiFileBody.contains(""""temperature":0.5"""))
        assertTrue(openAiFileBody.contains(""""top_p":0.9"""))

        // Anthropic batch clamps temperature, prefers temperature over top_p, and omits sampling when effort != null.
        val anthropic = AnthropicBatchClient(apiKey = "sk-ant", baseUrl = base, http = testHttp)
        reply(200, """{"id":"msgbatch_1"}""")
        anthropic.submitBatch("claude-x", null, items, SamplingConfig(temperature = 1.6, topP = 0.8))
        val antTempBody = server.takeRequest().body.readUtf8()
        assertTrue(antTempBody.contains(""""temperature":1.0"""))
        assertFalse(antTempBody.contains("top_p"))

        reply(200, """{"id":"msgbatch_2"}""")
        anthropic.submitBatch("claude-x", null, items, SamplingConfig(temperature = null, topP = 0.75))
        val antTopPBody = server.takeRequest().body.readUtf8()
        assertFalse(antTopPBody.contains("temperature"))
        assertTrue(antTopPBody.contains(""""top_p":0.75"""))

        reply(200, """{"id":"msgbatch_3"}""")
        anthropic.submitBatch("claude-x", "high", items, SamplingConfig(temperature = 0.5, topP = 0.8))
        val antEffortBody = server.takeRequest().body.readUtf8()
        assertTrue(antEffortBody.contains(""""output_config":{"effort":"high"}"""))
        assertFalse(antEffortBody.contains("temperature"))
        assertFalse(antEffortBody.contains("top_p"))

        // Gemini batch emits generationConfig with temperature and topP, with or without effort.
        val gemini = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)
        reply(200, """{"name":"batches/gem-1"}""")
        gemini.submitBatch("gemini-2.5", "low", items, SamplingConfig(temperature = 0.3, topP = 0.92))
        val gemWithEffort = server.takeRequest().body.readUtf8()
        assertTrue(gemWithEffort.contains(""""generationConfig":{"thinkingConfig":{"thinkingLevel":"low"},"temperature":0.3,"topP":0.92}"""))

        reply(200, """{"name":"batches/gem-2"}""")
        gemini.submitBatch("gemini-2.5", null, items, SamplingConfig(temperature = 0.4))
        val gemTempOnly = server.takeRequest().body.readUtf8()
        assertTrue(gemTempOnly.contains(""""generationConfig":{"temperature":0.4}"""))
    }
}
