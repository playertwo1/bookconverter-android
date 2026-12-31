package io.github.playertwo1.bookconverter.ui.library

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.PdfEpubPackager
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.translationModels
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.ChatGptPdfImageTranscriber
import io.github.playertwo1.bookconverter.data.EditablePdfReport
import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator
import io.github.playertwo1.bookconverter.data.PdfAgentConsent
import io.github.playertwo1.bookconverter.data.PdfAgentId
import io.github.playertwo1.bookconverter.data.PdfAgentRegistry
import io.github.playertwo1.bookconverter.data.PdfEditableExporter
import io.github.playertwo1.bookconverter.data.PdfPageDescriptor
import io.github.playertwo1.bookconverter.data.PdfPageTranscript
import io.github.playertwo1.bookconverter.data.PdfPageTranscriptionOutcome
import io.github.playertwo1.bookconverter.data.PdfRenderSession
import io.github.playertwo1.bookconverter.data.PdfTranscriptionWorkflow
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.ReviewedPdfPage
import io.github.playertwo1.bookconverter.data.SavedScannedPage
import io.github.playertwo1.bookconverter.data.ScannedPageStatus
import io.github.playertwo1.bookconverter.data.ScannedPdfRepository
import io.github.playertwo1.bookconverter.data.ScannedPdfSession
import io.github.playertwo1.bookconverter.data.ScannedPdfSessionStore
import io.github.playertwo1.bookconverter.data.StagedScannedPdf
import io.github.playertwo1.bookconverter.data.importEpub
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ScannedPdfViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = ProviderSettings(app)
    private val repository = ScannedPdfRepository(app)
    private val sessionStore = ScannedPdfSessionStore(File(app.filesDir, "scanned_pdf_sessions"))
    private val exportsDir = ExportCacheDirs.scannedPdf(app.cacheDir)

    private val _uiState = MutableStateFlow(
        ScannedPdfUiState(
            textLayerVerificationSupported = PdfEditableExporter.isTextLayerVerificationSupported(),
        ),
    )
    val uiState: StateFlow<ScannedPdfUiState> = _uiState.asStateFlow()

    private val _previewState = MutableStateFlow<ScannedPreviewState>(ScannedPreviewState.Idle)
    val previewState: StateFlow<ScannedPreviewState> = _previewState.asStateFlow()

    private var stagedFile: File? = null

    @Volatile
    private var currentDocHash: String? = null
    private var importJob: Job? = null
    private var processingJob: Job? = null
    private var bitmapJob: Job? = null
    private var exportJob: Job? = null
    private val activeExportDirs: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val activeImportGeneration = AtomicLong(0L)
    private val previewSessionHolder = ScannedPdfPreviewSessionHolder(
        openSession = repository::openRenderSession,
        renderPage = { session, pageNumber -> session.renderPageBitmap(pageNumber) },
    )

    private val persistence = SessionPersistenceController(
        scope = viewModelScope,
        ioDispatcher = Dispatchers.IO,
        saveAction = sessionStore::save,
        deleteAction = sessionStore::delete,
        onSaveError = { error ->
            _uiState.update { state ->
                state.copy(errorMessage = formatSessionSaveError(error))
            }
        },
    )

    private val modelsController = ScannedPdfModelsController(
        scope = viewModelScope,
        ioDispatcher = Dispatchers.IO,
        uiState = _uiState,
        isConnected = { settings.hasKey(Provider.CHATGPT) },
        accountLabel = { settings.chatGptTokens()?.let { it.email ?: "conta conectada" } },
        lastSavedModel = { settings.lastModel(Provider.CHATGPT) },
        fetchModels = {
            settings.client(Provider.CHATGPT)?.let { client ->
                translationModels(client.listModels())
            }
        },
    )

    init {
        refreshProviders()
        val cutoffMillis = System.currentTimeMillis() - ScannedPdfRepository.STALE_CACHE_TTL_MILLIS
        viewModelScope.launch(Dispatchers.IO) {
            repository.sweepStaleWorkFiles(
                activeDocHash = currentDocHash,
                cutoffMillis = cutoffMillis,
            )
        }
    }

    fun refreshProviders() {
        modelsController.refresh(forceReload = false)
    }

    private fun retryModels() {
        modelsController.refresh(forceReload = true)
    }

    fun importPdf(uri: Uri) {
        persistence.flushPendingSaveAsync()
        val generation = activeImportGeneration.incrementAndGet()
        val previousImportJob = importJob
        val previousProcessingJob = processingJob
        processingJob = null
        val previousBitmapJob = bitmapJob
        bitmapJob = null
        val previousExportJob = exportJob
        exportJob = null
        previousImportJob?.cancel()
        previousProcessingJob?.cancel()
        previousBitmapJob?.cancel()
        previousExportJob?.cancel()
        _previewState.value = ScannedPreviewState.Idle
        _uiState.update { it.copy(isBusy = true, errorMessage = null, pageRangeError = null, statusText = "Validando PDF…") }
        importJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            performScannedPdfImport(
                generation = generation,
                activeGeneration = activeImportGeneration,
                previousJobs = ScannedPdfPreviousJobs(
                    importJob = previousImportJob,
                    processingJob = previousProcessingJob,
                    bitmapJob = previousBitmapJob,
                    exportJob = previousExportJob,
                ),
                callbacks = ScannedPdfImportCallbacks(
                    flushPendingSave = { persistence.flushPendingSave() },
                    stageAndInspect = { repository.stageAndInspect(uri) },
                    loadOrCreateSession = { staged ->
                        val existing = sessionStore.load(staged.docHash)
                        if (existing != null && existing.pageCount == staged.pageCount) {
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
                            ).also { sessionStore.save(it) }
                        }
                    },
                    currentDocHash = { currentDocHash },
                    cleanupStaged = repository::cleanupStaged,
                    closePreviewSession = previewSessionHolder::close,
                    onCommit = { staged, session ->
                        stagedFile = staged.stagedFile
                        currentDocHash = staged.docHash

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
                    },
                    onFailure = { e ->
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                statusText = null,
                                errorMessage = e.message ?: "Não foi possível abrir o PDF selecionado.",
                            )
                        }
                    },
                ),
            )
        }
    }

    fun onEvent(event: ScannedPdfEvent) {
        when (event) {
            ScannedPdfEvent.OpenProviders -> Unit // Handled by Route
            ScannedPdfEvent.RetryModels -> retryModels()
            is ScannedPdfEvent.SelectModel -> {
                _uiState.update { it.copy(selectedModel = event.model) }
                viewModelScope.launch(Dispatchers.IO) {
                    settings.setLastModel(Provider.CHATGPT, event.model)
                }
                persistCurrentSession()
            }
            is ScannedPdfEvent.TogglePage -> {
                _uiState.update { state ->
                    val updated = state.pages.map {
                        if (it.pageNumber == event.pageNumber) it.copy(selected = !it.selected) else it
                    }
                    state.copy(pages = updated, errorMessage = null, pageRangeError = null)
                }
                persistCurrentSession()
            }
            ScannedPdfEvent.SelectAllPages -> {
                _uiState.update { state ->
                    state.copy(pages = state.pages.map { it.copy(selected = true) }, errorMessage = null, pageRangeError = null)
                }
                persistCurrentSession()
            }
            ScannedPdfEvent.DeselectAllPages -> {
                _uiState.update { state ->
                    state.copy(pages = state.pages.map { it.copy(selected = false) }, errorMessage = null, pageRangeError = null)
                }
                persistCurrentSession()
            }
            ScannedPdfEvent.SelectPreviewPages -> {
                _uiState.update { state ->
                    state.copy(pages = state.pages.map { it.copy(selected = it.pageNumber <= 2) }, errorMessage = null, pageRangeError = null)
                }
                persistCurrentSession()
            }
            is ScannedPdfEvent.ApplyPageRange -> {
                val result = applyPageRangeToState(_uiState.value, event.input)
                _uiState.value = result.state
                if (result.applied) {
                    persistCurrentSession()
                }
            }
            is ScannedPdfEvent.SetTitle -> {
                _uiState.update { it.copy(title = event.title, errorMessage = null) }
                persistCurrentSessionDebounced()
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
                val clamped = event.pageNumber.coerceIn(1, maxOf(1, _uiState.value.pageCount))
                _uiState.update { it.copy(activeReviewPage = clamped) }
                loadPreviewBitmap(clamped)
            }
            ScannedPdfEvent.RetryPreview -> {
                loadPreviewBitmap(_uiState.value.activeReviewPage)
            }
            is ScannedPdfEvent.UpdatePageText -> {
                _uiState.update { state ->
                    state.copy(
                        pages = state.pages.map {
                            if (it.pageNumber == event.pageNumber) {
                                it.copy(text = event.text, status = ScannedPageStatus.TRANSCRIBED, error = null)
                            } else {
                                it
                            }
                        },
                        errorMessage = null,
                    )
                }
                persistCurrentSessionDebounced()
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
                            } else {
                                it
                            }
                        },
                        errorMessage = null,
                    )
                }
                persistCurrentSessionDebounced()
            }
            is ScannedPdfEvent.ApprovePage -> {
                _uiState.update { state ->
                    val updated = state.pages.map { p ->
                        if (p.pageNumber == event.pageNumber) {
                            if (p.text.isBlank() && p.unreadableMarker.isBlank()) {
                                return@update state.copy(errorMessage = "Página ${p.pageNumber} está vazia: preencha o texto ou informe um marcador de trecho ilegível.")
                            }
                            p.copy(status = ScannedPageStatus.APPROVED, error = null)
                        } else {
                            p
                        }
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
        persistence.flushPendingSaveAsync()
        val state = _uiState.value
        val file = stagedFile ?: return
        if (!state.codexConnected) {
            _uiState.update { it.copy(errorMessage = "Conecte o ChatGPT / Codex em Provedores de IA antes de enviar.") }
            return
        }
        val readyModels = (state.modelsState as? ScannedPdfModelsState.Ready)?.models.orEmpty()
        if (state.selectedModel == null || state.selectedModel !in readyModels) {
            _uiState.update { it.copy(errorMessage = "Selecione um modelo disponível antes de enviar.") }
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
                statusText = if (previewOnly) "Preparando prévia (até 2 páginas)…" else "Preparando páginas selecionadas…",
                progressCurrent = 0,
                progressTotal = targets.size,
                transcriptionPhase = ScannedTranscriptionPhase.RENDERING,
                currentBatch = 1,
                totalBatches = 1,
            )
        }

        val generation = activeImportGeneration.get()
        processingJob = viewModelScope.launch {
            var renderSession: PdfRenderSession? = null
            try {
                persistence.flushPendingSave()
                if (activeImportGeneration.get() != generation) return@launch

                val completed = AtomicInteger(0)
                val renderedCount = AtomicInteger(0)
                val appliedPageNumbers = Collections.synchronizedSet(mutableSetOf<Int>())
                val isStillActive = { activeImportGeneration.get() == generation }

                renderSession = withContext(Dispatchers.IO) {
                    repository.openRenderSession(file)
                }
                val activeRenderSession = renderSession

                val transcriber = ChatGptPdfImageTranscriber.create(
                    settings = settings,
                    selectedModel = _uiState.value.selectedModel,
                    onPageTranscribed = { transcript ->
                        recordTranscribedPage(
                            uiState = _uiState,
                            transcript = transcript,
                            totalTargets = targets.size,
                            completed = completed,
                            appliedPageNumbers = appliedPageNumbers,
                            onPersist = ::persistCurrentSessionDebounced,
                            isActive = isStillActive,
                        )
                    },
                    onPageFailed = { _, pageNumber, message ->
                        recordFailedPage(
                            uiState = _uiState,
                            pageNumber = pageNumber,
                            errorMessage = message,
                            totalTargets = targets.size,
                            completed = completed,
                            appliedPageNumbers = appliedPageNumbers,
                            onPersist = ::persistCurrentSessionDebounced,
                            isActive = isStillActive,
                        )
                    },
                )
                val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(transcriber)))

                val allOutcomes = streamTargetPagesSinglePass(
                    targets = targets,
                    workflow = workflow,
                    uiState = _uiState,
                    completed = completed,
                    renderedCount = renderedCount,
                    isStillActive = isStillActive,
                    renderPageJpeg = activeRenderSession::renderPageJpeg,
                )

                if (activeImportGeneration.get() != generation) return@launch
                val missingTranscripts = allOutcomes
                    .filterIsInstance<PdfPageTranscriptionOutcome.Success>()
                    .map { it.transcript }
                    .filter { it.pageNumber !in appliedPageNumbers }
                val missingFailures = allOutcomes
                    .filterIsInstance<PdfPageTranscriptionOutcome.Failure>()
                    .filter { it.pageNumber !in appliedPageNumbers }

                val failedPages = allOutcomes.filterIsInstance<PdfPageTranscriptionOutcome.Failure>()
                val succeededCount = allOutcomes.count { it is PdfPageTranscriptionOutcome.Success }
                val firstFocusPage = failedPages.firstOrNull()?.pageNumber ?: targets.first().pageNumber
                _uiState.update { cur ->
                    if (activeImportGeneration.get() != generation) return@update cur
                    var updatedPages = if (missingTranscripts.isEmpty()) {
                        cur.pages
                    } else {
                        applyTranscriptsToPages(cur.pages, missingTranscripts)
                    }
                    if (missingFailures.isNotEmpty()) {
                        val failByPage = missingFailures.associateBy { it.pageNumber }
                        updatedPages = updatedPages.map { page ->
                            val fail = failByPage[page.pageNumber] ?: return@map page
                            page.copy(status = ScannedPageStatus.FAILED, error = fail.message)
                        }
                    }
                    val summaryStatus = when {
                        failedPages.isNotEmpty() && succeededCount > 0 ->
                            "$succeededCount página(s) transcritas e ${failedPages.size} falharam. Revise ou refaça as páginas com erro."
                        failedPages.isNotEmpty() ->
                            "${failedPages.size} página(s) falharam na transcrição. Tente novamente na revisão."
                        previewOnly ->
                            "Prévia concluída. Revise as páginas antes de enviar o restante."
                        else ->
                            "Transcrição concluída. Revise e salve o PDF editável."
                    }
                    cur.copy(
                        pages = updatedPages,
                        step = ScannedPdfStep.REVIEW,
                        previewCompleted = cur.previewCompleted || previewOnly,
                        activeReviewPage = firstFocusPage,
                        statusText = summaryStatus,
                    )
                }
                if (activeImportGeneration.get() != generation) return@launch
                persistCurrentSession()
                loadPreviewBitmap(firstFocusPage)
            } catch (cancel: CancellationException) {
                applyProcessingCancellation(
                    generation = generation,
                    activeGeneration = activeImportGeneration,
                    uiState = _uiState,
                    flushPendingSaveAsync = persistence::flushPendingSaveAsync,
                )
                throw cancel
            } catch (e: ProviderError) {
                if (activeImportGeneration.get() == generation) {
                    persistence.flushPendingSaveAsync()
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
                }
            } catch (e: Exception) {
                if (activeImportGeneration.get() == generation) {
                    persistence.flushPendingSaveAsync()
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
            } finally {
                val sessionToClose = renderSession
                if (sessionToClose != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { sessionToClose.close() }
                    }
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
                    } else {
                        it
                    }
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

    private fun cancelProcessing() {
        processingJob?.cancel()
        processingJob = null
    }

    fun exportToSaf(destinationUri: Uri) {
        val state = _uiState.value
        if (!canStartScannedPdfExport(state, exportJob)) return
        persistence.flushPendingSaveAsync()
        val reviewed = buildReviewedPagesOrReportError(state) ?: return
        val generation = activeImportGeneration.get()
        _uiState.update {
            if (activeImportGeneration.get() != generation) return@update it
            it.copy(
                isBusy = true,
                errorMessage = null,
                statusText = if (it.textLayerVerificationSupported) {
                    "Gerando e verificando PDF editável…"
                } else {
                    "Gerando e validando PDF editável…"
                },
            )
        }
        val exportContext = ScannedPdfExportContext(
            generation = generation,
            activeGeneration = activeImportGeneration,
            uiState = _uiState,
            exportsDir = exportsDir,
            activeExportDirs = activeExportDirs,
        )
        exportJob = viewModelScope.launch {
            performScannedPdfSafExport(
                context = exportContext,
                flushPendingSave = { persistence.flushPendingSave() },
                writeAndCopy = { tempPdf ->
                    val res = PdfEditableExporter.write(
                        sourcePageCount = state.pageCount,
                        pages = reviewed,
                        title = state.title.ifBlank { "PDF editável" },
                        output = tempPdf,
                    )
                    val out = getApplication<Application>().contentResolver.openOutputStream(destinationUri)
                        ?: throw IOException("Não foi possível salvar no local escolhido")
                    out.use { stream ->
                        tempPdf.inputStream().use { input -> input.copyTo(stream) }
                    }
                    res
                },
            )
        }
    }

    fun prepareShareIntent(onReady: (Intent) -> Unit) {
        val state = _uiState.value
        if (!canStartScannedPdfExport(state, exportJob)) return
        persistence.flushPendingSaveAsync()
        val reviewed = buildReviewedPagesOrReportError(state) ?: return
        val generation = activeImportGeneration.get()
        _uiState.update {
            if (activeImportGeneration.get() != generation) return@update it
            it.copy(isBusy = true, errorMessage = null, statusText = "Preparando PDF para compartilhamento…")
        }
        val safeName = state.title.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "pdf_editavel" }
        val exportContext = ScannedPdfExportContext(
            generation = generation,
            activeGeneration = activeImportGeneration,
            uiState = _uiState,
            exportsDir = exportsDir,
            activeExportDirs = activeExportDirs,
        )
        exportJob = viewModelScope.launch {
            performScannedPdfShareExport(
                context = exportContext,
                safeFileName = safeName,
                flushPendingSave = { persistence.flushPendingSave() },
                writePdf = { out ->
                    PdfEditableExporter.write(
                        sourcePageCount = state.pageCount,
                        pages = reviewed,
                        title = state.title.ifBlank { "PDF editável" },
                        output = out,
                    )
                },
                buildSharePayload = { sharedFile ->
                    val app = getApplication<Application>()
                    val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", sharedFile)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    Intent.createChooser(intent, "Compartilhar PDF editável")
                },
                onReady = onReady,
            )
        }
    }

    fun importAsEpubToLibrary(onImported: (Long) -> Unit) {
        val state = _uiState.value
        if (!canStartScannedPdfExport(state, exportJob)) return
        persistence.flushPendingSaveAsync()
        val reviewed = buildReviewedPagesOrReportError(state) ?: return
        val generation = activeImportGeneration.get()
        _uiState.update {
            if (activeImportGeneration.get() != generation) return@update it
            it.copy(
                isBusy = true,
                errorMessage = null,
                statusText = "Gerando EPUB e adicionando à biblioteca…",
            )
        }
        val safeName = state.title.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "pdf_escaneado" }
        val exportContext = ScannedPdfExportContext(
            generation = generation,
            activeGeneration = activeImportGeneration,
            uiState = _uiState,
            exportsDir = exportsDir,
            activeExportDirs = activeExportDirs,
        )
        exportJob = viewModelScope.launch {
            performScannedPdfEpubLibraryImport(
                context = exportContext,
                safeFileName = safeName,
                flushPendingSave = { persistence.flushPendingSave() },
                packageEpub = { tempEpub ->
                    packageReviewedPagesAsEpub(
                        pages = reviewed,
                        title = state.title,
                        output = tempEpub,
                    )
                },
                importIntoLibrary = { tempEpub, fileName ->
                    val app = getApplication<Application>()
                    val db = AppDatabase.get(app)
                    val result = tempEpub.inputStream().buffered().use { input ->
                        importEpub(
                            input = input,
                            sourceName = fileName,
                            booksDir = File(app.filesDir, "books"),
                            dao = db.books(),
                            seriesDao = db.series(),
                            bookAuthorDao = db.bookAuthors(),
                            coversDir = File(app.filesDir, "covers"),
                        )
                    }
                    if (!result.alreadyInLibrary) {
                        MetadataEnrichmentCoordinator.scheduleBookEnrichment(
                            context = app,
                            bookId = result.book.id,
                            metadataRevision = result.book.metadataRevision,
                        )
                    }
                    result.book.id
                },
                onImported = onImported,
            )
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
        val file = stagedFile ?: run {
            _previewState.value = ScannedPreviewState.Idle
            return
        }
        val generation = activeImportGeneration.get()
        bitmapJob?.cancel()
        bitmapJob = viewModelScope.launch {
            loadScannedPreviewState(
                target = _previewState,
                pageNumber = pageNumber,
                generation = generation,
                activeGeneration = activeImportGeneration,
                renderBitmap = { previewSessionHolder.renderPage(file, pageNumber) },
            )
        }
    }

    private fun buildCurrentSession(): ScannedPdfSession? {
        val hash = currentDocHash ?: return null
        val state = _uiState.value
        return ScannedPdfSession(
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
    }

    private fun persistCurrentSession() {
        if (currentDocHash == null) return
        persistence.saveImmediate { buildCurrentSession() }
    }

    private fun persistCurrentSessionDebounced() {
        if (currentDocHash == null) return
        persistence.scheduleDebouncedSave { buildCurrentSession() }
    }

    private fun discardSession() {
        activeImportGeneration.incrementAndGet()
        importJob?.cancel()
        importJob = null
        cancelProcessing()
        bitmapJob?.cancel()
        bitmapJob = null
        exportJob?.cancel()
        exportJob = null
        _previewState.value = ScannedPreviewState.Idle
        val hash = currentDocHash
        stagedFile = null
        currentDocHash = null
        persistence.cancelPendingAndDelete(
            docHash = hash,
            beforeDelete = {
                runBlocking { previewSessionHolder.close() }
                repository.cleanupStaged(hash)
            },
            afterDelete = { cleanupExportsDir() },
        )
        _uiState.update { state ->
            ScannedPdfUiState(
                codexConnected = state.codexConnected,
                codexAccount = state.codexAccount,
                modelsState = state.modelsState,
                selectedModel = state.selectedModel,
                textLayerVerificationSupported = state.textLayerVerificationSupported,
            )
        }
    }

    private fun cleanupExportsDir() {
        cleanupScannedPdfExportsDir(exportsDir, activeDirNames = activeExportDirs.toSet())
    }

    override fun onCleared() {
        activeImportGeneration.incrementAndGet()
        importJob?.cancel()
        importJob = null
        cancelProcessing()
        modelsController.cancel()
        bitmapJob?.cancel()
        bitmapJob = null
        exportJob?.cancel()
        exportJob = null
        _previewState.value = ScannedPreviewState.Idle
        val docHash = currentDocHash
        stagedFile = null
        currentDocHash = null
        persistence.flushPendingOnCleared(
            afterFlush = {
                runBlocking { previewSessionHolder.close() }
                repository.cleanupStaged(docHash)
            },
        )
    }
}

internal class ScannedPdfModelsController(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val uiState: MutableStateFlow<ScannedPdfUiState>,
    private val isConnected: () -> Boolean,
    private val accountLabel: () -> String?,
    private val lastSavedModel: () -> String?,
    private val fetchModels: () -> List<String>?,
) {
    private var modelsJob: Job? = null
    private val fetchGeneration = AtomicLong(0L)

    private data class ProviderSnapshot(
        val connected: Boolean,
        val account: String? = null,
        val savedModel: String? = null,
    )

    fun refresh(forceReload: Boolean = false) {
        val requestId = fetchGeneration.incrementAndGet()
        modelsJob?.cancel()
        modelsJob = scope.launch {
            val snapshot = withContext(ioDispatcher) {
                val connected = isConnected()
                if (!connected) {
                    ProviderSnapshot(connected = false)
                } else {
                    ProviderSnapshot(
                        connected = true,
                        account = accountLabel(),
                        savedModel = lastSavedModel(),
                    )
                }
            }
            if (fetchGeneration.get() != requestId) return@launch

            if (!snapshot.connected) {
                uiState.update { state ->
                    state.copy(
                        codexConnected = false,
                        codexAccount = null,
                        modelsState = ScannedPdfModelsState.Disconnected,
                        selectedModel = null,
                    )
                }
                return@launch
            }

            val currentModelsState = uiState.value.modelsState
            val hasLoadedModels = currentModelsState is ScannedPdfModelsState.Ready && currentModelsState.models.isNotEmpty()
            if (!forceReload && hasLoadedModels) {
                uiState.update { state ->
                    val chosen = state.selectedModel?.takeIf { it in currentModelsState.models }
                        ?: snapshot.savedModel?.takeIf { it in currentModelsState.models }
                        ?: currentModelsState.models.first()
                    state.copy(
                        codexConnected = true,
                        codexAccount = snapshot.account,
                        selectedModel = chosen,
                    )
                }
                return@launch
            }

            uiState.update { state ->
                state.copy(
                    codexConnected = true,
                    codexAccount = snapshot.account,
                    modelsState = ScannedPdfModelsState.Loading,
                    selectedModel = state.selectedModel ?: snapshot.savedModel,
                )
            }

            val result = withContext(ioDispatcher) {
                try {
                    val models = fetchModels()
                        ?: return@withContext ScannedPdfModelsState.Failed(
                            "Sessão do ChatGPT não encontrada. Conecte de novo em Ajustes.",
                        )
                    ScannedPdfModelsState.Ready(models)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProviderError) {
                    ScannedPdfModelsState.Failed(e.userMessage)
                } catch (e: Exception) {
                    val detail = e.message?.takeIf { it.isNotBlank() }?.take(160) ?: e.javaClass.simpleName
                    ScannedPdfModelsState.Failed("Falha ao listar modelos: $detail")
                }
            }
            if (fetchGeneration.get() != requestId || !uiState.value.codexConnected) return@launch
            when (result) {
                is ScannedPdfModelsState.Ready -> {
                    uiState.update { state ->
                        if (!state.codexConnected) return@update state
                        val chosen = state.selectedModel?.takeIf { it in result.models }
                            ?: snapshot.savedModel?.takeIf { it in result.models }
                            ?: result.models.firstOrNull()
                        state.copy(
                            modelsState = result,
                            selectedModel = chosen,
                        )
                    }
                }
                is ScannedPdfModelsState.Failed -> {
                    uiState.update { state ->
                        if (!state.codexConnected) return@update state
                        state.copy(
                            modelsState = result,
                        )
                    }
                }
                ScannedPdfModelsState.Disconnected, ScannedPdfModelsState.Loading -> Unit
            }
        }
    }

    fun cancel() {
        fetchGeneration.incrementAndGet()
        modelsJob?.cancel()
        modelsJob = null
    }
}

internal fun cleanupScannedPdfExportsDir(
    exportsDir: File,
    activeDirNames: Set<String> = emptySet(),
) {
    exportsDir.listFiles()?.forEach { entry ->
        when {
            entry.isDirectory -> if (entry.name !in activeDirNames) {
                entry.deleteRecursively()
            }
            entry.isFile -> entry.delete()
        }
    }
}

internal fun formatSessionSaveError(error: IOException): String = error.message?.takeIf { it.isNotBlank() }
    ?.let { "Não foi possível salvar o progresso da sessão: $it" }
    ?: "Não foi possível salvar o progresso da sessão no dispositivo."

internal suspend fun performScannedPdfImport(
    generation: Long,
    activeGeneration: AtomicLong,
    previousImportJob: Job?,
    previousProcessingJob: Job?,
    previousBitmapJob: Job?,
    flushPendingSave: suspend () -> Unit,
    stageAndInspect: () -> StagedScannedPdf,
    loadOrCreateSession: (StagedScannedPdf) -> ScannedPdfSession,
    currentDocHash: () -> String?,
    cleanupStaged: (String?) -> Unit,
    onCommit: (StagedScannedPdf, ScannedPdfSession) -> Unit,
    onFailure: (Exception) -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    performScannedPdfImport(
        generation = generation,
        activeGeneration = activeGeneration,
        previousJobs = ScannedPdfPreviousJobs(
            importJob = previousImportJob,
            processingJob = previousProcessingJob,
            bitmapJob = previousBitmapJob,
        ),
        callbacks = ScannedPdfImportCallbacks(
            flushPendingSave = flushPendingSave,
            stageAndInspect = stageAndInspect,
            loadOrCreateSession = loadOrCreateSession,
            currentDocHash = currentDocHash,
            cleanupStaged = cleanupStaged,
            onCommit = onCommit,
            onFailure = onFailure,
        ),
        ioDispatcher = ioDispatcher,
    )
}

internal fun applyProcessingCancellation(
    generation: Long,
    activeGeneration: AtomicLong,
    uiState: MutableStateFlow<ScannedPdfUiState>,
    flushPendingSaveAsync: () -> Unit,
) {
    if (activeGeneration.get() != generation) return
    flushPendingSaveAsync()
    uiState.update { state ->
        if (activeGeneration.get() != generation) return@update state
        state.copy(
            step = ScannedPdfStep.CONFIGURE,
            statusText = "Envio cancelado. Páginas já concluídas foram preservadas para retomada.",
        )
    }
}

internal suspend fun streamTargetPagesSinglePass(
    targets: List<ScannedPageUi>,
    workflow: PdfTranscriptionWorkflow,
    uiState: MutableStateFlow<ScannedPdfUiState>,
    completed: AtomicInteger,
    renderedCount: AtomicInteger,
    isStillActive: () -> Boolean,
    renderPageJpeg: suspend (Int) -> ByteArray,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): List<PdfPageTranscriptionOutcome> {
    currentCoroutineContext().ensureActive()
    if (targets.isEmpty() || !isStillActive()) return emptyList()
    uiState.update { state ->
        if (!isStillActive()) return@update state
        state.copy(currentBatch = 1, totalBatches = 1)
    }
    val descriptors = targets.map { PdfPageDescriptor(it.stableId, it.pageNumber) }
    val selectedIds = descriptors.map { it.stableId }.toSet()
    val consent = PdfAgentConsent(
        agentId = PdfAgentId.CODEX,
        selectedPageIds = selectedIds,
        externalProcessingConfirmed = uiState.value.externalConsentChecked,
        quotaUseConfirmed = uiState.value.quotaConsentChecked,
    )
    return workflow.transcribeStreaming(
        pages = descriptors,
        selectedPageIds = selectedIds,
        consent = consent,
        enforceBatchByteLimit = false,
        renderPage = { descriptor ->
            currentCoroutineContext().ensureActive()
            val bytes = withContext(ioDispatcher) {
                renderPageJpeg(descriptor.pageNumber)
            }
            val renderedSoFar = renderedCount.incrementAndGet()
            if (isStillActive()) {
                uiState.update { cur ->
                    if (!isStillActive() || completed.get() != 0) return@update cur
                    cur.copy(
                        transcriptionPhase = ScannedTranscriptionPhase.RENDERING,
                        statusText = "Renderizando página ${descriptor.pageNumber} ($renderedSoFar/${targets.size})…",
                    )
                }
            }
            bytes
        },
    )
}

internal fun recordTranscribedPage(
    uiState: MutableStateFlow<ScannedPdfUiState>,
    transcript: PdfPageTranscript,
    totalTargets: Int,
    completed: AtomicInteger,
    appliedPageNumbers: MutableSet<Int>,
    onPersist: () -> Unit,
    isActive: () -> Boolean = { true },
) {
    if (!isActive()) return
    val done = completed.incrementAndGet()
    appliedPageNumbers += transcript.pageNumber
    uiState.update { state ->
        if (!isActive()) return@update state
        val nextProgress = maxOf(state.progressCurrent, done)
        state.copy(
            pages = applyTranscriptsToPages(state.pages, listOf(transcript)),
            progressCurrent = nextProgress,
            transcriptionPhase = ScannedTranscriptionPhase.TRANSCRIBING,
            statusText = "Página ${transcript.pageNumber} transcrita ($nextProgress/$totalTargets).",
        )
    }
    if (isActive()) {
        onPersist()
    }
}

internal fun recordFailedPage(
    uiState: MutableStateFlow<ScannedPdfUiState>,
    pageNumber: Int,
    errorMessage: String,
    totalTargets: Int,
    completed: AtomicInteger,
    appliedPageNumbers: MutableSet<Int>,
    onPersist: () -> Unit,
    isActive: () -> Boolean = { true },
) {
    if (!isActive()) return
    val done = completed.incrementAndGet()
    appliedPageNumbers += pageNumber
    uiState.update { state ->
        if (!isActive()) return@update state
        val nextProgress = maxOf(state.progressCurrent, done)
        state.copy(
            pages = state.pages.map { page ->
                if (page.pageNumber == pageNumber) {
                    page.copy(status = ScannedPageStatus.FAILED, error = errorMessage)
                } else {
                    page
                }
            },
            progressCurrent = nextProgress,
            transcriptionPhase = ScannedTranscriptionPhase.TRANSCRIBING,
            statusText = "Falha na página $pageNumber ($nextProgress/$totalTargets). Continuando…",
        )
    }
    if (isActive()) {
        onPersist()
    }
}

internal fun applyTranscriptsToPages(
    pages: List<ScannedPageUi>,
    transcripts: List<PdfPageTranscript>,
): List<ScannedPageUi> {
    if (transcripts.isEmpty()) return pages
    val byPage = transcripts.associateBy { it.pageNumber }
    return pages.map { page ->
        val transcript = byPage[page.pageNumber] ?: return@map page
        val joinedText = transcript.blocks.sortedBy { it.order }.joinToString("\n\n") { it.text }
        page.copy(
            status = ScannedPageStatus.TRANSCRIBED,
            text = joinedText,
            unreadableMarker = transcript.unreadableMarker.orEmpty(),
            error = null,
        )
    }
}

internal class ScannedPdfPreviewSessionHolder<S : Closeable, B>(
    private val openSession: (File) -> S,
    private val renderPage: suspend (S, Int) -> B,
) {
    private val mutex = Mutex()
    private var activeFile: File? = null
    private var activeSession: S? = null

    suspend fun renderPage(file: File, pageNumber: Int): B = mutex.withLock {
        val session = ensureSessionLocked(file)
        try {
            renderPage.invoke(session, pageNumber)
        } catch (error: IllegalStateException) {
            closeSessionLocked()
            throw error
        } catch (error: IOException) {
            closeSessionLocked()
            throw error
        }
    }

    suspend fun close() {
        mutex.withLock {
            closeSessionLocked()
        }
    }

    private fun ensureSessionLocked(file: File): S {
        val existing = activeSession
        if (existing != null && activeFile == file) {
            return existing
        }
        closeSessionLocked()
        val opened = openSession(file)
        activeFile = file
        activeSession = opened
        return opened
    }

    private fun closeSessionLocked() {
        val session = activeSession
        activeSession = null
        activeFile = null
        if (session != null) {
            runCatching { session.close() }
        }
    }
}

internal suspend fun loadScannedPreviewState(
    target: MutableStateFlow<ScannedPreviewState>,
    pageNumber: Int,
    generation: Long,
    activeGeneration: AtomicLong,
    renderBitmap: suspend () -> Bitmap,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    recycleBitmap: (Bitmap) -> Unit = { bitmap ->
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    },
) {
    if (activeGeneration.get() != generation) return
    target.value = ScannedPreviewState.Loading(pageNumber)
    var renderedBitmap: Bitmap? = null
    var published = false
    try {
        val result = withContext(ioDispatcher) {
            runSuspendCatching {
                renderBitmap().also { renderedBitmap = it }
            }
        }
        currentCoroutineContext().ensureActive()
        if (activeGeneration.get() != generation) return
        target.value = result.fold(
            onSuccess = { bmp ->
                published = true
                ScannedPreviewState.Ready(pageNumber, bmp)
            },
            onFailure = { error ->
                val detail = error.message?.takeIf { it.isNotBlank() }
                ScannedPreviewState.Failed(
                    pageNumber = pageNumber,
                    message = if (detail != null) {
                        "Não foi possível carregar a prévia da página $pageNumber: $detail"
                    } else {
                        "Não foi possível carregar a prévia da página $pageNumber."
                    },
                )
            },
        )
    } finally {
        if (!published) {
            renderedBitmap?.let(recycleBitmap)
        }
    }
}

internal sealed interface PageRangeParseResult {
    data class Valid(val pages: Set<Int>) : PageRangeParseResult
    data class Invalid(val message: String) : PageRangeParseResult
}

internal fun parsePageRangeInput(input: String, pageCount: Int): PageRangeParseResult {
    if (pageCount <= 0) {
        return PageRangeParseResult.Invalid("Nenhuma página disponível para seleção.")
    }
    val trimmed = input.trim()
    if (trimmed.isEmpty()) {
        return PageRangeParseResult.Invalid("Informe ao menos uma página ou intervalo (ex.: 1-5, 10).")
    }
    val selected = LinkedHashSet<Int>()
    val tokens = trimmed.split(',')
    for (rawToken in tokens) {
        val token = rawToken.trim()
        if (token.isEmpty()) {
            return PageRangeParseResult.Invalid("Formato inválido. Use números e intervalos como 1-5, 10.")
        }
        val dashIdx = token.indexOf('-')
        if (dashIdx < 0) {
            val page = token.toIntOrNull()
                ?: return PageRangeParseResult.Invalid("Valor inválido \"$token\". Use números e intervalos como 1-5, 10.")
            if (page !in 1..pageCount) {
                return PageRangeParseResult.Invalid("Página $page fora dos limites (use páginas de 1 a $pageCount).")
            }
            selected += page
        } else {
            val parts = token.split('-')
            if (parts.size != 2) {
                return PageRangeParseResult.Invalid("Intervalo inválido \"$token\". Use início-fim (ex.: 1-5).")
            }
            val start = parts[0].trim().toIntOrNull()
            val end = parts[1].trim().toIntOrNull()
            if (start == null || end == null) {
                return PageRangeParseResult.Invalid("Intervalo inválido \"$token\". Use números como 1-5.")
            }
            if (start > end) {
                return PageRangeParseResult.Invalid("Intervalo invertido ($start-$end). Use início menor ou igual ao fim.")
            }
            if (start < 1 || end > pageCount) {
                return PageRangeParseResult.Invalid("Intervalo $start-$end fora dos limites (use páginas de 1 a $pageCount).")
            }
            for (page in start..end) {
                selected += page
            }
        }
    }
    return PageRangeParseResult.Valid(selected)
}

internal data class PageRangeApplyResult(
    val state: ScannedPdfUiState,
    val applied: Boolean,
)

internal fun applyPageRangeToState(state: ScannedPdfUiState, input: String): PageRangeApplyResult = when (val parsed = parsePageRangeInput(input, state.pageCount)) {
    is PageRangeParseResult.Valid -> PageRangeApplyResult(
        state = state.copy(
            pages = state.pages.map { page -> page.copy(selected = page.pageNumber in parsed.pages) },
            pageRangeError = null,
            errorMessage = null,
        ),
        applied = true,
    )
    is PageRangeParseResult.Invalid -> PageRangeApplyResult(
        state = state.copy(pageRangeError = parsed.message),
        applied = false,
    )
}

internal fun formatExportedPdfSummary(report: EditablePdfReport, isShare: Boolean): String {
    val pageLabel = if (report.pages == 1) "1 página" else "${report.pages} páginas"
    return if (report.extractedTextVerified) {
        if (isShare) {
            "PDF editável pronto para compartilhamento ($pageLabel, camada de texto verificada automaticamente)."
        } else {
            "PDF editável salvo ($pageLabel, camada de texto verificada automaticamente)."
        }
    } else {
        if (isShare) {
            "PDF editável pronto para compartilhamento ($pageLabel). A verificação automática da camada de texto requer Android 15; confira o texto em um editor de PDF."
        } else {
            "PDF editável salvo ($pageLabel). A verificação automática da camada de texto requer Android 15; confira o texto em um editor de PDF."
        }
    }
}

internal class SessionPersistenceController(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val debounceMs: Long = DEFAULT_SAVE_DEBOUNCE_MS,
    private val saveAction: (ScannedPdfSession) -> Unit,
    private val deleteAction: (String) -> Unit,
    private val onSaveError: (IOException) -> Unit,
) {
    companion object {
        const val DEFAULT_SAVE_DEBOUNCE_MS = 400L
    }

    private sealed interface PersistenceOp {
        data class Save(val session: ScannedPdfSession, val generation: Long) : PersistenceOp
        data class Delete(
            val docHash: String?,
            val beforeDelete: () -> Unit,
            val afterDelete: () -> Unit,
        ) : PersistenceOp
        data class Barrier(val ack: CompletableDeferred<Unit>) : PersistenceOp
    }

    private val stateLock = Any()
    private val ioLock = Any()
    private val pendingOps = ArrayDeque<PersistenceOp>()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)
    private var debounceJob: Job? = null
    private var pendingSnapshotProvider: (() -> ScannedPdfSession?)? = null
    private var generation: Long = 0L
    private var closed: Boolean = false
    private var teardownJob: Job? = null

    init {
        scope.launch(ioDispatcher) {
            for (signal in wakeup) {
                while (true) {
                    val op = synchronized(stateLock) {
                        if (closed) null else pendingOps.removeFirstOrNull()
                    } ?: break
                    executeOp(op, reportSaveErrors = true)
                }
            }
        }
    }

    private fun enqueueSaveLocked(session: ScannedPdfSession, targetGeneration: Long) {
        if (targetGeneration != generation) return
        val op = PersistenceOp.Save(session, targetGeneration)
        for (index in pendingOps.lastIndex downTo 0) {
            when (pendingOps[index]) {
                is PersistenceOp.Delete -> break
                is PersistenceOp.Save -> {
                    pendingOps[index] = op
                    wakeup.trySend(Unit)
                    return
                }
                is PersistenceOp.Barrier -> continue
            }
        }
        pendingOps.addLast(op)
        wakeup.trySend(Unit)
    }

    private fun executeOp(op: PersistenceOp, reportSaveErrors: Boolean) {
        synchronized(ioLock) {
            when (op) {
                is PersistenceOp.Save -> {
                    val activeGeneration = synchronized(stateLock) { generation }
                    if (op.generation != activeGeneration) return
                    if (reportSaveErrors) {
                        try {
                            saveAction(op.session)
                        } catch (e: IOException) {
                            onSaveError(e)
                        }
                    } else {
                        runCatching { saveAction(op.session) }
                    }
                }
                is PersistenceOp.Delete -> {
                    runCatching { op.beforeDelete() }
                    if (op.docHash != null) {
                        runCatching { deleteAction(op.docHash) }
                    }
                    runCatching { op.afterDelete() }
                }
                is PersistenceOp.Barrier -> {
                    op.ack.complete(Unit)
                }
            }
        }
    }

    fun scheduleDebouncedSave(snapshotProvider: () -> ScannedPdfSession?) {
        synchronized(stateLock) {
            if (closed) return
            debounceJob?.cancel()
            pendingSnapshotProvider = snapshotProvider
            val targetGeneration = generation
            debounceJob = scope.launch(ioDispatcher) {
                delay(debounceMs)
                synchronized(stateLock) {
                    if (closed || generation != targetGeneration) return@synchronized
                    val provider = pendingSnapshotProvider ?: return@synchronized
                    pendingSnapshotProvider = null
                    debounceJob = null
                    val snapshot = provider() ?: return@synchronized
                    enqueueSaveLocked(snapshot, targetGeneration)
                }
            }
        }
    }

    fun saveImmediate(session: ScannedPdfSession) {
        saveImmediate { session }
    }

    fun saveImmediate(snapshotProvider: () -> ScannedPdfSession?) {
        synchronized(stateLock) {
            if (closed) return
            debounceJob?.cancel()
            debounceJob = null
            pendingSnapshotProvider = null
            val session = snapshotProvider() ?: return
            enqueueSaveLocked(session, generation)
        }
    }

    fun flushPendingSaveAsync() {
        synchronized(stateLock) {
            if (closed) return
            debounceJob?.cancel()
            debounceJob = null
            val provider = pendingSnapshotProvider ?: return
            pendingSnapshotProvider = null
            val snapshot = provider() ?: return
            enqueueSaveLocked(snapshot, generation)
        }
    }

    suspend fun flushPendingSave() {
        val ack = CompletableDeferred<Unit>()
        val enqueued = synchronized(stateLock) {
            if (closed) {
                false
            } else {
                debounceJob?.cancel()
                debounceJob = null
                val provider = pendingSnapshotProvider
                pendingSnapshotProvider = null
                val snapshot = provider?.invoke()
                if (snapshot != null) {
                    enqueueSaveLocked(snapshot, generation)
                }
                pendingOps.addLast(PersistenceOp.Barrier(ack))
                wakeup.trySend(Unit)
                true
            }
        }
        if (enqueued) {
            ack.await()
        }
    }

    fun flushPendingOnCleared(afterFlush: () -> Unit = {}): Job {
        synchronized(stateLock) {
            if (closed) {
                return teardownJob ?: CompletableDeferred(Unit)
            }
            closed = true
            debounceJob?.cancel()
            debounceJob = null
            val provider = pendingSnapshotProvider
            pendingSnapshotProvider = null
            val snapshot = provider?.invoke()
            if (snapshot != null) {
                enqueueSaveLocked(snapshot, generation)
            }
            wakeup.close()
            val job = CoroutineScope(SupervisorJob() + ioDispatcher).launch {
                while (true) {
                    val op = synchronized(stateLock) { pendingOps.removeFirstOrNull() } ?: break
                    executeOp(op, reportSaveErrors = false)
                }
                synchronized(ioLock) {
                    runCatching { afterFlush() }
                }
            }
            teardownJob = job
            return job
        }
    }

    fun cancelPendingAndDelete(
        docHash: String?,
        beforeDelete: () -> Unit = {},
        afterDelete: () -> Unit = {},
    ) {
        synchronized(stateLock) {
            if (closed) return
            generation++
            debounceJob?.cancel()
            debounceJob = null
            pendingSnapshotProvider = null
            pendingOps.removeAll { it is PersistenceOp.Save && it.generation != generation }
            pendingOps.addLast(PersistenceOp.Delete(docHash, beforeDelete, afterDelete))
            wakeup.trySend(Unit)
        }
    }
}

internal fun packageReviewedPagesAsEpub(
    pages: List<ReviewedPdfPage>,
    title: String,
    output: File,
    language: String? = null,
) {
    val ordered = pages.sortedBy { it.sourcePage }
    val incompletePages = mutableSetOf<Int>()
    val pageTexts = ordered.mapIndexed { idx, page ->
        val body = page.text.trim()
        if (body.isNotEmpty()) {
            body
        } else {
            val marker = page.unreadableMarker?.trim().orEmpty()
            if (marker.isNotEmpty()) {
                "[$marker]"
            } else {
                incompletePages += idx
                ""
            }
        }
    }
    PdfEpubPackager.write(
        output = output,
        pageCount = ordered.size,
        title = title.trim().ifBlank { "PDF escaneado" },
        language = language,
        incompletePages = incompletePages,
        readPage = { idx -> pageTexts[idx] },
    )
    Epub.open(output).use { it.verify() }
}

@Suppress("LongParameterList")
internal suspend fun performScannedPdfEpubLibraryImport(
    context: ScannedPdfExportContext,
    safeFileName: String,
    flushPendingSave: suspend () -> Unit,
    packageEpub: (File) -> Unit,
    importIntoLibrary: suspend (File, String) -> Long,
    onImported: (Long) -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val tempDirName = "epub-import-${UUID.randomUUID()}"
    val tempDir = File(context.exportsDir, tempDirName)
    val fileName = if (safeFileName.endsWith(".epub", ignoreCase = true)) safeFileName else "$safeFileName.epub"
    val tempEpub = File(tempDir, fileName)
    context.activeExportDirs += tempDirName
    try {
        val result = io.github.playertwo1.bookconverter.ui.runSuspendCatching {
            flushPendingSave()
            currentCoroutineContext().ensureActive()
            withContext(ioDispatcher) {
                if (!tempDir.exists() && !tempDir.mkdirs() && !tempDir.isDirectory) {
                    throw IOException("Não foi possível criar pasta temporária para o EPUB")
                }
                packageEpub(tempEpub)
                importIntoLibrary(tempEpub, fileName)
            }
        }
        result.onSuccess { bookId ->
            if (context.activeGeneration.get() != context.generation) return@onSuccess
            context.uiState.update {
                if (context.activeGeneration.get() != context.generation) return@update it
                it.copy(
                    isBusy = false,
                    statusText = null,
                    errorMessage = null,
                )
            }
            onImported(bookId)
        }.onFailure { error ->
            if (context.activeGeneration.get() == context.generation) {
                context.uiState.update {
                    if (context.activeGeneration.get() != context.generation) return@update it
                    it.copy(
                        isBusy = false,
                        statusText = null,
                        errorMessage = error.message ?: "Não foi possível adicionar o EPUB à biblioteca",
                    )
                }
            }
        }
    } catch (cancel: CancellationException) {
        if (context.activeGeneration.get() == context.generation) {
            context.uiState.update {
                if (context.activeGeneration.get() != context.generation) return@update it
                it.copy(isBusy = false, statusText = null)
            }
        }
        throw cancel
    } finally {
        withContext(NonCancellable + ioDispatcher) {
            runCatching { tempDir.deleteRecursively() }
            context.activeExportDirs -= tempDirName
        }
    }
}
