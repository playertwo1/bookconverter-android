package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.providerClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Offline: each adapter against a local server answering in that provider's wire shape (bodies from the public API docs). */
class ProviderAdapterTest {
    private val server = MockWebServer().apply { start() }
    private val base = server.url("/").toString().removeSuffix("/")

    @After fun stop() = server.shutdown()

    private fun reply(status: Int, body: String) = server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body))

    private fun kindOf(block: () -> Unit): ErrorKind = try {
        block()
        fail("esperava ProviderError")
        error("")
    } catch (e: ProviderError) {
        e.kind
    }

    @Test fun openAiSendsEffortAndReadsTextAndUsage() {
        reply(200, """{"model":"gpt-x-2026","output":[{"type":"reasoning","summary":[]},{"type":"message","content":[{"type":"output_text","text":"⟦1⟧ Olá"}]}],"usage":{"input_tokens":120,"output_tokens":45}}""")
        val t = providerClient(Provider.OPENAI, "k", base).translate("gpt-x", "sys", "⟦1⟧ Hi", "low")
        assertEquals("⟦1⟧ Olá", t.text)
        assertEquals(120L, t.inputTokens)
        assertEquals(45L, t.outputTokens)
        val sent = server.takeRequest()
        assertEquals("/responses", sent.path)
        assertEquals("Bearer k", sent.getHeader("Authorization"))
        assertTrue(sent.body.readUtf8().contains(""""reasoning":{"effort":"low"}"""))
    }

    @Test fun openAiErrorsAreClassified() {
        val c = providerClient(Provider.OPENAI, "k", base)
        reply(400, """{"error":{"message":"Unsupported parameter: 'reasoning.effort' is not supported with this model.","type":"invalid_request_error","param":"reasoning.effort","code":"unsupported_parameter"}}""")
        assertEquals(ErrorKind.EFFORT_REJECTED, kindOf { c.translate("m", "s", "t", "high") })
        reply(401, """{"error":{"message":"Incorrect API key provided.","type":"invalid_request_error","code":"invalid_api_key"}}""")
        assertEquals(ErrorKind.INVALID_KEY, kindOf { c.listModels() })
        reply(404, """{"error":{"message":"The model `nope` does not exist or you do not have access to it.","code":"model_not_found"}}""")
        assertEquals(ErrorKind.MODEL_UNAVAILABLE, kindOf { c.translate("nope", "s", "t", null) })
        reply(429, """{"error":{"message":"You exceeded your current quota","code":"insufficient_quota"}}""")
        assertEquals(ErrorKind.RATE_LIMIT, kindOf { c.translate("m", "s", "t", null) })
        // A 400 that only mentions reasoning in passing is not an answer about effort.
        reply(400, """{"error":{"message":"max_output_tokens is too small to leave room for reasoning.","param":"max_output_tokens"}}""")
        assertEquals(ErrorKind.OTHER, kindOf { c.translate("m", "s", "t", "high") })
    }

    @Test fun geminiCountsThinkingAsOutputAndSkipsThoughtParts() {
        reply(200, """{"candidates":[{"content":{"parts":[{"text":"pensando…","thought":true},{"text":"⟦1⟧ Olá"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":90,"candidatesTokenCount":30,"thoughtsTokenCount":200},"modelVersion":"gemini-x-001"}""")
        val t = providerClient(Provider.GEMINI, "k", base).translate("gemini-x", "sys", "⟦1⟧ Hi", "low")
        assertEquals("⟦1⟧ Olá", t.text)
        assertEquals(230L, t.outputTokens)
        val sent = server.takeRequest()
        assertEquals("/models/gemini-x:generateContent", sent.path)
        assertEquals("k", sent.getHeader("x-goog-api-key"))
        assertTrue(sent.body.readUtf8().contains(""""thinkingLevel":"low""""))
    }

    @Test fun geminiErrorsAreClassified() {
        val c = providerClient(Provider.GEMINI, "k", base)
        reply(400, """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}""")
        assertEquals(ErrorKind.INVALID_KEY, kindOf { c.listModels() })
        reply(400, """{"error":{"code":400,"message":"Thinking level is not supported for this model.","status":"INVALID_ARGUMENT"}}""")
        assertEquals(ErrorKind.EFFORT_REJECTED, kindOf { c.translate("m", "s", "t", "medium") })
        reply(404, """{"error":{"code":404,"message":"models/nope is not found for API version v1beta","status":"NOT_FOUND"}}""")
        assertEquals(ErrorKind.MODEL_UNAVAILABLE, kindOf { c.translate("nope", "s", "t", null) })
        reply(200, """{"candidates":[{"finishReason":"SAFETY"}]}""")
        assertEquals(ErrorKind.REFUSED, kindOf { c.translate("m", "s", "t", null) })
    }

    @Test fun anthropicDirectHttp() {
        reply(200, """{"id":"msg_1","type":"message","role":"assistant","model":"claude-x-2026","content":[{"type":"thinking","thinking":"pensando..."},{"type":"text","text":"⟦1⟧ "},{"type":"text","text":"Olá"}],"stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":100,"output_tokens":40}}""")
        val c = providerClient(Provider.ANTHROPIC, "k", base)
        val t = c.translate("claude-x", "sys", "⟦1⟧ Hi", "low")
        assertEquals("⟦1⟧ Olá", t.text)
        assertEquals("claude-x-2026", t.model)
        assertEquals(100L, t.inputTokens)
        assertEquals(40L, t.outputTokens)
        val sent = server.takeRequest()
        assertEquals("/v1/messages", sent.path)
        assertEquals("k", sent.getHeader("x-api-key"))
        assertEquals("2023-06-01", sent.getHeader("anthropic-version"))
        val sentBody = sent.body.readUtf8()
        assertTrue(sentBody.contains(""""max_tokens":16000"""))
        assertTrue(sentBody.contains(""""system":"sys""""))
        assertTrue(sentBody.contains(""""output_config":{"effort":"low"}"""))

        reply(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""")
        assertEquals(ErrorKind.INVALID_KEY, kindOf { c.listModels() })
        val listReq = server.takeRequest()
        assertEquals("/v1/models", listReq.path)
        assertEquals("k", listReq.getHeader("x-api-key"))
        assertEquals("2023-06-01", listReq.getHeader("anthropic-version"))

        reply(400, """{"type":"error","error":{"type":"invalid_request_error","message":"This model does not support the effort parameter."}}""")
        assertEquals(ErrorKind.EFFORT_REJECTED, kindOf { c.translate("claude-old", "s", "t", "high") })
        server.takeRequest()

        reply(404, """{"type":"error","error":{"type":"not_found_error","message":"model: claude-nope"}}""")
        assertEquals(ErrorKind.MODEL_UNAVAILABLE, kindOf { c.translate("claude-nope", "s", "t", null) })
        server.takeRequest()
    }

    @Test fun anthropicListModelsPaginates() {
        reply(200, """{"data":[{"id":"claude-sonnet-4"},{"id":"claude-haiku-3"}],"has_more":true,"first_id":"claude-sonnet-4","last_id":"claude-haiku-3"}""")
        reply(200, """{"data":[{"id":"claude-opus-4"}],"has_more":false,"first_id":"claude-opus-4","last_id":"claude-opus-4"}""")
        val c = providerClient(Provider.ANTHROPIC, "k", base)
        val models = c.listModels()
        assertEquals(listOf("claude-haiku-3", "claude-opus-4", "claude-sonnet-4"), models)

        val first = server.takeRequest()
        assertEquals("/v1/models", first.path)
        assertEquals("k", first.getHeader("x-api-key"))
        assertEquals("2023-06-01", first.getHeader("anthropic-version"))

        val second = server.takeRequest()
        assertEquals("/v1/models?after_id=claude-haiku-3", second.path)
        assertEquals("k", second.getHeader("x-api-key"))
        assertEquals("2023-06-01", second.getHeader("anthropic-version"))
    }

    @Test fun anthropicRefusalAndBaseUrlNormalization() {
        val c = providerClient(Provider.ANTHROPIC, "k", "$base/v1/")
        reply(200, """{"id":"msg_ref","type":"message","role":"assistant","model":"claude-x","content":[],"stop_reason":"refusal","usage":{"input_tokens":10,"output_tokens":0}}""")
        assertEquals(ErrorKind.REFUSED, kindOf { c.translate("claude-x", "s", "t", null) })
        val sent = server.takeRequest()
        assertEquals("/v1/messages", sent.path)
        assertEquals("k", sent.getHeader("x-api-key"))
        assertEquals("2023-06-01", sent.getHeader("anthropic-version"))
    }

    @Test fun modelListHidesNonTextFamilies() {
        val ids = listOf(
            "gpt-5.1", "text-embedding-3-large", "tts-1", "whisper-1", "gpt-4o-transcribe", "dall-e-3", "gpt-image-1",
            "gpt-realtime", "omni-moderation-latest", "gpt-4o-search-preview", "gemini-3-pro", "gemini-embedding-001",
            "imagen-4.0-generate", "gemini-2.5-flash-preview-tts", "gemini-live-2.5-flash", "claude-sonnet-5-5",
        )
        assertEquals(listOf("gpt-5.1", "gemini-3-pro", "claude-sonnet-5-5"), io.github.playertwo1.bookconverter.core.provider.translationModels(ids))
    }

    @Test fun unreachableHostIsNetwork() {
        server.shutdown()
        assertEquals(ErrorKind.NETWORK, kindOf { providerClient(Provider.OPENAI, "k", base).listModels() })
    }

    @Test fun longErrorPayloadClassifiesFullBodyWhileTruncatingMessage() {
        val padding = "x".repeat(520)
        reply(400, """{"details":"$padding","error":"reasoning.effort is not supported"}""")
        try {
            providerClient(Provider.OPENAI, "k", base).translate("m", "s", "t", "high")
            fail("esperava ProviderError")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.EFFORT_REJECTED, e.kind)
            assertEquals(500, e.message?.length)
        }
    }

    @Test fun blankSuccessBodyReturnsEmptyJsonObject() {
        reply(200, "   ")
        val req = okhttp3.Request.Builder().url("$base/empty").get().build()
        val res = io.github.playertwo1.bookconverter.core.provider.executeJson(
            io.github.playertwo1.bookconverter.core.provider.http,
            req,
            allowBlank = true,
        )
        assertTrue(res.isEmpty())
    }

    @Test fun openAiSerializesSamplingAndOmitsWhenNull() {
        val c = providerClient(Provider.OPENAI, "k", base)
        reply(200, """{"model":"gpt-4o","output":[{"type":"message","content":[{"type":"output_text","text":"⟦1⟧ Olá"}]}]}""")
        c.translate("gpt-4o", "sys", "hi", null, SamplingConfig(temperature = 0.7, topP = 0.9))
        val withSampling = server.takeRequest().body.readUtf8()
        assertTrue(withSampling.contains(""""temperature":0.7"""))
        assertTrue(withSampling.contains(""""top_p":0.9"""))

        reply(200, """{"model":"gpt-4o","output":[{"type":"message","content":[{"type":"output_text","text":"⟦1⟧ Olá"}]}]}""")
        c.translate("gpt-4o", "sys", "hi", null, SamplingConfig())
        val withoutSampling = server.takeRequest().body.readUtf8()
        assertFalse(withoutSampling.contains("temperature"))
        assertFalse(withoutSampling.contains("top_p"))
    }

    @Test fun geminiSerializesSamplingInsideGenerationConfig() {
        val c = providerClient(Provider.GEMINI, "k", base)
        reply(200, """{"candidates":[{"content":{"parts":[{"text":"⟦1⟧ Olá"}]},"finishReason":"STOP"}]}""")
        c.translate("gemini-2.5", "sys", "hi", "low", SamplingConfig(temperature = 0.4, topP = 0.85))
        val withBoth = server.takeRequest().body.readUtf8()
        assertTrue(withBoth.contains(""""generationConfig""""))
        assertTrue(withBoth.contains(""""thinkingLevel":"low""""))
        assertTrue(withBoth.contains(""""temperature":0.4"""))
        assertTrue(withBoth.contains(""""topP":0.85"""))

        reply(200, """{"candidates":[{"content":{"parts":[{"text":"⟦1⟧ Olá"}]},"finishReason":"STOP"}]}""")
        c.translate("gemini-2.5", "sys", "hi", null, SamplingConfig(temperature = 0.6))
        val tempOnly = server.takeRequest().body.readUtf8()
        assertTrue(tempOnly.contains(""""generationConfig":{"temperature":0.6}"""))

        reply(200, """{"candidates":[{"content":{"parts":[{"text":"⟦1⟧ Olá"}]},"finishReason":"STOP"}]}""")
        c.translate("gemini-2.5", "sys", "hi", null, SamplingConfig())
        val none = server.takeRequest().body.readUtf8()
        assertFalse(none.contains("generationConfig"))
    }

    @Test fun anthropicAppliesSamplingGuards() {
        val c = providerClient(Provider.ANTHROPIC, "k", base)
        val okReply = """{"id":"msg_1","type":"message","role":"assistant","model":"claude-x","content":[{"type":"text","text":"⟦1⟧ Olá"}],"stop_reason":"end_turn"}"""

        // Clamps temperature to 1.0 and prefers temperature over top_p when both are set.
        reply(200, okReply)
        c.translate("claude-x", "sys", "hi", null, SamplingConfig(temperature = 1.8, topP = 0.8))
        val bothBody = server.takeRequest().body.readUtf8()
        assertTrue(bothBody.contains(""""temperature":1.0"""))
        assertFalse(bothBody.contains("top_p"))

        // Sends top_p when only top_p is set.
        reply(200, okReply)
        c.translate("claude-x", "sys", "hi", null, SamplingConfig(temperature = null, topP = 0.85))
        val topPBody = server.takeRequest().body.readUtf8()
        assertFalse(topPBody.contains("temperature"))
        assertTrue(topPBody.contains(""""top_p":0.85"""))

        // Omits sampling completely when effort is active.
        reply(200, okReply)
        c.translate("claude-x", "sys", "hi", "high", SamplingConfig(temperature = 0.5, topP = 0.8))
        val effortBody = server.takeRequest().body.readUtf8()
        assertTrue(effortBody.contains(""""output_config":{"effort":"high"}"""))
        assertFalse(effortBody.contains("temperature"))
        assertFalse(effortBody.contains("top_p"))
    }

    @Test fun openAiCompatibleSerializesSamplingAndChatGptOmitsIt() {
        val openRouter = providerClient(Provider.OPENROUTER, "k", base)
        reply(200, """{"model":"m","choices":[{"message":{"content":"⟦1⟧ Olá"},"finish_reason":"stop"}]}""")
        openRouter.translate("m", "sys", "hi", null, SamplingConfig(temperature = 0.3, topP = 0.95))
        val orBody = server.takeRequest().body.readUtf8()
        assertTrue(orBody.contains(""""temperature":0.3"""))
        assertTrue(orBody.contains(""""top_p":0.95"""))

        val chatGpt = providerClient(Provider.CHATGPT, "tok", base)
        val sse = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"⟦1⟧ Olá\"}\n\n" +
            "data: {\"type\":\"response.completed\",\"response\":{\"model\":\"gpt-5\",\"usage\":{\"input_tokens\":5,\"output_tokens\":5}}}\n\n"
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody(sse))
        chatGpt.translate("gpt-5", "sys", "hi", null, SamplingConfig(temperature = 0.7, topP = 0.9))
        val chatGptBody = server.takeRequest().body.readUtf8()
        assertFalse(chatGptBody.contains("temperature"))
        assertFalse(chatGptBody.contains("top_p"))
    }

    @Test fun samplingRejectionErrorsAreClassified() {
        val c = providerClient(Provider.OPENAI, "k", base)
        reply(400, """{"error":{"message":"Unsupported parameter: 'temperature' is not supported with this model.","param":"temperature"}}""")
        assertEquals(ErrorKind.SAMPLING_REJECTED, kindOf { c.translate("o3", "s", "t", null, SamplingConfig(temperature = 0.5)) })
        reply(422, """{"error":{"message":"Invalid parameter top_p: not allowed for this model."}}""")
        assertEquals(ErrorKind.SAMPLING_REJECTED, kindOf { c.translate("o3", "s", "t", null, SamplingConfig(topP = 0.8)) })
    }
}
