package io.github.playertwo1.bookconverter.ui.library

import android.app.Application
import android.net.Uri
import android.os.StatFs
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.PdfEpubPackager
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator
import io.github.playertwo1.bookconverter.data.PdfTextSourceFactory
import io.github.playertwo1.bookconverter.data.importEpub
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.coroutineContext

data class PdfPagePreview(val pageNumber: Int, val text: String)

sealed interface PdfConversionFeedback {
    val message: String

    data class Info(override val message: String) : PdfConversionFeedback
    data class Success(override val message: String) : PdfConversionFeedback
    data class Error(override val message: String) : PdfConversionFeedback
}

internal data class PreviewPageValidation(
    val validPageNumber: Int?,
    val isError: Boolean,
    val supportingText: String?,
)

internal fun validatePreviewPageInput(input: String, pageCount: Int): PreviewPageValidation {
    if (pageCount <= 0) {
        return PreviewPageValidation(validPageNumber = null, isError = false, supportingText = null)
    }
    val trimmed = input.trim()
    if (trimmed.isEmpty()) {
        return PreviewPageValidation(
            validPageNumber = null,
            isError = false,
            supportingText = "Entre 1 e $pageCount",
        )
    }
    val parsed = trimmed.toIntOrNull()
    if (parsed == null || parsed !in 1..pageCount) {
        return PreviewPageValidation(
            validPageNumber = null,
            isError = true,
            supportingText = "Informe uma página entre 1 e $pageCount.",
        )
    }
    return PreviewPageValidation(
        validPageNumber = parsed,
        isError = false,
        supportingText = null,
    )
}

internal fun formatPageRanges(pages: Collection<Int>): List<String> {
    val sorted = pages.filter { it > 0 }.distinct().sorted()
    if (sorted.isEmpty()) return emptyList()
    val ranges = mutableListOf<String>()
    var start = sorted.first()
    var end = start
    for (i in 1 until sorted.size) {
        val page = sorted[i]
        if (page == end + 1) {
            end = page
        } else {
            ranges += if (start == end) "$start" else "$start-$end"
            start = page
            end = page
        }
    }
    ranges += if (start == end) "$start" else "$start-$end"
    return ranges
}

internal data class IncompletePagesSummary(
    val collapsedText: String,
    val fullText: String,
    val isTruncated: Boolean,
    val hiddenRangeCount: Int,
)

internal fun summarizeIncompletePages(
    pages: Collection<Int>,
    maxCollapsedRanges: Int = 8,
): IncompletePagesSummary {
    val ranges = formatPageRanges(pages)
    val fullText = ranges.joinToString(", ")
    if (ranges.size <= maxCollapsedRanges) {
        return IncompletePagesSummary(
            collapsedText = fullText,
            fullText = fullText,
            isTruncated = false,
            hiddenRangeCount = 0,
        )
    }
    val hidden = ranges.size - maxCollapsedRanges
    val collapsedText = ranges.take(maxCollapsedRanges).joinToString(", ") + " … (+$hidden)"
    return IncompletePagesSummary(
        collapsedText = collapsedText,
        fullText = fullText,
        isTruncated = true,
        hiddenRangeCount = hidden,
    )
}

data class PdfConversionUiState(
    val sourceUri: Uri? = null,
    val fileName: String? = null,
    val title: String = "",
    val pageCount: Int = 0,
    val previews: List<PdfPagePreview> = emptyList(),
    val previewPageInput: String = "1",
    val busy: Boolean = false,
    val phase: String? = null,
    val progress: Int = 0,
    val incompletePages: List<Int> = emptyList(),
    val allowIncomplete: Boolean = false,
    val analysisComplete: Boolean = false,
    val outputFile: File? = null,
    val scannedPdfDetected: Boolean = false,
    val feedback: PdfConversionFeedback? = null,
)

internal object PdfConversionStateTransitions {
    fun selectPdfLoaded(
        sourceUri: Uri,
        fileName: String,
        pageCount: Int,
        previews: List<PdfPagePreview>,
    ): PdfConversionUiState = PdfConversionUiState(
        sourceUri = sourceUri,
        fileName = fileName,
        title = fileName.substringBeforeLast('.').ifBlank { "PDF convertido" },
        pageCount = pageCount,
        previews = previews,
        busy = false,
        feedback = PdfConversionFeedback.Info(
            if (previews.any { it.text.isBlank() }) {
                "A prévia contém página sem camada de texto. Você pode conferir outras páginas antes de continuar."
            } else {
                "A diagramação pode mudar; o PDF original será preservado."
            },
        ),
    )

    fun selectPdfError(errorMessage: String?): PdfConversionUiState = PdfConversionUiState(
        feedback = PdfConversionFeedback.Error(errorMessage ?: "Não foi possível ler este PDF"),
    )

    fun inspectPageInvalid(state: PdfConversionUiState): PdfConversionUiState = state.copy(
        feedback = PdfConversionFeedback.Error(
            if (state.pageCount > 0) {
                "Informe uma página entre 1 e ${state.pageCount}."
            } else {
                "Selecione um PDF válido antes de conferir uma página."
            },
        ),
    )

    fun inspectPageAlreadyLoaded(state: PdfConversionUiState, pageNumber: Int): PdfConversionUiState = state.copy(
        feedback = PdfConversionFeedback.Info("A página $pageNumber já está carregada na prévia."),
    )

    fun inspectPageLoaded(state: PdfConversionUiState, preview: PdfPagePreview): PdfConversionUiState = state.copy(
        previews = (state.previews + preview).sortedBy { it.pageNumber },
        busy = false,
        phase = null,
        feedback = if (preview.text.isBlank()) {
            PdfConversionFeedback.Info("A página ${preview.pageNumber} não contém texto extraível.")
        } else {
            PdfConversionFeedback.Success("Prévia da página ${preview.pageNumber} carregada.")
        },
    )

    fun inspectPageError(state: PdfConversionUiState, errorMessage: String?): PdfConversionUiState = state.copy(
        busy = false,
        phase = null,
        feedback = PdfConversionFeedback.Error(errorMessage ?: "Não foi possível ler esta página"),
    )

    fun analyzeMissingTitle(state: PdfConversionUiState): PdfConversionUiState = state.copy(feedback = PdfConversionFeedback.Error("Informe o título do EPUB."))

    fun analyzeCompleted(state: PdfConversionUiState, missingPages: List<Int>): PdfConversionUiState = state.copy(
        busy = false,
        phase = null,
        incompletePages = missingPages,
        allowIncomplete = false,
        analysisComplete = true,
        scannedPdfDetected = missingPages.isNotEmpty(),
        feedback = if (missingPages.isEmpty()) {
            PdfConversionFeedback.Success("Texto extraído em todas as páginas.")
        } else {
            PdfConversionFeedback.Info(
                "${missingPages.size} página(s) sem texto. A conversão completa foi interrompida; confirme se deseja incluir marcadores para elas.",
            )
        },
    )

    fun analyzeError(
        state: PdfConversionUiState,
        scannedPdfDetected: Boolean,
        errorMessage: String?,
    ): PdfConversionUiState = state.copy(
        busy = false,
        phase = null,
        analysisComplete = false,
        scannedPdfDetected = scannedPdfDetected,
        feedback = PdfConversionFeedback.Error(errorMessage ?: "Falha ao analisar o PDF"),
    )

    fun convertIncompleteUnconfirmed(state: PdfConversionUiState): PdfConversionUiState = state.copy(
        feedback = PdfConversionFeedback.Error(
            "Confirme a exportação textual incompleta ou volte a examinar o documento.",
        ),
    )

    fun convertSucceeded(state: PdfConversionUiState, outputFile: File): PdfConversionUiState = state.copy(
        busy = false,
        phase = null,
        outputFile = outputFile,
        feedback = PdfConversionFeedback.Success("EPUB validado e pronto para salvar ou adicionar à biblioteca."),
    )

    fun convertError(state: PdfConversionUiState, errorMessage: String?): PdfConversionUiState = state.copy(
        busy = false,
        phase = null,
        feedback = PdfConversionFeedback.Error(errorMessage ?: "Falha ao gerar EPUB"),
    )

    fun addToLibrarySucceeded(state: PdfConversionUiState): PdfConversionUiState = state.copy(
        busy = false,
        phase = null,
        feedback = PdfConversionFeedback.Success("EPUB adicionado à biblioteca."),
    )

    fun addToLibraryError(state: PdfConversionUiState, errorMessage: String?): PdfConversionUiState = state.copy(
        busy = false,
        phase = null,
        feedback = PdfConversionFeedback.Error(errorMessage ?: "Não foi possível adicionar o EPUB"),
    )

    fun saveSucceeded(state: PdfConversionUiState): PdfConversionUiState = state.copy(feedback = PdfConversionFeedback.Success("EPUB salvo com sucesso."))

    fun saveError(state: PdfConversionUiState, errorMessage: String?): PdfConversionUiState = state.copy(feedback = PdfConversionFeedback.Error(errorMessage ?: "Não foi possível salvar o EPUB"))

    fun cancelled(state: PdfConversionUiState): PdfConversionUiState = state.copy(
        busy = false,
        phase = null,
        analysisComplete = false,
        feedback = PdfConversionFeedback.Info("Operação cancelada; temporários removidos."),
    )

    fun dismissFeedback(state: PdfConversionUiState): PdfConversionUiState = state.copy(feedback = null)

    data class TitleChangeResult(
        val state: PdfConversionUiState,
        val staleOutputFile: File? = null,
    )

    fun titleChanged(state: PdfConversionUiState, newTitle: String): TitleChangeResult {
        val existingOutput = state.outputFile
        if (existingOutput != null && newTitle.trim() != state.title.trim()) {
            return TitleChangeResult(
                state = state.copy(
                    title = newTitle,
                    outputFile = null,
                    feedback = PdfConversionFeedback.Info(
                        "O título foi alterado. Gere o EPUB novamente para aplicar o novo título.",
                    ),
                ),
                staleOutputFile = existingOutput,
            )
        }
        return TitleChangeResult(
            state = state.copy(
                title = newTitle,
                feedback = if (existingOutput != null) state.feedback else null,
            ),
            staleOutputFile = null,
        )
    }
}

internal const val SCANNED_PDF_UNAVAILABLE_MESSAGE =
    "Este PDF não possui camada de texto selecionável. Continue no fluxo de PDF escaneado para transcrever as páginas."

private class ScannedPdfUnavailableException : IOException(SCANNED_PDF_UNAVAILABLE_MESSAGE)

private const val STALE_CACHE_TTL_MILLIS = 24L * 60 * 60 * 1000

internal fun sweepStalePdfConversionCache(
    cacheDir: File,
    cutoffMillis: Long,
) {
    cacheDir.listFiles()
        ?.filter { (it.name.startsWith("pdf-convert-") || it.name.startsWith("pdf-source-")) && it.lastModified() < cutoffMillis }
        ?.forEach { it.deleteRecursively() }
    val exportDir = ExportCacheDirs.pdfConversion(cacheDir)
    if (exportDir.isDirectory) {
        exportDir.listFiles()
            ?.filter { it.lastModified() < cutoffMillis }
            ?.forEach { it.deleteRecursively() }
    }
}

internal fun deleteFilesRecursively(files: Collection<File>) {
    files.forEach { file ->
        runCatching { file.deleteRecursively() }
    }
}

internal suspend fun cancelAndDeleteOnIo(
    previousJob: Job?,
    files: Collection<File>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    withContext(NonCancellable) {
        previousJob?.cancelAndJoin()
        if (files.isNotEmpty()) {
            withContext(ioDispatcher) {
                deleteFilesRecursively(files)
            }
        }
    }
}

internal fun teardownOnCleared(
    previousJob: Job?,
    files: Collection<File>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Job {
    previousJob?.cancel()
    return CoroutineScope(SupervisorJob() + ioDispatcher).launch {
        previousJob?.cancelAndJoin()
        deleteFilesRecursively(files)
    }
}

internal suspend fun <T> stagePdfWithCleanup(
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    stageCopy: () -> File,
    readCopy: suspend (File) -> T,
): Pair<File, T> {
    var privateCopy: File? = null
    return try {
        val result = withContext(ioDispatcher) {
            val staged = stageCopy()
            privateCopy = staged
            coroutineContext.ensureActive()
            readCopy(staged)
        }
        coroutineContext.ensureActive()
        val committed = requireNotNull(privateCopy)
        privateCopy = null
        committed to result
    } catch (cancel: CancellationException) {
        val orphan = privateCopy
        privateCopy = null
        if (orphan != null) {
            withContext(NonCancellable + ioDispatcher) {
                runCatching { orphan.delete() }
            }
        }
        throw cancel
    } catch (error: Exception) {
        val orphan = privateCopy
        privateCopy = null
        if (orphan != null) {
            withContext(NonCancellable + ioDispatcher) {
                runCatching { orphan.delete() }
            }
        }
        throw error
    }
}

internal suspend fun runAddToLibrary(
    state: MutableStateFlow<PdfConversionUiState>,
    importBookId: suspend () -> Long,
    onAdded: (Long) -> Unit,
) {
    state.update { it.copy(busy = true, phase = "Adicionando à biblioteca", feedback = null) }
    runSuspendCatching {
        val bookId = importBookId()
        coroutineContext.ensureActive()
        state.update(PdfConversionStateTransitions::addToLibrarySucceeded)
        onAdded(bookId)
    }.onFailure { error ->
        state.update { PdfConversionStateTransitions.addToLibraryError(it, error.message) }
    }
}

internal suspend fun runSaveTo(
    state: MutableStateFlow<PdfConversionUiState>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    saveAction: suspend () -> Unit,
): Boolean = withContext(ioDispatcher) {
    runSuspendCatching {
        saveAction()
        coroutineContext.ensureActive()
        state.update(PdfConversionStateTransitions::saveSucceeded)
        true
    }.getOrElse { error ->
        state.update { PdfConversionStateTransitions.saveError(it, error.message) }
        false
    }
}
class PdfConversionViewModel(app: Application) : AndroidViewModel(app) {
    private val resolver = app.contentResolver
    private val database = AppDatabase.get(app)
    private val _state = MutableStateFlow(PdfConversionUiState())
    val state = _state.asStateFlow()
    private var sourceFile: File? = null
    private var sessionDir: File? = null
    private var job: Job? = null
    private var activeGeneration: Long = 0L

    init {
        val cacheDir = app.cacheDir
        val cutoffMillis = System.currentTimeMillis() - STALE_CACHE_TTL_MILLIS
        viewModelScope.launch(Dispatchers.IO) {
            sweepStalePdfConversionCache(cacheDir = cacheDir, cutoffMillis = cutoffMillis)
        }
    }

    fun selectPdf(uri: Uri) {
        val previousJob = job
        val oldSessionDir = sessionDir
        sessionDir = null
        val oldSourceFile = sourceFile
        sourceFile = null
        val oldOutputFile = _state.value.outputFile
        val generation = ++activeGeneration
        previousJob?.cancel()
        _state.value = PdfConversionUiState(sourceUri = uri, busy = true, phase = "Lendo prévia")
        val filesToDelete = listOfNotNull(oldSessionDir, oldSourceFile, oldOutputFile)
        job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var stagedSource: File? = null
            try {
                cancelAndDeleteOnIo(previousJob, filesToDelete)
                coroutineContext.ensureActive()
                val info = withContext(Dispatchers.IO) { PdfTextSourceFactory.info(resolver, uri) }
                val (privateCopy, pageCount) = stagePdfWithCleanup(
                    stageCopy = {
                        PdfTextSourceFactory.stage(resolver, uri, getApplication<Application>().cacheDir)
                    },
                    readCopy = { staged ->
                        PdfTextSourceFactory.openPrivateCopy(staged).use { source ->
                            val count = source.pageCount
                            val previews = (0 until minOf(2, count)).map {
                                coroutineContext.ensureActive()
                                PdfPagePreview(it + 1, source.textForPage(it))
                            }
                            count to previews
                        }
                    },
                )
                stagedSource = privateCopy
                coroutineContext.ensureActive()
                if (activeGeneration != generation) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { privateCopy.delete() }
                    }
                    stagedSource = null
                    return@launch
                }
                sourceFile = privateCopy
                stagedSource = null
                _state.value = PdfConversionStateTransitions.selectPdfLoaded(
                    sourceUri = uri,
                    fileName = info.name,
                    pageCount = pageCount.first,
                    previews = pageCount.second,
                )
            } catch (cancel: CancellationException) {
                val orphan = stagedSource
                stagedSource = null
                if (orphan != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { orphan.delete() }
                    }
                }
                throw cancel
            } catch (error: Exception) {
                val orphan = stagedSource
                stagedSource = null
                if (orphan != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { orphan.delete() }
                    }
                }
                if (activeGeneration == generation) {
                    _state.value = PdfConversionStateTransitions.selectPdfError(error.message)
                }
            }
        }
    }

    fun setTitle(value: String) {
        if (_state.value.busy) return
        var staleOutput: File? = null
        _state.update { current ->
            val result = PdfConversionStateTransitions.titleChanged(current, value)
            staleOutput = result.staleOutputFile
            result.state
        }
        val fileToDelete = staleOutput
        if (fileToDelete != null) {
            viewModelScope.launch(Dispatchers.IO) {
                deleteFilesRecursively(listOf(fileToDelete))
            }
        }
    }
    fun setIncompleteAllowed(value: Boolean) {
        _state.update { it.copy(allowIncomplete = value) }
    }
    fun dismissFeedback() {
        _state.update(PdfConversionStateTransitions::dismissFeedback)
    }
    fun setPreviewPageInput(value: String) {
        _state.update { it.copy(previewPageInput = value) }
    }

    fun inspectPage() {
        val privateCopy = sourceFile ?: return
        val state = _state.value
        val number = validatePreviewPageInput(state.previewPageInput, state.pageCount).validPageNumber
        if (number == null) {
            _state.update(PdfConversionStateTransitions::inspectPageInvalid)
            return
        }
        if (state.previews.any { it.pageNumber == number }) {
            _state.update { PdfConversionStateTransitions.inspectPageAlreadyLoaded(it, number) }
            return
        }
        val previousJob = job
        val generation = ++activeGeneration
        previousJob?.cancel()
        job = viewModelScope.launch {
            cancelAndDeleteOnIo(previousJob, emptyList())
            coroutineContext.ensureActive()
            _state.update { it.copy(busy = true, phase = "Lendo página $number", feedback = null) }
            try {
                val preview = withContext(Dispatchers.IO) {
                    PdfTextSourceFactory.openPrivateCopy(privateCopy).use { source ->
                        PdfPagePreview(number, source.textForPage(number - 1))
                    }
                }
                coroutineContext.ensureActive()
                if (activeGeneration == generation) {
                    _state.update { PdfConversionStateTransitions.inspectPageLoaded(it, preview) }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                if (activeGeneration == generation) {
                    _state.update { PdfConversionStateTransitions.inspectPageError(it, error.message) }
                }
            }
        }
    }

    fun analyzeDocument() {
        val privateCopy = sourceFile ?: return
        if (_state.value.title.isBlank()) {
            _state.update(PdfConversionStateTransitions::analyzeMissingTitle)
            return
        }
        val previousJob = job
        val oldSessionDir = sessionDir
        sessionDir = null
        val generation = ++activeGeneration
        previousJob?.cancel()
        val filesToDelete = listOfNotNull(oldSessionDir)
        job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var directory: File? = null
            try {
                cancelAndDeleteOnIo(previousJob, filesToDelete)
                coroutineContext.ensureActive()
                _state.update {
                    it.copy(
                        busy = true,
                        phase = "Analisando páginas",
                        progress = 0,
                        analysisComplete = false,
                        scannedPdfDetected = false,
                        feedback = null,
                    )
                }
                val workingDir = File(getApplication<Application>().cacheDir, "pdf-convert-${UUID.randomUUID()}")
                directory = workingDir
                val missing = withContext(Dispatchers.IO) {
                    if (!workingDir.mkdirs()) throw IOException("Não foi possível criar a área temporária privada")
                    var totalBytes = 0L
                    var extractedCount = 0
                    val missing = ArrayList<Int>()
                    PdfTextSourceFactory.openPrivateCopy(privateCopy).use { source ->
                        for (index in 0 until source.pageCount) {
                            coroutineContext.ensureActive()
                            val text = source.textForPage(index).trim()
                            val bytes = text.toByteArray(Charsets.UTF_8)
                            totalBytes += bytes.size
                            if (bytes.size > 1024 * 1024 || totalBytes > PdfEpubPackager.MAX_EXTRACTED_BYTES) {
                                throw IOException("O texto extraído excede os limites de segurança")
                            }
                            if (text.isBlank()) missing += index + 1 else extractedCount++
                            File(workingDir, "page-${index + 1}.txt").writeBytes(bytes)
                            _state.update { it.copy(progress = index + 1, phase = "Analisando páginas") }
                        }
                    }
                    if (extractedCount == 0) throw ScannedPdfUnavailableException()
                    missing
                }
                coroutineContext.ensureActive()
                if (activeGeneration != generation) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        deleteFilesRecursively(listOf(workingDir))
                    }
                    directory = null
                    return@launch
                }
                sessionDir = workingDir
                directory = null
                _state.update { PdfConversionStateTransitions.analyzeCompleted(it, missing) }
            } catch (cancel: CancellationException) {
                val orphanDir = directory
                directory = null
                if (orphanDir != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        deleteFilesRecursively(listOf(orphanDir))
                    }
                }
                throw cancel
            } catch (error: Exception) {
                val orphanDir = directory
                directory = null
                if (orphanDir != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        deleteFilesRecursively(listOf(orphanDir))
                    }
                }
                if (activeGeneration == generation) {
                    _state.update {
                        PdfConversionStateTransitions.analyzeError(
                            state = it,
                            scannedPdfDetected = error is ScannedPdfUnavailableException,
                            errorMessage = error.message,
                        )
                    }
                }
            }
        }
    }

    fun convert() {
        val state = _state.value
        val directory = sessionDir ?: return
        if (!state.analysisComplete) return
        if (state.title.isBlank()) {
            _state.update(PdfConversionStateTransitions::analyzeMissingTitle)
            return
        }
        if (state.incompletePages.isNotEmpty() && !state.allowIncomplete) {
            _state.update(PdfConversionStateTransitions::convertIncompleteUnconfirmed)
            return
        }
        val previousJob = job
        val generation = ++activeGeneration
        previousJob?.cancel()
        job = viewModelScope.launch {
            var staged: File? = null
            var finalized: File? = null
            try {
                cancelAndDeleteOnIo(previousJob, emptyList())
                coroutineContext.ensureActive()
                _state.update { it.copy(busy = true, phase = "Montando EPUB", progress = 0, feedback = null) }
                val output = withContext(Dispatchers.IO) {
                    val spoolBytes = directory.listFiles().orEmpty().sumOf { it.length() }
                    if (StatFs(directory.parentFile?.absolutePath ?: directory.absolutePath).availableBytes < spoolBytes * 2 + 2L * 1024 * 1024) {
                        throw IOException("Espaço livre insuficiente para finalizar e validar o EPUB")
                    }
                    val dir = ExportCacheDirs.pdfConversion(getApplication<Application>().cacheDir).apply {
                        if (!exists() && !mkdirs() && !isDirectory) {
                            throw IOException("Não foi possível criar a pasta de exportação")
                        }
                    }
                    staged = File.createTempFile(".pdf-epub-", ".epub", dir)
                    PdfEpubPackager.write(
                        output = staged!!,
                        pageCount = state.pageCount,
                        title = state.title,
                        language = null,
                        incompletePages = state.incompletePages.map { it - 1 }.toSet(),
                        readPage = { index ->
                            coroutineContext.ensureActive()
                            _state.update { it.copy(progress = index + 1) }
                            File(directory, "page-${index + 1}.txt").readText(Charsets.UTF_8)
                        },
                    )
                    val (spineSize, verification) = Epub.open(staged!!).use { check ->
                        check.spine.size to check.verify()
                    }
                    if (spineSize != state.pageCount || verification.tocBroken > 0 || verification.blocks == 0) {
                        throw IOException("O EPUB gerado não passou na verificação de capítulos, índice e texto")
                    }
                    val finalFile = File(dir, "converted-${UUID.randomUUID()}.epub")
                    if (!staged!!.renameTo(finalFile)) throw IOException("Não foi possível finalizar o EPUB validado")
                    staged = null
                    finalized = finalFile
                    finalFile
                }
                coroutineContext.ensureActive()
                if (activeGeneration != generation) {
                    val orphan = finalized
                    finalized = null
                    if (orphan != null) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            deleteFilesRecursively(listOf(orphan))
                        }
                    }
                    return@launch
                }
                val replacedOutput = _state.value.outputFile?.takeIf { it != output }
                finalized = null
                _state.update { PdfConversionStateTransitions.convertSucceeded(it, output) }
                if (replacedOutput != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        deleteFilesRecursively(listOf(replacedOutput))
                    }
                }
            } catch (cancel: CancellationException) {
                val orphans = listOfNotNull(staged, finalized)
                staged = null
                finalized = null
                if (orphans.isNotEmpty()) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        deleteFilesRecursively(orphans)
                    }
                }
                throw cancel
            } catch (error: Exception) {
                val orphans = listOfNotNull(staged, finalized)
                staged = null
                finalized = null
                if (orphans.isNotEmpty()) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        deleteFilesRecursively(orphans)
                    }
                }
                if (activeGeneration == generation) {
                    _state.update { PdfConversionStateTransitions.convertError(it, error.message) }
                }
            }
        }
    }

    fun addToLibrary(onAdded: (Long) -> Unit) {
        val currentState = _state.value
        val file = currentState.outputFile ?: return
        val exportFileName = suggestedEpubFileName(currentState.title)
        val previousJob = job
        activeGeneration++
        previousJob?.cancel()
        job = viewModelScope.launch {
            cancelAndDeleteOnIo(previousJob, emptyList())
            coroutineContext.ensureActive()
            runAddToLibrary(
                state = _state,
                importBookId = {
                    withContext(Dispatchers.IO) {
                        val app = getApplication<Application>()
                        val result = file.inputStream().buffered().use { input ->
                            importEpub(
                                input = input,
                                sourceName = exportFileName,
                                booksDir = File(app.filesDir, "books"),
                                dao = database.books(),
                                seriesDao = database.series(),
                                bookAuthorDao = database.bookAuthors(),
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
                    }
                },
                onAdded = onAdded,
            )
        }
    }

    suspend fun saveTo(uri: Uri): Boolean {
        val file = _state.value.outputFile ?: return false
        return runSaveTo(state = _state) {
            val output = resolver.openOutputStream(uri, "w") ?: throw IOException("Não foi possível abrir o destino")
            output.use { target -> file.inputStream().use { source -> source.copyTo(target) } }
        }
    }

    fun reset() {
        val previousJob = job
        val oldSourceFile = sourceFile
        sourceFile = null
        val oldSessionDir = sessionDir
        sessionDir = null
        val oldOutputFile = _state.value.outputFile
        activeGeneration++
        previousJob?.cancel()
        _state.value = PdfConversionUiState()
        val filesToDelete = listOfNotNull(oldSessionDir, oldSourceFile, oldOutputFile)
        job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            cancelAndDeleteOnIo(previousJob, filesToDelete)
        }
    }

    fun cancelCurrent() {
        val previousJob = job
        val oldSessionDir = sessionDir
        sessionDir = null
        activeGeneration++
        previousJob?.cancel()
        _state.update(PdfConversionStateTransitions::cancelled)
        val filesToDelete = listOfNotNull(oldSessionDir)
        job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            cancelAndDeleteOnIo(previousJob, filesToDelete)
        }
    }

    override fun onCleared() {
        val previousJob = job
        job = null
        val oldSourceFile = sourceFile
        sourceFile = null
        val oldSessionDir = sessionDir
        sessionDir = null
        val oldOutputFile = _state.value.outputFile
        activeGeneration++
        teardownOnCleared(
            previousJob = previousJob,
            files = listOfNotNull(oldSessionDir, oldSourceFile, oldOutputFile),
            ioDispatcher = Dispatchers.IO,
        )
        super.onCleared()
    }

    companion object {
        private val INVALID_FILE_NAME_CHARS = Regex("""[\\/:*?"<>|]""")

        fun suggestedEpubFileName(title: String): String {
            val sanitized = title.trim()
                .replace(INVALID_FILE_NAME_CHARS, "_")
                .trim('.')
                .ifBlank { "livro-convertido" }
            return if (sanitized.endsWith(".epub", ignoreCase = true)) {
                sanitized
            } else {
                "$sanitized.epub"
            }
        }
    }
}
