package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.AnthropicBatchClient
import io.github.playertwo1.bookconverter.core.provider.ChatGptClient
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GeminiBatchClient
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveApi
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveAuth
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.OpenAiBatchClient
import io.github.playertwo1.bookconverter.core.provider.OpenRouterClient
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.arrayOrNull
import io.github.playertwo1.bookconverter.core.provider.asBooleanOrNull
import io.github.playertwo1.bookconverter.core.provider.asIntOrNull
import io.github.playertwo1.bookconverter.core.provider.asJsonArrayOrNull
import io.github.playertwo1.bookconverter.core.provider.asJsonObjectOrNull
import io.github.playertwo1.bookconverter.core.provider.asLongOrNull
import io.github.playertwo1.bookconverter.core.provider.asStringOrNull
import io.github.playertwo1.bookconverter.core.provider.booleanOrNull
import io.github.playertwo1.bookconverter.core.provider.defaultBatchHttp
import io.github.playertwo1.bookconverter.core.provider.executeJson
import io.github.playertwo1.bookconverter.core.provider.http
import io.github.playertwo1.bookconverter.core.provider.intOrNull
import io.github.playertwo1.bookconverter.core.provider.longOrNull
import io.github.playertwo1.bookconverter.core.provider.objectOrNull
import io.github.playertwo1.bookconverter.core.provider.parseJsonObject
import io.github.playertwo1.bookconverter.core.provider.providerClient
import io.github.playertwo1.bookconverter.core.provider.stringOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Timeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

class ProviderHttpAndSafeJsonTest {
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

    private fun expectProviderError(expectedKind: ErrorKind, block: () -> Unit): ProviderError {
        try {
            block()
            fail("Expected ProviderError($expectedKind)")
            error("unreachable")
        } catch (e: ProviderError) {
            assertEquals("Unexpected ErrorKind for message: ${e.message}", expectedKind, e.kind)
            return e
        }
    }

    @Test
    fun defaultBatchHttpSharesSingleProviderOkHttpPool() {
        assertSame(http, defaultBatchHttp)
    }

    @Test
    fun executeJsonHandlesBlankBodiesAccordingToAllowBlank() {
        val req = Request.Builder().url("$base/empty").get().build()

        reply(200, "   ")
        val emptyObj = executeJson(testHttp, req, allowBlank = true)
        assertTrue(emptyObj.isEmpty())

        reply(200, "   ")
        expectProviderError(ErrorKind.BAD_OUTPUT) {
            executeJson(testHttp, req, allowBlank = false)
        }
    }

    @Test
    fun parseJsonObjectRejectsMalformedAndNonObjectPayloads() {
        expectProviderError(ErrorKind.BAD_OUTPUT) { parseJsonObject("{truncated") }
        expectProviderError(ErrorKind.BAD_OUTPUT) { parseJsonObject("[1, 2, 3]") }
        expectProviderError(ErrorKind.BAD_OUTPUT) { parseJsonObject("\"just a string\"") }
        expectProviderError(ErrorKind.BAD_OUTPUT) { parseJsonObject("null") }
        expectProviderError(ErrorKind.BAD_OUTPUT) { parseJsonObject("   ", allowBlank = false) }
        assertTrue(parseJsonObject("   ", allowBlank = true).isEmpty())
    }

    @Test
    fun openAiRejectsMalformedAndNonObjectJsonWithBadOutput() {
        val client = providerClient(Provider.OPENAI, "k", base)

        reply(200, "{not valid json")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gpt-x", "sys", "hi", null) }

        reply(200, "[1,2,3]")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gpt-x", "sys", "hi", null) }

        reply(200, "\"plain-string\"")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.listModels() }
    }

    @Test
    fun openAiTranslateHandlesMissingFieldsRefusalsAndBlankOutputWithoutNpe() {
        val client = providerClient(Provider.OPENAI, "k", base)

        // Missing output array
        reply(200, """{"model":"gpt-x","status":"completed"}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gpt-x", "sys", "hi", null) }

        // Message without content array
        reply(200, """{"model":"gpt-x","output":[{"type":"message"}]}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gpt-x", "sys", "hi", null) }

        // output_text block without text field / blank text
        reply(200, """{"model":"gpt-x","output":[{"type":"message","content":[{"type":"output_text"},{"type":"output_text","text":"   "}]}]}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gpt-x", "sys", "hi", null) }

        // Refusal content block
        reply(200, """{"model":"gpt-x","output":[{"type":"message","content":[{"type":"refusal","refusal":"I cannot translate this passage."}]}]}""")
        val refusalErr = expectProviderError(ErrorKind.REFUSED) { client.translate("gpt-x", "sys", "hi", null) }
        assertTrue(refusalErr.message.orEmpty().contains("I cannot translate this passage."))
    }

    @Test
    fun geminiRejectsMalformedAndNonObjectJsonWithBadOutput() {
        val client = providerClient(Provider.GEMINI, "k", base)

        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gemini-x", "sys", "hi", null) }

        reply(200, "[1, 2]")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gemini-x", "sys", "hi", null) }

        reply(200, "123")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.listModels() }
    }

    @Test
    fun geminiHandlesJsonNullAndNonPrimitiveFieldsSafely() {
        val client = providerClient(Provider.GEMINI, "k", base)

        // listModels with nextPageToken: null exits cleanly after one page and skips malformed items
        reply(
            200,
            """
      {
        "models": [
          {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent", null, {}]},
          {"name": null, "supportedGenerationMethods": ["generateContent"]},
          {"name": "models/ignored-model", "supportedGenerationMethods": "not-an-array"},
          "not-an-object"
        ],
        "nextPageToken": null
      }
            """.trimIndent(),
        )
        assertEquals(listOf("gemini-2.5-flash"), client.listModels())
        assertEquals(1, server.requestCount)

        // listModels with blank nextPageToken also exits cleanly
        reply(200, """{"models": [{"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]}], "nextPageToken": ""}""")
        assertEquals(listOf("gemini-2.5-pro"), client.listModels())

        // translate with text: null throws BAD_OUTPUT instead of returning "null"
        reply(
            200,
            """
      {
        "candidates": [
          {
            "content": {
              "parts": [
                {"text": null, "thought": null}
              ]
            },
            "finishReason": null
          }
        ],
        "promptFeedback": {"blockReason": null}
      }
            """.trimIndent(),
        )
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gemini-x", "sys", "hi", null) }

        // translate with malformed nested structures throws BAD_OUTPUT
        reply(200, """{"candidates": "not-an-array"}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gemini-x", "sys", "hi", null) }

        reply(200, """{"candidates": [{"content": {"parts": ["not-an-object", {"text": ["not-primitive"]}]}}]}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gemini-x", "sys", "hi", null) }

        // translate with valid text, null text part, null modelVersion, and non-object usageMetadata succeeds
        reply(
            200,
            """
      {
        "candidates": [
          {
            "content": {
              "parts": [
                {"text": "hidden thought", "thought": true},
                {"text": null, "thought": null},
                {"text": "Texto traduzido", "thought": false}
              ]
            }
          }
        ],
        "usageMetadata": "unexpected",
        "modelVersion": null
      }
            """.trimIndent(),
        )
        val translated = client.translate("gemini-fallback", "sys", "hi", null)
        assertEquals("Texto traduzido", translated.text)
        assertEquals("gemini-fallback", translated.model)
        assertEquals(null, translated.inputTokens)
        assertEquals(null, translated.outputTokens)
    }

    @Test
    fun openRouterRejectsMalformedAndNonObjectJsonWithBadOutput() {
        val client = OpenRouterClient(apiKey = "k", baseUrl = base, clientHttp = testHttp)

        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("m", "sys", "hi", null) }

        reply(200, "[\"not-an-object\"]")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("m", "sys", "hi", null) }

        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.fetchModels() }
    }

    @Test
    fun openRouterHandlesNonPrimitiveNestedFieldsSafely() {
        val client = OpenRouterClient(apiKey = "k", baseUrl = base, clientHttp = testHttp)

        // Non-array choices -> BAD_OUTPUT
        reply(200, """{"choices": "not-an-array"}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("m", "sys", "hi", null) }

        // Non-object choice -> BAD_OUTPUT
        reply(200, """{"choices": ["not-an-object"]}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("m", "sys", "hi", null) }

        // Non-object message -> BAD_OUTPUT
        reply(200, """{"choices": [{"message": "not-an-object"}]}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("m", "sys", "hi", null) }

        // Non-primitive content -> BAD_OUTPUT
        reply(200, """{"choices": [{"message": {"content": ["not", "primitive"], "refusal": null}}]}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("m", "sys", "hi", null) }

        // Non-object usage with valid content succeeds with null token counts
        reply(
            200,
            """
      {
        "model": ["not-primitive"],
        "choices": [
          {
            "message": {"content": "Tradução válida", "refusal": null},
            "finish_reason": null
          }
        ],
        "usage": "not-an-object"
      }
            """.trimIndent(),
        )
        val translated = client.translate("requested-model", "sys", "hi", null)
        assertEquals("Tradução válida", translated.text)
        assertEquals("requested-model", translated.model)
        assertEquals(null, translated.inputTokens)
        assertEquals(null, translated.outputTokens)
    }

    @Test
    fun chatGptRejectsMalformedModelsSseFramesAndNullStreamBodyWithBadOutput() {
        val client = ChatGptClient({ "tok" }, base, testHttp)

        // Malformed /models JSON
        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.listModels() }

        // Non-object /models JSON
        reply(200, "[]")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.listModels() }

        // Malformed SSE data frame
        reply(200, "event: message\ndata: {broken-json\n\n", contentType = "text/event-stream")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gpt-x", "sys", "hi", null) }

        // Non-object SSE data frame
        reply(200, "event: message\ndata: [1, 2, 3]\n\n", contentType = "text/event-stream")
        expectProviderError(ErrorKind.BAD_OUTPUT) { client.translate("gpt-x", "sys", "hi", null) }

        // Null response body on streamResponses
        val nullBodyHttp = object : OkHttpClient() {
            override fun newCall(request: Request): Call = object : Call {
                override fun request(): Request = request
                override fun execute(): Response = Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(null)
                    .build()
                override fun enqueue(responseCallback: Callback) = throw UnsupportedOperationException()
                override fun cancel() {}
                override fun isExecuted(): Boolean = false
                override fun isCanceled(): Boolean = false
                override fun timeout(): Timeout = Timeout.NONE
                override fun clone(): Call = this
            }
        }
        val nullBodyClient = ChatGptClient({ "tok" }, base, nullBodyHttp)
        expectProviderError(ErrorKind.BAD_OUTPUT) { nullBodyClient.translate("gpt-x", "sys", "hi", null) }
    }

    @Test
    fun batchClientsRejectMalformedJsonAndJsonlLinesWithBadOutput(): Unit = runBlocking {
        val openAiBatch = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)
        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { runBlocking { openAiBatch.pollBatch("b-1") } }

        reply(200, "[1,2,3]")
        expectProviderError(ErrorKind.BAD_OUTPUT) { runBlocking { openAiBatch.pollBatch("b-2") } }

        // Malformed JSONL line in OpenAI batch results
        reply(200, """{"id":"b-3","output_file_id":"file-out"}""")
        reply(200, "{broken-jsonl-line", contentType = "application/jsonl")
        expectProviderError(ErrorKind.BAD_OUTPUT) { runBlocking { openAiBatch.fetchResults("b-3") } }

        val anthropicBatch = AnthropicBatchClient(apiKey = "ant-key", baseUrl = base, http = testHttp)
        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { runBlocking { anthropicBatch.pollBatch("mb-1") } }

        // Non-object JSONL line in Anthropic batch results
        reply(200, "[\"not-an-object\"]", contentType = "application/jsonl")
        expectProviderError(ErrorKind.BAD_OUTPUT) { runBlocking { anthropicBatch.fetchResults("mb-2") } }

        val geminiBatch = GeminiBatchClient(apiKey = "gem-key", baseUrl = base, http = testHttp)
        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { runBlocking { geminiBatch.pollBatch("batches/g-1") } }

        reply(200, "\"scalar\"")
        expectProviderError(ErrorKind.BAD_OUTPUT) { runBlocking { geminiBatch.fetchResults("batches/g-2") } }
    }

    @Test
    fun googleDriveClientsRejectMalformedJsonAndPreserveAuthErrorClassification() {
        val auth = GoogleDriveAuth(
            authEndpoint = "$base/oauth2/auth",
            tokenEndpoint = "$base/oauth2/token",
            userInfoEndpoint = "$base/oauth2/userinfo",
            http = testHttp,
            now = { 1_800_000_000L },
        )
        val api = GoogleDriveApi(baseUrl = base, http = testHttp)
        val tokens = GoogleDriveTokens("cid", null, "acc", "ref", 1_799_999_000L)

        // GoogleDriveAuth malformed JSON & non-object JSON -> BAD_OUTPUT
        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { auth.refresh(tokens) }

        reply(200, "[1,2]")
        expectProviderError(ErrorKind.BAD_OUTPUT) { auth.refresh(tokens) }

        // GoogleDriveAuth 4xx -> SIGNED_OUT
        reply(400, """{"error":"invalid_grant"}""")
        expectProviderError(ErrorKind.SIGNED_OUT) { auth.refresh(tokens) }

        reply(403, """{"error":"access_denied"}""")
        expectProviderError(ErrorKind.SIGNED_OUT) { auth.refresh(tokens) }

        // GoogleDriveApi malformed JSON & non-object JSON -> BAD_OUTPUT
        reply(200, "{broken")
        expectProviderError(ErrorKind.BAD_OUTPUT) { api.listFolders("tok") }

        reply(200, "[1,2]")
        expectProviderError(ErrorKind.BAD_OUTPUT) { api.listFolders("tok") }

        // GoogleDriveApi 401 -> SIGNED_OUT; 500 -> SERVER
        reply(401, """{"error":{"code":401,"message":"Invalid Credentials"}}""")
        expectProviderError(ErrorKind.SIGNED_OUT) { api.listFolders("tok") }

        reply(500, """{"error":{"code":500,"message":"Backend Error"}}""")
        expectProviderError(ErrorKind.SERVER) { api.listFolders("tok") }
    }

    @Test
    fun nullSafeJsonHelpersHandleJsonNullAndWrongTypesWithoutThrowing() {
        val obj = parseJsonObject(
            """
      {
        "str": "hello",
        "nullField": null,
        "num": 42,
        "big": 9876543210,
        "flag": true,
        "nested": {"k": "v"},
        "arr": [1, 2]
      }
            """.trimIndent(),
        )

        assertEquals("hello", obj.stringOrNull("str"))
        assertNull(obj.stringOrNull("nullField"))
        assertNull(obj.stringOrNull("nested"))
        assertNull(obj.stringOrNull("arr"))
        assertNull(obj.stringOrNull("missing"))

        assertEquals(42, obj.intOrNull("num"))
        assertNull(obj.intOrNull("nullField"))
        assertNull(obj.intOrNull("str"))
        assertNull(obj.intOrNull("nested"))

        assertEquals(9876543210L, obj.longOrNull("big"))
        assertNull(obj.longOrNull("nullField"))
        assertNull(obj.longOrNull("arr"))

        assertEquals(true, obj.booleanOrNull("flag"))
        assertNull(obj.booleanOrNull("nullField"))
        assertNull(obj.booleanOrNull("nested"))

        assertEquals("v", obj.objectOrNull("nested")?.stringOrNull("k"))
        assertNull(obj.objectOrNull("nullField"))
        assertNull(obj.objectOrNull("arr"))
        assertNull(obj.objectOrNull("str"))

        assertEquals(2, obj.arrayOrNull("arr")?.size)
        assertNull(obj.arrayOrNull("nullField"))
        assertNull(obj.arrayOrNull("nested"))
        assertNull(obj.arrayOrNull("str"))

        assertNull(JsonNull.asStringOrNull())
        assertNull(JsonNull.asIntOrNull())
        assertNull(JsonNull.asLongOrNull())
        assertNull(JsonNull.asBooleanOrNull())
        assertNull(JsonNull.asJsonObjectOrNull())
        assertNull(JsonNull.asJsonArrayOrNull())
    }

    @Test
    fun geminiListModelsStopsCleanlyWhenNextPageTokenIsJsonNull() {
        val client = providerClient(Provider.GEMINI, "k", base)

        reply(
            200,
            """
      {
        "models": [
          {"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]},
          {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
          {"name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"]}
        ],
        "nextPageToken": null
      }
            """.trimIndent(),
        )

        val models = client.listModels()
        assertEquals(listOf("gemini-2.5-flash", "gemini-2.5-pro"), models)
        assertEquals(1, server.requestCount)
        val req = server.takeRequest()
        assertEquals("/models?pageSize=1000", req.path)
    }

    @Test
    fun geminiTranslateHandlesExplicitJsonNullFields() {
        val client = providerClient(Provider.GEMINI, "k", base)

        reply(
            200,
            """
      {
        "candidates": [
          {
            "content": {
              "parts": [
                {"text": "⟦1⟧ Olá", "thought": null}
              ]
            },
            "finishReason": null
          }
        ],
        "usageMetadata": null,
        "modelVersion": null
      }
            """.trimIndent(),
        )

        val t = client.translate("gemini-2.5-flash", "sys", "⟦1⟧ Hi", null)
        assertEquals("⟦1⟧ Olá", t.text)
        assertEquals("gemini-2.5-flash", t.model)
        assertNull(t.inputTokens)
        assertNull(t.outputTokens)
    }

    @Test
    fun missingRequiredResponseFieldsThrowBadOutputInsteadOfNpeOrIae(): Unit = runBlocking {
        val openAi = providerClient(Provider.OPENAI, "k", base)
        reply(200, """{"data": null}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { openAi.listModels() }

        val chatGpt = ChatGptClient({ "tok" }, base, testHttp)
        reply(200, """{"models": null, "data": null}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { chatGpt.listModels() }

        val openAiBatch = OpenAiBatchClient(apiKey = "sk-test", baseUrl = base, http = testHttp)
        reply(200, """{"id": null}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) {
            runBlocking {
                openAiBatch.submitBatch(
                    "gpt-5-mini",
                    null,
                    listOf(io.github.playertwo1.bookconverter.core.provider.BatchRequestItem("c1", "sys", "hi")),
                )
            }
        }

        val driveApi = GoogleDriveApi(baseUrl = base, http = testHttp)
        reply(200, """{"id": null, "name": "Books"}""")
        expectProviderError(ErrorKind.BAD_OUTPUT) { driveApi.createFolder("tok", "Books") }
    }

    @Test
    fun non2xxErrorBodyReadIsCappedToMaxErrorBodyChars() {
        val oversizedError = "E".repeat(200_000)
        reply(500, oversizedError, contentType = "text/plain")
        val req = okhttp3.Request.Builder().url("$base/fail-huge").get().build()
        try {
            executeJson(testHttp, req)
            org.junit.Assert.fail("Esperava ProviderError")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.SERVER, e.kind)
            assertEquals(500, e.status)
            assertEquals(io.github.playertwo1.bookconverter.core.provider.MAX_ERROR_BODY_CHARS, e.message?.length)
        }
    }
}
