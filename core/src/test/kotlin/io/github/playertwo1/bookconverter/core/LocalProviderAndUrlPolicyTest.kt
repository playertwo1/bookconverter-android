package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.http.ProviderUrlPolicy
import io.github.playertwo1.bookconverter.core.http.SharedHttpClient
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.LocalLlmClient
import io.github.playertwo1.bookconverter.core.provider.OpenRouterClient
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.batchProviderClient
import io.github.playertwo1.bookconverter.core.provider.providerClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class LocalProviderAndUrlPolicyTest {

    private val server = MockWebServer().apply { start() }
    private val base = server.url("/").toString().removeSuffix("/")

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun allowsLoopbackDotLocalAndPrivateLanHttpForLocalProviderOnly() {
        val allowedLocalHttp = listOf(
            "http://localhost:11434/v1",
            "http://127.0.0.1:11434/v1",
            "http://127.0.1.1:8080/v1",
            "http://[::1]:11434/v1",
            "http://10.0.2.2:11434/v1",
            "http://10.20.30.40:11434/v1",
            "http://172.16.0.1:11434/v1",
            "http://172.31.255.254:11434/v1",
            "http://192.168.1.50:11434/v1",
            "http://169.254.1.2:11434/v1",
            "http://[fe80::1]:11434/v1",
            "http://[fc00::1]:11434/v1",
            "http://[fd12:3456:789a::1]:11434/v1",
            "http://ollama.local:11434/v1",
            "http://my-mac.local/v1",
            "https://ollama.example.com/v1",
        )

        val cloudProviders = listOf(
            Provider.OPENAI,
            Provider.CHATGPT,
            Provider.ANTHROPIC,
            Provider.GEMINI,
            Provider.OPENROUTER,
        )

        for (url in allowedLocalHttp) {
            assertTrue(
                "Expected LOCAL to accept $url",
                ProviderUrlPolicy.isValidProviderBaseUrl(Provider.LOCAL, url, allowBlank = false),
            )
            if (url.startsWith("http://")) {
                for (cloud in cloudProviders) {
                    assertFalse(
                        "Expected cloud provider $cloud to reject cleartext $url",
                        ProviderUrlPolicy.isValidProviderBaseUrl(cloud, url, allowBlank = false),
                    )
                }
            }
        }
    }

    @Test
    fun rejectsPublicHttpUrlsAcrossEveryProviderIncludingLocal() {
        val rejectedHttp = listOf(
            "http://example.com/v1",
            "http://api.openai.com/v1",
            "http://8.8.8.8:11434/v1",
            "http://172.15.255.255:11434/v1",
            "http://172.32.0.1:11434/v1",
            "http://192.169.0.1:11434/v1",
            "http://[2001:4860:4860::8888]:11434/v1",
            "http://.local:11434/v1",
            "http://local:11434/v1",
            "ftp://localhost:11434/v1",
            "not-a-url",
        )

        for (provider in Provider.entries) {
            for (url in rejectedHttp) {
                assertFalse(
                    "Expected $provider to reject $url",
                    ProviderUrlPolicy.isValidProviderBaseUrl(provider, url, allowBlank = false),
                )
            }
        }
    }

    @Test
    fun sharedHttpClientBlocksPublicCleartextHttpAndAllowsLoopbackHttp() {
        val publicRequest = Request.Builder().url("http://example.com/v1/models").get().build()
        try {
            SharedHttpClient.longTimeout.newCall(publicRequest).execute().use {
                fail("Expected cleartext HTTP to public host to be blocked")
            }
        } catch (e: IOException) {
            assertTrue(
                "Expected cleartext block message, got: ${e.message}",
                e.message.orEmpty().contains("example.com"),
            )
        }

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"id":"llama3.2"}]}"""),
        )
        val localClient = providerClient(Provider.LOCAL, apiKey = "", baseUrl = "$base/v1")
        assertEquals(listOf("llama3.2"), localClient.listModels())
    }

    @Test
    fun sharedHttpClientsNeverFollowRedirectsAcrossSchemes() {
        val clients = listOf(
            SharedHttpClient.longTimeout,
            SharedHttpClient.shortTimeout,
            SharedHttpClient.withTimeoutSeconds(30),
        )
        assertTrue(clients.none { it.followSslRedirects })
    }

    @Test
    fun localLlmClientOmitsAuthorizationAndOpenRouterHeadersWhenKeyIsBlank() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"id":"qwen2.5:14b"},{"id":"llama3.2"}]}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "model": "llama3.2",
                      "choices": [
                        {
                          "message": {"role": "assistant", "content": "Olá mundo"},
                          "finish_reason": "stop"
                        }
                      ],
                      "usage": {"prompt_tokens": 12, "completion_tokens": 4}
                    }
                    """.trimIndent(),
                ),
        )

        val client = LocalLlmClient(apiKey = "   ", baseUrl = "$base/v1")
        assertEquals(listOf("llama3.2", "qwen2.5:14b"), client.listModels())

        val modelsReq = server.takeRequest()
        assertEquals("/v1/models", modelsReq.path)
        assertNull("Expected no Authorization header when key is blank", modelsReq.getHeader("Authorization"))
        assertNull("Expected no HTTP-Referer header on LOCAL", modelsReq.getHeader("HTTP-Referer"))
        assertNull("Expected no X-Title header on LOCAL", modelsReq.getHeader("X-Title"))

        val translation = client.translate("llama3.2", "Translate", "Hello world", null)
        assertEquals("Olá mundo", translation.text)

        val chatReq = server.takeRequest()
        assertEquals("/v1/chat/completions", chatReq.path)
        assertNull("Expected no Authorization header when key is blank", chatReq.getHeader("Authorization"))
        assertNull("Expected no HTTP-Referer header on LOCAL", chatReq.getHeader("HTTP-Referer"))
        assertNull("Expected no X-Title header on LOCAL", chatReq.getHeader("X-Title"))
    }

    @Test
    fun localLlmClientSendsBearerTokenWhenOptionalKeyIsProvidedWithoutOpenRouterHeaders() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"id":"local-model"}]}"""),
        )

        val client = LocalLlmClient(apiKey = "  litellm-secret  ", baseUrl = "$base/v1")
        assertEquals(listOf("local-model"), client.listModels())

        val req = server.takeRequest()
        assertEquals("Bearer litellm-secret", req.getHeader("Authorization"))
        assertNull("Expected no HTTP-Referer header on LOCAL", req.getHeader("HTTP-Referer"))
        assertNull("Expected no X-Title header on LOCAL", req.getHeader("X-Title"))
    }

    @Test
    fun openRouterClientOmitsAuthorizationWhenBlankAndSendsWhenPresent() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"id":"m1"}]}"""),
        )
        val keylessOpenRouter = OpenRouterClient(apiKey = "", baseUrl = "$base/v1")
        assertEquals(listOf("m1"), keylessOpenRouter.listModels())
        val req1 = server.takeRequest()
        assertNull(req1.getHeader("Authorization"))
        assertEquals("BookConverter", req1.getHeader("X-Title"))

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"id":"m2"}]}"""),
        )
        val keyedOpenRouter = OpenRouterClient(apiKey = "sk-or-123", baseUrl = "$base/v1")
        assertEquals(listOf("m2"), keyedOpenRouter.listModels())
        val req2 = server.takeRequest()
        assertEquals("Bearer sk-or-123", req2.getHeader("Authorization"))
        assertEquals("BookConverter", req2.getHeader("X-Title"))
    }

    @Test
    fun batchProviderClientRejectsLocalProviderWithPlanUnavailable() {
        try {
            batchProviderClient(Provider.LOCAL, apiKey = "", baseUrl = "http://localhost:11434/v1")
            fail("Expected ProviderError for batchProviderClient(Provider.LOCAL)")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.PLAN_UNAVAILABLE, e.kind)
            assertTrue(e.message.orEmpty().contains("Local / Ollama"))
        }
    }
}
