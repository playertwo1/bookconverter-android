package io.github.playertwo1.bookconverter.ui.settings

import io.github.playertwo1.bookconverter.core.provider.ChatGptTokens
import io.github.playertwo1.bookconverter.core.provider.PendingSignIn
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.data.ProviderTuning
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ProvidersViewModelTest {

    private class FakeProvidersSettings(
        private val keys: MutableMap<Provider, String> = mutableMapOf(),
        private val baseUrls: MutableMap<Provider, String> = mutableMapOf(),
        private val verified: MutableMap<Provider, Int> = mutableMapOf(),
        private val tunings: MutableMap<Provider, ProviderTuning> = mutableMapOf(),
        var tokens: ChatGptTokens? = null,
        var onCall: (String) -> Unit = {},
    ) : ProvidersSettingsGateway {
        override val hostId: String = "urn:uuid:test-host"
        override var chatGptClientId: String? = "client-1"

        override fun hasKey(p: Provider): Boolean {
            onCall("hasKey:$p")
            return if (p == Provider.CHATGPT) tokens != null else keys.containsKey(p)
        }

        override fun baseUrl(p: Provider): String? {
            onCall("baseUrl:$p")
            return baseUrls[p]
        }

        override fun setBaseUrl(p: Provider, url: String?): Boolean {
            onCall("setBaseUrl:$p")
            val u = url?.trim()?.trimEnd('/').orEmpty()
            if (u.isEmpty()) {
                baseUrls.remove(p)
                verified.remove(p)
                return true
            }
            if (!u.startsWith("https://") || u.length <= "https://".length) return false
            baseUrls[p] = u
            verified.remove(p)
            return true
        }

        override fun setKey(p: Provider, key: String?) {
            onCall("setKey:$p")
            val clean = key?.trim().orEmpty()
            if (clean.isEmpty()) keys.remove(p) else keys[p] = clean
            verified.remove(p)
        }

        override fun verifiedModels(p: Provider): Int? {
            onCall("verifiedModels:$p")
            return verified[p]
        }

        override fun setVerified(p: Provider, models: Int) {
            onCall("setVerified:$p")
            verified[p] = models
        }

        override fun chatGptTokens(): ChatGptTokens? {
            onCall("chatGptTokens")
            return tokens
        }

        override fun setChatGptTokens(tokens: ChatGptTokens?) {
            onCall("setChatGptTokens")
            this.tokens = tokens
            if (tokens == null) verified.remove(Provider.CHATGPT)
        }

        override fun client(p: Provider): ProviderClient? {
            onCall("client:$p")
            if (!hasKey(p)) return null
            return object : ProviderClient {
                override fun listModels(): List<String> = listOf("gpt-4o-mini")
                override fun translate(model: String, system: String, text: String, effort: String?): Translation = error("Unused in test")
            }
        }

        override fun tuning(p: Provider): ProviderTuning {
            onCall("tuning:$p")
            return tunings[p]?.clamped() ?: ProviderTuning()
        }

        override fun setTuning(p: Provider, tuning: ProviderTuning) {
            onCall("setTuning:$p")
            tunings[p] = tuning.clamped()
        }

        override fun resetTuning(p: Provider) {
            onCall("resetTuning:$p")
            tunings.remove(p)
        }
    }

    private class FakeChatGptOAuth(
        var revokeBlock: (ChatGptTokens) -> Unit = {},
    ) : ChatGptOAuthGateway {
        override fun listen(): ServerSocket = ServerSocket(0)
        override fun start(
            port: Int,
            hostId: String,
            hostName: String,
            clientId: String?,
            idTokenHint: String?,
            loginHint: String?,
        ): PendingSignIn = error("Unused in test")

        override fun openBrowser(url: String) = Unit
        override fun awaitCallback(server: ServerSocket): Map<String, String> = emptyMap()
        override suspend fun awaitForeground() = Unit
        override fun finish(pending: PendingSignIn, callback: Map<String, String>): ChatGptTokens = error("Unused in test")
        override fun revoke(tokens: ChatGptTokens) = revokeBlock(tokens)
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    private fun sampleChatGptTokens() = ChatGptTokens(
        clientId = "client-1",
        subject = "sub-1",
        email = "user@example.com",
        idToken = "id-tok",
        accessToken = "access-tok",
        refreshToken = "refresh-tok",
        expiresAt = Long.MAX_VALUE,
        scopes = "openid profile email",
    )

    private fun createController(
        scope: CoroutineScope,
        settings: FakeProvidersSettings,
        oauth: FakeChatGptOAuth = FakeChatGptOAuth(),
        ioDispatcher: CoroutineDispatcher,
    ) = ProvidersController(
        scope = scope,
        settings = settings,
        chatGptOAuth = oauth,
        ioDispatcher = ioDispatcher,
        mainDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun initSaveRefreshAndSignOutRunAllSettingsCallsOnIoDispatcher() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-providers-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorded = CopyOnWriteArrayList<Pair<String, String>>()
            val settings = FakeProvidersSettings(
                tokens = sampleChatGptTokens(),
                onCall = { op -> recorded += op to Thread.currentThread().name },
            )
            val revoked = CopyOnWriteArrayList<String>()
            val oauth = FakeChatGptOAuth(
                revokeBlock = { revoked += Thread.currentThread().name },
            )

            val controller = createController(scope, settings, oauth, ioDispatcher)
            waitUntil {
                controller.rows.value.first { it.provider == Provider.CHATGPT }.account == "user@example.com"
            }

            // Invalid URL must be rejected synchronously without calling settings.
            val invalidErr = controller.save(Provider.OPENAI, "sk-test", "http://insecure.example.com")
            assertEquals("A URL base precisa começar com https://", invalidErr)

            val validErr = controller.save(Provider.OPENAI, "sk-test", "https://gateway.example.com/v1")
            assertNull(validErr)
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.OPENAI }
                row.hasKey && row.baseUrl == "https://gateway.example.com/v1"
            }

            controller.verify(Provider.OPENAI)
            waitUntil {
                controller.rows.value.first { it.provider == Provider.OPENAI }.check == Check.Ok(1)
            }

            controller.removeKey(Provider.OPENAI)
            waitUntil {
                !controller.rows.value.first { it.provider == Provider.OPENAI }.hasKey
            }

            controller.signOutChatGpt()
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.CHATGPT }
                !row.hasKey && row.account == null && revoked.size == 1
            }

            assertTrue(recorded.isNotEmpty())
            assertTrue(
                "Expected all provider settings calls on test-providers-io, got: $recorded",
                recorded.all { (_, threadName) -> threadName.startsWith("test-providers-io") },
            )
            assertEquals(1, revoked.size)
            assertTrue(revoked.all { it.startsWith("test-providers-io") })
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun signOutChatGptDeduplicatesInFlightCalls() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-signout-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val enteredRevoke = CountDownLatch(1)
            val releaseRevoke = CountDownLatch(1)
            val clearCalls = AtomicInteger(0)
            val revokeCalls = AtomicInteger(0)
            val settings = FakeProvidersSettings(
                tokens = sampleChatGptTokens(),
                onCall = { op ->
                    if (op == "setChatGptTokens") clearCalls.incrementAndGet()
                },
            )
            val oauth = FakeChatGptOAuth(
                revokeBlock = {
                    revokeCalls.incrementAndGet()
                    enteredRevoke.countDown()
                    releaseRevoke.await(3, TimeUnit.SECONDS)
                },
            )
            val controller = createController(scope, settings, oauth, ioDispatcher)
            waitUntil {
                controller.rows.value.first { it.provider == Provider.CHATGPT }.hasKey
            }

            controller.signOutChatGpt()
            assertTrue(enteredRevoke.await(3, TimeUnit.SECONDS))
            // Second tap while revocation is still in flight must be ignored.
            controller.signOutChatGpt()
            releaseRevoke.countDown()

            waitUntil { !controller.rows.value.first { it.provider == Provider.CHATGPT }.hasKey }
            delay(50L)
            assertEquals(1, clearCalls.get())
            assertEquals(1, revokeCalls.get())
            assertNotNull(controller.rows.value.firstOrNull { it.provider == Provider.CHATGPT })
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun tuningValidationSaveAndResetWorkForApiKeyAndChatGptProviders() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-tuning-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorded = CopyOnWriteArrayList<Pair<String, String>>()
            val settings = FakeProvidersSettings(
                onCall = { op -> recorded += op to Thread.currentThread().name },
            )
            val controller = createController(scope, settings, ioDispatcher = ioDispatcher)
            waitUntil { controller.rows.value.size == Provider.entries.size }

            // Validation rejects out-of-range inputs synchronously before touching settings.
            assertNotNull(controller.save(Provider.GEMINI, "sk-gem", "", "0", "4000", "3000"))
            assertNotNull(controller.save(Provider.GEMINI, "sk-gem", "", "17", "4000", "3000"))
            assertNotNull(controller.save(Provider.GEMINI, "sk-gem", "", "1", "60001", "3000"))
            assertNotNull(controller.save(Provider.GEMINI, "sk-gem", "", "1", "4000", "499"))
            assertNotNull(controller.saveTuning(Provider.CHATGPT, "4", "0", "20001"))

            // Save custom free-tier tuning on Gemini alongside key.
            assertNull(controller.save(Provider.GEMINI, "sk-gem", "", "1", "4000", "2500"))
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.GEMINI }
                row.hasKey && row.maxConcurrency == 1 && row.requestIntervalMs == 4_000L && row.maxChunkChars == 2_500
            }

            // Save custom tuning on ChatGPT.
            assertNull(controller.saveTuning(Provider.CHATGPT, "8", "500", "6000"))
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.CHATGPT }
                row.maxConcurrency == 8 && row.requestIntervalMs == 500L && row.maxChunkChars == 6_000
            }

            // Reset restores defaults without removing keys.
            controller.resetTuning(Provider.GEMINI)
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.GEMINI }
                row.hasKey && row.tuning == ProviderTuning()
            }

            controller.resetTuning(Provider.CHATGPT)
            waitUntil {
                controller.rows.value.first { it.provider == Provider.CHATGPT }.tuning == ProviderTuning()
            }

            assertTrue(
                "Expected all provider settings calls on test-tuning-io, got: $recorded",
                recorded.all { (_, threadName) -> threadName.startsWith("test-tuning-io") },
            )
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }
}
