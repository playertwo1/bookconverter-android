package io.github.playertwo1.bookconverter.ui.settings

import io.github.playertwo1.bookconverter.core.provider.ChatGptTokens
import io.github.playertwo1.bookconverter.core.provider.PendingSignIn
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.data.ProviderTuning
import io.github.playertwo1.bookconverter.data.parseApiKeys
import io.github.playertwo1.bookconverter.ui.theme.DarkBookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.LightBookconverterColors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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
            return when (p) {
                Provider.CHATGPT -> tokens != null
                Provider.LOCAL -> !baseUrls[Provider.LOCAL].isNullOrBlank()
                else -> keys.containsKey(p)
            }
        }

        override fun hasStoredApiKey(p: Provider): Boolean {
            onCall("hasStoredApiKey:$p")
            return if (p == Provider.CHATGPT) tokens != null else keys.containsKey(p)
        }

        override fun keyCount(p: Provider): Int {
            onCall("keyCount:$p")
            return if (p == Provider.CHATGPT) {
                if (tokens != null) 1 else 0
            } else {
                parseApiKeys(keys[p]).size
            }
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
            if (!isValidProviderBaseUrl(u, p)) return false
            baseUrls[p] = u
            verified.remove(p)
            return true
        }

        override fun setKey(p: Provider, key: String?) {
            onCall("setKey:$p")
            val parsed = parseApiKeys(key)
            if (parsed.isEmpty()) keys.remove(p) else keys[p] = parsed.joinToString("\n")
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
                override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation = error("Unused in test")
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

    @Test
    fun blankKeyOnUnconfiguredProviderReturnsErrorAndSetsApiKeyTarget() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-blank-key-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorded = CopyOnWriteArrayList<String>()
            val settings = FakeProvidersSettings(
                onCall = { op -> recorded += op },
            )
            val controller = createController(scope, settings, ioDispatcher = ioDispatcher)
            waitUntil { controller.rows.value.all { it.loaded } }
            recorded.clear()

            val err = controller.save(Provider.OPENAI, "   ", "https://gateway.example.com/v1")
            assertEquals("Informe uma chave de API para salvar.", err)
            assertEquals(
                ProviderValidationError(ProviderFieldErrorTarget.API_KEY, "Informe uma chave de API para salvar."),
                controller.validationErrors.value[Provider.OPENAI],
            )
            assertNull(controller.saveConfirmations.value[Provider.OPENAI])
            assertTrue("Validation failure must not touch settings, got: $recorded", recorded.isEmpty())

            // Clearing feedback resets the validation error.
            controller.clearValidationError(Provider.OPENAI)
            assertNull(controller.validationErrors.value[Provider.OPENAI])

            // Saving a valid key succeeds and allows subsequent blank-key URL updates.
            assertNull(controller.save(Provider.OPENAI, "sk-valid", "https://gateway.example.com/v1"))
            waitUntil {
                controller.rows.value.first { it.provider == Provider.OPENAI }.hasKey &&
                    controller.saveConfirmations.value[Provider.OPENAI]?.message == "Configurações salvas"
            }

            assertNull(controller.save(Provider.OPENAI, "", "https://gateway2.example.com/v1"))
            waitUntil {
                controller.rows.value.first { it.provider == Provider.OPENAI }.baseUrl == "https://gateway2.example.com/v1"
            }
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun saveWithUpdateBaseUrlFalsePreservesPersistedGatewayUrlBeforeLoadCompletes() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-url-guard-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val releaseInitialLoad = CountDownLatch(1)
            val enteredInitialLoad = CountDownLatch(1)
            val settings = FakeProvidersSettings(
                baseUrls = mutableMapOf(Provider.OPENAI to "https://gateway.ai.cloudflare.com/v1"),
                onCall = { op ->
                    if (op == "tuning:CHATGPT" && enteredInitialLoad.count > 0) {
                        enteredInitialLoad.countDown()
                        releaseInitialLoad.await(3, TimeUnit.SECONDS)
                    }
                },
            )
            val controller = createController(scope, settings, ioDispatcher = ioDispatcher)
            assertTrue(enteredInitialLoad.await(3, TimeUnit.SECONDS))
            assertFalse(controller.rows.value.first { it.provider == Provider.OPENAI }.loaded)

            // Saving before initial load completes with updateBaseUrl = false must not wipe the persisted URL.
            assertNull(controller.save(Provider.OPENAI, "sk-new-key", "", updateBaseUrl = false))
            releaseInitialLoad.countDown()

            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.OPENAI }
                row.loaded && row.hasKey && row.baseUrl == "https://gateway.ai.cloudflare.com/v1"
            }
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun saveAndSaveTuningEmitStructuredConfirmationsAndTargets() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-confirm-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settings = FakeProvidersSettings()
            val controller = createController(scope, settings, ioDispatcher = ioDispatcher)
            waitUntil { controller.rows.value.all { it.loaded } }

            // Each tuning field reports its specific validation target.
            assertNotNull(controller.saveTuning(Provider.CHATGPT, "0", "0", "3000"))
            assertEquals(ProviderFieldErrorTarget.CONCURRENCY, controller.validationErrors.value[Provider.CHATGPT]?.target)
            assertTrue(controller.validationErrors.value[Provider.CHATGPT]?.isTuningError == true)

            assertNotNull(controller.saveTuning(Provider.CHATGPT, "4", "99999", "3000"))
            assertEquals(ProviderFieldErrorTarget.INTERVAL_MS, controller.validationErrors.value[Provider.CHATGPT]?.target)

            assertNotNull(controller.saveTuning(Provider.CHATGPT, "4", "0", "100"))
            assertEquals(ProviderFieldErrorTarget.CHUNK_CHARS, controller.validationErrors.value[Provider.CHATGPT]?.target)

            // Valid saveTuning clears validation error and emits structured confirmation.
            assertNull(controller.saveTuning(Provider.CHATGPT, "2", "1000", "4000"))
            assertNull(controller.validationErrors.value[Provider.CHATGPT])
            waitUntil { controller.saveConfirmations.value[Provider.CHATGPT]?.message == "Ajustes salvos" }
            val firstSeq = controller.saveConfirmations.value[Provider.CHATGPT]!!.sequence

            // Valid save on API-key provider emits structured confirmation with strictly increasing sequence.
            assertNull(controller.save(Provider.ANTHROPIC, "sk-ant-123", ""))
            waitUntil { controller.saveConfirmations.value[Provider.ANTHROPIC]?.message == "Configurações salvas" }
            val secondSeq = controller.saveConfirmations.value[Provider.ANTHROPIC]!!.sequence
            assertTrue(secondSeq > firstSeq)

            // Resetting tuning clears confirmation.
            controller.resetTuning(Provider.CHATGPT)
            assertNull(controller.saveConfirmations.value[Provider.CHATGPT])
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun providerStatusDotColorMapsAllFourSemanticStatesInDarkAndLightThemes() {
        for (colors in listOf(DarkBookconverterColors, LightBookconverterColors)) {
            val verified = ProviderRow(Provider.OPENAI, hasKey = true, baseUrl = null, check = Check.Ok(5))
            val failed = ProviderRow(Provider.ANTHROPIC, hasKey = true, baseUrl = null, check = Check.Failed("Erro"))
            val configuredIdle = ProviderRow(Provider.OPENAI, hasKey = true, baseUrl = null, check = Check.Idle)
            val running = ProviderRow(Provider.OPENAI, hasKey = true, baseUrl = null, check = Check.Running)
            val signingIn = ProviderRow(Provider.CHATGPT, hasKey = false, baseUrl = null, check = Check.Idle, signingIn = true)
            val unconfigured = ProviderRow(Provider.GEMINI, hasKey = false, baseUrl = null, check = Check.Idle)

            assertEquals(colors.positive, providerStatusDotColor(verified, colors))
            assertEquals(colors.danger, providerStatusDotColor(failed, colors))
            assertEquals(colors.accent, providerStatusDotColor(configuredIdle, colors))
            assertEquals(colors.accent, providerStatusDotColor(running, colors))
            assertEquals(colors.accent, providerStatusDotColor(signingIn, colors))
            assertEquals(colors.textTertiary, providerStatusDotColor(unconfigured, colors))
        }
    }

    @Test
    fun secretInputsUseSharedSecretTextFieldWithoutRememberSaveable() {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/ui"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/ui"),
        )
        val uiRoot = candidates.firstOrNull { it.isDirectory }
            ?: error("ui directory not found from working directory ${File(".").absolutePath}")

        val providersSrc = File(uiRoot, "settings/ProvidersScreen.kt").readText()
        val settingsSrc = File(uiRoot, "settings/SettingsScreen.kt").readText()
        val secretFieldSrc = File(uiRoot, "components/SecretTextField.kt").readText()

        assertTrue("ProvidersScreen must use SecretTextField", providersSrc.contains("SecretTextField("))
        assertFalse(
            "ProvidersScreen must not use PasswordVisualTransformation directly",
            providersSrc.contains("PasswordVisualTransformation"),
        )
        assertTrue("SettingsScreen must use SecretTextField", settingsSrc.contains("SecretTextField("))
        assertFalse(
            "SettingsScreen must not use PasswordVisualTransformation directly",
            settingsSrc.contains("PasswordVisualTransformation"),
        )
        assertFalse(
            "SecretTextField must never use rememberSaveable for visibility or secret state",
            Regex("""(?:by|=)\s+rememberSaveable\b""").containsMatchIn(secretFieldSrc),
        )
        assertFalse(
            "ProvidersScreen key state must never use rememberSaveable",
            Regex("""var\s+key\s+by\s+rememberSaveable""").containsMatchIn(providersSrc),
        )
    }

    @Test
    fun localProviderSavesKeylessLanHttpVerifiesAndRejectsPublicHttp() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-local-provider-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settings = FakeProvidersSettings()
            val controller = createController(scope, settings, ioDispatcher = ioDispatcher)
            waitUntil { controller.rows.value.all { it.loaded } }

            // Public HTTP is rejected for LOCAL.
            val publicHttpErr = controller.save(Provider.LOCAL, key = "", baseUrl = "http://example.com/v1")
            assertNotNull(publicHttpErr)
            assertEquals(ProviderFieldErrorTarget.BASE_URL, controller.validationErrors.value[Provider.LOCAL]?.target)

            // Cloud providers still reject loopback HTTP.
            val cloudHttpErr = controller.save(Provider.OPENROUTER, key = "sk-or", baseUrl = "http://localhost:11434/v1")
            assertEquals("A URL base precisa começar com https://", cloudHttpErr)

            // LOCAL saves LAN HTTP with empty API key and allows verify().
            assertNull(controller.save(Provider.LOCAL, key = "", baseUrl = "http://192.168.1.50:11434/v1"))
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.LOCAL }
                row.hasKey && !row.hasStoredKey && row.baseUrl == "http://192.168.1.50:11434/v1"
            }

            controller.verify(Provider.LOCAL)
            waitUntil {
                controller.rows.value.first { it.provider == Provider.LOCAL }.check == Check.Ok(1)
            }

            // Optional API key can be added and removed without losing local server configuration.
            assertNull(controller.save(Provider.LOCAL, key = "local-token", baseUrl = "http://192.168.1.50:11434/v1"))
            waitUntil {
                controller.rows.value.first { it.provider == Provider.LOCAL }.hasStoredKey
            }
            controller.removeKey(Provider.LOCAL)
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.LOCAL }
                row.hasKey && !row.hasStoredKey
            }

            // Removing local server config unconfigures LOCAL completely.
            controller.removeLocalConfig()
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.LOCAL }
                !row.hasKey && row.baseUrl == null
            }
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun multiKeySaveReportsKeyCountAndRejectsDelimiterOnlyInputWithoutWipingSavedKeys() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-multikey-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorded = CopyOnWriteArrayList<String>()
            val settings = FakeProvidersSettings(
                onCall = { op -> recorded += op },
            )
            val controller = createController(scope, settings, ioDispatcher = ioDispatcher)
            waitUntil { controller.rows.value.all { it.loaded } }

            // Save comma- and newline-separated keys with duplicates.
            assertNull(controller.save(Provider.OPENAI, "sk-1, sk-2\nsk-1\n , sk-3 ", ""))
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.OPENAI }
                row.hasKey && row.keyCount == 3
            }

            // Delimiter-only input must trigger API_KEY validation error and preserve existing saved keys.
            recorded.clear()
            val err = controller.save(Provider.OPENAI, " , \n , ", "")
            assertEquals("Informe ao menos uma chave de API válida.", err)
            assertEquals(
                ProviderValidationError(ProviderFieldErrorTarget.API_KEY, "Informe ao menos uma chave de API válida."),
                controller.validationErrors.value[Provider.OPENAI],
            )
            assertTrue("Delimiter-only validation failure must not touch settings, got: $recorded", recorded.isEmpty())
            val preserved = controller.rows.value.first { it.provider == Provider.OPENAI }
            assertTrue(preserved.hasKey)
            assertEquals(3, preserved.keyCount)

            // Removing keys clears both hasKey and keyCount.
            controller.removeKey(Provider.OPENAI)
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.OPENAI }
                !row.hasKey && row.keyCount == 0
            }
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun providerStatusLineTextShowsSavedKeyCountForMultipleKeys() {
        val singleIdle = ProviderRow(Provider.OPENAI, hasKey = true, keyCount = 1, baseUrl = null, check = Check.Idle)
        val multiIdle = ProviderRow(Provider.OPENAI, hasKey = true, keyCount = 3, baseUrl = null, check = Check.Idle)
        val singleOk = ProviderRow(Provider.OPENAI, hasKey = true, keyCount = 1, baseUrl = null, check = Check.Ok(12))
        val multiOk = ProviderRow(Provider.OPENAI, hasKey = true, keyCount = 3, baseUrl = null, check = Check.Ok(12))

        assertEquals("Chave salva · verificar conexão", providerStatusLineText(singleIdle))
        assertEquals("3 chaves salvas · verificar conexão", providerStatusLineText(multiIdle))
        assertTrue(providerStatusLineText(singleOk).startsWith("Conectado · 12 modelos"))
        assertTrue(providerStatusLineText(multiOk).startsWith("Conectado · 3 chaves · 12 modelos"))
    }

    @Test
    fun apiKeySupportingTextShowsLiveParsedKeyCount() {
        assertEquals(
            "Separe várias chaves por vírgula ou quebra de linha para rotação automática em caso de limite ou erro.",
            apiKeySupportingText(rawKey = "", isLocal = false),
        )
        assertEquals(
            "Opcional. Se o servidor exigir autenticação, informe uma ou mais chaves separadas por vírgula ou quebra de linha.",
            apiKeySupportingText(rawKey = " \n , ", isLocal = true),
        )
        assertEquals(
            "1 chave pronta para salvar · Separe várias chaves por vírgula ou quebra de linha",
            apiKeySupportingText(rawKey = "sk-only", isLocal = false),
        )
        assertEquals(
            "3 chaves prontas para salvar · Separe várias chaves por vírgula ou quebra de linha",
            apiKeySupportingText(rawKey = "sk-1\nsk-2\nsk-1\nsk-3", isLocal = false),
        )
        assertEquals(
            "2 chaves prontas para salvar · Opcional · Separe várias chaves por vírgula ou quebra de linha",
            apiKeySupportingText(rawKey = "tok-1, tok-2", isLocal = true),
        )
    }

    @Test
    fun providersScreenUsesEditorialTopBarForHeadingSemantics() {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/ui/settings/ProvidersScreen.kt"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/ui/settings/ProvidersScreen.kt"),
        )
        val providersSrc = (candidates.firstOrNull { it.isFile } ?: error("ProvidersScreen.kt not found")).readText()

        assertTrue(
            "ProvidersScreen must use EditorialTopBar for heading semantics and 48 dp back target",
            providersSrc.contains("EditorialTopBar("),
        )
    }

    @Test
    fun validateProviderTuningParsesOptionalSamplingAndRejectsOutOfRange() {
        val blank = validateProviderTuning("4", "0", "3000", "", "   ")
        assertTrue(blank is ProviderTuningValidation.Valid)
        val blankTuning = (blank as ProviderTuningValidation.Valid).tuning
        assertNull(blankTuning.temperature)
        assertNull(blankTuning.topP)

        val validDecimals = validateProviderTuning("4", "0", "3000", "0,75", "0.9")
        assertTrue(validDecimals is ProviderTuningValidation.Valid)
        val validTuning = (validDecimals as ProviderTuningValidation.Valid).tuning
        assertEquals(0.75, validTuning.temperature!!, 1e-6)
        assertEquals(0.9, validTuning.topP!!, 1e-6)

        val badTemp = validateProviderTuning("4", "0", "3000", "2.5", "0.9")
        assertTrue(badTemp is ProviderTuningValidation.Invalid)
        assertEquals(ProviderFieldErrorTarget.TEMPERATURE, (badTemp as ProviderTuningValidation.Invalid).target)

        val badTopP = validateProviderTuning("4", "0", "3000", "0.7", "1.2")
        assertTrue(badTopP is ProviderTuningValidation.Invalid)
        assertEquals(ProviderFieldErrorTarget.TOP_P, (badTopP as ProviderTuningValidation.Invalid).target)

        val nonNumeric = validateProviderTuning("4", "0", "3000", "abc", "")
        assertTrue(nonNumeric is ProviderTuningValidation.Invalid)
        assertEquals(ProviderFieldErrorTarget.TEMPERATURE, (nonNumeric as ProviderTuningValidation.Invalid).target)
    }

    @Test
    fun controllerPersistsAndResetsSamplingAndOmitsForChatGpt() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-sampling-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settings = FakeProvidersSettings(keys = mutableMapOf(Provider.OPENAI to "sk-test"))
            val controller = createController(scope, settings, ioDispatcher = ioDispatcher)
            waitUntil { controller.rows.value.first { it.provider == Provider.OPENAI }.loaded }

            val err = controller.save(
                p = Provider.OPENAI,
                key = "",
                baseUrl = "",
                concurrencyInput = "4",
                intervalMsInput = "0",
                chunkCharsInput = "3000",
                temperatureInput = "0.6",
                topPInput = "0.85",
            )
            assertNull(err)
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.OPENAI }
                row.temperature == 0.6 && row.topP == 0.85
            }

            // ChatGPT ignores sampling inputs even if passed.
            val chatGptErr = controller.saveTuning(
                p = Provider.CHATGPT,
                concurrencyInput = "2",
                intervalMsInput = "0",
                chunkCharsInput = "3000",
                temperatureInput = "0.7",
                topPInput = "0.9",
            )
            assertNull(chatGptErr)
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.CHATGPT }
                row.maxConcurrency == 2 && row.temperature == null && row.topP == null
            }

            controller.resetTuning(Provider.OPENAI)
            waitUntil {
                val row = controller.rows.value.first { it.provider == Provider.OPENAI }
                row.temperature == null && row.topP == null
            }
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }
}
