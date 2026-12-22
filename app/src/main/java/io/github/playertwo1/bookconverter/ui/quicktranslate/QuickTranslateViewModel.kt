package io.github.playertwo1.bookconverter.ui.quicktranslate

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.fallbackModel
import io.github.playertwo1.bookconverter.data.shortLabel
import io.github.playertwo1.bookconverter.core.provider.translationModels
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.TextExporter
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import io.github.playertwo1.bookconverter.data.GoogleDriveSettings
import io.github.playertwo1.bookconverter.data.PdfExporter
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.label
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

enum class ExportFormat(val label: String, val extension: String, val mimeType: String) {
    TXT("TXT", "txt", "text/plain"),
    DOC("DOC (.docx)", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PDF("PDF", "pdf", "application/pdf"),
    MD("MD", "md", "text/markdown"),
}

data class QuickTranslateUiState(
    val title: String = "",
    val sourceText: String = "",
    val translatedText: String = "",
    val selectedSeriesId: Long? = null,
    val seriesList: List<Series> = emptyList(),
    val availableProviders: List<Provider> = emptyList(),
    val selectedProvider: Provider? = null,
    val availableModels: List<String> = emptyList(),
    val selectedModel: String? = null,
    val isLoadingModels: Boolean = false,
    val modelsError: String? = null,
    val askConsent: Boolean = false,
    val providerLabel: String = "",
    val hasCredentials: Boolean = false,
    val isTranslating: Boolean = false,
    val isExporting: Boolean = false,
    val isUploadingToDrive: Boolean = false,
    val progressText: String? = null,
    val exportProgressText: String? = null,
    val tokensSummary: String? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
) {
    val canEditSourceInputs: Boolean
        get() = !isTranslating

    val canEditOutput: Boolean
        get() = !isTranslating && !isExporting && !isUploadingToDrive

    val canExport: Boolean
        get() = !isTranslating && !isExporting && !isUploadingToDrive
}

internal interface QuickTranslateSettingsGateway {
    fun hasKey(provider: Provider): Boolean
    var lastProvider: Provider?
    fun lastModel(provider: Provider): String?
    fun setLastModel(provider: Provider, model: String)
    fun consented(provider: Provider): Boolean
    fun setConsented(provider: Provider)
    fun rejectedEfforts(provider: Provider, model: String): Set<String>
    fun rejectEffort(provider: Provider, model: String, effort: String)
    fun client(provider: Provider): ProviderClient?
}

private class ProviderSettingsGateway(
    private val settings: ProviderSettings,
) : QuickTranslateSettingsGateway {
    override fun hasKey(provider: Provider): Boolean = settings.hasKey(provider)
    override var lastProvider: Provider?
        get() = settings.lastProvider
        set(value) {
            settings.lastProvider = value
        }
    override fun lastModel(provider: Provider): String? = settings.lastModel(provider)
    override fun setLastModel(provider: Provider, model: String) = settings.setLastModel(provider, model)
    override fun consented(provider: Provider): Boolean = settings.consented(provider)
    override fun setConsented(provider: Provider) = settings.setConsented(provider)
    override fun rejectedEfforts(provider: Provider, model: String): Set<String> = settings.rejectedEfforts(provider, model)
    override fun rejectEffort(provider: Provider, model: String, effort: String) = settings.rejectEffort(provider, model, effort)
    override fun client(provider: Provider): ProviderClient? = settings.client(provider)
}

internal interface QuickTranslateDriveGateway {
    val isConnected: Boolean
    val selectedFolderName: String
    suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile
    suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile
}

private class QuickTranslateDriveNotConnectedException :
    Exception("Conecte o Google Drive em Ajustes primeiro.")

private data class QuickTranslateSettingsSnapshot(
    val availableProviders: List<Provider>,
    val currentProvider: Provider?,
    val model: String?,
)

private sealed interface QuickTranslatePreflight {
    data class Failed(
        val message: String,
        val fallbackProvider: Provider? = null,
        val fallbackSavedModel: String? = null,
    ) : QuickTranslatePreflight

    data class NeedsConsent(
        val provider: Provider,
        val providerChanged: Boolean,
        val fallbackSavedModel: String?,
    ) : QuickTranslatePreflight

    data class Ready(
        val provider: Provider,
        val providerChanged: Boolean,
        val client: ProviderClient,
        val model: String,
        val fallbackAvailableModels: List<String>,
        val resolvedFromFallback: Boolean,
        val rejectedEfforts: Set<String>,
    ) : QuickTranslatePreflight
}

internal class QuickTranslateController(
    private val scope: CoroutineScope,
    private val settings: QuickTranslateSettingsGateway,
    private val stateFlow: MutableStateFlow<QuickTranslateUiState> = MutableStateFlow(QuickTranslateUiState()),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val exportCoordinator: QuickTranslateExportCoordinator = QuickTranslateExportCoordinator(stateFlow),
    private val createDriveGateway: () -> QuickTranslateDriveGateway = {
        throw QuickTranslateDriveNotConnectedException()
    },
    private val loadSeriesContext: suspend (Long) -> Pair<List<GlossaryTerm>, String?> = {
        emptyList<GlossaryTerm>() to null
    },
    private val writePdfToTempFile: (text: String, title: String?) -> File = { _, _ ->
        throw IOException("Exportação de PDF não configurada.")
    },
) {
    val state: StateFlow<QuickTranslateUiState> = stateFlow.asStateFlow()

    private var refreshSettingsJob: Job? = null
    private var translationJob: Job? = null
    private var modelsJob: Job? = null

    fun setTitle(title: String) {
        stateFlow.update { current ->
            if (!current.canEditOutput) current else current.copy(title = title)
        }
    }

    fun setSourceText(text: String) {
        stateFlow.update { current ->
            if (!current.canEditSourceInputs) current else current.copy(sourceText = text, errorMessage = null)
        }
    }

    fun setTranslatedText(text: String) {
        stateFlow.update { current ->
            if (!current.canEditOutput) current else current.copy(translatedText = text)
        }
    }

    fun selectSeries(seriesId: Long?) {
        stateFlow.update { current ->
            if (!current.canEditSourceInputs) current else current.copy(selectedSeriesId = seriesId)
        }
    }

    fun clearSourceText() {
        stateFlow.update { current ->
            if (!current.canEditSourceInputs) current else current.copy(sourceText = "", errorMessage = null)
        }
    }

    fun clearError() {
        stateFlow.update { it.copy(errorMessage = null) }
    }

    fun clearStatus() {
        stateFlow.update { it.copy(statusMessage = null) }
    }

    fun cancelTranslation() {
        val wasTranslating = translationJob?.isActive == true || stateFlow.value.isTranslating
        val jobToCancel = translationJob
        translationJob = null
        jobToCancel?.cancel()
        stateFlow.update {
            it.copy(
                isTranslating = false,
                progressText = null,
                errorMessage = null,
                statusMessage = if (wasTranslating) "Tradução cancelada." else it.statusMessage,
            )
        }
    }

    fun refreshSettings() {
        refreshSettingsJob?.cancel()
        refreshSettingsJob = scope.launch {
            val currentState = stateFlow.value
            val snapshot = withContext(ioDispatcher) {
                val available = Provider.entries.filter { settings.hasKey(it) }
                val currentProvider = currentState.selectedProvider?.takeIf { it in available }
                    ?: settings.lastProvider?.takeIf { it in available }
                    ?: available.firstOrNull()
                val providerChanged = currentState.selectedProvider != currentProvider
                val keptModel = if (!providerChanged) currentState.selectedModel else null
                val model = currentProvider?.let { provider ->
                    keptModel?.takeIf { it.isNotBlank() } ?: settings.lastModel(provider)
                }
                QuickTranslateSettingsSnapshot(
                    availableProviders = available,
                    currentProvider = currentProvider,
                    model = model,
                )
            }

            val currentProvider = snapshot.currentProvider
            if (currentProvider != null) {
                val latestState = stateFlow.value
                val providerChanged = latestState.selectedProvider != currentProvider
                val model = snapshot.model
                stateFlow.update {
                    it.copy(
                        availableProviders = snapshot.availableProviders,
                        selectedProvider = currentProvider,
                        selectedModel = model,
                        availableModels = if (providerChanged) emptyList() else it.availableModels,
                        modelsError = if (providerChanged) null else it.modelsError,
                        askConsent = if (providerChanged) false else it.askConsent,
                        providerLabel = formatProviderLabel(currentProvider, model),
                        hasCredentials = true,
                    )
                }
                if (!latestState.isTranslating) {
                    loadModels(currentProvider)
                }
            } else {
                modelsJob?.cancel()
                modelsJob = null
                stateFlow.update {
                    it.copy(
                        availableProviders = emptyList(),
                        selectedProvider = null,
                        availableModels = emptyList(),
                        selectedModel = null,
                        isLoadingModels = false,
                        modelsError = null,
                        askConsent = false,
                        providerLabel = "Nenhum provedor configurado",
                        hasCredentials = false,
                    )
                }
            }
        }
    }

    fun selectProvider(provider: Provider) {
        if (stateFlow.value.isTranslating) return
        refreshSettingsJob?.cancel()
        modelsJob?.cancel()
        refreshSettingsJob = scope.launch {
            val savedModel = withContext(ioDispatcher) {
                if (!settings.hasKey(provider)) return@withContext null
                settings.lastProvider = provider
                Pair(true, settings.lastModel(provider))
            } ?: return@launch
            if (stateFlow.value.isTranslating) return@launch
            val model = savedModel.second
            stateFlow.update {
                it.copy(
                    selectedProvider = provider,
                    availableModels = emptyList(),
                    selectedModel = model,
                    isLoadingModels = true,
                    modelsError = null,
                    askConsent = false,
                    providerLabel = formatProviderLabel(provider, model),
                    hasCredentials = true,
                )
            }
            loadModels(provider)
        }
    }

    fun selectModel(modelId: String) {
        if (stateFlow.value.isTranslating) return
        val provider = stateFlow.value.selectedProvider ?: return
        val clean = modelId.trim()
        if (clean.isEmpty()) return
        stateFlow.update {
            it.copy(
                selectedModel = clean,
                providerLabel = formatProviderLabel(provider, clean),
            )
        }
        scope.launch(ioDispatcher) {
            settings.setLastModel(provider, clean)
        }
    }

    fun retryModels() {
        if (stateFlow.value.isTranslating) return
        val provider = stateFlow.value.selectedProvider ?: return
        loadModels(provider)
    }

    fun acceptConsent() {
        val currentSelected = stateFlow.value.selectedProvider
        scope.launch {
            withContext(ioDispatcher) {
                val provider = currentSelected?.takeIf { settings.hasKey(it) }
                    ?: settings.lastProvider?.takeIf { settings.hasKey(it) }
                    ?: Provider.entries.firstOrNull { settings.hasKey(it) }
                provider?.let(settings::setConsented)
            }
            stateFlow.update { it.copy(askConsent = false) }
            translate()
        }
    }

    fun dismissConsent() {
        stateFlow.update { it.copy(askConsent = false) }
    }

    private fun loadModels(provider: Provider) {
        modelsJob?.cancel()
        modelsJob = scope.launch {
            stateFlow.update { it.copy(isLoadingModels = true, modelsError = null) }
            try {
                val currentSelectedModel = stateFlow.value.selectedModel
                val loaded = withContext(ioDispatcher) {
                    val client = settings.client(provider) ?: return@withContext null
                    val models = translationModels(client.listModels())
                    val savedModel = settings.lastModel(provider)
                    val preferred = currentSelectedModel?.takeIf { it in models }
                        ?: savedModel?.takeIf { it in models }
                        ?: models.firstOrNull()
                    if (!preferred.isNullOrBlank()) {
                        settings.setLastModel(provider, preferred)
                    }
                    Triple(models, preferred, savedModel)
                }
                if (stateFlow.value.selectedProvider != provider) return@launch
                if (loaded == null) {
                    stateFlow.update {
                        it.copy(
                            isLoadingModels = false,
                            modelsError = "Chave não encontrada. Salve a chave de novo em Ajustes.",
                        )
                    }
                    return@launch
                }
                val (models, preferred, savedModel) = loaded
                val finalModel = stateFlow.value.selectedModel?.takeIf { it in models }
                    ?: preferred
                    ?: stateFlow.value.selectedModel
                    ?: savedModel
                stateFlow.update {
                    it.copy(
                        availableModels = models,
                        selectedModel = finalModel,
                        isLoadingModels = false,
                        modelsError = if (models.isEmpty()) "Nenhum modelo disponível para ${provider.shortLabel}." else null,
                        providerLabel = formatProviderLabel(provider, finalModel),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ProviderError) {
                if (stateFlow.value.selectedProvider != provider) return@launch
                stateFlow.update {
                    it.copy(
                        isLoadingModels = false,
                        modelsError = e.userMessage,
                    )
                }
            } catch (e: Exception) {
                if (stateFlow.value.selectedProvider != provider) return@launch
                stateFlow.update {
                    it.copy(
                        isLoadingModels = false,
                        modelsError = "Falha ao listar modelos: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun translate() {
        val current = stateFlow.value
        val rawSource = current.sourceText.trim()
        if (rawSource.isBlank()) {
            stateFlow.update { it.copy(errorMessage = "Digite ou cole um texto para traduzir.") }
            return
        }

        val blocks = QuickTranslateViewModel.splitIntoBlocks(rawSource, maxChars = 3000)
        if (blocks.isEmpty()) {
            stateFlow.update { it.copy(errorMessage = "Texto vazio.") }
            return
        }

        val selectedProviderSnapshot = current.selectedProvider
        val selectedModelSnapshot = current.selectedModel

        translationJob?.cancel()
        val launchedJob = scope.launch(start = CoroutineStart.LAZY) {
            val activeJob = coroutineContext[Job]
            stateFlow.update {
                it.copy(
                    isTranslating = true,
                    progressText = if (blocks.size > 1) "Traduzindo parte 1/${blocks.size}…" else "Traduzindo…",
                    errorMessage = null,
                    statusMessage = null,
                )
            }

            try {
                val preflight = withContext(ioDispatcher) {
                    val provider = selectedProviderSnapshot?.takeIf { settings.hasKey(it) }
                        ?: settings.lastProvider?.takeIf { settings.hasKey(it) }
                        ?: Provider.entries.firstOrNull { settings.hasKey(it) }
                        ?: return@withContext QuickTranslatePreflight.Failed(
                            "Nenhum provedor configurado. Configure uma chave ou login em Ajustes.",
                        )

                    val providerChanged = selectedProviderSnapshot != provider
                    val fallbackSavedModel = if (providerChanged) {
                        settings.lastModel(provider)?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }

                    if (!settings.consented(provider)) {
                        return@withContext QuickTranslatePreflight.NeedsConsent(
                            provider = provider,
                            providerChanged = providerChanged,
                            fallbackSavedModel = fallbackSavedModel,
                        )
                    }

                    val client = try {
                        settings.client(provider)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    } ?: return@withContext QuickTranslatePreflight.Failed(
                        message = "Credencial ausente ou expirada para ${provider.label}. Configure em Ajustes.",
                        fallbackProvider = provider.takeIf { providerChanged },
                        fallbackSavedModel = fallbackSavedModel,
                    )

                    val currentSelectedModel = if (providerChanged) null else selectedModelSnapshot
                    var model = currentSelectedModel?.takeIf { it.isNotBlank() }
                        ?: (if (providerChanged) fallbackSavedModel else settings.lastModel(provider)?.takeIf { it.isNotBlank() })
                    var fallbackAvailableModels = emptyList<String>()
                    var resolvedFromFallback = false
                    if (model.isNullOrBlank()) {
                        fallbackAvailableModels = try {
                            translationModels(client.listModels())
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            emptyList()
                        }
                        model = fallbackAvailableModels.firstOrNull { it.isNotBlank() } ?: fallbackModel(provider)
                        settings.setLastModel(provider, model)
                        resolvedFromFallback = true
                    }

                    val rejected = settings.rejectedEfforts(provider, model)
                    QuickTranslatePreflight.Ready(
                        provider = provider,
                        providerChanged = providerChanged,
                        client = client,
                        model = model,
                        fallbackAvailableModels = fallbackAvailableModels,
                        resolvedFromFallback = resolvedFromFallback,
                        rejectedEfforts = rejected,
                    )
                }

                coroutineContext.ensureActive()
                if (translationJob !== activeJob) return@launch

                val ready = when (preflight) {
                    is QuickTranslatePreflight.NeedsConsent -> {
                        if (preflight.providerChanged) {
                            modelsJob?.cancel()
                            modelsJob = null
                        }
                        stateFlow.update {
                            it.copy(
                                selectedProvider = preflight.provider,
                                selectedModel = if (preflight.providerChanged) preflight.fallbackSavedModel else it.selectedModel,
                                availableModels = if (preflight.providerChanged) emptyList() else it.availableModels,
                                isLoadingModels = if (preflight.providerChanged) false else it.isLoadingModels,
                                modelsError = if (preflight.providerChanged) null else it.modelsError,
                                providerLabel = if (preflight.providerChanged) {
                                    formatProviderLabel(preflight.provider, preflight.fallbackSavedModel)
                                } else {
                                    it.providerLabel
                                },
                                askConsent = true,
                                isTranslating = false,
                                progressText = null,
                                errorMessage = null,
                            )
                        }
                        return@launch
                    }
                    is QuickTranslatePreflight.Failed -> {
                        val fallbackProvider = preflight.fallbackProvider
                        if (fallbackProvider != null) {
                            modelsJob?.cancel()
                            modelsJob = null
                        }
                        stateFlow.update {
                            it.copy(
                                selectedProvider = fallbackProvider ?: it.selectedProvider,
                                selectedModel = if (fallbackProvider != null) preflight.fallbackSavedModel else it.selectedModel,
                                availableModels = if (fallbackProvider != null) emptyList() else it.availableModels,
                                isLoadingModels = if (fallbackProvider != null) false else it.isLoadingModels,
                                modelsError = if (fallbackProvider != null) null else it.modelsError,
                                providerLabel = if (fallbackProvider != null) {
                                    formatProviderLabel(fallbackProvider, preflight.fallbackSavedModel)
                                } else {
                                    it.providerLabel
                                },
                                isTranslating = false,
                                progressText = null,
                                errorMessage = preflight.message,
                            )
                        }
                        return@launch
                    }
                    is QuickTranslatePreflight.Ready -> preflight
                }

                val provider = ready.provider
                val client = ready.client
                val model = ready.model

                if (ready.providerChanged) {
                    modelsJob?.cancel()
                    modelsJob = null
                    stateFlow.update {
                        it.copy(
                            selectedProvider = provider,
                            selectedModel = model,
                            availableModels = ready.fallbackAvailableModels,
                            isLoadingModels = false,
                            modelsError = null,
                            providerLabel = formatProviderLabel(provider, model),
                        )
                    }
                } else if (ready.resolvedFromFallback) {
                    stateFlow.update {
                        it.copy(
                            availableModels = if (ready.fallbackAvailableModels.isNotEmpty()) ready.fallbackAvailableModels else it.availableModels,
                            selectedModel = model,
                            providerLabel = formatProviderLabel(provider, model),
                        )
                    }
                }

                val seriesId = stateFlow.value.selectedSeriesId
                val (glossaryTerms, styleNotes) = withContext(ioDispatcher) {
                    if (seriesId != null) {
                        loadSeriesContext(seriesId)
                    } else {
                        emptyList<GlossaryTerm>() to null
                    }
                }
                coroutineContext.ensureActive()

                var currentEffort: String? = if (ready.rejectedEfforts.contains("medium") || ready.rejectedEfforts.contains("effort")) null else "medium"
                val translatedBlocks = mutableListOf<String>()
                var totalInputTokens = 0L
                var totalOutputTokens = 0L

                val glossaryIndex = if (glossaryTerms.isNotEmpty()) {
                    Glossary.buildIndex(glossaryTerms)
                } else {
                    null
                }

                for ((index, block) in blocks.withIndex()) {
                    coroutineContext.ensureActive()
                    if (translationJob !== activeJob) return@launch
                    stateFlow.update {
                        it.copy(
                            progressText = if (blocks.size > 1) {
                                "Traduzindo parte ${index + 1}/${blocks.size}…"
                            } else {
                                "Traduzindo…"
                            }
                        )
                    }

                    val matched = glossaryIndex?.matchTerms(block).orEmpty()

                    val systemPrompt = Prompt.systemPrompt(
                        glossary = matched,
                        styleNotes = styleNotes,
                        basePrompt = QuickTranslateViewModel.BASE_TRANSLATE_PROMPT,
                    )

                    val translation = withContext(ioDispatcher) {
                        try {
                            client.translate(
                                model = model,
                                system = systemPrompt,
                                text = block,
                                effort = currentEffort,
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: ProviderError) {
                            if (e.kind == ErrorKind.EFFORT_REJECTED && currentEffort != null) {
                                val rejectedEffort = currentEffort
                                currentEffort = null
                                settings.rejectEffort(provider, model, rejectedEffort)
                                settings.rejectEffort(provider, model, "effort")
                                client.translate(
                                    model = model,
                                    system = systemPrompt,
                                    text = block,
                                    effort = null,
                                )
                            } else {
                                throw e
                            }
                        }
                    }

                    coroutineContext.ensureActive()
                    if (translationJob !== activeJob) return@launch

                    val cleaned = translation.text.replace(QuickTranslateViewModel.MARKER_REGEX, "").trim()
                    translatedBlocks.add(cleaned)
                    translation.inputTokens?.let { totalInputTokens += it }
                    translation.outputTokens?.let { totalOutputTokens += it }
                }

                coroutineContext.ensureActive()
                if (translationJob !== activeJob) return@launch

                val fullText = translatedBlocks.joinToString("\n\n")
                val tokensText = if (totalInputTokens > 0 || totalOutputTokens > 0) {
                    "Tokens: $totalInputTokens entrada · $totalOutputTokens saída (${totalInputTokens + totalOutputTokens} total)"
                } else {
                    null
                }

                stateFlow.update {
                    it.copy(
                        translatedText = fullText,
                        isTranslating = false,
                        progressText = null,
                        tokensSummary = tokensText,
                        errorMessage = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ProviderError) {
                if (translationJob !== activeJob) return@launch
                stateFlow.update {
                    it.copy(
                        isTranslating = false,
                        progressText = null,
                        errorMessage = e.userMessage,
                    )
                }
            } catch (e: Exception) {
                if (translationJob !== activeJob) return@launch
                stateFlow.update {
                    it.copy(
                        isTranslating = false,
                        progressText = null,
                        errorMessage = "Erro na tradução: ${e.message ?: "Falha desconhecida"}",
                    )
                }
            }
        }
        translationJob = launchedJob
        launchedJob.start()
    }

    fun uploadToDrive(format: ExportFormat): Job? {
        val current = stateFlow.value
        if (!current.canExport) return null
        val textToExport = current.translatedText
        if (textToExport.isBlank()) {
            stateFlow.update { it.copy(errorMessage = "Nenhum texto traduzido para enviar.") }
            return null
        }

        val titleToExport = current.title.trim().takeIf { it.isNotEmpty() }
        val fileName = QuickTranslateViewModel.suggestedFileName(current.title, format)

        return scope.launch {
            exportCoordinator.runDriveUpload(
                progressText = "Enviando ao Drive…",
                onError = { e ->
                    if (e is QuickTranslateDriveNotConnectedException) {
                        e.message ?: "Conecte o Google Drive em Ajustes primeiro."
                    } else {
                        "Erro ao enviar para o Google Drive: ${e.message ?: "Falha no upload"}"
                    }
                },
            ) {
                val (uploadedName, folderName) = withContext(ioDispatcher) {
                    val driveSettings = createDriveGateway()
                    if (!driveSettings.isConnected) {
                        throw QuickTranslateDriveNotConnectedException()
                    }
                    val uploaded = if (format == ExportFormat.PDF) {
                        val tempOut = writePdfToTempFile(textToExport, titleToExport)
                        try {
                            driveSettings.uploadToConfiguredFolder(
                                fileName = fileName,
                                mimeType = format.mimeType,
                                file = tempOut,
                            )
                        } finally {
                            tempOut.delete()
                        }
                    } else {
                        val bytes = when (format) {
                            ExportFormat.TXT -> TextExporter.toTxt(textToExport)
                            ExportFormat.DOC -> TextExporter.toDocx(textToExport, titleToExport)
                            ExportFormat.MD -> TextExporter.toMarkdown(textToExport, titleToExport)
                            ExportFormat.PDF -> error("Unreachable")
                        }
                        driveSettings.uploadToConfiguredFolder(
                            fileName = fileName,
                            mimeType = format.mimeType,
                            bytes = bytes,
                        )
                    }
                    uploaded.name to driveSettings.selectedFolderName
                }

                "Enviado para o Google Drive ($folderName): $uploadedName"
            }
        }
    }

    private fun formatProviderLabel(provider: Provider?, model: String?): String = when {
        provider == null -> "Nenhum provedor configurado"
        !model.isNullOrBlank() -> "${provider.shortLabel} ($model)"
        else -> provider.shortLabel
    }
}

internal class QuickTranslateExportCoordinator(
    private val state: MutableStateFlow<QuickTranslateUiState>,
) {
    suspend fun runExport(
        progressText: String = "Exportando…",
        onError: (Exception) -> String,
        block: suspend () -> String,
    ): Boolean {
        val current = state.value
        if (current.isExporting || current.isUploadingToDrive) return false
        state.update {
            it.copy(
                isExporting = true,
                exportProgressText = progressText,
                errorMessage = null,
                statusMessage = null,
            )
        }
        return try {
            val statusMessage = block()
            state.update {
                it.copy(
                    statusMessage = statusMessage,
                    errorMessage = null,
                )
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            state.update {
                it.copy(
                    errorMessage = onError(e),
                    statusMessage = null,
                )
            }
            false
        } finally {
            state.update {
                it.copy(
                    isExporting = false,
                    exportProgressText = null,
                )
            }
        }
    }

    suspend fun runDriveUpload(
        progressText: String = "Enviando ao Drive…",
        onError: (Exception) -> String,
        block: suspend () -> String,
    ): Boolean {
        val current = state.value
        if (current.isExporting || current.isUploadingToDrive) return false
        state.update {
            it.copy(
                isUploadingToDrive = true,
                exportProgressText = progressText,
                errorMessage = null,
                statusMessage = null,
            )
        }
        return try {
            val statusMessage = block()
            state.update {
                it.copy(
                    statusMessage = statusMessage,
                    errorMessage = null,
                )
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            state.update {
                it.copy(
                    errorMessage = onError(e),
                    statusMessage = null,
                )
            }
            false
        } finally {
            state.update {
                it.copy(
                    isUploadingToDrive = false,
                    exportProgressText = null,
                )
            }
        }
    }
}

typealias QuickTranslateState = QuickTranslateUiState

class QuickTranslateViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = ProviderSettings(app)
    private val database = AppDatabase.get(app)

    private val _uiState = MutableStateFlow(QuickTranslateUiState())
    private val exportCoordinator = QuickTranslateExportCoordinator(_uiState)
    private val controller = QuickTranslateController(
        scope = viewModelScope,
        settings = ProviderSettingsGateway(settings),
        stateFlow = _uiState,
        ioDispatcher = Dispatchers.IO,
        exportCoordinator = exportCoordinator,
        createDriveGateway = {
            val driveSettings = GoogleDriveSettings(getApplication())
            object : QuickTranslateDriveGateway {
                override val isConnected: Boolean get() = driveSettings.isConnected
                override val selectedFolderName: String get() = driveSettings.selectedFolderName
                override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile =
                    driveSettings.uploadToConfiguredFolder(fileName = fileName, mimeType = mimeType, file = file)
                override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile =
                    driveSettings.uploadToConfiguredFolder(fileName = fileName, mimeType = mimeType, bytes = bytes)
            }
        },
        loadSeriesContext = { seriesId ->
            val seriesDao = database.series()
            val s = seriesDao.byId(seriesId)
            val entries = seriesDao.glossaryForSeries(seriesId)
            val terms = entries.map {
                GlossaryTerm(source = it.sourceTerm, target = it.targetTerm, notes = it.notes)
            }
            terms to s?.styleNotes?.takeIf { it.isNotBlank() }
        },
        writePdfToTempFile = { textToExport, titleToExport ->
            val exportsDir = ExportCacheDirs.quickTranslate(getApplication<Application>().cacheDir).apply { mkdirs() }
            val tempOut = File.createTempFile("tmp_drive_", ".pdf", exportsDir)
            try {
                tempOut.outputStream().use { outStream ->
                    PdfExporter.writeTo(textToExport, outStream, titleToExport)
                }
                tempOut
            } catch (e: Exception) {
                tempOut.delete()
                throw e
            }
        },
    )
    val state: StateFlow<QuickTranslateUiState> = controller.state
    val uiState: StateFlow<QuickTranslateUiState> get() = state
    init {
        refreshSettings()
        viewModelScope.launch {
            database.series().observeAll().collect { list ->
                _uiState.update { it.copy(seriesList = list) }
            }
        }
    }

    fun setTitle(title: String) = controller.setTitle(title)

    fun setSourceText(text: String) = controller.setSourceText(text)

    fun setTranslatedText(text: String) = controller.setTranslatedText(text)

    fun selectSeries(seriesId: Long?) = controller.selectSeries(seriesId)

    fun clearSourceText() = controller.clearSourceText()

    fun clearError() = controller.clearError()

    fun clearStatus() = controller.clearStatus()

    fun cancelTranslation() = controller.cancelTranslation()

    fun refreshSettings() = controller.refreshSettings()

    fun selectProvider(provider: Provider) = controller.selectProvider(provider)

    fun selectModel(modelId: String) = controller.selectModel(modelId)

    fun retryModels() = controller.retryModels()

    fun acceptConsent() = controller.acceptConsent()

    fun dismissConsent() = controller.dismissConsent()

    fun translate() = controller.translate()

    fun exportToUri(uri: Uri, format: ExportFormat) {
        val current = _uiState.value
        if (!current.canExport) return
        val textToExport = current.translatedText
        if (textToExport.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Nenhum texto traduzido para exportar.") }
            return
        }
        val titleToExport = current.title.trim().takeIf { it.isNotEmpty() }

        viewModelScope.launch {
            exportCoordinator.runExport(
                progressText = "Exportando…",
                onError = { e -> "Erro ao exportar: ${e.message ?: "Falha ao gravar arquivo"}" },
            ) {
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { stream ->
                        when (format) {
                            ExportFormat.TXT -> stream.write(TextExporter.toTxt(textToExport))
                            ExportFormat.DOC -> stream.write(TextExporter.toDocx(textToExport, titleToExport))
                            ExportFormat.PDF -> PdfExporter.writeTo(textToExport, stream, titleToExport)
                            ExportFormat.MD -> stream.write(TextExporter.toMarkdown(textToExport, titleToExport))
                        }
                        stream.flush()
                    } ?: throw IOException("Não foi possível salvar o arquivo no local escolhido")
                }
                "Exportado em ${format.label} com sucesso!"
            }
        }
    }

    fun uploadToDrive(format: ExportFormat) {
        controller.uploadToDrive(format)
    }

    companion object {
        fun suggestedFileName(title: String, format: ExportFormat): String {
            val base = title.trim().ifBlank { "traducao" }
                .replace(Regex("""[\\/:*?"<>|]"""), "_")
            return "$base.${format.extension}"
        }
        internal val MARKER_REGEX = Regex("""^⟦\d+⟧\s*""")

        internal const val BASE_TRANSLATE_PROMPT =
            "You are a literary translator. Translate the text the user sends into Brazilian Portuguese (pt-BR) " +
            "for publication: natural, fluent prose that keeps the author's tone, register, rhythm and meaning, " +
            "with no omissions, additions or explanations. " +
            "Preserve paragraph breaks and proper names unless a glossary says otherwise. " +
            "Reply with the translation only: no preamble, notes or code fences."

        fun splitIntoBlocks(text: String, maxChars: Int = 3000): List<String> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.length <= maxChars) return listOf(trimmed)

            val paragraphs = trimmed.split(Regex("\n\n+"))
            val blocks = mutableListOf<String>()
            val current = StringBuilder()

            for (para in paragraphs) {
                val p = para.trim()
                if (p.isEmpty()) continue

                if (p.length > maxChars) {
                    if (current.isNotEmpty()) {
                        blocks.add(current.toString().trim())
                        current.clear()
                    }
                    val lines = p.split("\n")
                    val subCurrent = StringBuilder()
                    for (line in lines) {
                        val l = line.trim()
                        if (l.isEmpty()) continue
                        if (l.length > maxChars) {
                            if (subCurrent.isNotEmpty()) {
                                blocks.add(subCurrent.toString().trim())
                                subCurrent.clear()
                            }
                            var start = 0
                            while (start < l.length) {
                                val end = (start + maxChars).coerceAtMost(l.length)
                                blocks.add(l.substring(start, end).trim())
                                start = end
                            }
                        } else {
                            if (subCurrent.isNotEmpty() && subCurrent.length + l.length + 1 > maxChars) {
                                blocks.add(subCurrent.toString().trim())
                                subCurrent.clear()
                            }
                            if (subCurrent.isNotEmpty()) subCurrent.append("\n")
                            subCurrent.append(l)
                        }
                    }
                    if (subCurrent.isNotEmpty()) {
                        blocks.add(subCurrent.toString().trim())
                    }
                } else {
                    if (current.isNotEmpty() && current.length + p.length + 2 > maxChars) {
                        blocks.add(current.toString().trim())
                        current.clear()
                    }
                    if (current.isNotEmpty()) {
                        current.append("\n\n")
                    }
                    current.append(p)
                }
            }
            if (current.isNotEmpty()) {
                blocks.add(current.toString().trim())
            }
            return blocks.ifEmpty { listOf(trimmed) }
        }
    }
}
