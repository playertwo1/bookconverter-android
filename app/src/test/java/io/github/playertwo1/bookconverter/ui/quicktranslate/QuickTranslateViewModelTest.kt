package io.github.playertwo1.bookconverter.ui.quicktranslate

import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.data.DriveUploadGateway
import io.github.playertwo1.bookconverter.data.PdfExporter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class QuickTranslateViewModelTest {

    private class FakeSettingsGateway(
        override var lastProvider: Provider? = Provider.OPENAI,
        private val keys: MutableSet<Provider> = mutableSetOf(Provider.OPENAI),
        private val models: MutableMap<Provider, String> = mutableMapOf(Provider.OPENAI to "gpt-4o-mini"),
        private val consentedProviders: MutableSet<Provider> = keys.toMutableSet(),
        private val rejected: MutableMap<Pair<Provider, String>, MutableSet<String>> = mutableMapOf(),
        var clientFactory: (Provider) -> ProviderClient? = { provider ->
            if (provider !in keys) {
                null
            } else {
                object : ProviderClient {
                    override fun listModels(): List<String> = listOfNotNull(models[provider], "gpt-4o-mini").distinct()
                    override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation = Translation(text = "Traduzido: $text", inputTokens = 10, outputTokens = 12, model = model)
                }
            }
        },
        var onCall: (String) -> Unit = {},
    ) : QuickTranslateSettingsGateway {
        override fun hasKey(provider: Provider): Boolean {
            onCall("hasKey:$provider")
            return provider in keys
        }

        override fun lastModel(provider: Provider): String? {
            onCall("lastModel:$provider")
            return models[provider]
        }

        override fun setLastModel(provider: Provider, model: String) {
            onCall("setLastModel:$provider:$model")
            models[provider] = model
        }

        override fun consented(provider: Provider): Boolean {
            onCall("consented:$provider")
            return provider in consentedProviders
        }

        override fun setConsented(provider: Provider) {
            onCall("setConsented:$provider")
            consentedProviders += provider
        }

        override fun client(provider: Provider): ProviderClient? {
            onCall("client:$provider")
            return clientFactory(provider)
        }

        override fun rejectedEfforts(provider: Provider, model: String): Set<String> {
            onCall("rejectedEfforts:$provider:$model")
            return rejected[provider to model]?.toSet().orEmpty()
        }

        override fun rejectEffort(provider: Provider, model: String, effort: String) {
            onCall("rejectEffort:$provider:$model:$effort")
            rejected.getOrPut(provider to model) { mutableSetOf() }.add(effort)
        }
    }

    private class FakeDriveGateway(
        private val connected: Boolean,
        private val folderName: String = "Traduções",
        private val onCall: (String) -> Unit = {},
        private val onIsConnected: () -> Unit = {},
        private val onUpload: (String, String) -> DriveUploadedFile = { fileName, _ ->
            DriveUploadedFile(id = "file-1", name = fileName, webViewLink = null)
        },
    ) : DriveUploadGateway {
        override val isConnected: Boolean
            get() {
                onCall("isConnected")
                onIsConnected()
                return connected
            }

        override val selectedFolderName: String
            get() {
                onCall("selectedFolderName")
                return folderName
            }

        override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile {
            onCall("uploadFile:$fileName")
            return onUpload(fileName, mimeType)
        }

        override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile {
            onCall("uploadBytes:$fileName")
            return onUpload(fileName, mimeType)
        }
    }

    private fun createController(
        scope: CoroutineScope,
        state: MutableStateFlow<QuickTranslateUiState>,
        settings: QuickTranslateSettingsGateway,
        ioDispatcher: CoroutineDispatcher,
        createDriveGateway: () -> DriveUploadGateway = { FakeDriveGateway(connected = false) },
    ): QuickTranslateController = QuickTranslateController(
        scope = scope,
        settings = settings,
        stateFlow = state,
        ioDispatcher = ioDispatcher,
        exportCoordinator = QuickTranslateExportCoordinator(state),
        createDriveGateway = createDriveGateway,
        loadSeriesContext = { emptyList<io.github.playertwo1.bookconverter.core.translate.GlossaryTerm>() to null },
        withTempPdf = { text, title, block ->
            PdfExporter.withTempPdf(
                exportsDir = File(System.getProperty("java.io.tmpdir").orEmpty()),
                text = text,
                title = title,
                writer = { content, out, _ -> out.write(content.toByteArray()) },
            ) { tempOut ->
                block(tempOut)
            }
        },
    )

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Timed out waiting for condition after ${timeoutMs}ms")
            }
            delay(10L)
        }
    }

    @Test
    fun refreshSettingsTranslateAndUploadRunAllBlockingCallsOnIoDispatcher() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-quick-translate-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val recordedThreads = CopyOnWriteArrayList<Pair<String, String>>()

        try {
            val state = MutableStateFlow(
                QuickTranslateUiState(
                    title = "Capitulo 1",
                    sourceText = "Hello world",
                ),
            )
            val settings = FakeSettingsGateway(
                lastProvider = Provider.OPENAI,
                keys = mutableSetOf(Provider.OPENAI),
                models = mutableMapOf(), // force listModels + setLastModel
                onCall = { op -> recordedThreads += op to Thread.currentThread().name },
            )
            val controller = createController(
                scope = scope,
                state = state,
                settings = settings,
                ioDispatcher = ioDispatcher,
                createDriveGateway = {
                    recordedThreads += "createDriveGateway" to Thread.currentThread().name
                    FakeDriveGateway(
                        connected = true,
                        folderName = "Meus Livros",
                        onCall = { op -> recordedThreads += op to Thread.currentThread().name },
                    )
                },
            )

            controller.refreshSettings()
            awaitCondition { state.value.providerLabel == "OpenAI (gpt-4o-mini)" }
            assertTrue(state.value.hasCredentials)

            controller.translate()
            awaitCondition { !state.value.isTranslating && state.value.translatedText.isNotBlank() }
            assertEquals("Traduzido: Hello world", state.value.translatedText)
            assertNull(state.value.errorMessage)

            controller.uploadToDrive(ExportFormat.TXT)
            awaitCondition { !state.value.isUploadingToDrive && state.value.statusMessage != null }
            assertEquals("Enviado para o Google Drive (Meus Livros): Capitulo 1.txt", state.value.statusMessage)
            assertNull(state.value.errorMessage)

            assertTrue("Expected settings and Drive calls to be recorded", recordedThreads.isNotEmpty())
            val offIoCalls = recordedThreads.filter { (_, thread) -> !thread.startsWith("test-quick-translate-io") }
            assertTrue("All settings/Drive calls must run on IO executor, but saw: $offIoCalls", offIoCalls.isEmpty())
        } finally {
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun uploadToDriveShowsDisconnectedErrorAndGuardsConcurrentTapsDuringAsyncCheck() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-quick-drive-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val checkStarted = CountDownLatch(1)
        val allowCheckFinish = CountDownLatch(1)
        val createCount = AtomicInteger(0)

        try {
            val state = MutableStateFlow(
                QuickTranslateUiState(
                    title = "Nota",
                    translatedText = "Texto traduzido",
                ),
            )
            val controller = createController(
                scope = scope,
                state = state,
                settings = FakeSettingsGateway(),
                ioDispatcher = ioDispatcher,
                createDriveGateway = {
                    createCount.incrementAndGet()
                    FakeDriveGateway(
                        connected = false,
                        onIsConnected = {
                            checkStarted.countDown()
                            allowCheckFinish.await(5, TimeUnit.SECONDS)
                        },
                    )
                },
            )

            val firstJob = controller.uploadToDrive(ExportFormat.TXT)
            assertTrue(checkStarted.await(5, TimeUnit.SECONDS))
            assertTrue(state.value.isUploadingToDrive)

            // Concurrent tap while async isConnected check is in flight must be ignored
            val secondJob = controller.uploadToDrive(ExportFormat.TXT)
            assertNull(secondJob)
            assertEquals(1, createCount.get())

            allowCheckFinish.countDown()
            firstJob?.join()

            assertFalse(state.value.isUploadingToDrive)
            assertNull(state.value.statusMessage)
            assertEquals("Conecte o Google Drive em Ajustes primeiro.", state.value.errorMessage)
        } finally {
            allowCheckFinish.countDown()
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun refreshSettingsCancelsPriorSlowRefreshSoStaleResultCannotOverwriteNewerState() = runBlocking {
        val ioExecutor = Executors.newFixedThreadPool(2) { r -> Thread(r, "test-quick-refresh-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val callCount = AtomicInteger(0)

        try {
            val state = MutableStateFlow(QuickTranslateUiState())
            val settings = FakeSettingsGateway(
                lastProvider = Provider.OPENAI,
                keys = mutableSetOf(Provider.OPENAI),
                models = mutableMapOf(Provider.OPENAI to "stale-model"),
                onCall = { op ->
                    if (op == "lastModel:OPENAI" && callCount.incrementAndGet() == 1) {
                        firstStarted.countDown()
                        releaseFirst.await(5, TimeUnit.SECONDS)
                    }
                },
            )
            val controller = createController(
                scope = scope,
                state = state,
                settings = settings,
                ioDispatcher = ioDispatcher,
            )

            controller.refreshSettings()
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

            // Update saved model and trigger a second refresh; first refresh must be cancelled
            settings.setLastModel(Provider.OPENAI, "fresh-model")
            controller.refreshSettings()
            awaitCondition { state.value.providerLabel == "OpenAI (fresh-model)" }

            releaseFirst.countDown()
            delay(100L)

            assertEquals("OpenAI (fresh-model)", state.value.providerLabel)
            assertTrue(state.value.hasCredentials)
        } finally {
            releaseFirst.countDown()
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun translateHandlesEffortRejectionAndCancellationSafely() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-quick-translate-cancel-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val translateStarted = CountDownLatch(1)
        val releaseTranslate = CountDownLatch(1)
        val recordedThreads = CopyOnWriteArrayList<Pair<String, String>>()

        try {
            val state = MutableStateFlow(QuickTranslateUiState(sourceText = "Hello"))
            val settings = FakeSettingsGateway(
                lastProvider = Provider.OPENAI,
                keys = mutableSetOf(Provider.OPENAI),
                models = mutableMapOf(Provider.OPENAI to "gpt-4o-mini"),
                onCall = { op -> recordedThreads += op to Thread.currentThread().name },
            )
            settings.clientFactory = {
                object : ProviderClient {
                    override fun listModels(): List<String> = listOf("gpt-4o-mini")
                    override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                        if (effort != null) {
                            throw ProviderError(400, "Effort unsupported", ErrorKind.EFFORT_REJECTED)
                        }
                        translateStarted.countDown()
                        releaseTranslate.await(5, TimeUnit.SECONDS)
                        return Translation(text = "Olá", inputTokens = 5, outputTokens = 5, model = model)
                    }
                }
            }

            val controller = createController(
                scope = scope,
                state = state,
                settings = settings,
                ioDispatcher = ioDispatcher,
            )

            controller.translate()
            assertTrue(translateStarted.await(5, TimeUnit.SECONDS))
            assertTrue(state.value.isTranslating)

            controller.cancelTranslation()
            assertFalse(state.value.isTranslating)
            assertNull(state.value.progressText)

            releaseTranslate.countDown()
            delay(100L)

            assertFalse(state.value.isTranslating)
            assertNull(state.value.errorMessage)
            assertTrue(
                "rejectEffort must run on IO executor",
                recordedThreads.any { (op, thread) -> op.startsWith("rejectEffort:") && thread.startsWith("test-quick-translate-cancel-io") },
            )
        } finally {
            releaseTranslate.countDown()
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun unsavedTranslationSetsShouldConfirmExitAndClearsOnSaveOrExport() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-quick-exit-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        try {
            val state = MutableStateFlow(QuickTranslateUiState(sourceText = "Hello world"))
            val controller = createController(
                scope = scope,
                state = state,
                settings = FakeSettingsGateway(),
                ioDispatcher = ioDispatcher,
                createDriveGateway = { FakeDriveGateway(connected = true, folderName = "Pasta") },
            )

            assertFalse(state.value.shouldConfirmExit)

            controller.translate()
            awaitCondition { !state.value.isTranslating && state.value.translatedText.isNotBlank() }
            assertTrue(state.value.hasUnsavedTranslation)
            assertTrue(state.value.shouldConfirmExit)

            controller.markTranslationSaved()
            assertFalse(state.value.hasUnsavedTranslation)
            assertFalse(state.value.shouldConfirmExit)

            controller.setTranslatedText("Texto editado")
            assertTrue(state.value.hasUnsavedTranslation)
            assertTrue(state.value.shouldConfirmExit)

            controller.uploadToDrive(ExportFormat.TXT)
            awaitCondition { !state.value.isUploadingToDrive && state.value.statusMessage != null }
            assertFalse(state.value.hasUnsavedTranslation)
            assertFalse(state.value.shouldConfirmExit)
        } finally {
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun cancelAllActiveWorkCancelsInFlightDriveUploadAndResetsBusyFlags() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-quick-cancel-all-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val uploadStarted = CountDownLatch(1)
        val releaseUpload = CountDownLatch(1)

        try {
            val state = MutableStateFlow(QuickTranslateUiState(translatedText = "Traduzido"))
            val controller = createController(
                scope = scope,
                state = state,
                settings = FakeSettingsGateway(),
                ioDispatcher = ioDispatcher,
                createDriveGateway = {
                    FakeDriveGateway(
                        connected = true,
                        onUpload = { name, _ ->
                            uploadStarted.countDown()
                            releaseUpload.await(5, TimeUnit.SECONDS)
                            DriveUploadedFile(id = "1", name = name, webViewLink = null)
                        },
                    )
                },
            )

            val job = controller.uploadToDrive(ExportFormat.TXT)
            assertTrue(uploadStarted.await(5, TimeUnit.SECONDS))
            assertTrue(state.value.isUploadingToDrive)
            assertTrue(state.value.shouldConfirmExit)

            controller.cancelAllActiveWork()
            assertTrue(job?.isCancelled == true)
            assertFalse(state.value.isUploadingToDrive)
            assertFalse(state.value.isTranslating)
            assertFalse(state.value.isExporting)
        } finally {
            releaseUpload.countDown()
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }
}
