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
    val message: String? = null,
)

internal const val SCANNED_PDF_UNAVAILABLE_MESSAGE =
    "Este PDF não possui camada de texto selecionável. Continue no fluxo de PDF escaneado para transcrever as páginas."

private class ScannedPdfUnavailableException : IOException(SCANNED_PDF_UNAVAILABLE_MESSAGE)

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
                _state.value = PdfConversionUiState(
                    sourceUri = uri,
                    fileName = info.name,
                    title = info.name.substringBeforeLast('.').ifBlank { "PDF convertido" },
                    pageCount = pageCount.first,
                    previews = pageCount.second,
                    busy = false,
                    message = if (pageCount.second.any { it.text.isBlank() }) "A prévia contém página sem camada de texto. Você pode conferir outras páginas antes de continuar." else "A diagramação pode mudar; o PDF original será preservado.",
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                sourceFile?.delete()
                sourceFile = null
                _state.value = PdfConversionUiState(message = error.message ?: "Não foi possível ler este PDF")
            }
        }
    }

    fun setTitle(value: String) { _state.value = _state.value.copy(title = value, message = null) }
    fun setIncompleteAllowed(value: Boolean) { _state.value = _state.value.copy(allowIncomplete = value) }
    fun setPreviewPageInput(value: String) {
        _state.update { current ->
            val parsed = value.toIntOrNull()?.takeIf { it in 1..current.pageCount }
            current.copy(previewPageInput = value, previewPageNumber = parsed ?: current.previewPageNumber)
        }
    }

    fun inspectPage() {
        val privateCopy = sourceFile ?: return
        val state = _state.value
        val number = state.previewPageInput.toIntOrNull()?.takeIf { it in 1..state.pageCount } ?: return
        if (number !in 1..state.pageCount || state.previews.any { it.pageNumber == number }) return
        job?.cancel()
        job = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, phase = "Lendo página $number", message = null)
            try {
                val preview = withContext(Dispatchers.IO) {
                    PdfTextSourceFactory.openPrivateCopy(privateCopy).use { source ->
                        PdfPagePreview(number, source.textForPage(number - 1))
                    }
                }
                _state.value = _state.value.copy(previews = (_state.value.previews + preview).sortedBy { it.pageNumber }, busy = false, phase = null,
                    message = if (preview.text.isBlank()) "A página $number não contém texto extraível." else "Prévia da página $number carregada.")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.value = _state.value.copy(busy = false, phase = null, message = error.message ?: "Não foi possível ler esta página")
            }
        }
    }

    fun analyzeDocument() {
        val privateCopy = sourceFile ?: return
        if (_state.value.title.isBlank()) {
            _state.value = _state.value.copy(message = "Informe o título do EPUB.")
            return
        }
        job?.cancel()
        clearSession()
        job = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, phase = "Analisando páginas", progress = 0, analysisComplete = false, scannedPdfDetected = false, message = null)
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
                    _state.value = _state.value.copy(
                        busy = false,
                        phase = null,
                        incompletePages = missing,
                        allowIncomplete = false,
                        analysisComplete = true,
                        scannedPdfDetected = missing.isNotEmpty(),
                        message = if (missing.isEmpty()) "Texto extraído em todas as páginas." else "${missing.size} página(s) sem texto. A conversão completa foi interrompida; confirme se deseja incluir marcadores para elas.",
                    )
                }
            } catch (cancel: CancellationException) {
                clearSession(directory)
                throw cancel
            } catch (error: Exception) {
                clearSession(directory)
                _state.value = _state.value.copy(
                    busy = false,
                    phase = null,
                    analysisComplete = false,
                    scannedPdfDetected = error is ScannedPdfUnavailableException,
                    message = error.message ?: "Falha ao analisar o PDF",
                )
            }
        }
    }

    fun convert() {
        val state = _state.value
        val directory = sessionDir ?: return
        if (!state.analysisComplete) return
        if (state.incompletePages.isNotEmpty() && !state.allowIncomplete) {
            _state.value = state.copy(message = "Confirme a exportação textual incompleta ou volte a examinar o documento.")
            return
        }
        job?.cancel()
        job = viewModelScope.launch {
            var staged: File? = null
            try {
                _state.value = state.copy(busy = true, phase = "Montando EPUB", progress = 0, message = null)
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
                _state.value = _state.value.copy(busy = false, phase = null, outputFile = output, message = "EPUB validado e pronto para salvar ou adicionar à biblioteca.")
            } catch (cancel: CancellationException) {
                staged?.delete()
                throw cancel
            } catch (error: Exception) {
                staged?.delete()
                _state.value = _state.value.copy(busy = false, phase = null, message = error.message ?: "Falha ao gerar EPUB")
            }
        }
    }

    fun addToLibrary(onAdded: (Long) -> Unit) {
        val file = _state.value.outputFile ?: return
        job?.cancel()
        job = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, phase = "Adicionando à biblioteca", message = null)
            try {
                val imported = withContext(Dispatchers.IO) {
                    file.inputStream().buffered().use { input ->
                        importEpub(input, file.name, File(getApplication<Application>().filesDir, "books"), database.books(), seriesDao = database.series())
                    }
                }
                _state.value = _state.value.copy(busy = false, phase = null, message = "EPUB adicionado à biblioteca.")
                onAdded(imported.book.id)
            } catch (error: Exception) {
                _state.value = _state.value.copy(busy = false, phase = null, message = error.message ?: "Não foi possível adicionar o EPUB")
            }
        }
    }

    suspend fun saveTo(uri: Uri): Boolean {
        val file = _state.value.outputFile ?: return false
        return withContext(Dispatchers.IO) {
            try {
                val output = resolver.openOutputStream(uri, "w") ?: throw IOException("Não foi possível abrir o destino")
                output.use { target -> file.inputStream().use { source -> source.copyTo(target) } }
                true
            } catch (error: Exception) {
                _state.value = _state.value.copy(message = error.message ?: "Não foi possível salvar o EPUB")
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
        _state.value = _state.value.copy(busy = false, phase = null, analysisComplete = false, message = "Operação cancelada; temporários removidos.")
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
