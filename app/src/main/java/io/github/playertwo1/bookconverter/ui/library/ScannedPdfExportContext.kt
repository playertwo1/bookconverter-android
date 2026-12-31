package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.PdfEpubPackager
import io.github.playertwo1.bookconverter.data.EditablePdfReport
import io.github.playertwo1.bookconverter.data.ScannedPdfSession
import io.github.playertwo1.bookconverter.data.StagedScannedPdf
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class ScannedPdfPreviousJobs(
    val importJob: Job? = null,
    val processingJob: Job? = null,
    val bitmapJob: Job? = null,
    val exportJob: Job? = null,
)

internal data class ScannedPdfImportCallbacks(
    val flushPendingSave: suspend () -> Unit,
    val stageAndInspect: () -> StagedScannedPdf,
    val loadOrCreateSession: (StagedScannedPdf) -> ScannedPdfSession,
    val currentDocHash: () -> String?,
    val cleanupStaged: (String?) -> Unit,
    val closePreviewSession: suspend () -> Unit = {},
    val onCommit: (StagedScannedPdf, ScannedPdfSession) -> Unit,
    val onFailure: (Exception) -> Unit,
)

internal suspend fun performScannedPdfImport(
    generation: Long,
    activeGeneration: AtomicLong,
    previousJobs: ScannedPdfPreviousJobs,
    callbacks: ScannedPdfImportCallbacks,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val stagedForCleanup = AtomicReference<String?>(null)
    suspend fun cleanupOrphanIfNeeded() {
        val orphan = stagedForCleanup.getAndSet(null) ?: return
        if (orphan != callbacks.currentDocHash()) {
            withContext(NonCancellable + ioDispatcher) {
                runCatching { callbacks.cleanupStaged(orphan) }
            }
        }
    }

    try {
        runSuspendCatching {
            withContext(NonCancellable) {
                previousJobs.importJob?.cancelAndJoin()
                previousJobs.processingJob?.cancelAndJoin()
                previousJobs.bitmapJob?.cancelAndJoin()
                previousJobs.exportJob?.cancelAndJoin()
            }
            currentCoroutineContext().ensureActive()
            if (activeGeneration.get() != generation) return

            callbacks.flushPendingSave()
            currentCoroutineContext().ensureActive()
            if (activeGeneration.get() != generation) return

            val staged = withContext(ioDispatcher) {
                val result = callbacks.stageAndInspect()
                stagedForCleanup.set(result.docHash)
                result
            }
            currentCoroutineContext().ensureActive()
            if (activeGeneration.get() != generation) {
                cleanupOrphanIfNeeded()
                return
            }

            val session = withContext(ioDispatcher) { callbacks.loadOrCreateSession(staged) }
            currentCoroutineContext().ensureActive()
            if (activeGeneration.get() != generation) {
                cleanupOrphanIfNeeded()
                return
            }

            val replacedDocHash = callbacks.currentDocHash()
            withContext(NonCancellable + ioDispatcher) {
                runCatching { callbacks.closePreviewSession() }
            }
            stagedForCleanup.set(null)
            callbacks.onCommit(staged, session)

            if (replacedDocHash != null && replacedDocHash != staged.docHash) {
                withContext(NonCancellable + ioDispatcher) {
                    runCatching { callbacks.cleanupStaged(replacedDocHash) }
                }
            }
        }.onFailure { error ->
            cleanupOrphanIfNeeded()
            if (activeGeneration.get() == generation) {
                callbacks.onFailure(error as? Exception ?: IllegalStateException(error))
            }
        }
    } catch (cancel: CancellationException) {
        cleanupOrphanIfNeeded()
        throw cancel
    }
}

internal data class ScannedPdfExportContext(
    val generation: Long,
    val activeGeneration: AtomicLong,
    val uiState: MutableStateFlow<ScannedPdfUiState>,
    val exportsDir: File,
    val activeExportDirs: MutableSet<String>,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
)

internal fun canStartScannedPdfExport(
    state: ScannedPdfUiState,
    exportJob: Job?,
): Boolean = !state.isBusy && exportJob?.isActive != true

internal suspend fun performScannedPdfSafExport(
    context: ScannedPdfExportContext,
    flushPendingSave: suspend () -> Unit,
    writeAndCopy: (File) -> EditablePdfReport,
) {
    var runDir: File? = null
    try {
        runSuspendCatching {
            flushPendingSave()
            currentCoroutineContext().ensureActive()
            if (context.activeGeneration.get() != context.generation) return

            val report = withContext(context.ioDispatcher) {
                val isolatedDir = allocateIsolatedExportDir(
                    exportsDir = context.exportsDir,
                    prefix = "saf",
                    activeExportDirs = context.activeExportDirs,
                )
                runDir = isolatedDir
                val tempPdf = File(isolatedDir, "editable-${System.currentTimeMillis()}.pdf")
                writeAndCopy(tempPdf)
            }
            currentCoroutineContext().ensureActive()
            if (context.activeGeneration.get() != context.generation) return

            context.uiState.update { state ->
                if (context.activeGeneration.get() != context.generation) return@update state
                state.copy(
                    step = ScannedPdfStep.EXPORTED,
                    isBusy = false,
                    statusText = null,
                    canShareOrSave = true,
                    exportedReportSummary = formatExportedPdfSummary(report, isShare = false),
                )
            }
        }.onFailure { e ->
            if (context.activeGeneration.get() == context.generation) {
                context.uiState.update { state ->
                    if (context.activeGeneration.get() != context.generation) return@update state
                    state.copy(
                        isBusy = false,
                        statusText = null,
                        errorMessage = e.message ?: "Falha ao salvar PDF editável",
                    )
                }
            }
        }
    } finally {
        val dirToClean = runDir
        if (dirToClean != null) {
            withContext(NonCancellable + context.ioDispatcher) {
                try {
                    runCatching { dirToClean.deleteRecursively() }
                } finally {
                    context.activeExportDirs.remove(dirToClean.name)
                }
            }
        }
    }
}

internal suspend fun <T> performScannedPdfShareExport(
    context: ScannedPdfExportContext,
    safeFileName: String,
    flushPendingSave: suspend () -> Unit,
    writePdf: (File) -> EditablePdfReport,
    buildSharePayload: (File) -> T,
    onReady: (T) -> Unit,
) {
    var runDir: File? = null
    var keepDir = false
    try {
        runSuspendCatching {
            flushPendingSave()
            currentCoroutineContext().ensureActive()
            if (context.activeGeneration.get() != context.generation) return

            val (sharedFile, report) = withContext(context.ioDispatcher) {
                val isolatedDir = allocateIsolatedExportDir(
                    exportsDir = context.exportsDir,
                    prefix = "share",
                    activeExportDirs = context.activeExportDirs,
                )
                runDir = isolatedDir
                cleanupScannedPdfExportsDir(
                    exportsDir = context.exportsDir,
                    activeDirNames = context.activeExportDirs.toSet(),
                )
                if (!isolatedDir.exists()) isolatedDir.mkdirs()
                val out = File(isolatedDir, "$safeFileName.pdf")
                val res = writePdf(out)
                out to res
            }
            currentCoroutineContext().ensureActive()
            if (context.activeGeneration.get() != context.generation) return

            val payload = buildSharePayload(sharedFile)
            currentCoroutineContext().ensureActive()
            if (context.activeGeneration.get() != context.generation) return

            context.uiState.update { state ->
                if (context.activeGeneration.get() != context.generation) return@update state
                state.copy(
                    step = ScannedPdfStep.EXPORTED,
                    isBusy = false,
                    statusText = null,
                    canShareOrSave = true,
                    exportedReportSummary = formatExportedPdfSummary(report, isShare = true),
                )
            }
            if (context.activeGeneration.get() != context.generation) return

            keepDir = true
            onReady(payload)
        }.onFailure { e ->
            if (context.activeGeneration.get() == context.generation) {
                context.uiState.update { state ->
                    if (context.activeGeneration.get() != context.generation) return@update state
                    state.copy(
                        isBusy = false,
                        statusText = null,
                        errorMessage = e.message ?: "Falha ao preparar compartilhamento",
                    )
                }
            }
        }
    } finally {
        val dirToClean = runDir
        if (dirToClean != null) {
            if (!keepDir) {
                withContext(NonCancellable + context.ioDispatcher) {
                    try {
                        runCatching { dirToClean.deleteRecursively() }
                    } finally {
                        context.activeExportDirs.remove(dirToClean.name)
                    }
                }
            } else {
                context.activeExportDirs.remove(dirToClean.name)
            }
        }
    }
}

internal fun packageScannedPdfToEpub(
    output: File,
    title: String,
    pageCount: Int,
    pages: List<ScannedPageUi>,
) {
    val pagesByNumber = pages.associateBy { it.pageNumber }
    val incompletePages = mutableSetOf<Int>()
    val pageTexts = Array(pageCount) { index ->
        val page = pagesByNumber[index + 1]
        val bodyText = page?.text?.trim().orEmpty()
        val rawMarker = page?.unreadableMarker?.trim().orEmpty()
        val formattedMarker = when {
            rawMarker.isEmpty() -> ""
            rawMarker.startsWith("[") && rawMarker.endsWith("]") -> rawMarker
            else -> "[$rawMarker]"
        }
        val combined = listOf(bodyText, formattedMarker)
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
        if (combined.isEmpty()) {
            incompletePages += index
        }
        combined
    }

    PdfEpubPackager.write(
        output = output,
        pageCount = pageCount,
        title = title.trim(),
        language = null,
        incompletePages = incompletePages,
        readPage = { index -> pageTexts[index] },
    )
    val (spineSize, verification) = Epub.open(output).use { epub ->
        epub.spine.size to epub.verify()
    }
    if (spineSize != pageCount || verification.tocBroken > 0 || verification.blocks == 0) {
        output.delete()
        throw IOException("O EPUB gerado não passou na verificação de capítulos, índice e texto")
    }
}

internal suspend fun performScannedPdfEpubImport(
    context: ScannedPdfExportContext,
    epubFileName: String,
    flushPendingSave: suspend () -> Unit,
    packageAndImport: suspend (File) -> Long,
    onImported: (Long) -> Unit,
) {
    var runDir: File? = null
    try {
        runSuspendCatching {
            flushPendingSave()
            currentCoroutineContext().ensureActive()
            if (context.activeGeneration.get() != context.generation) return

            val bookId = withContext(context.ioDispatcher) {
                val isolatedDir = allocateIsolatedExportDir(
                    exportsDir = context.exportsDir,
                    prefix = "epub",
                    activeExportDirs = context.activeExportDirs,
                )
                runDir = isolatedDir
                val tempEpub = File(isolatedDir, epubFileName)
                packageAndImport(tempEpub)
            }
            currentCoroutineContext().ensureActive()
            if (context.activeGeneration.get() != context.generation) return

            context.uiState.update { state ->
                if (context.activeGeneration.get() != context.generation) return@update state
                state.copy(
                    isBusy = false,
                    statusText = null,
                    errorMessage = null,
                )
            }
            if (context.activeGeneration.get() != context.generation) return

            onImported(bookId)
        }.onFailure { e ->
            if (context.activeGeneration.get() == context.generation) {
                context.uiState.update { state ->
                    if (context.activeGeneration.get() != context.generation) return@update state
                    state.copy(
                        isBusy = false,
                        statusText = null,
                        errorMessage = e.message ?: "Falha ao adicionar livro à biblioteca",
                    )
                }
            }
        }
    } finally {
        val dirToClean = runDir
        if (dirToClean != null) {
            withContext(NonCancellable + context.ioDispatcher) {
                try {
                    runCatching { dirToClean.deleteRecursively() }
                } finally {
                    context.activeExportDirs.remove(dirToClean.name)
                }
            }
        }
    }
}

private fun allocateIsolatedExportDir(
    exportsDir: File,
    prefix: String,
    activeExportDirs: MutableSet<String>,
): File {
    if (!exportsDir.exists()) exportsDir.mkdirs()
    val dirName = "$prefix-${UUID.randomUUID()}"
    activeExportDirs.add(dirName)
    return File(exportsDir, dirName).apply { mkdirs() }
}
