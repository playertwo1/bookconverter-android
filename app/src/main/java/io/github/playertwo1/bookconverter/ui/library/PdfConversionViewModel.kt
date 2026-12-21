package io.github.playertwo1.bookconverter.ui.library

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.os.StatFs
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.PdfEpubPackager
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import io.github.playertwo1.bookconverter.data.PdfTextSourceFactory
import io.github.playertwo1.bookconverter.data.importEpub
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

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
    val previewPageNumber: Int = 1,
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

    fun selectPdfError(errorMessage: String?): PdfConversionUiState =
        PdfConversionUiState(
            feedback = PdfConversionFeedback.Error(errorMessage ?: "Não foi possível ler este PDF"),
        )

    fun inspectPageInvalid(state: PdfConversionUiState): PdfConversionUiState =
        state.copy(
            feedback = PdfConversionFeedback.Error(
                if (state.pageCount > 0) {
                    "Informe uma página entre 1 e ${state.pageCount}."
                } else {
                    "Selecione um PDF válido antes de conferir uma página."
                },
            ),
        )

    fun inspectPageAlreadyLoaded(state: PdfConversionUiState, pageNumber: Int): PdfConversionUiState =
        state.copy(
            feedback = PdfConversionFeedback.Info("A página $pageNumber já está carregada na prévia."),
        )

    fun inspectPageLoaded(state: PdfConversionUiState, preview: PdfPagePreview): PdfConversionUiState =
        state.copy(
            previews = (state.previews + preview).sortedBy { it.pageNumber },
            busy = false,
            phase = null,
            feedback = if (preview.text.isBlank()) {
                PdfConversionFeedback.Info("A página ${preview.pageNumber} não contém texto extraível.")
            } else {
                PdfConversionFeedback.Success("Prévia da página ${preview.pageNumber} carregada.")
            },
        )

    fun inspectPageError(state: PdfConversionUiState, errorMessage: String?): PdfConversionUiState =
        state.copy(
            busy = false,
            phase = null,
            feedback = PdfConversionFeedback.Error(errorMessage ?: "Não foi possível ler esta página"),
        )

    fun analyzeMissingTitle(state: PdfConversionUiState): PdfConversionUiState =
        state.copy(feedback = PdfConversionFeedback.Error("Informe o título do EPUB."))

    fun analyzeCompleted(state: PdfConversionUiState, missingPages: List<Int>): PdfConversionUiState =
        state.copy(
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
    ): PdfConversionUiState =
        state.copy(
            busy = false,
            phase = null,
            analysisComplete = false,
            scannedPdfDetected = scannedPdfDetected,
            feedback = PdfConversionFeedback.Error(errorMessage ?: "Falha ao analisar o PDF"),
        )

    fun convertIncompleteUnconfirmed(state: PdfConversionUiState): PdfConversionUiState =
        state.copy(
            feedback = PdfConversionFeedback.Error(
                "Confirme a exportação textual incompleta ou volte a examinar o documento.",
            ),
        )

    fun convertSucceeded(state: PdfConversionUiState, outputFile: File): PdfConversionUiState =
        state.copy(
            busy = false,
            phase = null,
            outputFile = outputFile,
            feedback = PdfConversionFeedback.Success("EPUB validado e pronto para salvar ou adicionar à biblioteca."),
        )

    fun convertError(state: PdfConversionUiState, errorMessage: String?): PdfConversionUiState =
        state.copy(
            busy = false,
            phase = null,
            feedback = PdfConversionFeedback.Error(errorMessage ?: "Falha ao gerar EPUB"),
        )

    fun addToLibrarySucceeded(state: PdfConversionUiState): PdfConversionUiState =
        state.copy(
            busy = false,
            phase = null,
            feedback = PdfConversionFeedback.Success("EPUB adicionado à biblioteca."),
        )

    fun addToLibraryError(state: PdfConversionUiState, errorMessage: String?): PdfConversionUiState =
        state.copy(
            busy = false,
            phase = null,
            feedback = PdfConversionFeedback.Error(errorMessage ?: "Não foi possível adicionar o EPUB"),
        )

    fun saveSucceeded(state: PdfConversionUiState): PdfConversionUiState =
        state.copy(feedback = PdfConversionFeedback.Success("EPUB salvo com sucesso."))

    fun saveError(state: PdfConversionUiState, errorMessage: String?): PdfConversionUiState =
        state.copy(feedback = PdfConversionFeedback.Error(errorMessage ?: "Não foi possível salvar o EPUB"))

    fun cancelled(state: PdfConversionUiState): PdfConversionUiState =
        state.copy(
            busy = false,
            phase = null,
            analysisComplete = false,
            feedback = PdfConversionFeedback.Info("Operação cancelada; temporários removidos."),
        )

    fun dismissFeedback(state: PdfConversionUiState): PdfConversionUiState =
        state.copy(feedback = null)
}

internal const val SCANNED_PDF_UNAVAILABLE_MESSAGE =
    "Este PDF não possui camada de texto selecionável. Continue no fluxo de PDF escaneado para transcrever as páginas."

private class ScannedPdfUnavailableException : IOException(SCANNED_PDF_UNAVAILABLE_MESSAGE)

internal suspend fun runAddToLibrary(
    state: MutableStateFlow<PdfConversionUiState>,
    importBookId: suspend () -> Long,
    onAdded: (Long) -> Unit,
) {
    state.update { it.copy(busy = true, phase = "Adicionando à biblioteca", feedback = null) }
    runSuspendCatching {
        val bookId = importBookId()
        state.update(PdfConversionStateTransitions::addToLibrarySucceeded)
        onAdded(bookId)
    }.onFailure { error ->
        state.update { PdfConversionStateTransitions.addToLibraryError(it, error.message) }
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

    init {
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        app.cacheDir.listFiles()?.filter { (it.name.startsWith("pdf-convert-") || it.name.startsWith("pdf-source-")) && it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    }

    fun selectPdf(uri: Uri) {
        job?.cancel()
        clearSession()
        sourceFile?.delete()
        sourceFile = null
        _state.value.outputFile?.delete()
        _state.value = PdfConversionUiState(sourceUri = uri, busy = true, phase = "Lendo prévia")
        job = viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { PdfTextSourceFactory.info(resolver, uri) }
                val pageCount = withContext(Dispatchers.IO) {
                    val privateCopy = PdfTextSourceFactory.stage(resolver, uri, getApplication<Application>().cacheDir)
                    sourceFile = privateCopy
                    PdfTextSourceFactory.openPrivateCopy(privateCopy).use { source ->
                        val count = source.pageCount
                        val previews = (0 until minOf(2, count)).map { PdfPagePreview(it + 1, source.textForPage(it)) }
                        count to previews
                    }
                }
                _state.value = PdfConversionStateTransitions.selectPdfLoaded(
                    sourceUri = uri,
                    fileName = info.name,
                    pageCount = pageCount.first,
                    previews = pageCount.second,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                sourceFile?.delete()
                sourceFile = null
                _state.value = PdfConversionStateTransitions.selectPdfError(error.message)
            }
        }
    }

    fun setTitle(value: String) { _state.update { it.copy(title = value, feedback = null) } }
    fun setIncompleteAllowed(value: Boolean) { _state.update { it.copy(allowIncomplete = value) } }
    fun dismissFeedback() { _state.update(PdfConversionStateTransitions::dismissFeedback) }
    fun setPreviewPageInput(value: String) {
        _state.update { current ->
            val parsed = value.trim().toIntOrNull()?.takeIf { it in 1..current.pageCount }
            current.copy(previewPageInput = value, previewPageNumber = parsed ?: current.previewPageNumber)
        }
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
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { it.copy(busy = true, phase = "Lendo página $number", feedback = null) }
            try {
                val preview = withContext(Dispatchers.IO) {
                    PdfTextSourceFactory.openPrivateCopy(privateCopy).use { source ->
                        PdfPagePreview(number, source.textForPage(number - 1))
                    }
                }
                _state.update { PdfConversionStateTransitions.inspectPageLoaded(it, preview) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.update { PdfConversionStateTransitions.inspectPageError(it, error.message) }
            }
        }
    }

    fun analyzeDocument() {
        val privateCopy = sourceFile ?: return
        if (_state.value.title.isBlank()) {
            _state.update(PdfConversionStateTransitions::analyzeMissingTitle)
            return
        }
        job?.cancel()
        clearSession()
        job = viewModelScope.launch {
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
            val directory = File(getApplication<Application>().cacheDir, "pdf-convert-${UUID.randomUUID()}")
            sessionDir = directory
            try {
                withContext(Dispatchers.IO) {
                    if (!directory.mkdirs()) throw IOException("Não foi possível criar a área temporária privada")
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
                            File(directory, "page-${index + 1}.txt").writeBytes(bytes)
                            _state.update { it.copy(progress = index + 1, phase = "Analisando páginas") }
                        }
                    }
                    if (extractedCount == 0) throw ScannedPdfUnavailableException()
                    missing
                }.also { missing ->
                    _state.update { PdfConversionStateTransitions.analyzeCompleted(it, missing) }
                }
            } catch (cancel: CancellationException) {
                clearSession(directory)
                throw cancel
            } catch (error: Exception) {
                clearSession(directory)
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

    fun convert() {
        val state = _state.value
        val directory = sessionDir ?: return
        if (!state.analysisComplete) return
        if (state.incompletePages.isNotEmpty() && !state.allowIncomplete) {
            _state.update(PdfConversionStateTransitions::convertIncompleteUnconfirmed)
            return
        }
        job?.cancel()
        job = viewModelScope.launch {
            var staged: File? = null
            try {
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
                    finalFile
                }
                clearSession()
                _state.update { PdfConversionStateTransitions.convertSucceeded(it, output) }
            } catch (cancel: CancellationException) {
                staged?.delete()
                throw cancel
            } catch (error: Exception) {
                staged?.delete()
                _state.update { PdfConversionStateTransitions.convertError(it, error.message) }
            }
        }
    }

    fun addToLibrary(onAdded: (Long) -> Unit) {
        val file = _state.value.outputFile ?: return
        job?.cancel()
        job = viewModelScope.launch {
            runAddToLibrary(
                state = _state,
                importBookId = {
                    withContext(Dispatchers.IO) {
                        file.inputStream().buffered().use { input ->
                            importEpub(
                                input,
                                file.name,
                                File(getApplication<Application>().filesDir, "books"),
                                database.books(),
                                seriesDao = database.series(),
                            ).book.id
                        }
                    }
                },
                onAdded = onAdded,
            )
        }
    }

    suspend fun saveTo(uri: Uri): Boolean {
        val file = _state.value.outputFile ?: return false
        return withContext(Dispatchers.IO) {
            runSuspendCatching {
                val output = resolver.openOutputStream(uri, "w") ?: throw IOException("Não foi possível abrir o destino")
                output.use { target -> file.inputStream().use { source -> source.copyTo(target) } }
                _state.update(PdfConversionStateTransitions::saveSucceeded)
                true
            }.getOrElse { error ->
                _state.update { PdfConversionStateTransitions.saveError(it, error.message) }
                false
            }
        }
    }

    fun reset() {
        job?.cancel()
        sourceFile?.delete()
        sourceFile = null
        clearSession()
        _state.value.outputFile?.delete()
        _state.value = PdfConversionUiState()
    }

    fun cancelCurrent() {
        job?.cancel()
        val current = sessionDir
        if (current != null) clearSession(current)
        _state.update(PdfConversionStateTransitions::cancelled)
    }

    private fun clearSession(expected: File? = null) {
        if (expected == null || sessionDir === expected) {
            sessionDir?.deleteRecursively()
            sessionDir = null
        } else {
            expected.deleteRecursively()
        }
    }

    override fun onCleared() {
        job?.cancel()
        sourceFile?.delete()
        clearSession()
        _state.value.outputFile?.delete()
        super.onCleared()
    }
}
