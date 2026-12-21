package io.github.playertwo1.bookconverter.ui.quicktranslate

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.Translation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class QuickTranslateControllerTest {

    private class FakeSettingsGateway(
        val keys: MutableSet<Provider> = mutableSetOf(),
        override var lastProvider: Provider? = null,
        val lastModels: MutableMap<Provider, String> = mutableMapOf(),
        val consentedProviders: MutableSet<Provider> = mutableSetOf(),
        val clients: MutableMap<Provider, ProviderClient> = mutableMapOf(),
    ) : QuickTranslateSettingsGateway {
        private val rejected = mutableMapOf<Pair<Provider, String>, MutableSet<String>>()

        override fun hasKey(provider: Provider): Boolean = provider in keys

        override fun lastModel(provider: Provider): String? = lastModels[provider]

        override fun setLastModel(provider: Provider, model: String) {
            lastModels[provider] = model
        }

        override fun consented(provider: Provider): Boolean = provider in consentedProviders

        override fun setConsented(provider: Provider) {
            consentedProviders += provider
        }

        override fun rejectedEfforts(provider: Provider, model: String): Set<String> =
            rejected[provider to model].orEmpty()

        override fun rejectEffort(provider: Provider, model: String, effort: String) {
            rejected.getOrPut(provider to model) { mutableSetOf() } += effort
        }

        override fun client(provider: Provider): ProviderClient? =
            if (provider in keys) clients[provider] else null
    }

    private class FakeProviderClient(
        var listModelsBlock: () -> List<String> = { listOf("gpt-4o-mini", "gpt-4o") },
        var translateBlock: (model: String, system: String, text: String, effort: String?) -> Translation = { model, _, text, _ ->
            Translation(text = "PT:$text", inputTokens = 10, outputTokens = 20, model = model)
        },
    ) : ProviderClient {
        override fun listModels(): List<String> = listModelsBlock()
        override fun translate(model: String, system: String, text: String, effort: String?): Translation =
            translateBlock(model, system, text, effort)
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    @Test
    fun refreshSettingsPopulatesAvailableProvidersKeepsActiveSelectionAndLoadsModels() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val settings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.OPENAI, Provider.ANTHROPIC),
            lastProvider = Provider.OPENAI,
            clients = mutableMapOf(
                Provider.OPENAI to FakeProviderClient(
                    listModelsBlock = { listOf("gpt-4o-mini", "text-embedding-3-small", "gpt-4o") },
                ),
                Provider.ANTHROPIC to FakeProviderClient(
                    listModelsBlock = { listOf("claude-3-5-sonnet-20241022", "claude-3-5-haiku-20241022") },
                ),
            ),
        )
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = settings,
                ioDispatcher = Dispatchers.Unconfined,
            )

            controller.refreshSettings()
            assertEquals(listOf(Provider.OPENAI, Provider.ANTHROPIC), controller.state.value.availableProviders)
            assertEquals(Provider.OPENAI, controller.state.value.selectedProvider)
            assertEquals(listOf("gpt-4o-mini", "gpt-4o"), controller.state.value.availableModels)
            assertEquals("gpt-4o-mini", controller.state.value.selectedModel)
            assertTrue(controller.state.value.hasCredentials)
            assertFalse(controller.state.value.isLoadingModels)
            assertNull(controller.state.value.modelsError)

            // Switch to Anthropic and refresh again; active selection must be preserved.
            controller.selectProvider(Provider.ANTHROPIC)
            assertEquals(Provider.ANTHROPIC, settings.lastProvider)
            assertEquals(Provider.ANTHROPIC, controller.state.value.selectedProvider)
            assertEquals("claude-3-5-sonnet-20241022", controller.state.value.selectedModel)
            assertEquals("claude-3-5-sonnet-20241022", settings.lastModel(Provider.ANTHROPIC))

            controller.selectModel("claude-3-5-haiku-20241022")
            assertEquals("claude-3-5-haiku-20241022", settings.lastModel(Provider.ANTHROPIC))
            assertEquals("Claude (claude-3-5-haiku-20241022)", controller.state.value.providerLabel)

            controller.refreshSettings()
            assertEquals(Provider.ANTHROPIC, controller.state.value.selectedProvider)
            assertEquals("claude-3-5-haiku-20241022", controller.state.value.selectedModel)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun refreshSettingsFallsBackWhenActiveRemovedAndClearsWhenNoProvidersConfigured() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val settings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.OPENAI, Provider.GEMINI),
            lastProvider = Provider.GEMINI,
            clients = mutableMapOf(
                Provider.OPENAI to FakeProviderClient(listModelsBlock = { listOf("gpt-4o") }),
                Provider.GEMINI to FakeProviderClient(listModelsBlock = { listOf("gemini-2.5-flash") }),
            ),
        )
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = settings,
                ioDispatcher = Dispatchers.Unconfined,
            )

            controller.refreshSettings()
            assertEquals(Provider.GEMINI, controller.state.value.selectedProvider)

            settings.keys.remove(Provider.GEMINI)
            controller.refreshSettings()
            assertEquals(listOf(Provider.OPENAI), controller.state.value.availableProviders)
            assertEquals(Provider.OPENAI, controller.state.value.selectedProvider)
            assertEquals("gpt-4o", controller.state.value.selectedModel)

            settings.keys.clear()
            controller.refreshSettings()
            assertTrue(controller.state.value.availableProviders.isEmpty())
            assertNull(controller.state.value.selectedProvider)
            assertNull(controller.state.value.selectedModel)
            assertTrue(controller.state.value.availableModels.isEmpty())
            assertFalse(controller.state.value.hasCredentials)
            assertFalse(controller.state.value.isLoadingModels)
            assertNull(controller.state.value.modelsError)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun modelLoadFailureSetsModelsErrorAndRetryModelsRecovers() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val shouldFail = AtomicBoolean(true)
        val serverError = ProviderError(503, "Service unavailable", ErrorKind.SERVER)
        val settings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.OPENAI),
            lastProvider = Provider.OPENAI,
            clients = mutableMapOf(
                Provider.OPENAI to FakeProviderClient(
                    listModelsBlock = {
                        if (shouldFail.get()) {
                            throw serverError
                        }
                        listOf("gpt-4o-mini", "gpt-4o")
                    },
                ),
            ),
        )
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = settings,
                ioDispatcher = Dispatchers.Unconfined,
            )

            controller.refreshSettings()
            assertFalse(controller.state.value.isLoadingModels)
            assertEquals(serverError.userMessage, controller.state.value.modelsError)
            assertTrue(controller.state.value.availableModels.isEmpty())

            shouldFail.set(false)
            controller.retryModels()
            assertFalse(controller.state.value.isLoadingModels)
            assertNull(controller.state.value.modelsError)
            assertEquals(listOf("gpt-4o-mini", "gpt-4o"), controller.state.value.availableModels)
            assertEquals("gpt-4o-mini", controller.state.value.selectedModel)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun translateFallsBackToDefaultModelWhenNoModelSelectedAndListModelsFails() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val usedModels = CopyOnWriteArrayList<String>()
        val settings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.ANTHROPIC),
            lastProvider = Provider.ANTHROPIC,
            consentedProviders = mutableSetOf(Provider.ANTHROPIC),
            clients = mutableMapOf(
                Provider.ANTHROPIC to FakeProviderClient(
                    listModelsBlock = { throw RuntimeException("offline") },
                    translateBlock = { model, _, text, _ ->
                        usedModels += model
                        Translation(text = "Traduzido: $text", inputTokens = 5, outputTokens = 7, model = model)
                    },
                ),
            ),
        )
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = settings,
                ioDispatcher = Dispatchers.Unconfined,
            )
            controller.setSourceText("Hello world")
            controller.translate()

            assertEquals(listOf("claude-3-5-haiku-20241022"), usedModels)
            assertEquals("claude-3-5-haiku-20241022", settings.lastModel(Provider.ANTHROPIC))
            assertEquals("claude-3-5-haiku-20241022", controller.state.value.selectedModel)
            assertEquals("Traduzido: Hello world", controller.state.value.translatedText)
            assertFalse(controller.state.value.isTranslating)
            assertNull(controller.state.value.errorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun translateGatesOnConsentUntilAccepted() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val translateCalls = AtomicInteger(0)
        val settings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.OPENAI),
            lastProvider = Provider.OPENAI,
            lastModels = mutableMapOf(Provider.OPENAI to "gpt-4o-mini"),
            clients = mutableMapOf(
                Provider.OPENAI to FakeProviderClient(
                    translateBlock = { model, _, text, _ ->
                        translateCalls.incrementAndGet()
                        Translation(text = "PT: $text", inputTokens = 1, outputTokens = 2, model = model)
                    },
                ),
            ),
        )
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = settings,
                ioDispatcher = Dispatchers.Unconfined,
            )
            controller.refreshSettings()
            controller.setSourceText("Hello consent")

            controller.translate()
            assertTrue(controller.state.value.askConsent)
            assertFalse(settings.consented(Provider.OPENAI))
            assertEquals(0, translateCalls.get())

            controller.dismissConsent()
            assertFalse(controller.state.value.askConsent)
            assertFalse(settings.consented(Provider.OPENAI))
            assertEquals(0, translateCalls.get())

            controller.translate()
            assertTrue(controller.state.value.askConsent)

            controller.acceptConsent()
            assertFalse(controller.state.value.askConsent)
            assertTrue(settings.consented(Provider.OPENAI))
            assertEquals(1, translateCalls.get())
            assertEquals("PT: Hello consent", controller.state.value.translatedText)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelTranslationStopsRemainingBlocksResetsStateWithNoErrorAndIgnoresLateResults() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-quick-translate-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val firstBlockStarted = CountDownLatch(1)
        val releaseFirstBlock = CountDownLatch(1)
        val blockCalls = AtomicInteger(0)

        val settings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.OPENAI, Provider.ANTHROPIC),
            lastProvider = Provider.OPENAI,
            lastModels = mutableMapOf(Provider.OPENAI to "gpt-4o-mini"),
            consentedProviders = mutableSetOf(Provider.OPENAI),
            clients = mutableMapOf(
                Provider.OPENAI to FakeProviderClient(
                    listModelsBlock = { listOf("gpt-4o-mini", "gpt-4o") },
                    translateBlock = { model, _, text, _ ->
                        val call = blockCalls.incrementAndGet()
                        if (call == 1) {
                            firstBlockStarted.countDown()
                            releaseFirstBlock.await(3, TimeUnit.SECONDS)
                        }
                        Translation(text = "Late result $call: ${text.take(10)}", inputTokens = 1, outputTokens = 2, model = model)
                    },
                ),
                Provider.ANTHROPIC to FakeProviderClient(
                    listModelsBlock = { listOf("claude-3-5-haiku-20241022") },
                ),
            ),
        )
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = settings,
                ioDispatcher = ioDispatcher,
            )
            controller.refreshSettings()
            waitUntil { !controller.state.value.isLoadingModels }

            // Create text that splits into 3 blocks (> 6000 chars across paragraphs).
            val longText = List(3) { idx -> "Paragraph $idx " + "a".repeat(2500) }.joinToString("\n\n")
            controller.setSourceText(longText)
            controller.translate()

            assertTrue(firstBlockStarted.await(3, TimeUnit.SECONDS))
            assertTrue(controller.state.value.isTranslating)

            // Provider and model changes must be ignored while translating.
            controller.selectProvider(Provider.ANTHROPIC)
            controller.selectModel("gpt-4o")
            assertEquals(Provider.OPENAI, controller.state.value.selectedProvider)
            assertEquals("gpt-4o-mini", controller.state.value.selectedModel)

            // Cancel while block 1 is in flight.
            controller.cancelTranslation()
            assertFalse(controller.state.value.isTranslating)
            assertNull(controller.state.value.progressText)
            assertNull(controller.state.value.errorMessage)
            assertEquals("Tradução cancelada.", controller.state.value.statusMessage)

            // Release the blocking first call and verify remaining blocks do not run and late results are ignored.
            releaseFirstBlock.countDown()
            delay(150L)
            assertEquals(1, blockCalls.get())
            assertEquals("", controller.state.value.translatedText)
            assertFalse(controller.state.value.isTranslating)
            assertNull(controller.state.value.errorMessage)
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun translateFallbackWithPriorConsentClearsStaleModelAndFallsBackWhenListModelsFails() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val usedModels = CopyOnWriteArrayList<String>()
        val settings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.OPENAI, Provider.ANTHROPIC),
            lastProvider = Provider.OPENAI,
            lastModels = mutableMapOf(Provider.OPENAI to "gpt-4o"),
            consentedProviders = mutableSetOf(Provider.OPENAI, Provider.ANTHROPIC),
            clients = mutableMapOf(
                Provider.OPENAI to FakeProviderClient(
                    listModelsBlock = { listOf("gpt-4o", "gpt-4o-mini") },
                ),
                Provider.ANTHROPIC to FakeProviderClient(
                    listModelsBlock = { throw RuntimeException("offline") },
                    translateBlock = { model, _, text, _ ->
                        usedModels += model
                        Translation(text = "Claude: $text", inputTokens = 4, outputTokens = 6, model = model)
                    },
                ),
            ),
        )
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = settings,
                ioDispatcher = Dispatchers.Unconfined,
            )
            controller.refreshSettings()
            assertEquals(Provider.OPENAI, controller.state.value.selectedProvider)
            assertEquals("gpt-4o", controller.state.value.selectedModel)
            assertEquals(listOf("gpt-4o", "gpt-4o-mini"), controller.state.value.availableModels)

            // Remove active provider credentials without calling refreshSettings().
            settings.keys.remove(Provider.OPENAI)
            controller.setSourceText("Hello fallback")
            controller.translate()

            assertEquals(listOf("claude-3-5-haiku-20241022"), usedModels)
            assertEquals(Provider.ANTHROPIC, controller.state.value.selectedProvider)
            assertEquals("claude-3-5-haiku-20241022", controller.state.value.selectedModel)
            assertEquals("Claude (claude-3-5-haiku-20241022)", controller.state.value.providerLabel)
            assertTrue(controller.state.value.availableModels.isEmpty())
            assertEquals("claude-3-5-haiku-20241022", settings.lastModel(Provider.ANTHROPIC))
            assertEquals("Claude: Hello fallback", controller.state.value.translatedText)
            assertFalse(controller.state.value.isTranslating)
            assertNull(controller.state.value.errorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun translateFallbackWithConsentPromptClearsStaleModelBeforeAndAfterAcceptConsent() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val usedModels = CopyOnWriteArrayList<String>()
        val settings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.OPENAI, Provider.ANTHROPIC),
            lastProvider = Provider.OPENAI,
            lastModels = mutableMapOf(
                Provider.OPENAI to "gpt-4o",
                Provider.ANTHROPIC to "claude-3-5-sonnet-20241022",
            ),
            consentedProviders = mutableSetOf(Provider.OPENAI),
            clients = mutableMapOf(
                Provider.OPENAI to FakeProviderClient(
                    listModelsBlock = { listOf("gpt-4o", "gpt-4o-mini") },
                ),
                Provider.ANTHROPIC to FakeProviderClient(
                    listModelsBlock = { listOf("claude-3-5-sonnet-20241022", "claude-3-5-haiku-20241022") },
                    translateBlock = { model, _, text, _ ->
                        usedModels += model
                        Translation(text = "Claude: $text", inputTokens = 3, outputTokens = 5, model = model)
                    },
                ),
            ),
        )
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = settings,
                ioDispatcher = Dispatchers.Unconfined,
            )
            controller.refreshSettings()
            assertEquals(Provider.OPENAI, controller.state.value.selectedProvider)
            assertEquals("gpt-4o", controller.state.value.selectedModel)

            // Remove active provider credentials; fallback provider has not been consented yet.
            settings.keys.remove(Provider.OPENAI)
            controller.setSourceText("Hello consent fallback")
            controller.translate()

            assertTrue(controller.state.value.askConsent)
            assertEquals(Provider.ANTHROPIC, controller.state.value.selectedProvider)
            assertEquals("claude-3-5-sonnet-20241022", controller.state.value.selectedModel)
            assertEquals("Claude (claude-3-5-sonnet-20241022)", controller.state.value.providerLabel)
            assertTrue(controller.state.value.availableModels.isEmpty())
            assertNull(controller.state.value.modelsError)
            assertTrue(usedModels.isEmpty())

            controller.acceptConsent()
            assertFalse(controller.state.value.askConsent)
            assertTrue(settings.consented(Provider.ANTHROPIC))
            assertEquals(listOf("claude-3-5-sonnet-20241022"), usedModels)
            assertEquals("Claude: Hello consent fallback", controller.state.value.translatedText)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun translateFallbackQueriesAndRecordsRejectedEffortsOnlyUnderFallbackProviderAndModel() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val queriedPairs = CopyOnWriteArrayList<Pair<Provider, String>>()
        val rejectedPairs = CopyOnWriteArrayList<Triple<Provider, String, String>>()
        val translateModels = CopyOnWriteArrayList<Pair<String, String?>>()

        val baseSettings = FakeSettingsGateway(
            keys = mutableSetOf(Provider.OPENAI, Provider.GEMINI),
            lastProvider = Provider.OPENAI,
            lastModels = mutableMapOf(
                Provider.OPENAI to "gpt-4o",
                Provider.GEMINI to "gemini-2.5-flash",
            ),
            consentedProviders = mutableSetOf(Provider.OPENAI, Provider.GEMINI),
            clients = mutableMapOf(
                Provider.OPENAI to FakeProviderClient(
                    listModelsBlock = { listOf("gpt-4o") },
                ),
                Provider.GEMINI to FakeProviderClient(
                    listModelsBlock = { listOf("gemini-2.5-flash") },
                    translateBlock = { model, _, text, effort ->
                        translateModels += model to effort
                        if (effort != null) {
                            throw ProviderError(400, "effort not supported", ErrorKind.EFFORT_REJECTED)
                        }
                        Translation(text = "Gemini: $text", inputTokens = 2, outputTokens = 3, model = model)
                    },
                ),
            ),
        )
        val trackingSettings = object : QuickTranslateSettingsGateway by baseSettings {
            override fun rejectedEfforts(provider: Provider, model: String): Set<String> {
                queriedPairs += provider to model
                return baseSettings.rejectedEfforts(provider, model)
            }

            override fun rejectEffort(provider: Provider, model: String, effort: String) {
                rejectedPairs += Triple(provider, model, effort)
                baseSettings.rejectEffort(provider, model, effort)
            }
        }
        try {
            val controller = QuickTranslateController(
                scope = scope,
                settings = trackingSettings,
                ioDispatcher = Dispatchers.Unconfined,
            )
            controller.refreshSettings()
            assertEquals(Provider.OPENAI, controller.state.value.selectedProvider)
            assertEquals("gpt-4o", controller.state.value.selectedModel)

            baseSettings.keys.remove(Provider.OPENAI)
            controller.setSourceText("Hello effort fallback")
            controller.translate()

            assertEquals(
                listOf("gemini-2.5-flash" to "medium", "gemini-2.5-flash" to null),
                translateModels,
            )
            assertEquals(listOf(Provider.GEMINI to "gemini-2.5-flash"), queriedPairs)
            assertEquals(
                listOf(
                    Triple(Provider.GEMINI, "gemini-2.5-flash", "medium"),
                    Triple(Provider.GEMINI, "gemini-2.5-flash", "effort"),
                ),
                rejectedPairs,
            )
            assertTrue(baseSettings.rejectedEfforts(Provider.GEMINI, "gpt-4o").isEmpty())
            assertEquals("Gemini: Hello effort fallback", controller.state.value.translatedText)
        } finally {
            scope.cancel()
        }
    }
}
