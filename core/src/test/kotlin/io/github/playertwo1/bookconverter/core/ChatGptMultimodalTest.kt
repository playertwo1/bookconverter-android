package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.ChatGptClient
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class ChatGptMultimodalTest {
    private val server = MockWebServer().apply { start() }
    private val base = server.url("/").toString().removeSuffix("/")
    private val client = ChatGptClient({ "tok-123" }, base, OkHttpClient())
    private val json = Json { ignoreUnknownKeys = true }

    @After fun stop() = server.shutdown()

    private fun replySse(vararg events: String) {
        val body = events.joinToString("\n\n") { "data: $it" } + "\n\ndata: [DONE]\n\n"
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody(body))
    }

    private fun replyError(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body))
    }

    private fun kindOf(block: () -> Unit): ErrorKind = try {
        block()
        fail("esperava ProviderError")
        error("")
    } catch (e: ProviderError) {
        e.kind
    }

    @Test fun transcribeImageSendsMultimodalPayloadAndParsesSse() {
        replySse(
            """{"type":"response.output_text.delta","delta":"Capítulo 1\n"}""",
            """{"type":"response.output_text.delta","delta":"Texto transcrito."}""",
            """{"type":"response.completed","response":{"model":"gpt-5.4","usage":{"input_tokens":512,"output_tokens":64}}}""",
        )

        val result = client.transcribeImage(
            model = "gpt-5.4",
            system = "Transcreva fielmente.",
            prompt = "Transcreva a página.",
            imageBase64Jpeg = "QUJD",
            effort = "low",
        )

        assertEquals("Capítulo 1\nTexto transcrito.", result.text)
        assertEquals("gpt-5.4", result.model)
        assertEquals(512L, result.inputTokens)
        assertEquals(64L, result.outputTokens)

        val sent = server.takeRequest()
        assertEquals("/responses", sent.path)
        assertEquals("Bearer tok-123", sent.getHeader("Authorization"))

        val payload = json.parseToJsonElement(sent.body.readUtf8()).jsonObject
        assertEquals("gpt-5.4", payload["model"]?.jsonPrimitive?.content)
        assertEquals("Transcreva fielmente.", payload["instructions"]?.jsonPrimitive?.content)
        assertEquals(false, payload["store"]?.jsonPrimitive?.boolean)
        assertEquals(true, payload["stream"]?.jsonPrimitive?.boolean)
        assertEquals("low", payload["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)

        val input = payload["input"]!!.jsonArray
        assertEquals(1, input.size)
        val item = input[0].jsonObject
        assertEquals("user", item["role"]?.jsonPrimitive?.content)
        val content = item["content"]!!.jsonArray
        assertEquals(2, content.size)
        assertEquals("input_text", content[0].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("Transcreva a página.", content[0].jsonObject["text"]?.jsonPrimitive?.content)
        assertEquals("input_image", content[1].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("data:image/jpeg;base64,QUJD", content[1].jsonObject["image_url"]?.jsonPrimitive?.content)
    }

    @Test fun transcribeImageClassifiesErrors() {
        replyError(401, """{"error":{"message":"invalid token"}}""")
        assertEquals(ErrorKind.SIGNED_OUT, kindOf { client.transcribeImage("gpt-5.4", "sys", "p", "QUJD") })

        replySse("""{"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"limit"}}}""")
        assertEquals(ErrorKind.RATE_LIMIT, kindOf { client.transcribeImage("gpt-5.4", "sys", "p", "QUJD") })

        replySse("""{"type":"error","error":{"code":"subscription_sharing_user_not_eligible","message":"not eligible"}}""")
        assertEquals(ErrorKind.PLAN_UNAVAILABLE, kindOf { client.transcribeImage("gpt-5.4", "sys", "p", "QUJD") })

        replySse("""{"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"}}}""")
        assertEquals(ErrorKind.BAD_OUTPUT, kindOf { client.transcribeImage("gpt-5.4", "sys", "p", "QUJD") })
    }
}
