package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.translationModels
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun Provider?.supportsBatchTranslation(): Boolean = when (this) {
    Provider.OPENAI, Provider.ANTHROPIC, Provider.GEMINI -> true
    Provider.CHATGPT, Provider.OPENROUTER, Provider.LOCAL, null -> false
}

internal fun hasBatchCeilingConflict(
    batchMode: Boolean,
    budget: String,
    batchWithoutCeilingFor: String?,
): Boolean = batchMode && (budget.toLongOrNull() ?: 0L) > 0L && batchWithoutCeilingFor != budget

internal fun resolveEffortForModel(
    currentEffort: String?,
    rejectedEfforts: Set<String>,
): String? = (currentEffort ?: "medium").takeUnless { it in rejectedEfforts }

internal class ProviderSelectionStore(
    val hasKey: (Provider) -> Boolean,
    val setLastProvider: (Provider) -> Unit,
    val lastModel: (Provider) -> String?,
    val setLastModel: (Provider, String) -> Unit,
    val rejectedEfforts: (Provider, String) -> Set<String>,
    val listModelsForProvider: (Provider) -> List<String>?,
)

internal fun io.github.playertwo1.bookconverter.data.ProviderSettings.asSelectionStore(): ProviderSelectionStore = ProviderSelectionStore(
    hasKey = ::hasKey,
    setLastProvider = { lastProvider = it },
    lastModel = ::lastModel,
    setLastModel = ::setLastModel,
    rejectedEfforts = ::rejectedEfforts,
    listModelsForProvider = { p -> client(p)?.listModels() },
)

internal fun availableProviders(hasKey: (Provider) -> Boolean): List<Provider> = Provider.entries.filter(hasKey)

internal fun resolveListedModel(
    ids: List<String>,
    preferredModel: String? = null,
    savedModel: String? = null,
    fallbackToFirst: Boolean = false,
): String? = preferredModel?.takeIf { it in ids }
    ?: savedModel?.takeIf { it in ids }
    ?: if (fallbackToFirst) ids.firstOrNull() else null

internal fun missingCredentialMessageFor(provider: Provider): String = if (provider == Provider.LOCAL) {
    "Servidor local não configurado. Configure o endereço em Ajustes."
} else {
    "Chave não encontrada. Salve a chave de novo em Ajustes."
}

internal class ProviderModelLoader(
    private val scope: CoroutineScope,
    private val listModelsForProvider: suspend (Provider) -> List<String>?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private var loadJob: Job? = null

    fun cancel() {
        val active = loadJob
        loadJob = null
        active?.cancel()
    }

    fun load(
        provider: Provider,
        isStillCurrent: () -> Boolean,
        onLoading: () -> Unit,
        onResult: suspend (Models) -> Unit,
    ) {
        loadJob?.cancel()
        loadJob = scope.launch {
            onLoading()
            val result = withContext(ioDispatcher) {
                runSuspendCatching {
                    val ids = listModelsForProvider(provider)
                        ?: return@withContext Models.Failed(missingCredentialMessageFor(provider))
                    Models.Ready(translationModels(ids))
                }.getOrElse { e ->
                    when (e) {
                        is ProviderError -> Models.Failed(e.userMessage)
                        else -> Models.Failed("Falha ao listar modelos: " + (e.message ?: e.javaClass.simpleName))
                    }
                }
            }
            if (!isStillCurrent()) return@launch
            onResult(result)
        }
    }
}

internal class ProviderSelectionCallbacks(
    val currentProvider: () -> Provider?,
    val currentRejectedEfforts: () -> Set<String>,
    val onAvailableProvidersUpdated: (List<Provider>) -> Unit,
    val onNoProviderAvailable: () -> Unit,
    val onActiveProviderRetained: (Provider) -> Unit = {},
    val onProviderSelected: (Provider) -> Unit,
    val onModelsStateChanged: (Models) -> Unit,
    val onModelSelected: (modelId: String, rejected: Set<String>) -> Unit,
    val onEffortSelected: (String?) -> Unit,
)

internal class ProviderModelSelectionCoordinator(
    private val scope: CoroutineScope,
    private val store: ProviderSelectionStore,
    private val callbacks: ProviderSelectionCallbacks,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val canMutate: () -> Boolean = { true },
) {
    private val modelLoader = ProviderModelLoader(
        scope = scope,
        listModelsForProvider = { provider -> store.listModelsForProvider(provider) },
        ioDispatcher = ioDispatcher,
    )

    fun refreshProviders() {
        val available = availableProviders(store.hasKey)
        val current = callbacks.currentProvider()
        callbacks.onAvailableProvidersUpdated(available)
        if (current == null || current !in available) {
            available.firstOrNull()?.let(::selectProvider) ?: callbacks.onNoProviderAvailable()
        } else {
            callbacks.onActiveProviderRetained(current)
        }
    }

    fun selectProvider(provider: Provider) {
        if (!canMutate()) return
        store.setLastProvider(provider)
        callbacks.onProviderSelected(provider)
        loadModels(provider)
    }

    fun retryModels() {
        if (!canMutate()) return
        callbacks.currentProvider()?.let(::loadModels)
    }

    fun loadModels(provider: Provider) {
        modelLoader.load(
            provider = provider,
            isStillCurrent = { callbacks.currentProvider() == provider },
            onLoading = { callbacks.onModelsStateChanged(Models.Loading) },
            onResult = { result ->
                callbacks.onModelsStateChanged(result)
                if (result is Models.Ready) {
                    resolveListedModel(
                        ids = result.ids,
                        savedModel = store.lastModel(provider),
                    )?.let(::selectModel)
                }
            },
        )
    }

    fun selectModel(id: String) {
        if (!canMutate()) return
        val provider = callbacks.currentProvider() ?: return
        store.setLastModel(provider, id)
        val rejected = store.rejectedEfforts(provider, id)
        callbacks.onModelSelected(id, rejected)
    }

    fun selectEffort(effort: String?) {
        if (!canMutate()) return
        if (effort != null && effort in callbacks.currentRejectedEfforts()) return
        callbacks.onEffortSelected(effort)
    }
}
