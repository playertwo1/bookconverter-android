package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.http.SharedHttpClient
import io.github.playertwo1.bookconverter.core.metadata.defaultMetadataHttpClient
import io.github.playertwo1.bookconverter.core.provider.AnthropicClient
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.defaultBatchHttp
import io.github.playertwo1.bookconverter.core.provider.http
import io.github.playertwo1.bookconverter.core.provider.providerClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

class AnthropicClientTest {
    private val server = MockWebServer().apply { start() }
    private val base = server.url("/").toString().removeSuffix("/")
    private val testHttp = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    @After fun stop() = server.shutdown()

    private fun reply(status: Int, body: String) = server.enqueue(
        MockResponse()
            .setResponseCode(status)
            .setHeader("Content-Type", "application/json")
            .setBody(body),
    )

    private fun assertErrorKind(expected: ErrorKind, block: () -> Unit): ProviderError {
        try {
            block()
            fail("Expected ProviderError($expected)")
            error("unreachable")
        } catch (e: ProviderError) {
            assertEquals(expected, e.kind)
            return e
        }
    }

    @Test fun listModelsPaginatesWithAfterIdCursorAndSortsResults() {
        reply(
            200,
            """
      {
        "data": [
          {"id": "claude-sonnet-4-20250514", "type": "model"},
          {"id": "claude-3-5-haiku-20241022", "type": "model"}
        ],
        "has_more": true,
        "first_id": "claude-sonnet-4-20250514",
        "last_id": "claude-3-5-haiku-20241022"
      }
            """.trimIndent(),
        )
        reply(
            200,
            """
      {
        "data": [
          {"id": "claude-opus-4-20250514", "type": "model"}
        ],
        "has_more": false,
        "first_id": "claude-opus-4-20250514",
        "last_id": "claude-opus-4-20250514"
      }
            """.trimIndent(),
        )

        val client = AnthropicClient("ant-key-1", base, testHttp)
        val models = client.listModels()

        assertEquals(
            listOf("claude-3-5-haiku-20241022", "claude-opus-4-20250514", "claude-sonnet-4-20250514"),
            models,
        )

        val firstReq = server.takeRequest()
        assertEquals("GET", firstReq.method)
        assertEquals("/v1/models", firstReq.path)
        assertEquals("ant-key-1", firstReq.getHeader("x-api-key"))
        assertEquals("2023-06-01", firstReq.getHeader("anthropic-version"))

        val secondReq = server.takeRequest()
        assertEquals("GET", secondReq.method)
        assertEquals("/v1/models?after_id=claude-3-5-haiku-20241022", secondReq.path)
        assertEquals("ant-key-1", secondReq.getHeader("x-api-key"))
        assertEquals("2023-06-01", secondReq.getHeader("anthropic-version"))
    }

    @Test fun translateSendsExpectedPayloadEffortAndParsesTextAndUsage() {
        reply(
            200,
            """
      {
        "id": "msg_123",
        "type": "message",
        "role": "assistant",
        "model": "claude-sonnet-4-20250514",
        "content": [
          {"type": "thinking", "thinking": "internal thought"},
          {"type": "text", "text": "⟦1⟧ Olá, "},
          {"type": "text", "text": "mundo!"}
        ],
        "stop_reason": "end_turn",
        "usage": {"input_tokens": 210, "output_tokens": 85}
      }
            """.trimIndent(),
        )

        val client = AnthropicClient("ant-key-2", "$base/v1/", testHttp)
        val result = client.translate(
            model = "claude-sonnet-4",
            system = "Traduza para pt-BR",
            text = "⟦1⟧ Hello, world!",
            effort = "high",
        )

        assertEquals("⟦1⟧ Olá, mundo!", result.text)
        assertEquals("claude-sonnet-4-20250514", result.model)
        assertEquals(210L, result.inputTokens)
        assertEquals(85L, result.outputTokens)

        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/v1/messages", sent.path)
        assertEquals("ant-key-2", sent.getHeader("x-api-key"))
        assertEquals("2023-06-01", sent.getHeader("anthropic-version"))

        val body = Json.parseToJsonElement(sent.body.readUtf8()).jsonObject
        assertEquals("claude-sonnet-4", body["model"]?.jsonPrimitive?.content)
        assertEquals(16000L, body["max_tokens"]?.jsonPrimitive?.long)
        assertEquals("Traduza para pt-BR", body["system"]?.jsonPrimitive?.content)
        assertEquals("high", body["output_config"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)
        val messages = body["messages"]!!.jsonArray
        assertEquals(1, messages.size)
        assertEquals("user", messages[0].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("⟦1⟧ Hello, world!", messages[0].jsonObject["content"]?.jsonPrimitive?.content)
    }

    @Test fun translateOmitsOutputConfigWhenEffortIsNull() {
        reply(
            200,
            """
      {
        "id": "msg_124",
        "type": "message",
        "role": "assistant",
        "model": "claude-sonnet-4",
        "content": [{"type": "text", "text": "Ok"}],
        "stop_reason": "end_turn",
        "usage": {"input_tokens": 10, "output_tokens": 5}
      }
            """.trimIndent(),
        )

        val client = providerClient(Provider.ANTHROPIC, "ant-key-3", base)
        val result = client.translate("claude-sonnet-4", "sys", "hello", null)
        assertEquals("Ok", result.text)

        val sent = server.takeRequest()
        val body = Json.parseToJsonElement(sent.body.readUtf8()).jsonObject
        assertFalse("output_config should be omitted when effort is null", body.containsKey("output_config"))
    }

    @Test fun translateMapsRefusalStopReasonToRefusedErrorKind() {
        reply(
            200,
            """
      {
        "id": "msg_refused",
        "type": "message",
        "role": "assistant",
        "model": "claude-sonnet-4",
        "content": [{"type": "text", "text": "I cannot translate this."}],
        "stop_reason": "refusal",
        "usage": {"input_tokens": 50, "output_tokens": 10}
      }
            """.trimIndent(),
        )

        val client = AnthropicClient("ant-key-4", base, testHttp)
        val err = assertErrorKind(ErrorKind.REFUSED) {
            client.translate("claude-sonnet-4", "sys", "text", null)
        }
        assertEquals(200, err.status)
    }

    @Test fun translateAndListModelsMapHttpAndNetworkErrors() {
        val client = AnthropicClient("ant-key-5", base, testHttp)

        reply(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""")
        val e401 = assertErrorKind(ErrorKind.INVALID_KEY) { client.listModels() }
        assertEquals(401, e401.status)

        reply(400, """{"type":"error","error":{"type":"invalid_request_error","message":"output_config.effort is not supported by this model"}}""")
        val e400 = assertErrorKind(ErrorKind.EFFORT_REJECTED) { client.translate("claude-old", "sys", "hi", "max") }
        assertEquals(400, e400.status)

        reply(404, """{"type":"error","error":{"type":"not_found_error","message":"model: claude-missing"}}""")
        val e404 = assertErrorKind(ErrorKind.MODEL_UNAVAILABLE) { client.translate("claude-missing", "sys", "hi", null) }
        assertEquals(404, e404.status)

        reply(429, """{"type":"error","error":{"type":"rate_limit_error","message":"rate limit exceeded"}}""")
        val e429 = assertErrorKind(ErrorKind.RATE_LIMIT) { client.translate("claude-sonnet-4", "sys", "hi", null) }
        assertEquals(429, e429.status)

        reply(503, """{"type":"error","error":{"type":"overloaded_error","message":"overloaded"}}""")
        val e503 = assertErrorKind(ErrorKind.SERVER) { client.translate("claude-sonnet-4", "sys", "hi", null) }
        assertEquals(503, e503.status)

        server.shutdown()
        val eNet = assertErrorKind(ErrorKind.NETWORK) { client.listModels() }
        assertNull(eNet.status)
    }

    @Test fun sharedHttpClientProfilesShareOneConnectionPoolAndDispatcher() {
        val longClient = SharedHttpClient.longTimeout
        val shortClient = SharedHttpClient.shortTimeout
        val customTimeoutClient = defaultMetadataHttpClient(timeoutSeconds = 30L)

        assertSame(longClient, http)
        assertSame(longClient, defaultBatchHttp)
        assertSame(shortClient, defaultMetadataHttpClient())
        assertSame(shortClient, defaultMetadataHttpClient(15L))

        assertSame(longClient.connectionPool, shortClient.connectionPool)
        assertSame(longClient.dispatcher, shortClient.dispatcher)
        assertSame(longClient.connectionPool, customTimeoutClient.connectionPool)
        assertSame(longClient.dispatcher, customTimeoutClient.dispatcher)

        assertEquals(TimeUnit.MINUTES.toMillis(10).toInt(), longClient.readTimeoutMillis)
        assertEquals(TimeUnit.MINUTES.toMillis(15).toInt(), longClient.callTimeoutMillis)
        assertEquals(TimeUnit.SECONDS.toMillis(15).toInt(), shortClient.connectTimeoutMillis)
        assertEquals(TimeUnit.SECONDS.toMillis(15).toInt(), shortClient.readTimeoutMillis)
        assertEquals(TimeUnit.SECONDS.toMillis(15).toInt(), shortClient.writeTimeoutMillis)
    }
}
