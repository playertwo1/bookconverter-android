package io.github.playertwo1.bookconverter.ui.library

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.translationModels
import io.github.playertwo1.bookconverter.data.ChatGptPdfImageTranscriber
import io.github.playertwo1.bookconverter.data.PdfAgentConsent
import io.github.playertwo1.bookconverter.data.PdfAgentId
import io.github.playertwo1.bookconverter.data.PdfAgentRegistry
import io.github.playertwo1.bookconverter.data.PdfEditableExporter
import io.github.playertwo1.bookconverter.data.PdfImagePage
import io.github.playertwo1.bookconverter.data.PdfTranscriptionWorkflow
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.ReviewedPdfPage
import io.github.playertwo1.bookconverter.data.SavedScannedPage
import io.github.playertwo1.bookconverter.data.ScannedPageStatus
import io.github.playertwo1.bookconverter.data.ScannedPdfRepository
import io.github.playertwo1.bookconverter.data.ScannedPdfSession
import io.github.playertwo1.bookconverter.data.ScannedPdfSessionStore
import kotlinx.coroutines.CancellationException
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

class ScannedPdfViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = ProviderSettings(app)
    private val repository = ScannedPdfRepository(app)
    private val sessionStore = ScannedPdfSessionStore(File(app.filesDir, "scanned_pdf_sessions"))
    private val exportsDir = File(app.cacheDir, "exports")

    private val _uiState = MutableStateFlow(ScannedPdfUiState())
    val uiState: StateFlow<ScannedPdfUiState> = _uiState.asStateFlow()

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    private var stagedFile: File? = null
    private var currentDocHash: String? = null
    private var processingJob: Job? = null
    private var bitmapJob: Job? = null

    init {
        refreshProviders()
    }

    fun refreshProviders() {
        val connected = settings.hasKey(Provider.CHATGPT)
        val account = if (connected) settings.chatGptTokens()?.let { it.email ?: "conta conectada" } else null
        val savedModel = if (connected) settings.lastModel(Provider.CHATGPT) else null
        _uiState.update { state ->
            state.copy(
                codexConnected = connected,
                codexAccount = account,
                selectedModel = state.selectedModel ?: savedModel,
            )
        }
        if (connected && _uiState.value.availableModels.isEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                val models = runCatching {
                    val client = settings.client(Provider.CHATGPT) ?: return@runCatching emptyList()
                    translationModels(client.listModels())
                }.getOrDefault(emptyList())
                if (models.isNotEmpty()) {
                    _uiState.update { state ->
                        val chosen = state.selectedModel?.takeIf { it in models } ?: models.first()
                        state.copy(availableModels = models, selectedModel = chosen)
                    }
                }
            }
        }
    }

    fun importPdf(uri: Uri) {
        _uiState.update { it.copy(isBusy = true, errorMessage = null, statusText = "Validando PDF via SAF…") }
        viewModelScope.launch {
            try {
                val staged = withContext(Dispatchers.IO) { repository.stageAndInspect(uri) }
                stagedFile = staged.stagedFile
                currentDocHash = staged.docHash

                val existing = withContext(Dispatchers.IO) { sessionStore.load(staged.docHash) }
                val session = if (existing != null && existing.pageCount == staged.pageCount) {
                    existing
                } else {
                    val baseTitle = staged.displayName.removeSuffix(".pdf").removeSuffix(".PDF").ifBlank { "PDF editável" }
                    ScannedPdfSession(
                        docHash = staged.docHash,
                        displayName = staged.displayName,
                        title = baseTitle,
                        pageCount = staged.pageCount,
                        selectedPages = (1..staged.pageCount).toList(),
                        pages = (1..staged.pageCount).map { num ->
                            SavedScannedPage(pageNumber = num, stableId = "${staged.docHash.take(12)}-p$num")
                        },
                    ).also { withContext(Dispatchers.IO) { sessionStore.save(it) } }
                }

                val selectedSet = session.selectedPages.toSet()
                val uiPages = session.pages.map { p ->
                    ScannedPageUi(
                        pageNumber = p.pageNumber,
                        stableId = p.stableId,
                        selected = p.pageNumber in selectedSet,
                        status = p.status,
                        text = p.text,
                        unreadableMarker = p.unreadableMarker.orEmpty(),
                        error = p.error,
                    )
                }
                val completedCount = uiPages.count { it.status == ScannedPageStatus.TRANSCRIBED || it.status == ScannedPageStatus.APPROVED }
                val nextStep = if (completedCount > 0) ScannedPdfStep.REVIEW else ScannedPdfStep.CONFIGURE
                val firstReview = uiPages.firstOrNull { it.status == ScannedPageStatus.TRANSCRIBED || it.status == ScannedPageStatus.APPROVED }?.pageNumber ?: 1

                _uiState.update { state ->
                    state.copy(
                        step = nextStep,
                        isBusy = false,
                        statusText = if (completedCount > 0) "Sessão retomada: $completedCount página(s) já concluídas serão preservadas." else null,
                        displayName = session.displayName,
                        docHashShort = session.docHash.take(12),
                        title = session.title,
                        pageCount = session.pageCount,
                        previewCompleted = session.previewCompleted,
                        selectedModel = session.selectedModel ?: state.selectedModel,
                        pages = uiPages,
                        activeReviewPage = firstReview,
                        canShareOrSave = false,
                        exportedReportSummary = null,
                    )
                }
                if (nextStep == ScannedPdfStep.REVIEW) {
                    loadPreviewBitmap(firstReview)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusText = null,
                        errorMessage = e.message ?: "Não foi possível abrir o PDF selecionado.",
                    )
                }
            }
        }
    }

    fun onEvent(event: ScannedPdfEvent) {
        when (event) {
            ScannedPdfEvent.OpenProviders -> Unit // Handled by Route
            is ScannedPdfEvent.SelectModel -> {
                settings.setLastModel(Provider.CHATGPT, event.model)
                _uiState.update { it.copy(selectedModel = event.model) }
                persistCurrentSession()
            }
            is ScannedPdfEvent.TogglePage -> {
                _uiState.update { state ->
                    val updated = state.pages.map {
                        if (it.pageNumber == event.pageNumber) it.copy(selected = !it.selected) else it
                    }
                    state.copy(pages = updated, errorMessage = null)
                }
                persistCurrentSession()
            }
            ScannedPdfEvent.SelectAllPages -> {
                _uiState.update { state -> state.copy(pages = state.pages.map { it.copy(selected = true) }, errorMessage = null) }
                persistCurrentSession()
            }
            ScannedPdfEvent.SelectPreviewPages -> {
                _uiState.update { state ->
                    state.copy(pages = state.pages.map { it.copy(selected = it.pageNumber <= 2) }, errorMessage = null)
                }
                persistCurrentSession()
            }
            is ScannedPdfEvent.SetTitle -> {
                _uiState.update { it.copy(title = event.title, errorMessage = null) }
                persistCurrentSession()
            }
            is ScannedPdfEvent.SetExternalConsent -> {
                _uiState.update { it.copy(externalConsentChecked = event.checked, errorMessage = null) }
            }
            is ScannedPdfEvent.SetQuotaConsent -> {
                _uiState.update { it.copy(quotaConsentChecked = event.checked, errorMessage = null) }
            }
            ScannedPdfEvent.RunPreview -> startTranscription(previewOnly = true)
            ScannedPdfEvent.RunRemaining -> startTranscription(previewOnly = false)
            ScannedPdfEvent.CancelProcessing -> cancelProcessing()
            is ScannedPdfEvent.SelectReviewPage -> {
                _uiState.update { it.copy(activeReviewPage = event.pageNumber) }
                loadPreviewBitmap(event.pageNumber)
            }
            is ScannedPdfEvent.UpdatePageText -> {
                _uiState.update { state ->
                    state.copy(
                        pages = state.pages.map {
                            if (it.pageNumber == event.pageNumber) {
                                it.copy(text = event.text, status = ScannedPageStatus.TRANSCRIBED, error = null)
                            } else it
                        },
                        errorMessage = null,
                    )
                }
                persistCurrentSession()
            }
            is ScannedPdfEvent.UpdateUnreadableMarker -> {
                _uiState.update { state ->
                    state.copy(
                        pages = state.pages.map {
                            if (it.pageNumber == event.pageNumber) {
                                val nextStatus = if (event.marker.isNotBlank() || it.status == ScannedPageStatus.APPROVED) {
                                    ScannedPageStatus.TRANSCRIBED
                                } else {
                                    it.status
                                }
                                it.copy(unreadableMarker = event.marker, status = nextStatus, error = null)
                            } else it
                        },
                        errorMessage = null,
                    )
                }
                persistCurrentSession()
            }
            is ScannedPdfEvent.ApprovePage -> {
                _uiState.update { state ->
                    val updated = state.pages.map { p ->
                        if (p.pageNumber == event.pageNumber) {
                            if (p.text.isBlank() && p.unreadableMarker.isBlank()) {
                                return@update state.copy(errorMessage = "Página ${p.pageNumber} está vazia: preencha o texto ou informe um marcador de trecho ilegível.")
                            }
                            p.copy(status = ScannedPageStatus.APPROVED, error = null)
                        } else p
                    }
                    val nextPending = updated.firstOrNull { it.pageNumber > event.pageNumber && it.status != ScannedPageStatus.APPROVED }?.pageNumber
                        ?: event.pageNumber
                    state.copy(pages = updated, activeReviewPage = nextPending, errorMessage = null)
                }
                persistCurrentSession()
                loadPreviewBitmap(_uiState.value.activeReviewPage)
            }
            is ScannedPdfEvent.RedoPage -> redoSinglePage(event.pageNumber)
            is ScannedPdfEvent.SetPartialExportConfirmed -> {
                _uiState.update { it.copy(partialExportConfirmed = event.checked, errorMessage = null) }
            }
            ScannedPdfEvent.BackToConfigure -> {
                _uiState.update { it.copy(step = ScannedPdfStep.CONFIGURE, errorMessage = null, statusText = null) }
            }
            ScannedPdfEvent.DiscardSession -> discardSession()
            ScannedPdfEvent.ClearError -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun startTranscription(previewOnly: Boolean, explicitPages: List<Int>? = null) {
        if (processingJob?.isActive == true) return
        val state = _uiState.value
        val file = stagedFile ?: return
        if (!state.codexConnected) {
            _uiState.update { it.copy(errorMessage = "Conecte o ChatGPT / Codex em Provedores de IA antes de enviar.") }
            return
        }
        if (!state.externalConsentChecked || !state.quotaConsentChecked) {
            _uiState.update { it.copy(errorMessage = "Confirme os dois termos de consentimento antes do envio.") }
            return
        }
        val candidates = if (explicitPages != null) {
            val wanted = explicitPages.toSet()
            state.pages.filter { it.pageNumber in wanted }
        } else {
            state.pages.filter { page ->
                page.selected && page.status != ScannedPageStatus.APPROVED && page.status != ScannedPageStatus.TRANSCRIBED
            }
        }
        val targets = if (previewOnly && explicitPages == null) candidates.take(2) else candidates
        if (targets.isEmpty()) {
            _uiState.update { it.copy(step = ScannedPdfStep.REVIEW, statusText = "Todas as páginas selecionadas já foram transcritas.") }
            loadPreviewBitmap(state.activeReviewPage)
            return
        }

        _uiState.update {
            it.copy(
                step = ScannedPdfStep.TRANSCRIBING,
                errorMessage = null,
                statusText = if (previewOnly) "Transcrevendo prévia (até 2 páginas)…" else "Transcrevendo páginas selecionadas…",
                progressCurrent = 0,
                progressTotal = targets.size,
            )
        }

        processingJob = viewModelScope.launch {
            try {
                val rendered = ArrayList<PdfImagePage>(targets.size)
                var totalBytes = 0L
                for ((idx, page) in targets.withIndex()) {
                    ensureActive()
                    val jpeg = withContext(Dispatchers.IO) { repository.renderPageJpeg(file, page.pageNumber) }
                    totalBytes += jpeg.size
                    if (totalBytes > PdfTranscriptionWorkflow.MAX_SELECTED_IMAGE_BYTES) {
                        throw IOException("O lote selecionado excede 16 MiB de imagens. Selecione menos páginas por vez e retome depois.")
                    }
                    rendered += PdfImagePage(page.stableId, page.pageNumber, jpeg)
                    _uiState.update { it.copy(statusText = "Renderizando página ${page.pageNumber} (${idx + 1}/${targets.size})…") }
                }

                val selectedIds = rendered.map { it.stableId }.toSet()
                val consent = PdfAgentConsent(
                    agentId = PdfAgentId.CODEX,
                    selectedPageIds = selectedIds,
                    externalProcessingConfirmed = _uiState.value.externalConsentChecked,
                    quotaUseConfirmed = _uiState.value.quotaConsentChecked,
                )

                var completed = 0
                val transcriber = ChatGptPdfImageTranscriber.create(
                    settings = settings,
                    selectedModel = _uiState.value.selectedModel,
                    onPageTranscribed = { transcript ->
                        completed++
                        applyTranscriptAndPersist(transcript)
                        _uiState.update {
                            it.copy(
                                progressCurrent = completed,
                                statusText = "Página ${transcript.pageNumber} transcrita ($completed/${targets.size}).",
                            )
                        }
                    },
                )
                val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(transcriber)))
                val transcripts = workflow.transcribe(rendered, selectedIds, consent)
                transcripts.forEach { applyTranscriptAndPersist(it) }

                val firstPage = targets.first().pageNumber
                _uiState.update { cur ->
                    cur.copy(
                        step = ScannedPdfStep.REVIEW,
                        previewCompleted = cur.previewCompleted || previewOnly,
                        activeReviewPage = firstPage,
                        statusText = if (previewOnly) {
                            "Prévia concluída. Revise as páginas antes de enviar o restante."
                        } else {
                            "Transcrição concluída. Revise e salve o PDF editável."
                        },
                    )
                }
                persistCurrentSession()
                loadPreviewBitmap(firstPage)
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        step = ScannedPdfStep.CONFIGURE,
                        statusText = "Envio cancelado. Páginas já concluídas foram preservadas para retomada.",
                    )
                }
            } catch (e: ProviderError) {
                _uiState.update {
                    it.copy(
                        step = if (it.pages.any { p -> p.status == ScannedPageStatus.TRANSCRIBED || p.status == ScannedPageStatus.APPROVED }) {
                            ScannedPdfStep.REVIEW
                        } else {
                            ScannedPdfStep.CONFIGURE
                        },
                        errorMessage = e.userMessage,
                        statusText = null,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        step = if (it.pages.any { p -> p.status == ScannedPageStatus.TRANSCRIBED || p.status == ScannedPageStatus.APPROVED }) {
                            ScannedPdfStep.REVIEW
                        } else {
                            ScannedPdfStep.CONFIGURE
                        },
                        errorMessage = e.message ?: "Falha durante a transcrição",
                        statusText = null,
                    )
                }
            }
        }
    }

    private fun redoSinglePage(pageNumber: Int) {
        _uiState.update { state ->
            state.copy(
                pages = state.pages.map {
                    if (it.pageNumber == pageNumber) {
                        it.copy(selected = true, status = ScannedPageStatus.PENDING, error = null)
                    } else it
                },
            )
        }
        persistCurrentSession()
        if (_uiState.value.externalConsentChecked && _uiState.value.quotaConsentChecked) {
            startTranscription(previewOnly = false, explicitPages = listOf(pageNumber))
        } else {
            _uiState.update {
                it.copy(
                    step = ScannedPdfStep.CONFIGURE,
                    statusText = "Página $pageNumber marcada para refazer. Confirme o envio para reprocessar apenas ela.",
                )
            }
        }
    }

    private fun applyTranscriptAndPersist(transcript: io.github.playertwo1.bookconverter.data.PdfPageTranscript) {
        val joinedText = transcript.blocks.sortedBy { it.order }.joinToString("\n\n") { it.text }
        _uiState.update { state ->
            state.copy(
                pages = state.pages.map { p ->
                    if (p.pageNumber == transcript.pageNumber) {
                        p.copy(
                            status = ScannedPageStatus.TRANSCRIBED,
                            text = joinedText,
                            unreadableMarker = transcript.unreadableMarker.orEmpty(),
                            error = null,
                        )
                    } else p
                },
            )
        }
        persistCurrentSession()
    }

    private fun cancelProcessing() {
        processingJob?.cancel()
        processingJob = null
    }

    fun exportToSaf(destinationUri: Uri) {
        val state = _uiState.value
        val reviewed = buildReviewedPagesOrReportError(state) ?: return
        _uiState.update { it.copy(isBusy = true, errorMessage = null, statusText = "Gerando e verificando PDF editável…") }
        viewModelScope.launch {
            var tempPdf: File? = null
            try {
                val report = withContext(Dispatchers.IO) {
                    if (!exportsDir.exists()) exportsDir.mkdirs()
                    tempPdf = File(exportsDir, "editable-${System.currentTimeMillis()}.pdf")
                    val res = PdfEditableExporter.write(
                        sourcePageCount = state.pageCount,
                        pages = reviewed,
                        title = state.title.ifBlank { "PDF editável" },
                        output = tempPdf!!,
                    )
                    val out = getApplication<Application>().contentResolver.openOutputStream(destinationUri)
                        ?: throw IOException("Não foi possível abrir o destino SAF escolhido")
                    out.use { stream ->
                        tempPdf!!.inputStream().use { input -> input.copyTo(stream) }
                    }
                    res
                }
                _uiState.update {
                    it.copy(
                        step = ScannedPdfStep.EXPORTED,
                        isBusy = false,
                        statusText = null,
                        canShareOrSave = true,
                        exportedReportSummary = "PDF editável salvo via SAF (${report.pages} página(s), camada de texto verificada).",
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusText = null,
                        errorMessage = e.message ?: "Falha ao salvar PDF editável",
                    )
                }
            } finally {
                tempPdf?.delete()
            }
        }
    }

    fun prepareShareIntent(onReady: (Intent) -> Unit) {
        val state = _uiState.value
        val reviewed = buildReviewedPagesOrReportError(state) ?: return
        _uiState.update { it.copy(isBusy = true, errorMessage = null, statusText = "Preparando PDF para compartilhamento…") }
        viewModelScope.launch {
            try {
                val sharedFile = withContext(Dispatchers.IO) {
                    cleanupExportsDir()
                    if (!exportsDir.exists()) exportsDir.mkdirs()
                    val safeName = state.title.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "pdf_editavel" }
                    val out = File(exportsDir, "$safeName.pdf")
                    PdfEditableExporter.write(
                        sourcePageCount = state.pageCount,
                        pages = reviewed,
                        title = state.title.ifBlank { "PDF editável" },
                        output = out,
                    )
                    out
                }
                val app = getApplication<Application>()
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", sharedFile)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                _uiState.update {
                    it.copy(
                        step = ScannedPdfStep.EXPORTED,
                        isBusy = false,
                        statusText = null,
                        canShareOrSave = true,
                        exportedReportSummary = "PDF editável validado e pronto para abrir em um editor compatível.",
                    )
                }
                onReady(Intent.createChooser(intent, "Compartilhar PDF editável"))
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusText = null,
                        errorMessage = e.message ?: "Falha ao preparar compartilhamento",
                    )
                }
            }
        }
    }

    private fun buildReviewedPagesOrReportError(state: ScannedPdfUiState): List<ReviewedPdfPage>? {
        if (state.title.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Informe um título antes de exportar.") }
            return null
        }
        val missingPages = state.pages.filter { it.text.isBlank() && it.unreadableMarker.isBlank() }
        if (missingPages.isNotEmpty() && !state.partialExportConfirmed) {
            _uiState.update {
                it.copy(
                    errorMessage = "Faltam páginas sem transcrição (${missingPages.joinToString { p -> p.pageNumber.toString() }}). " +
                        "Transcreva todas ou marque a confirmação de exportação parcial.",
                )
            }
            return null
        }
        return state.pages.sortedBy { it.pageNumber }.map { p ->
            val marker = p.unreadableMarker.trim().ifBlank {
                if (p.text.isBlank()) "Página não transcrita pelo usuário" else null
            }
            ReviewedPdfPage(
                stableId = p.stableId,
                sourcePage = p.pageNumber,
                text = p.text,
                unreadableMarker = marker,
            )
        }
    }

    private fun loadPreviewBitmap(pageNumber: Int) {
        val file = stagedFile ?: return
        bitmapJob?.cancel()
        bitmapJob = viewModelScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching { repository.renderPageBitmap(file, pageNumber) }.getOrNull()
            }
            val old = _previewBitmap.value
            _previewBitmap.value = bmp
            if (old != null && old !== bmp && !old.isRecycled) {
                old.recycle()
            }
        }
    }

    private fun persistCurrentSession() {
        val hash = currentDocHash ?: return
        val state = _uiState.value
        val session = ScannedPdfSession(
            docHash = hash,
            displayName = state.displayName,
            title = state.title,
            pageCount = state.pageCount,
            selectedPages = state.pages.filter { it.selected }.map { it.pageNumber },
            previewCompleted = state.previewCompleted,
            selectedModel = state.selectedModel,
            pages = state.pages.map {
                SavedScannedPage(
                    pageNumber = it.pageNumber,
                    stableId = it.stableId,
                    status = it.status,
                    text = it.text,
                    unreadableMarker = it.unreadableMarker.ifBlank { null },
                    error = it.error,
                )
            },
        )
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { sessionStore.save(session) }
        }
    }

    private fun discardSession() {
        cancelProcessing()
        bitmapJob?.cancel()
        val old = _previewBitmap.value
        _previewBitmap.value = null
        if (old != null && !old.isRecycled) old.recycle()
        val hash = currentDocHash
        stagedFile = null
        currentDocHash = null
        viewModelScope.launch(Dispatchers.IO) {
            repository.cleanupStaged(hash)
            if (hash != null) sessionStore.delete(hash)
            cleanupExportsDir()
        }
        _uiState.update { state ->
            ScannedPdfUiState(
                codexConnected = state.codexConnected,
                codexAccount = state.codexAccount,
                availableModels = state.availableModels,
                selectedModel = state.selectedModel,
            )
        }
    }

    private fun cleanupExportsDir() {
        exportsDir.listFiles()?.forEach { it.delete() }
    }

    override fun onCleared() {
        cancelProcessing()
        bitmapJob?.cancel()
        val old = _previewBitmap.value
        _previewBitmap.value = null
        if (old != null && !old.isRecycled) old.recycle()
        repository.cleanupStaged(currentDocHash)
    }
}
