package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ProviderModelSelectionCoordinatorTest {

    @Test
    fun pureBatchAndEffortHelpersMatchExpectedContracts() {
        assertTrue(Provider.OPENAI.supportsBatchTranslation())
        assertTrue(Provider.ANTHROPIC.supportsBatchTranslation())
        assertTrue(Provider.GEMINI.supportsBatchTranslation())
        assertFalse(Provider.CHATGPT.supportsBatchTranslation())
        assertFalse(Provider.OPENROUTER.supportsBatchTranslation())
        assertFalse(Provider.LOCAL.supportsBatchTranslation())
        assertFalse((null as Provider?).supportsBatchTranslation())

        assertFalse(hasBatchCeilingConflict(batchMode = false, budget = "5000", batchWithoutCeilingFor = null))
        assertFalse(hasBatchCeilingConflict(batchMode = true, budget = "", batchWithoutCeilingFor = null))
        assertFalse(hasBatchCeilingConflict(batchMode = true, budget = "0", batchWithoutCeilingFor = null))
        assertTrue(hasBatchCeilingConflict(batchMode = true, budget = "5000", batchWithoutCeilingFor = null))
        assertFalse(hasBatchCeilingConflict(batchMode = true, budget = "5000", batchWithoutCeilingFor = "5000"))

        assertEquals("medium", resolveEffortForModel(null, emptySet()))
        assertEquals("high", resolveEffortForModel("high", setOf("low")))
        assertNull(resolveEffortForModel("high", setOf("high")))
        assertNull(resolveEffortForModel(null, setOf("medium")))
    }

    @Test
    fun refreshProvidersSelectsFirstAvailableRestoresLastModelAndFiltersRejectedEffort() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var available = emptyList<Provider>()
            var provider: Provider? = null
            var models: Models = Models.Idle
            var model: String? = null
            var effort: String? = "medium"
            var rejected = emptySet<String>()
            val savedModels = mutableMapOf(Provider.OPENAI to "gpt-4o")

            val coordinator = ProviderModelSelectionCoordinator(
                scope = scope,
                store = ProviderSelectionStore(
                    hasKey = { it == Provider.OPENAI || it == Provider.GEMINI },
                    setLastProvider = {},
                    lastModel = { savedModels[it] },
                    setLastModel = { p, id -> savedModels[p] = id },
                    rejectedEfforts = { _, id -> if (id == "gpt-4o") setOf("medium") else emptySet() },
                    listModelsForProvider = { listOf("gpt-4o", "gpt-4.1") },
                ),
                callbacks = ProviderSelectionCallbacks(
                    currentProvider = { provider },
                    currentRejectedEfforts = { rejected },
                    onAvailableProvidersUpdated = { available = it },
                    onNoProviderAvailable = {
                        provider = null
                        models = Models.Idle
                        model = null
                    },
                    onProviderSelected = { p ->
                        provider = p
                        models = Models.Loading
                        model = null
                        effort = "medium"
                        rejected = emptySet()
                    },
                    onModelsStateChanged = { models = it },
                    onModelSelected = { id, rej ->
                        model = id
                        rejected = rej
                        effort = resolveEffortForModel(effort, rej)
                    },
                    onEffortSelected = { effort = it },
                ),
                ioDispatcher = Dispatchers.Unconfined,
            )

            coordinator.refreshProviders()

            assertEquals(listOf(Provider.OPENAI, Provider.GEMINI), available)
            assertEquals(Provider.OPENAI, provider)
            assertEquals(Models.Ready(listOf("gpt-4o", "gpt-4.1")), models)
            assertEquals("gpt-4o", model)
            assertEquals(setOf("medium"), rejected)
            assertNull("Rejected default effort should be cleared to null", effort)

            // Rejected effort cannot be re-selected
            coordinator.selectEffort("medium")
            assertNull(effort)
            coordinator.selectEffort("high")
            assertEquals("high", effort)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun loadModelsFormatsProviderErrorAndGenericErrorAndMissingKey() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var provider: Provider? = Provider.OPENAI
            var models: Models = Models.Idle
            var behavior: () -> List<String>? = { null }

            val coordinator = ProviderModelSelectionCoordinator(
                scope = scope,
                store = ProviderSelectionStore(
                    hasKey = { true },
                    setLastProvider = {},
                    lastModel = { null },
                    setLastModel = { _, _ -> },
                    rejectedEfforts = { _, _ -> emptySet() },
                    listModelsForProvider = { behavior() },
                ),
                callbacks = ProviderSelectionCallbacks(
                    currentProvider = { provider },
                    currentRejectedEfforts = { emptySet() },
                    onAvailableProvidersUpdated = {},
                    onNoProviderAvailable = {},
                    onProviderSelected = { provider = it },
                    onModelsStateChanged = { models = it },
                    onModelSelected = { _, _ -> },
                    onEffortSelected = {},
                ),
                ioDispatcher = Dispatchers.Unconfined,
            )

            coordinator.retryModels()
            assertEquals(Models.Failed("Chave não encontrada. Salve a chave de novo em Ajustes."), models)

            val authError = ProviderError(401, "Chave inválida", ErrorKind.INVALID_KEY)
            behavior = { throw authError }
            coordinator.retryModels()
            assertEquals(Models.Failed(authError.userMessage), models)

            behavior = { throw IOException("timeout") }
            coordinator.retryModels()
            assertEquals(Models.Failed("Falha ao listar modelos: timeout"), models)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun switchingProvidersCancelsInFlightModelFetchAndDiscardsStaleResults() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var provider: Provider? = null
            var models: Models = Models.Idle
            val openAiStarted = CompletableDeferred<Unit>()
            val releaseOpenAi = CompletableDeferred<Unit>()

            val coordinator = ProviderModelSelectionCoordinator(
                scope = scope,
                store = ProviderSelectionStore(
                    hasKey = { true },
                    setLastProvider = {},
                    lastModel = { null },
                    setLastModel = { _, _ -> },
                    rejectedEfforts = { _, _ -> emptySet() },
                    listModelsForProvider = { p ->
                        if (p == Provider.OPENAI) {
                            openAiStarted.complete(Unit)
                            runBlocking { releaseOpenAi.await() }
                            listOf("gpt-4o")
                        } else {
                            listOf("gemini-2.5-pro")
                        }
                    },
                ),
                callbacks = ProviderSelectionCallbacks(
                    currentProvider = { provider },
                    currentRejectedEfforts = { emptySet() },
                    onAvailableProvidersUpdated = {},
                    onNoProviderAvailable = {},
                    onProviderSelected = {
                        provider = it
                        models = Models.Loading
                    },
                    onModelsStateChanged = { models = it },
                    onModelSelected = { _, _ -> },
                    onEffortSelected = {},
                ),
                ioDispatcher = Dispatchers.IO,
            )

            coordinator.selectProvider(Provider.OPENAI)
            openAiStarted.await()

            coordinator.selectProvider(Provider.GEMINI)
            releaseOpenAi.complete(Unit)

            val deadline = System.currentTimeMillis() + 3_000L
            while (models !is Models.Ready && System.currentTimeMillis() < deadline) {
                delay(10L)
            }
            assertEquals(Provider.GEMINI, provider)
            assertEquals(Models.Ready(listOf("gemini-2.5-pro")), models)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun mutationGuardBlocksProviderModelAndEffortChangesWhenStarting() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var starting = true
            var provider: Provider? = Provider.OPENAI
            var model: String? = "gpt-4o"
            var effort: String? = "medium"

            val coordinator = ProviderModelSelectionCoordinator(
                scope = scope,
                store = ProviderSelectionStore(
                    hasKey = { true },
                    setLastProvider = {},
                    lastModel = { null },
                    setLastModel = { _, _ -> },
                    rejectedEfforts = { _, _ -> emptySet() },
                    listModelsForProvider = { listOf("gemini-2.5-pro") },
                ),
                callbacks = ProviderSelectionCallbacks(
                    currentProvider = { provider },
                    currentRejectedEfforts = { emptySet() },
                    onAvailableProvidersUpdated = {},
                    onNoProviderAvailable = {},
                    onProviderSelected = { provider = it },
                    onModelsStateChanged = {},
                    onModelSelected = { id, _ -> model = id },
                    onEffortSelected = { effort = it },
                ),
                ioDispatcher = Dispatchers.Unconfined,
                canMutate = { !starting },
            )

            coordinator.selectProvider(Provider.GEMINI)
            coordinator.selectModel("gemini-2.5-pro")
            coordinator.selectEffort("high")

            assertEquals(Provider.OPENAI, provider)
            assertEquals("gpt-4o", model)
            assertEquals("medium", effort)

            starting = false
            coordinator.selectEffort("high")
            assertEquals("high", effort)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun availableProvidersAndResolveListedModelFollowPriorityOrder() {
        val providers = availableProviders { it == Provider.GEMINI || it == Provider.LOCAL }
        assertEquals(listOf(Provider.GEMINI, Provider.LOCAL), providers)

        val ids = listOf("m1", "m2", "m3")
        assertEquals("m2", resolveListedModel(ids, preferredModel = "m2", savedModel = "m1", fallbackToFirst = true))
        assertEquals("m1", resolveListedModel(ids, preferredModel = "missing", savedModel = "m1", fallbackToFirst = true))
        assertEquals("m1", resolveListedModel(ids, preferredModel = "missing", savedModel = "other", fallbackToFirst = true))
        assertNull(resolveListedModel(ids, preferredModel = "missing", savedModel = "other", fallbackToFirst = false))
        assertNull(resolveListedModel(emptyList(), preferredModel = "m1", savedModel = "m2", fallbackToFirst = true))
    }

    @Test
    fun providerModelLoaderFormatsLocalMissingConfigAndGuardsStaleCallbacks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var currentProvider = Provider.LOCAL
            val observed = mutableListOf<Models>()
            val loader = ProviderModelLoader(
                scope = scope,
                listModelsForProvider = { null },
                ioDispatcher = Dispatchers.Unconfined,
            )

            loader.load(
                provider = Provider.LOCAL,
                isStillCurrent = { currentProvider == Provider.LOCAL },
                onLoading = { observed += Models.Loading },
                onResult = { observed += it },
            )
            assertEquals(
                listOf(
                    Models.Loading,
                    Models.Failed("Servidor local não configurado. Configure o endereço em Ajustes."),
                ),
                observed,
            )

            observed.clear()
            currentProvider = Provider.OPENAI
            loader.load(
                provider = Provider.LOCAL,
                isStillCurrent = { currentProvider == Provider.LOCAL },
                onLoading = { observed += Models.Loading },
                onResult = { observed += it },
            )
            assertEquals(listOf(Models.Loading), observed)
        } finally {
            scope.cancel()
        }
    }
}
