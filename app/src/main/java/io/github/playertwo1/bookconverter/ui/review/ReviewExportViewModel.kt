package io.github.playertwo1.bookconverter.ui.review

import android.app.Application
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.ChunkTranslationInput
import io.github.playertwo1.bookconverter.core.epub.ExportValidationReport
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.TextExporter
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.GoogleDriveSettings
import io.github.playertwo1.bookconverter.data.PdfExporter
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.label
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ReviewBlockItem(
    val chunkId: Long,
    val chunkIndex: Int,
    val blockInChunkIndex: Int,
    val globalIndex: Int,
    val originalText: String,
    val translatedText: String?,
    val status: String,
)

enum class ReviewFilter {
    TODOS,
    PENDENTES,
}

data class ReviewExportUiState(
    val isLoading: Boolean = true,
    val book: Book? = null,
    val job: TranslationJob? = null,
    val blocks: List<ReviewBlockItem> = emptyList(),
    val totalBlocksCount: Int = 0,
    val translatedBlocksCount: Int = 0,
    val isExporting: Boolean = false,
    val retranslatingBlockKey: String? = null,
    val exportReport: ExportValidationReport? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

internal data class CachedSourceBlocks(
    val sourceText: String,
    val blockCount: Int,
    val blocks: List<String>?,
)

internal data class DecodedChunksSnapshot(
    val isLoading: Boolean = true,
    val book: Book? = null,
    val job: TranslationJob? = null,
    val blocks: List<ReviewBlockItem> = emptyList(),
    val totalBlocksCount: Int = 0,
    val translatedBlocksCount: Int = 0,
)

private data class ReviewActionState(
    val isExporting: Boolean = false,
    val retranslatingBlockKey: String? = null,
    val exportReport: ExportValidationReport? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

internal data class DecodedReviewBlocks(
    val blocks: List<ReviewBlockItem>,
    val translatedCount: Int,
)

internal fun decodeReviewChunks(
    chunks: List<TranslationChunk>,
    sourceBlocksCache: MutableMap<Long, CachedSourceBlocks>,
    decodeBlocks: (String?, Int) -> List<String>? = EpubExporter::decodeChunkBlocks,
): DecodedReviewBlocks {
    val blockItems = mutableListOf<ReviewBlockItem>()
    var globalIdx = 1
    var translatedCount = 0

    for (chunk in chunks) {
        val cachedSource = sourceBlocksCache[chunk.id]
        val sourceBlocks = if (
            cachedSource != null &&
            cachedSource.sourceText == chunk.sourceText &&
            cachedSource.blockCount == chunk.blockCount
        ) {
            cachedSource.blocks
        } else {
            decodeBlocks(chunk.sourceText, chunk.blockCount).also { decoded ->
                sourceBlocksCache[chunk.id] = CachedSourceBlocks(
                    sourceText = chunk.sourceText,
                    blockCount = chunk.blockCount,
                    blocks = decoded,
                )
            }
        }
        val translatedBlocks = decodeBlocks(chunk.translatedText, chunk.blockCount)
        val count = maxOf(1, chunk.blockCount)

        for (blockIndex in 0 until count) {
            val original = sourceBlocks?.getOrNull(blockIndex) ?: chunk.sourceText
            val translated = translatedBlocks?.getOrNull(blockIndex)
            val isBlockTranslated = !translated.isNullOrBlank()
            if (isBlockTranslated) {
                translatedCount++
            }

            val blockStatus = if (isBlockTranslated) {
                ChunkStatus.COMPLETED
            } else {
                chunk.status
            }

            blockItems.add(
                ReviewBlockItem(
                    chunkId = chunk.id,
                    chunkIndex = chunk.chunkIndex,
                    blockInChunkIndex = blockIndex,
                    globalIndex = globalIdx++,
                    originalText = original,
                    translatedText = translated,
                    status = blockStatus,
                )
            )
        }
    }

    return DecodedReviewBlocks(
        blocks = blockItems,
        translatedCount = translatedCount,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeDecodedReviewChunks(
    chunksFlow: Flow<List<TranslationChunk>>,
    sourceBlocksCache: MutableMap<Long, CachedSourceBlocks>,
    decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    decodeBlocks: (String?, Int) -> List<String>? = EpubExporter::decodeChunkBlocks,
    loadJobAndBook: suspend () -> Pair<TranslationJob?, Book?>,
): Flow<DecodedChunksSnapshot> =
    chunksFlow
        .distinctUntilChanged()
        .conflate()
        .mapLatest { chunks ->
            val decoded = decodeReviewChunks(
                chunks = chunks,
                sourceBlocksCache = sourceBlocksCache,
                decodeBlocks = decodeBlocks,
            )
            val (currentJob, currentBook) = loadJobAndBook()
            DecodedChunksSnapshot(
                isLoading = false,
                book = currentBook,
                job = currentJob,
                blocks = decoded.blocks,
                totalBlocksCount = decoded.blocks.size,
                translatedBlocksCount = decoded.translatedCount,
            )
        }
        .flowOn(decodeDispatcher)

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewExportViewModel(private val app: Application) : AndroidViewModel(app) {

    private val database = AppDatabase.get(app)
    private val dao = database.translations()
    private val bookDao = database.books()
    private val settings = ProviderSettings(app)

    private val jobIdFlow = MutableStateFlow<Long?>(null)
    private val actionState = MutableStateFlow(ReviewActionState())

    private val observedDataFlow: Flow<DecodedChunksSnapshot> = jobIdFlow.flatMapLatest { jobId ->
        if (jobId == null) {
            flowOf(DecodedChunksSnapshot(isLoading = true))
        } else {
            val chunkMapper = ReviewChunkBlockMapper()
            dao.observeChunksForJob(jobId)
                .distinctUntilChanged()
                .conflate()
                .mapLatest { chunks ->
                    val context = currentCoroutineContext()
                    val snapshot = chunkMapper.map(chunks) { context.ensureActive() }
                    val (currentJob, currentBook) = withContext(Dispatchers.IO) {
                        val currentJob = dao.jobById(jobId)
                        val currentBook = currentJob?.let { bookDao.byId(it.bookId) }
                        currentJob to currentBook
                    }
                    DecodedChunksSnapshot(
                        isLoading = false,
                        book = currentBook,
                        job = currentJob,
                        blocks = snapshot.blocks,
                        totalBlocksCount = snapshot.totalBlocksCount,
                        translatedBlocksCount = snapshot.translatedBlocksCount,
                    )
                }
                .flowOn(Dispatchers.Default)
        }
    }

    val uiState: StateFlow<ReviewExportUiState> = combine(observedDataFlow, actionState) { data, action ->
        ReviewExportUiState(
            isLoading = data.isLoading,
            book = data.book,
            job = data.job,
            blocks = data.blocks,
            totalBlocksCount = data.totalBlocksCount,
            translatedBlocksCount = data.translatedBlocksCount,
            isExporting = action.isExporting,
            retranslatingBlockKey = action.retranslatingBlockKey,
            exportReport = action.exportReport,
            statusMessage = action.statusMessage,
            errorMessage = action.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ReviewExportUiState(),
    )

    fun load(jobId: Long) {
        if (jobIdFlow.value == jobId) return
        actionState.update { it.copy(errorMessage = null) }
        jobIdFlow.value = jobId
    }

    fun saveEditedBlock(chunkId: Long, blockInChunkIndex: Int, newText: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val chunk = dao.chunkById(chunkId) ?: return@launch
                val existingBlocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, chunk.blockCount)
                val sourceBlocks = EpubExporter.decodeChunkBlocks(chunk.sourceText, chunk.blockCount) ?: emptyList()
                val count = maxOf(1, chunk.blockCount)

                val blocks = (0 until count).map { i ->
                    if (i == blockInChunkIndex) {
                        newText.trim()
                    } else {
                        existingBlocks?.getOrNull(i)
                            ?: sourceBlocks.getOrNull(i)
                            ?: ""
                    }
                }

                val encoded = EpubExporter.encodeEditedBlocks(blocks)
                val now = System.currentTimeMillis()
                val targetJobId = uiState.value.job?.id ?: chunk.jobId
                dao.saveEditedChunkAndSyncJob(targetJobId, chunkId, encoded, now)

                actionState.update { it.copy(statusMessage = "Bloco atualizado com sucesso!") }
            } catch (e: Exception) {
                actionState.update { it.copy(errorMessage = "Erro ao salvar alteração: ${e.message}") }
            }
        }
    }

    fun retranslateBlock(chunkId: Long, blockInChunkIndex: Int) {
        val blockKey = "$chunkId:$blockInChunkIndex"
        viewModelScope.launch {
            actionState.update { it.copy(retranslatingBlockKey = blockKey, errorMessage = null) }
            try {
                withContext(Dispatchers.IO) {
                    val chunk = dao.chunkById(chunkId) ?: error("Bloco não encontrado (chunk $chunkId)")
                    val currentJob = uiState.value.job ?: dao.jobById(chunk.jobId) ?: error("Tradução não encontrada")

                    val sourceBlocks = EpubExporter.decodeChunkBlocks(chunk.sourceText, chunk.blockCount)
                    val originalBlock = sourceBlocks?.getOrNull(blockInChunkIndex) ?: chunk.sourceText

                    val provider = runCatching { Provider.valueOf(currentJob.provider) }.getOrNull()?.takeIf { settings.hasKey(it) }
                        ?: settings.lastProvider?.takeIf { settings.hasKey(it) }
                        ?: Provider.entries.firstOrNull { settings.hasKey(it) }
                        ?: error("Nenhum provedor configurado. Configure uma chave em Ajustes.")

                    val client: ProviderClient = settings.client(provider) ?: error("Credencial ausente ou sessão expirada para ${provider.label}")

                    var model = currentJob.modelId.takeIf { it.isNotBlank() }
                        ?: settings.lastModel(provider)
                        ?: when (provider) {
                            Provider.OPENAI -> "gpt-4o-mini"
                            Provider.CHATGPT -> "gpt-4o"
                            Provider.ANTHROPIC -> "claude-3-5-haiku-20241022"
                            Provider.GEMINI -> "gemini-1.5-flash"
                            Provider.OPENROUTER -> "openai/gpt-4o-mini"
                        }

                    val jobGlossary = Glossary.parseSnapshot(currentJob.glossarySnapshot)
                    val matched = Glossary.matchTerms(originalBlock, jobGlossary)
                    val systemPrompt = Prompt.systemPrompt(
                        glossary = matched,
                        styleNotes = currentJob.styleNotesSnapshot,
                    )

                    val rejectedEfforts = settings.rejectedEfforts(provider, model)
                    var effort = (currentJob.effort ?: "medium").takeUnless {
                        rejectedEfforts.contains(it) || rejectedEfforts.contains("effort")
                    }
                    val textToSend = "⟦1⟧\n$originalBlock"

                    val reply = try {
                        client.translate(
                            model = model,
                            system = systemPrompt,
                            text = textToSend,
                            effort = effort,
                        )
                    } catch (e: ProviderError) {
                        if (e.kind == ErrorKind.EFFORT_REJECTED && effort != null) {
                            val rejectedEffort = effort
                            effort = null
                            settings.rejectEffort(provider, model, rejectedEffort)
                            settings.rejectEffort(provider, model, "effort")
                            client.translate(
                                model = model,
                                system = systemPrompt,
                                text = textToSend,
                                effort = null,
                            )
                        } else {
                            throw e
                        }
                    }

                    val decodedBlock = try {
                        Prompt.decode(reply.text, 1).first()
                    } catch (_: Exception) {
                        reply.text.replace(Regex("^⟦1⟧\\s*"), "").trim()
                    }

                    val existingBlocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, chunk.blockCount)
                    val count = maxOf(1, chunk.blockCount)
                    val updatedBlocks = (0 until count).map { i ->
                        if (i == blockInChunkIndex) {
                            decodedBlock
                        } else {
                            existingBlocks?.getOrNull(i)
                                ?: sourceBlocks?.getOrNull(i)
                                ?: ""
                        }
                    }

                    val encoded = EpubExporter.encodeEditedBlocks(updatedBlocks)
                    val now = System.currentTimeMillis()
                    dao.saveEditedChunkAndSyncJob(currentJob.id, chunkId, encoded, now)
                }

                actionState.update {
                    it.copy(
                        retranslatingBlockKey = null,
                        statusMessage = "Bloco retraduzido com sucesso!",
                    )
                }
            } catch (e: ProviderError) {
                actionState.update {
                    it.copy(
                        retranslatingBlockKey = null,
                        errorMessage = e.userMessage,
                    )
                }
            } catch (e: Exception) {
                actionState.update {
                    it.copy(
                        retranslatingBlockKey = null,
                        errorMessage = "Falha ao retraduzir: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun exportToUri(uri: Uri) {
        viewModelScope.launch {
            actionState.update { it.copy(isExporting = true, errorMessage = null) }
            try {
                val report = withContext(Dispatchers.IO) {
                    val book = uiState.value.book ?: error("Livro não carregado")
                    val job = uiState.value.job ?: error("Tradução não carregada")
                    val chunks = dao.chunksForJob(job.id)
                    val originalFile = File(book.privatePath)
                    if (!originalFile.exists()) {
                        error("Arquivo original não encontrado: ${book.privatePath}")
                    }

                    val chunkInputs = chunks.map { c ->
                        ChunkTranslationInput(
                            spineIndex = c.spineIndex,
                            startBlockIndex = c.startBlockIndex,
                            endBlockIndex = c.endBlockIndex,
                            blockCount = c.blockCount,
                            translatedText = c.translatedText,
                        )
                    }

                    val exportsDir = File(app.cacheDir, "exports").apply { mkdirs() }
                    val tempOut = File(exportsDir, "tmp_export_${System.currentTimeMillis()}.epub")

                    try {
                        val rep = EpubExporter.exportPtBrFromChunks(originalFile, tempOut, chunkInputs)
                        if (!rep.valid) {
                            actionState.update { it.copy(exportReport = rep) }
                            error("EPUB não aprovado na validação: ${rep.issues.joinToString("; ")}")
                        }

                        app.contentResolver.openOutputStream(uri)?.use { outStream ->
                            tempOut.inputStream().use { inStream ->
                                inStream.copyTo(outStream)
                            }
                        } ?: error("Falha ao abrir URI para escrita")
                        rep
                    } finally {
                        tempOut.delete()
                    }
                }

                val statusMsg = if (report.warnings.isNotEmpty()) {
                    "EPUB pt-BR exportado com avisos: ${report.warnings.joinToString("; ")}"
                } else {
                    "EPUB pt-BR exportado com sucesso!"
                }
                actionState.update {
                    it.copy(
                        isExporting = false,
                        exportReport = report,
                        statusMessage = statusMsg,
                    )
                }
            } catch (e: Exception) {
                actionState.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = "Falha ao salvar EPUB: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    suspend fun prepareShareExport(): Pair<Uri, ExportValidationReport>? {
        actionState.update { it.copy(isExporting = true, errorMessage = null) }
        return try {
            val result = withContext(Dispatchers.IO) {
                val book = uiState.value.book ?: error("Livro não carregado")
                val job = uiState.value.job ?: error("Tradução não carregada")
                val chunks = dao.chunksForJob(job.id)
                val originalFile = File(book.privatePath)
                if (!originalFile.exists()) {
                    error("Arquivo original não encontrado: ${book.privatePath}")
                }

                val chunkInputs = chunks.map { c ->
                    ChunkTranslationInput(
                        spineIndex = c.spineIndex,
                        startBlockIndex = c.startBlockIndex,
                        endBlockIndex = c.endBlockIndex,
                        blockCount = c.blockCount,
                        translatedText = c.translatedText,
                    )
                }

                val safeTitle = book.title
                    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    .trim('_')
                    .take(50)
                    .ifBlank { "livro" }

                val exportsDir = File(app.cacheDir, "exports").apply { mkdirs() }
                val outFile = File(exportsDir, "$safeTitle-pt-BR.epub")

                val report = EpubExporter.exportPtBrFromChunks(originalFile, outFile, chunkInputs)
                if (!report.valid) {
                    outFile.delete()
                    return@withContext Pair<Uri?, ExportValidationReport>(null, report)
                }
                val uri = FileProvider.getUriForFile(
                    app,
                    "${app.packageName}.fileprovider",
                    outFile,
                )
                Pair(uri, report)
            }

            val shareUri = result.first
            val report = result.second
            if (shareUri == null || !report.valid) {
                actionState.update {
                    it.copy(
                        isExporting = false,
                        exportReport = report,
                        errorMessage = "EPUB não aprovado na validação: ${report.issues.joinToString("; ")}",
                    )
                }
                return null
            }

            val statusMsg = if (report.warnings.isNotEmpty()) {
                "EPUB pronto para compartilhar (avisos: ${report.warnings.joinToString("; ")})"
            } else {
                "EPUB gerado e pronto para compartilhamento!"
            }
            actionState.update {
                it.copy(
                    isExporting = false,
                    exportReport = report,
                    statusMessage = statusMsg,
                )
            }
            Pair(shareUri, report)
        } catch (e: Exception) {
            actionState.update {
                it.copy(
                    isExporting = false,
                    errorMessage = "Falha ao preparar EPUB para compartilhar: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            null
        }
    }

    fun exportBookAsDocx(uri: Uri) {
        viewModelScope.launch {
            actionState.update { it.copy(isExporting = true, errorMessage = null) }
            try {
                withContext(Dispatchers.IO) {
                    val (fullText, bookTitle) = getFullBookTextAndTitle()
                    val docxBytes = TextExporter.toDocx(fullText, bookTitle)
                    app.contentResolver.openOutputStream(uri)?.use { outStream ->
                        outStream.write(docxBytes)
                    } ?: error("Falha ao abrir URI para gravação do DOCX")
                }

                actionState.update {
                    it.copy(
                        isExporting = false,
                        statusMessage = "Livro exportado em DOCX com sucesso!",
                    )
                }
            } catch (e: Exception) {
                actionState.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = "Falha ao salvar DOCX: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun exportBookAsPdf(uri: Uri) {
        viewModelScope.launch {
            actionState.update { it.copy(isExporting = true, errorMessage = null) }
            try {
                withContext(Dispatchers.IO) {
                    val (fullText, bookTitle) = getFullBookTextAndTitle()
                    app.contentResolver.openOutputStream(uri)?.use { outStream ->
                        PdfExporter.writeTo(fullText, outStream, bookTitle)
                    } ?: error("Falha ao abrir URI para gravação do PDF")
                }

                actionState.update {
                    it.copy(
                        isExporting = false,
                        statusMessage = "Livro exportado em PDF com sucesso!",
                    )
                }
            } catch (e: Exception) {
                actionState.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = "Falha ao salvar PDF: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun uploadToDrive(format: String = "EPUB") {
        val driveSettings = GoogleDriveSettings(app)
        if (!driveSettings.isConnected) {
            actionState.update { it.copy(errorMessage = "Conecte o Google Drive em Ajustes primeiro.") }
            return
        }

        viewModelScope.launch {
            actionState.update { it.copy(isExporting = true, errorMessage = null) }
            try {
                val uploaded = withContext(Dispatchers.IO) {
                    val book = uiState.value.book ?: error("Livro não carregado")
                    val job = uiState.value.job ?: error("Tradução não carregada")
                    val safeTitle = book.title
                        .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                        .trim('_')
                        .take(50)
                        .ifBlank { "livro" }

                    when (format.uppercase()) {
                        "EPUB" -> {
                            val chunks = dao.chunksForJob(job.id)
                            val originalFile = File(book.privatePath)
                            if (!originalFile.exists()) {
                                error("Arquivo original não encontrado: ${book.privatePath}")
                            }
                            val chunkInputs = chunks.map { c ->
                                ChunkTranslationInput(
                                    spineIndex = c.spineIndex,
                                    startBlockIndex = c.startBlockIndex,
                                    endBlockIndex = c.endBlockIndex,
                                    blockCount = c.blockCount,
                                    translatedText = c.translatedText,
                                )
                            }
                            val exportsDir = File(app.cacheDir, "exports").apply { mkdirs() }
                            val tempOut = File(exportsDir, "tmp_drive_${System.currentTimeMillis()}.epub")
                            try {
                                val rep = EpubExporter.exportPtBrFromChunks(originalFile, tempOut, chunkInputs)
                                if (!rep.valid) {
                                    error("EPUB não aprovado na validação: ${rep.issues.joinToString("; ")}")
                                }
                                val fileName = "$safeTitle-pt-BR.epub"
                                driveSettings.uploadToConfiguredFolder(fileName, "application/epub+zip", tempOut)
                            } finally {
                                tempOut.delete()
                            }
                        }
                        "DOCX" -> {
                            val (fullText, bookTitle) = getFullBookTextAndTitle()
                            val bytes = TextExporter.toDocx(fullText, bookTitle)
                            val fileName = "$safeTitle-pt-BR.docx"
                            driveSettings.uploadToConfiguredFolder(
                                fileName,
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                bytes,
                            )
                        }
                        "PDF" -> {
                            val (fullText, bookTitle) = getFullBookTextAndTitle()
                            val exportsDir = File(app.cacheDir, "exports").apply { mkdirs() }
                            val tempOut = File.createTempFile("tmp_drive_", ".pdf", exportsDir)
                            try {
                                tempOut.outputStream().use { outStream ->
                                    PdfExporter.writeTo(fullText, outStream, bookTitle)
                                }
                                val fileName = "$safeTitle-pt-BR.pdf"
                                driveSettings.uploadToConfiguredFolder(fileName, "application/pdf", tempOut)
                            } finally {
                                tempOut.delete()
                            }
                        }
                        else -> error("Formato não suportado para Google Drive: $format")
                    }
                }

                val folderName = driveSettings.selectedFolderName
                actionState.update {
                    it.copy(
                        isExporting = false,
                        statusMessage = "Enviado para o Google Drive ($folderName): ${uploaded.name}",
                    )
                }
            } catch (e: Exception) {
                actionState.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = "Falha ao enviar para o Google Drive: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    private suspend fun getFullBookTextAndTitle(): Pair<String, String?> {
        val book = uiState.value.book ?: error("Livro não carregado")
        val blocks = uiState.value.blocks
        val fullText = if (blocks.isNotEmpty()) {
            blocks.joinToString("\n\n") { item ->
                (item.translatedText?.takeIf { it.isNotBlank() } ?: item.originalText).trim()
            }
        } else {
            val job = uiState.value.job ?: error("Tradução não carregada")
            val chunks = dao.chunksForJob(job.id)
            val list = mutableListOf<String>()
            for (chunk in chunks) {
                val sourceBlocks = EpubExporter.decodeChunkBlocks(chunk.sourceText, chunk.blockCount)
                val translatedBlocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, chunk.blockCount)
                val count = maxOf(1, chunk.blockCount)
                for (blockIndex in 0 until count) {
                    val original = sourceBlocks?.getOrNull(blockIndex) ?: chunk.sourceText
                    val translated = translatedBlocks?.getOrNull(blockIndex)
                    val text = translated?.takeIf { it.isNotBlank() } ?: original
                    list.add(text.trim())
                }
            }
            list.joinToString("\n\n")
        }
        return Pair(fullText, book.title.takeIf { it.isNotBlank() })
    }

    fun clearStatusMessage() {
        actionState.update { it.copy(statusMessage = null) }
    }

    fun clearErrorMessage() {
        actionState.update { it.copy(errorMessage = null) }
    }
}
