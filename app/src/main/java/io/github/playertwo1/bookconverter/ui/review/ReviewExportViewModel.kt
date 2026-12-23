package io.github.playertwo1.bookconverter.ui.review

import android.app.Application
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.epub.ExportValidationReport
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.epub.TocEntry
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.resolveSavedOrFallbackModel
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.TextExporter
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.EpubExportPipeline
import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import io.github.playertwo1.bookconverter.data.GoogleDriveSettings
import io.github.playertwo1.bookconverter.data.PdfExporter
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.label
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class ReviewBlockKey(
    val chunkId: Long,
    val blockInChunkIndex: Int,
) {
    val key: String
        get() = "$chunkId:$blockInChunkIndex"
}

data class BatchRetranslateState(
    val isRunning: Boolean = false,
    val completedCount: Int = 0,
    val succeededCount: Int = 0,
    val totalCount: Int = 0,
    val activeBlockKey: String? = null,
    val activeBlockKeys: Set<String> = emptySet(),
    val failedBlockKeys: List<ReviewBlockKey> = emptyList(),
    val cancelled: Boolean = false,
    val fatalErrorMessage: String? = null,
) {
    val hasFailures: Boolean
        get() = failedBlockKeys.isNotEmpty()

    val isFinished: Boolean
        get() = !isRunning && (totalCount > 0 || fatalErrorMessage != null)
}

data class ReviewBlockItem(
    val chunkId: Long,
    val chunkIndex: Int,
    val spineIndex: Int = 0,
    val blockInChunkIndex: Int,
    val globalIndex: Int,
    val originalText: String,
    val translatedText: String?,
    val status: String,
)

enum class ReviewFilter {
    TODOS,
    PENDENTES,
    TRADUZIDOS,
}

data class ReviewChapterOption(
    val spineIndex: Int,
    val title: String,
    val blockCount: Int,
)

sealed interface ReviewBlockRetryAction {
    data class SaveEditedBlock(
        val chunkId: Long,
        val blockInChunkIndex: Int,
        val newText: String,
    ) : ReviewBlockRetryAction

    data class RetranslateBlock(
        val chunkId: Long,
        val blockInChunkIndex: Int,
    ) : ReviewBlockRetryAction
}

data class ReviewBlockFeedback(
    val id: Long,
    val message: String,
    val isError: Boolean,
    val retryAction: ReviewBlockRetryAction? = null,
)

data class ReviewExportUiState(
    val isLoading: Boolean = true,
    val book: Book? = null,
    val job: TranslationJob? = null,
    val blocks: List<ReviewBlockItem> = emptyList(),
    val filteredBlocks: List<ReviewBlockItem> = emptyList(),
    val chapters: List<ReviewChapterOption> = emptyList(),
    val chapterTitlesBySpine: Map<Int, String> = emptyMap(),
    val searchQuery: String = "",
    val filter: ReviewFilter = ReviewFilter.TODOS,
    val selectedSpineIndex: Int? = null,
    val totalBlocksCount: Int = 0,
    val translatedBlocksCount: Int = 0,
    val exportMode: EpubExportMode = EpubExportMode.MONOLINGUAL,
    val isExporting: Boolean = false,
    val exportProgressLabel: String? = null,
    val retranslatingBlockKey: String? = null,
    val batchRetranslate: BatchRetranslateState = BatchRetranslateState(),
    val exportReport: ExportValidationReport? = null,
    val exportReportMode: EpubExportMode? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val blockFeedback: ReviewBlockFeedback? = null,
) {
    val hasActiveFilters: Boolean
        get() = filter != ReviewFilter.TODOS || selectedSpineIndex != null || searchQuery.isNotBlank()
}

internal data class DecodedChunksSnapshot(
    val isLoading: Boolean = true,
    val book: Book? = null,
    val job: TranslationJob? = null,
    val blocks: List<ReviewBlockItem> = emptyList(),
    val chapters: List<ReviewChapterOption> = emptyList(),
    val chapterTitlesBySpine: Map<Int, String> = emptyMap(),
    val totalBlocksCount: Int = 0,
    val translatedBlocksCount: Int = 0,
)

internal data class FilteredReviewSnapshot(
    val data: DecodedChunksSnapshot = DecodedChunksSnapshot(),
    val filteredBlocks: List<ReviewBlockItem> = emptyList(),
)

internal const val REVIEW_SEARCH_DEBOUNCE_MS = 200L

internal data class RetranslationTarget(
    val provider: Provider,
    val model: String,
)

internal fun resolveRetranslationTarget(
    jobProviderName: String,
    jobModelId: String?,
    hasKey: (Provider) -> Boolean,
    lastProvider: Provider?,
    lastModel: (Provider) -> String?,
): RetranslationTarget? {
    val jobProvider = runCatching { Provider.valueOf(jobProviderName) }.getOrNull()
    val provider = jobProvider?.takeIf(hasKey)
        ?: lastProvider?.takeIf(hasKey)
        ?: Provider.entries.firstOrNull(hasKey)
        ?: return null
    val preferredModel = jobModelId.takeIf { jobProvider != null && provider == jobProvider }
    val model = resolveSavedOrFallbackModel(
        provider = provider,
        preferredModel = preferredModel,
        savedModel = lastModel(provider),
    )
    return RetranslationTarget(provider = provider, model = model)
}

internal fun fallbackChapterLabel(spineIndex: Int): String = when (spineIndex) {
    Epub.METADATA_SPINE_INDEX -> "Metadados"
    Epub.TOC_SPINE_INDEX -> "Sumário"
    else -> "Capítulo ${spineIndex + 1}"
}

internal fun chapterLabelFor(
    spineIndex: Int,
    chapterTitlesBySpine: Map<Int, String>,
): String = chapterTitlesBySpine[spineIndex]?.takeIf { it.isNotBlank() } ?: fallbackChapterLabel(spineIndex)

internal fun resolveChapterTitles(
    spine: List<String>,
    toc: List<TocEntry>,
): Map<Int, String> {
    if (spine.isEmpty() || toc.isEmpty()) return emptyMap()

    val fragmentlessTitlesByPath = HashMap<String, String>()
    val firstTitlesByPath = HashMap<String, String>()

    fun visit(entries: List<TocEntry>) {
        for (entry in entries) {
            val cleanTitle = entry.title.trim()
            if (cleanTitle.isNotEmpty() && entry.path.isNotBlank()) {
                firstTitlesByPath.putIfAbsent(entry.path, cleanTitle)
                if (entry.fragment.isNullOrBlank()) {
                    fragmentlessTitlesByPath.putIfAbsent(entry.path, cleanTitle)
                }
            }
            if (entry.children.isNotEmpty()) {
                visit(entry.children)
            }
        }
    }

    visit(toc)

    val result = LinkedHashMap<Int, String>(spine.size)
    spine.forEachIndexed { spineIndex, path ->
        val title = fragmentlessTitlesByPath[path] ?: firstTitlesByPath[path]
        if (!title.isNullOrBlank()) {
            result[spineIndex] = title
        }
    }
    return result
}

internal fun resolveChapterTitlesFromFile(file: File?): Map<Int, String> {
    if (file == null || !file.isFile) return emptyMap()
    return runCatching {
        Epub.open(file).use { epub ->
            resolveChapterTitles(epub.spine, epub.toc)
        }
    }.getOrDefault(emptyMap())
}

internal fun buildChapterOptions(
    blocks: List<ReviewBlockItem>,
    chapterTitlesBySpine: Map<Int, String>,
): List<ReviewChapterOption> {
    if (blocks.isEmpty()) return emptyList()
    val countsBySpine = LinkedHashMap<Int, Int>()
    for (block in blocks) {
        countsBySpine[block.spineIndex] = (countsBySpine[block.spineIndex] ?: 0) + 1
    }
    return countsBySpine.entries
        .sortedBy { it.key }
        .map { (spineIndex, count) ->
            ReviewChapterOption(
                spineIndex = spineIndex,
                title = chapterLabelFor(spineIndex, chapterTitlesBySpine),
                blockCount = count,
            )
        }
}

internal fun filterReviewBlocks(
    blocks: List<ReviewBlockItem>,
    filter: ReviewFilter,
    selectedSpineIndex: Int?,
    searchQuery: String,
): List<ReviewBlockItem> {
    val normalizedQuery = searchQuery.trim()
    if (filter == ReviewFilter.TODOS && selectedSpineIndex == null && normalizedQuery.isEmpty()) {
        return blocks
    }
    return blocks.filter { block ->
        val matchesStatus = when (filter) {
            ReviewFilter.TODOS -> true
            ReviewFilter.PENDENTES -> block.translatedText.isNullOrBlank()
            ReviewFilter.TRADUZIDOS -> !block.translatedText.isNullOrBlank()
        }
        if (!matchesStatus) return@filter false
        if (selectedSpineIndex != null && block.spineIndex != selectedSpineIndex) return@filter false
        if (normalizedQuery.isEmpty()) return@filter true
        block.originalText.contains(normalizedQuery, ignoreCase = true) ||
            (block.translatedText?.contains(normalizedQuery, ignoreCase = true) == true)
    }
}

internal fun buildFullBookText(blocks: List<ReviewBlockItem>): String =
    blocks
        .filter { it.spineIndex >= 0 }
        .joinToString("\n\n") { item ->
            (item.translatedText?.takeIf { it.isNotBlank() } ?: item.originalText).trim()
        }

@OptIn(FlowPreview::class)
internal class ReviewFilterController(
    private val debounceMs: Long = REVIEW_SEARCH_DEBOUNCE_MS,
    private val filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val searchQueryFlow = MutableStateFlow("")
    val filterFlow = MutableStateFlow(ReviewFilter.TODOS)
    val selectedSpineIndexFlow = MutableStateFlow<Int?>(null)

    private val debouncedSearchQueryFlow: Flow<String> = searchQueryFlow
        .debounce { query -> if (query.isBlank()) 0L else debounceMs }
        .distinctUntilChanged()

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun setFilter(filter: ReviewFilter) {
        filterFlow.value = filter
    }

    fun setSelectedSpineIndex(spineIndex: Int?) {
        selectedSpineIndexFlow.value = spineIndex
    }

    fun resetFilters() {
        searchQueryFlow.value = ""
        filterFlow.value = ReviewFilter.TODOS
        selectedSpineIndexFlow.value = null
    }

    fun filteredSnapshotFlow(
        dataFlow: Flow<DecodedChunksSnapshot>,
        onFilterEvaluated: () -> Unit = {},
    ): Flow<FilteredReviewSnapshot> =
        combine(
            dataFlow,
            debouncedSearchQueryFlow,
            filterFlow,
            selectedSpineIndexFlow,
        ) { data, debouncedQuery, filter, selectedSpine ->
            onFilterEvaluated()
            FilteredReviewSnapshot(
                data = data,
                filteredBlocks = filterReviewBlocks(
                    blocks = data.blocks,
                    filter = filter,
                    selectedSpineIndex = selectedSpine,
                    searchQuery = debouncedQuery,
                ),
            )
        }.flowOn(filterDispatcher)
}

internal data class ReviewActionState(
    val exportMode: EpubExportMode = EpubExportMode.MONOLINGUAL,
    val isExporting: Boolean = false,
    val exportProgressLabel: String? = null,
    val retranslatingBlockKey: String? = null,
    val batchRetranslate: BatchRetranslateState = BatchRetranslateState(),
    val exportReport: ExportValidationReport? = null,
    val exportReportMode: EpubExportMode? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val blockFeedback: ReviewBlockFeedback? = null,
)

internal class MissingCredentialException(message: String) : Exception(message)

internal fun isFatalCredentialError(error: Throwable): Boolean = when (error) {
    is MissingCredentialException -> true
    is ProviderError -> error.kind == ErrorKind.INVALID_KEY ||
        error.kind == ErrorKind.SIGNED_OUT ||
        error.kind == ErrorKind.PLAN_UNAVAILABLE
    else -> false
}

internal fun describeActiveFilterScope(
    filter: ReviewFilter,
    selectedChapterTitle: String?,
    searchQuery: String,
): String {
    val parts = mutableListOf<String>()
    parts += when (filter) {
        ReviewFilter.TODOS -> "Todos os blocos"
        ReviewFilter.PENDENTES -> "Apenas pendentes"
        ReviewFilter.TRADUZIDOS -> "Apenas traduzidos"
    }
    if (!selectedChapterTitle.isNullOrBlank()) {
        parts += "Capítulo: $selectedChapterTitle"
    }
    val trimmedQuery = searchQuery.trim()
    if (trimmedQuery.isNotEmpty()) {
        parts += "Busca: \"$trimmedQuery\""
    }
    return parts.joinToString(" · ")
}

internal fun batchRetranslateButtonLabel(
    filter: ReviewFilter,
    count: Int,
    hasChapterOrSearchFilter: Boolean,
): String = when {
    count <= 1 -> "Retraduzir 1 bloco"
    filter == ReviewFilter.PENDENTES && !hasChapterOrSearchFilter -> "Retraduzir pendentes ($count)"
    else -> "Retraduzir filtrados ($count)"
}

internal fun batchRetranslateSummaryText(state: BatchRetranslateState): String {
    val failedCount = state.failedBlockKeys.size
    return when {
        state.fatalErrorMessage != null -> {
            if (state.succeededCount > 0) {
                "Lote interrompido (${state.succeededCount} de ${state.totalCount} salvos): ${state.fatalErrorMessage}"
            } else {
                "Lote interrompido: ${state.fatalErrorMessage}"
            }
        }
        state.cancelled && failedCount > 0 ->
            "Lote cancelado: ${state.succeededCount} de ${state.totalCount} blocos salvos · $failedCount falha(s)."
        state.cancelled ->
            "Lote cancelado: ${state.succeededCount} de ${state.totalCount} blocos salvos."
        failedCount > 0 ->
            "Lote concluído: ${state.succeededCount} traduzido(s), $failedCount falha(s)."
        else ->
            "Lote concluído: ${state.succeededCount} de ${state.totalCount} blocos retraduzidos."
    }
}

internal data class BatchChunkRetranslationResult(
    val succeeded: List<ReviewBlockKey> = emptyList(),
    val failed: List<ReviewBlockKey> = emptyList(),
)

internal class ReviewBatchRetranslationRunner(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ReviewActionState>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var batchJob: Job? = null
    private val runGeneration = AtomicLong(0L)
    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null
    @Volatile
    private var activeManuallyEditedKeys: MutableSet<ReviewBlockKey>? = null

    fun markBlockManuallyEdited(key: ReviewBlockKey) {
        activeManuallyEditedKeys?.add(key)
    }

    fun isBlockManuallyEdited(key: ReviewBlockKey): Boolean =
        activeManuallyEditedKeys?.contains(key) == true

    private inline fun updateStateIfCurrent(
        generation: Long,
        transform: (ReviewActionState) -> ReviewActionState,
    ) {
        state.update { current ->
            if (runGeneration.get() != generation) current else transform(current)
        }
    }

    fun start(
        targets: List<ReviewBlockKey>,
        precheck: suspend () -> Unit = {},
        retranslateSingle: suspend (ReviewBlockKey) -> Boolean,
    ): Boolean {
        val snapshot = targets.distinct()
        if (snapshot.isEmpty()) return false
        val current = state.value
        if (current.isExporting || current.batchRetranslate.isRunning || current.retranslatingBlockKey != null) {
            return false
        }

        val generation = runGeneration.incrementAndGet()
        val runCancelled = AtomicBoolean(false)
        val runManuallyEdited = ConcurrentHashMap.newKeySet<ReviewBlockKey>()
        activeCancelFlag = runCancelled
        activeManuallyEditedKeys = runManuallyEdited
        state.update {
            it.copy(
                errorMessage = null,
                statusMessage = null,
                batchRetranslate = BatchRetranslateState(
                    isRunning = true,
                    completedCount = 0,
                    succeededCount = 0,
                    totalCount = snapshot.size,
                    activeBlockKey = null,
                    activeBlockKeys = emptySet(),
                    failedBlockKeys = emptyList(),
                    cancelled = false,
                    fatalErrorMessage = null,
                ),
            )
        }

        batchJob = scope.launch(dispatcher) {
            var completedCount = 0
            var succeededCount = 0
            val failed = mutableListOf<ReviewBlockKey>()
            var fatalError: String? = null
            var wasCancelled = false

            try {
                precheck()

                for (target in snapshot) {
                    if (runCancelled.get() || !currentCoroutineContext().isActive) {
                        wasCancelled = true
                        break
                    }

                    updateStateIfCurrent(generation) {
                        it.copy(
                            batchRetranslate = it.batchRetranslate.copy(
                                activeBlockKey = target.key,
                                activeBlockKeys = setOf(target.key),
                            ),
                        )
                    }

                    try {
                        val updated = retranslateSingle(target)
                        completedCount += 1
                        if (updated) {
                            succeededCount += 1
                        } else {
                            failed.add(target)
                        }
                        updateStateIfCurrent(generation) {
                            it.copy(
                                batchRetranslate = it.batchRetranslate.copy(
                                    completedCount = completedCount,
                                    succeededCount = succeededCount,
                                    failedBlockKeys = failed.toList(),
                                ),
                            )
                        }
                    } catch (ce: CancellationException) {
                        wasCancelled = true
                        throw ce
                    } catch (e: Exception) {
                        completedCount += 1
                        failed.add(target)
                        if (isFatalCredentialError(e)) {
                            fatalError = (e as? ProviderError)?.userMessage ?: e.message ?: "Credencial inválida."
                            updateStateIfCurrent(generation) {
                                it.copy(
                                    errorMessage = fatalError,
                                    batchRetranslate = it.batchRetranslate.copy(
                                        completedCount = completedCount,
                                        succeededCount = succeededCount,
                                        failedBlockKeys = failed.toList(),
                                        fatalErrorMessage = fatalError,
                                    ),
                                )
                            }
                            break
                        } else {
                            updateStateIfCurrent(generation) {
                                it.copy(
                                    batchRetranslate = it.batchRetranslate.copy(
                                        completedCount = completedCount,
                                        succeededCount = succeededCount,
                                        failedBlockKeys = failed.toList(),
                                    ),
                                )
                            }
                        }
                    }

                    if (runCancelled.get()) {
                        wasCancelled = true
                        break
                    }
                }
            } catch (ce: CancellationException) {
                wasCancelled = true
            } catch (e: Exception) {
                fatalError = (e as? ProviderError)?.userMessage ?: e.message ?: e.javaClass.simpleName
                updateStateIfCurrent(generation) {
                    it.copy(errorMessage = fatalError)
                }
            } finally {
                val cancelledFinal = wasCancelled || (runCancelled.get() && completedCount < snapshot.size)
                if (activeManuallyEditedKeys === runManuallyEdited) {
                    activeManuallyEditedKeys = null
                }
                updateStateIfCurrent(generation) {
                    it.copy(
                        batchRetranslate = BatchRetranslateState(
                            isRunning = false,
                            completedCount = completedCount,
                            succeededCount = succeededCount,
                            totalCount = snapshot.size,
                            activeBlockKey = null,
                            activeBlockKeys = emptySet(),
                            failedBlockKeys = failed.toList(),
                            cancelled = cancelledFinal,
                            fatalErrorMessage = fatalError,
                        ),
                    )
                }
            }
        }
        return true
    }

    fun startByChunk(
        targets: List<ReviewBlockKey>,
        maxConcurrency: Int = TranslationEngine.DEFAULT_MAX_CONCURRENCY,
        precheck: suspend () -> Unit = {},
        retranslateChunk: suspend (chunkId: Long, blocks: List<ReviewBlockKey>) -> BatchChunkRetranslationResult,
    ): Boolean {
        val snapshot = targets.distinct()
        if (snapshot.isEmpty()) return false
        val current = state.value
        if (current.isExporting || current.batchRetranslate.isRunning || current.retranslatingBlockKey != null) {
            return false
        }

        val chunkGroups: List<Pair<Long, List<ReviewBlockKey>>> = snapshot
            .groupBy { it.chunkId }
            .entries
            .map { (chunkId, blocks) -> chunkId to blocks }
        val concurrency = maxConcurrency.coerceAtLeast(1)

        val generation = runGeneration.incrementAndGet()
        val runCancelled = AtomicBoolean(false)
        val runManuallyEdited = ConcurrentHashMap.newKeySet<ReviewBlockKey>()
        activeCancelFlag = runCancelled
        activeManuallyEditedKeys = runManuallyEdited
        state.update {
            it.copy(
                errorMessage = null,
                statusMessage = null,
                batchRetranslate = BatchRetranslateState(
                    isRunning = true,
                    completedCount = 0,
                    succeededCount = 0,
                    totalCount = snapshot.size,
                    activeBlockKey = null,
                    activeBlockKeys = emptySet(),
                    failedBlockKeys = emptyList(),
                    cancelled = false,
                    fatalErrorMessage = null,
                ),
            )
        }

        batchJob = scope.launch(dispatcher) {
            val stateLock = Any()
            var completedCount = 0
            var succeededCount = 0
            val failed = mutableListOf<ReviewBlockKey>()
            val activeKeys = LinkedHashSet<String>()
            var fatalError: String? = null
            var wasCancelled = false
            val fatalAbortTriggered = AtomicBoolean(false)

            fun publishProgress(errorMsg: String? = null) {
                val activeSnapshot = activeKeys.toSet()
                val activeFirst = activeKeys.firstOrNull()
                val completedSnapshot = completedCount
                val succeededSnapshot = succeededCount
                val failedSnapshot = failed.toList()
                val fatalSnapshot = fatalError
                updateStateIfCurrent(generation) {
                    it.copy(
                        errorMessage = errorMsg ?: it.errorMessage,
                        batchRetranslate = it.batchRetranslate.copy(
                            completedCount = completedSnapshot,
                            succeededCount = succeededSnapshot,
                            activeBlockKey = activeFirst,
                            activeBlockKeys = activeSnapshot,
                            failedBlockKeys = failedSnapshot,
                            fatalErrorMessage = fatalSnapshot,
                        ),
                    )
                }
            }

            try {
                precheck()

                coroutineScope {
                    val workersScopeJob = coroutineContext[Job]
                    val semaphore = Semaphore(concurrency)

                    for ((chunkId, chunkBlocks) in chunkGroups) {
                        if (runCancelled.get() || fatalAbortTriggered.get() || !currentCoroutineContext().isActive) {
                            if (runCancelled.get()) wasCancelled = true
                            break
                        }

                        semaphore.acquire()
                        if (runCancelled.get() || fatalAbortTriggered.get() || !currentCoroutineContext().isActive) {
                            semaphore.release()
                            if (runCancelled.get()) wasCancelled = true
                            break
                        }

                        val blockKeys = chunkBlocks.map { it.key }
                        synchronized(stateLock) {
                            activeKeys.addAll(blockKeys)
                            publishProgress()
                        }

                        launch {
                            try {
                                val result = retranslateChunk(chunkId, chunkBlocks)
                                val succeededSet = result.succeeded.toSet()
                                val failedList = if (result.failed.isNotEmpty() || succeededSet.size == chunkBlocks.size) {
                                    result.failed
                                } else {
                                    chunkBlocks.filterNot { it in succeededSet }
                                }
                                synchronized(stateLock) {
                                    activeKeys.removeAll(blockKeys.toSet())
                                    completedCount += succeededSet.size + failedList.size
                                    succeededCount += succeededSet.size
                                    failed.addAll(failedList)
                                    publishProgress()
                                }
                            } catch (ce: CancellationException) {
                                synchronized(stateLock) {
                                    activeKeys.removeAll(blockKeys.toSet())
                                    publishProgress()
                                }
                                if (!fatalAbortTriggered.get()) {
                                    wasCancelled = true
                                }
                                throw ce
                            } catch (e: Exception) {
                                val isFatal = isFatalCredentialError(e)
                                var shouldCancelSiblings = false
                                synchronized(stateLock) {
                                    activeKeys.removeAll(blockKeys.toSet())
                                    completedCount += chunkBlocks.size
                                    failed.addAll(chunkBlocks)
                                    if (isFatal) {
                                        if (fatalError == null) {
                                            fatalError = (e as? ProviderError)?.userMessage
                                                ?: e.message
                                                ?: "Credencial inválida."
                                        }
                                        shouldCancelSiblings = fatalAbortTriggered.compareAndSet(false, true)
                                        publishProgress(errorMsg = fatalError)
                                    } else {
                                        publishProgress()
                                    }
                                }
                                if (shouldCancelSiblings) {
                                    workersScopeJob?.cancel(CancellationException("fatal_credential_error"))
                                }
                            } finally {
                                semaphore.release()
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                if (!fatalAbortTriggered.get()) {
                    wasCancelled = true
                }
            } catch (e: Exception) {
                synchronized(stateLock) {
                    fatalError = (e as? ProviderError)?.userMessage ?: e.message ?: e.javaClass.simpleName
                }
                updateStateIfCurrent(generation) {
                    it.copy(errorMessage = fatalError)
                }
            } finally {
                val finalState = synchronized(stateLock) {
                    val cancelledFinal = !fatalAbortTriggered.get() &&
                        (wasCancelled || (runCancelled.get() && completedCount < snapshot.size))
                    BatchRetranslateState(
                        isRunning = false,
                        completedCount = completedCount,
                        succeededCount = succeededCount,
                        totalCount = snapshot.size,
                        activeBlockKey = null,
                        activeBlockKeys = emptySet(),
                        failedBlockKeys = failed.toList(),
                        cancelled = cancelledFinal,
                        fatalErrorMessage = fatalError,
                    )
                }
                if (activeManuallyEditedKeys === runManuallyEdited) {
                    activeManuallyEditedKeys = null
                }
                updateStateIfCurrent(generation) {
                    it.copy(batchRetranslate = finalState)
                }
            }
        }
        return true
    }

    fun cancel() {
        if (!state.value.batchRetranslate.isRunning) return
        activeCancelFlag?.set(true)
        batchJob?.cancel()
    }

    fun dismissSummary() {
        if (state.value.batchRetranslate.isRunning) return
        state.update {
            it.copy(batchRetranslate = BatchRetranslateState())
        }
    }

    fun reset() {
        runGeneration.incrementAndGet()
        activeCancelFlag?.set(true)
        activeCancelFlag = null
        activeManuallyEditedKeys = null
        batchJob?.cancel()
        batchJob = null
        state.update {
            it.copy(batchRetranslate = BatchRetranslateState())
        }
    }
}

internal object ReviewEpubExportNaming {
    fun fileName(safeTitle: String, mode: EpubExportMode): String =
        EpubExportPipeline.epubFileName(safeTitle, mode)

    fun badgeLabel(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "pt-BR"
        EpubExportMode.BILINGUAL -> "Bilíngue"
    }

    fun shareChooserTitle(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "Compartilhar EPUB pt-BR"
        EpubExportMode.BILINGUAL -> "Compartilhar EPUB bilíngue"
    }

    fun exportedLabel(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "EPUB pt-BR"
        EpubExportMode.BILINGUAL -> "EPUB bilíngue"
    }

    fun saveButtonLabel(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "Salvar EPUB pt-BR"
        EpubExportMode.BILINGUAL -> "Salvar EPUB bilíngue"
    }

    fun saveContentDescription(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "Salvar EPUB apenas em pt-BR"
        EpubExportMode.BILINGUAL -> "Salvar EPUB bilíngue"
    }

    fun shareButtonLabel(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "Compartilhar EPUB pt-BR"
        EpubExportMode.BILINGUAL -> "Compartilhar EPUB bilíngue"
    }

    fun shareContentDescription(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "Compartilhar EPUB apenas em pt-BR"
        EpubExportMode.BILINGUAL -> "Compartilhar EPUB bilíngue"
    }

    fun driveButtonLabel(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "Enviar EPUB pt-BR p/ Drive"
        EpubExportMode.BILINGUAL -> "Enviar EPUB bilíngue p/ Drive"
    }

    fun driveContentDescription(mode: EpubExportMode): String = when (mode) {
        EpubExportMode.MONOLINGUAL -> "Enviar EPUB apenas em pt-BR para o Google Drive"
        EpubExportMode.BILINGUAL -> "Enviar EPUB bilíngue para o Google Drive"
    }

    fun validationBannerText(mode: EpubExportMode, report: ExportValidationReport): String {
        val summary = "${exportedLabel(mode)} válido · ${report.spineCountExported}/${report.spineCountOriginal} capítulos · ${report.translatedBlocks} blocos traduzidos · original intacto"
        return if (report.warnings.isNotEmpty()) {
            "$summary\nAvisos: ${report.warnings.joinToString("; ")}"
        } else {
            summary
        }
    }
}

internal object ReviewExportProgressLabels {
    const val EXPORT_EPUB = "Exportando EPUB…"
    const val PREPARE_SHARE = "Preparando EPUB para compartilhar…"
    const val EXPORT_DOCX = "Exportando DOCX…"
    const val EXPORT_PDF = "Exportando PDF…"

    fun uploadToDrive(format: String): String =
        "Enviando ${format.uppercase()} ao Drive…"
}

internal class ReviewExportActionRunner(
    val state: MutableStateFlow<ReviewActionState> = MutableStateFlow(ReviewActionState()),
) {
    private val nextFeedbackId = AtomicLong(0L)

    fun emitBlockFeedback(
        message: String,
        isError: Boolean,
        retryAction: ReviewBlockRetryAction? = null,
        clearRetranslatingKey: Boolean = false,
    ): ReviewBlockFeedback {
        val feedback = ReviewBlockFeedback(
            id = nextFeedbackId.incrementAndGet(),
            message = message,
            isError = isError,
            retryAction = retryAction,
        )
        state.update { current ->
            current.copy(
                retranslatingBlockKey = if (clearRetranslatingKey) null else current.retranslatingBlockKey,
                blockFeedback = feedback,
            )
        }
        return feedback
    }

    fun consumeBlockFeedback(feedbackId: Long) {
        state.update { current ->
            if (current.blockFeedback?.id == feedbackId) {
                current.copy(blockFeedback = null)
            } else {
                current
            }
        }
    }

    suspend fun <T> runExport(
        progressLabel: String,
        onError: (Exception) -> String,
        block: suspend () -> T,
    ): T? {
        if (state.value.isExporting || state.value.batchRetranslate.isRunning) return null
        state.update {
            it.copy(
                isExporting = true,
                exportProgressLabel = progressLabel,
                errorMessage = null,
            )
        }
        return try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            state.update {
                it.copy(
                    errorMessage = onError(e),
                )
            }
            null
        } finally {
            state.update {
                it.copy(
                    isExporting = false,
                    exportProgressLabel = null,
                )
            }
        }
    }

    fun setExportMode(mode: EpubExportMode) {
        state.update { it.copy(exportMode = mode) }
    }

    fun recordExportReport(
        report: ExportValidationReport,
        mode: EpubExportMode,
        statusMessage: String? = state.value.statusMessage,
        errorMessage: String? = state.value.errorMessage,
    ) {
        state.update {
            it.copy(
                exportReport = report,
                exportReportMode = mode,
                statusMessage = statusMessage,
                errorMessage = errorMessage,
            )
        }
    }
}

internal data class MergedChunkBlocks(
    val encodedText: String?,
    val allBlocksTranslated: Boolean,
)

internal fun mergeEditedBlock(
    existingTranslatedText: String?,
    blockCount: Int,
    blockInChunkIndex: Int,
    newBlockText: String,
): MergedChunkBlocks? = mergeEditedBlocks(
    existingTranslatedText = existingTranslatedText,
    blockCount = blockCount,
    updatesByBlockIndex = mapOf(blockInChunkIndex to newBlockText),
)

internal fun mergeEditedBlocks(
    existingTranslatedText: String?,
    blockCount: Int,
    updatesByBlockIndex: Map<Int, String>,
): MergedChunkBlocks? {
    val count = maxOf(1, blockCount)
    if (updatesByBlockIndex.isEmpty() || updatesByBlockIndex.keys.any { it !in 0 until count }) {
        return null
    }
    val existingBlocks = EpubExporter.decodeChunkBlocks(existingTranslatedText, count)
    val blocks = (0 until count).map { i ->
        val updated = updatesByBlockIndex[i]
        if (updated != null) {
            updated.trim()
        } else {
            existingBlocks?.getOrNull(i)?.trim() ?: ""
        }
    }
    val allBlocksTranslated = blocks.all { it.isNotBlank() }
    val encodedText = if (blocks.any { it.isNotBlank() }) {
        EpubExporter.encodeEditedBlocks(blocks)
    } else {
        null
    }
    return MergedChunkBlocks(
        encodedText = encodedText,
        allBlocksTranslated = allBlocksTranslated,
    )
}

internal class ResolvedRetranslationContext(
    val job: TranslationJob,
    val provider: Provider,
    val client: ProviderClient,
    val model: String,
    val glossaryIndex: Glossary.Index,
    initialRejectedEfforts: Set<String> = emptySet(),
    private val onPersistRejectedEffort: (String) -> Unit = {},
) {
    private val rejectedEfforts: MutableSet<String> =
        ConcurrentHashMap.newKeySet<String>().apply { addAll(initialRejectedEfforts) }

    fun resolveEffort(): String? = (job.effort ?: "medium").takeUnless {
        rejectedEfforts.contains(it) || rejectedEfforts.contains("effort")
    }

    fun markEffortRejected(rejectedEffort: String) {
        val addedEffort = rejectedEfforts.add(rejectedEffort)
        val addedWildcard = rejectedEfforts.add("effort")
        if (addedEffort || addedWildcard) {
            onPersistRejectedEffort(rejectedEffort)
        }
    }
}

private suspend fun translateWithEffortFallback(
    ctx: ResolvedRetranslationContext,
    systemPrompt: String,
    textToSend: String,
): String {
    val effort = ctx.resolveEffort()
    return try {
        ctx.client.translate(
            model = ctx.model,
            system = systemPrompt,
            text = textToSend,
            effort = effort,
        ).text
    } catch (e: ProviderError) {
        if (e.kind == ErrorKind.EFFORT_REJECTED && effort != null) {
            ctx.markEffortRejected(effort)
            ctx.client.translate(
                model = ctx.model,
                system = systemPrompt,
                text = textToSend,
                effort = null,
            ).text
        } else {
            throw e
        }
    }
}

internal suspend fun translateAndSaveChunkBlocksCore(
    chunkId: Long,
    blockIndices: List<Int>,
    ctx: ResolvedRetranslationContext,
    loadChunk: suspend (Long) -> TranslationChunk?,
    saveChunk: suspend (jobId: Long, chunkId: Long, translatedText: String?, updatedAt: Long, markCompleted: Boolean) -> Unit,
    nowMs: () -> Long = System::currentTimeMillis,
    withChunkWriteLock: suspend (chunkId: Long, action: suspend () -> Boolean) -> Boolean = { _, action -> action() },
    isBlockManuallyEdited: (chunkId: Long, blockIndex: Int) -> Boolean = { _, _ -> false },
): BatchChunkRetranslationResult {
    val distinctIndices = blockIndices.distinct()
    if (distinctIndices.isEmpty()) return BatchChunkRetranslationResult()

    val chunk = loadChunk(chunkId) ?: error("Bloco não encontrado (chunk $chunkId)")
    val count = maxOf(1, chunk.blockCount)
    val validIndices = distinctIndices.filter { it in 0 until count }
    val invalidKeys = distinctIndices
        .filterNot { it in 0 until count }
        .map { ReviewBlockKey(chunkId, it) }

    if (validIndices.isEmpty()) {
        return BatchChunkRetranslationResult(failed = invalidKeys)
    }

    val initialTranslatedBlocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, count)
    val alreadyManuallyEditedKeys = validIndices
        .filter { isBlockManuallyEdited(chunkId, it) }
        .map { ReviewBlockKey(chunkId, it) }
    val indicesToTranslate = validIndices.filterNot { isBlockManuallyEdited(chunkId, it) }

    if (indicesToTranslate.isEmpty()) {
        return BatchChunkRetranslationResult(
            succeeded = alreadyManuallyEditedKeys,
            failed = invalidKeys,
        )
    }

    val sourceBlocks = EpubExporter.decodeChunkBlocks(chunk.sourceText, chunk.blockCount)
    val originalBlocks = indicesToTranslate.map { idx ->
        sourceBlocks?.getOrNull(idx) ?: chunk.sourceText
    }

    suspend fun persistUpdates(updatesByIndex: Map<Int, String>): Boolean {
        if (updatesByIndex.isEmpty()) return false
        return withContext(NonCancellable) {
            withChunkWriteLock(chunkId) {
                val latestChunk = loadChunk(chunkId) ?: return@withChunkWriteLock false
                val latestCount = maxOf(1, latestChunk.blockCount)
                val latestBlocks = EpubExporter.decodeChunkBlocks(latestChunk.translatedText, latestCount)
                val effectiveUpdates = LinkedHashMap<Int, String>(updatesByIndex.size)
                for ((idx, newText) in updatesByIndex) {
                    if (idx !in 0 until latestCount) continue
                    if (isBlockManuallyEdited(chunkId, idx)) continue
                    val initialText = initialTranslatedBlocks?.getOrNull(idx)?.trim() ?: ""
                    val currentText = latestBlocks?.getOrNull(idx)?.trim() ?: ""
                    if (currentText != initialText) continue
                    effectiveUpdates[idx] = newText
                }
                if (effectiveUpdates.isEmpty()) {
                    return@withChunkWriteLock true
                }
                val merged = mergeEditedBlocks(
                    existingTranslatedText = latestChunk.translatedText,
                    blockCount = latestChunk.blockCount,
                    updatesByBlockIndex = effectiveUpdates,
                ) ?: return@withChunkWriteLock false

                saveChunk(
                    ctx.job.id,
                    chunkId,
                    merged.encodedText,
                    nowMs(),
                    merged.allBlocksTranslated,
                )
                true
            }
        }
    }

    suspend fun translateSingleOriginal(originalBlock: String): String {
        val matched = ctx.glossaryIndex.matchTerms(originalBlock)
        val systemPrompt = Prompt.systemPrompt(
            glossary = matched,
            styleNotes = ctx.job.styleNotesSnapshot,
            customInstructions = ctx.job.customInstructionsSnapshot,
        )
        val replyText = translateWithEffortFallback(
            ctx = ctx,
            systemPrompt = systemPrompt,
            textToSend = EpubExporter.encodeEditedBlocks(listOf(originalBlock)),
        )
        return runSuspendCatching {
            Prompt.decode(replyText, 1).first()
        }.getOrElse {
            replyText.replace(Regex("^⟦1⟧\\s*"), "").trim()
        }
    }

    if (indicesToTranslate.size == 1) {
        val idx = indicesToTranslate.first()
        val decodedBlock = translateSingleOriginal(originalBlocks.first())
        val saved = persistUpdates(mapOf(idx to decodedBlock))
        val targetKey = ReviewBlockKey(chunkId, idx)
        return if (saved) {
            BatchChunkRetranslationResult(
                succeeded = alreadyManuallyEditedKeys + targetKey,
                failed = invalidKeys,
            )
        } else {
            BatchChunkRetranslationResult(
                succeeded = alreadyManuallyEditedKeys,
                failed = invalidKeys + targetKey,
            )
        }
    }

    val matched = ctx.glossaryIndex.matchTerms(originalBlocks.joinToString("\n"))
    val systemPrompt = Prompt.systemPrompt(
        glossary = matched,
        styleNotes = ctx.job.styleNotesSnapshot,
        customInstructions = ctx.job.customInstructionsSnapshot,
    )
    val textToSend = EpubExporter.encodeEditedBlocks(originalBlocks)
    val replyText = translateWithEffortFallback(
        ctx = ctx,
        systemPrompt = systemPrompt,
        textToSend = textToSend,
    )

    val decodedBlocks: List<String>? = try {
        Prompt.decode(replyText, indicesToTranslate.size)
    } catch (e: ProviderError) {
        if (e.kind == ErrorKind.BAD_OUTPUT) {
            null
        } else {
            throw e
        }
    }

    if (decodedBlocks != null) {
        val updatesByIndex = LinkedHashMap<Int, String>(indicesToTranslate.size)
        indicesToTranslate.forEachIndexed { offset, blockIndex ->
            updatesByIndex[blockIndex] = decodedBlocks[offset]
        }
        val saved = persistUpdates(updatesByIndex)
        val translatedKeys = indicesToTranslate.map { ReviewBlockKey(chunkId, it) }
        return if (saved) {
            BatchChunkRetranslationResult(
                succeeded = alreadyManuallyEditedKeys + translatedKeys,
                failed = invalidKeys,
            )
        } else {
            BatchChunkRetranslationResult(
                succeeded = alreadyManuallyEditedKeys,
                failed = invalidKeys + translatedKeys,
            )
        }
    }

    // BAD_OUTPUT fallback: retranslate each targeted block individually so marker errors
    // do not fail healthy blocks in the chunk.
    val fallbackUpdates = LinkedHashMap<Int, String>()
    val succeededKeys = mutableListOf<ReviewBlockKey>().apply { addAll(alreadyManuallyEditedKeys) }
    val failedKeys = mutableListOf<ReviewBlockKey>().apply { addAll(invalidKeys) }

    for (offset in indicesToTranslate.indices) {
        currentCoroutineContext().ensureActive()
        val blockIndex = indicesToTranslate[offset]
        val key = ReviewBlockKey(chunkId, blockIndex)
        if (isBlockManuallyEdited(chunkId, blockIndex)) {
            succeededKeys.add(key)
            continue
        }
        try {
            val decoded = translateSingleOriginal(originalBlocks[offset])
            fallbackUpdates[blockIndex] = decoded
            succeededKeys.add(key)
        } catch (ce: CancellationException) {
            if (fallbackUpdates.isNotEmpty()) {
                persistUpdates(fallbackUpdates)
            }
            throw ce
        } catch (e: Exception) {
            if (isFatalCredentialError(e)) {
                if (fallbackUpdates.isNotEmpty()) {
                    persistUpdates(fallbackUpdates)
                }
                throw e
            }
            failedKeys.add(key)
        }
    }

    if (fallbackUpdates.isNotEmpty()) {
        val saved = persistUpdates(fallbackUpdates)
        if (!saved) {
            val newlyTranslatedKeys = fallbackUpdates.keys.map { ReviewBlockKey(chunkId, it) }
            succeededKeys.removeAll(newlyTranslatedKeys.toSet())
            failedKeys.addAll(newlyTranslatedKeys)
        }
    }

    return BatchChunkRetranslationResult(
        succeeded = succeededKeys,
        failed = failedKeys,
    )
}

internal data class ReviewDriveUploadOutcome(
    val uploadedFileName: String,
    val folderName: String,
)

internal interface ReviewDriveGateway {
    val isConnected: Boolean
    val selectedFolderName: String
    suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile
    suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile
}

private class ReviewDriveNotConnectedException :
    Exception("Conecte o Google Drive em Ajustes primeiro.")

internal class ReviewDriveUploadController(
    private val scope: CoroutineScope,
    private val actionRunner: ReviewExportActionRunner,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val createDriveGateway: () -> ReviewDriveGateway,
) {
    fun uploadToDrive(
        format: String,
        performUpload: suspend (ReviewDriveGateway) -> DriveUploadedFile,
    ): Job? {
        if (actionRunner.state.value.isExporting || actionRunner.state.value.batchRetranslate.isRunning) return null
        return scope.launch {
            val outcome = actionRunner.runExport(
                progressLabel = ReviewExportProgressLabels.uploadToDrive(format),
                onError = { e ->
                    if (e is ReviewDriveNotConnectedException) {
                        e.message ?: "Conecte o Google Drive em Ajustes primeiro."
                    } else {
                        "Falha ao enviar para o Google Drive: ${e.message ?: e.javaClass.simpleName}"
                    }
                },
            ) {
                withContext(ioDispatcher) {
                    val driveSettings = createDriveGateway()
                    if (!driveSettings.isConnected) {
                        throw ReviewDriveNotConnectedException()
                    }
                    val uploaded = performUpload(driveSettings)
                    ReviewDriveUploadOutcome(
                        uploadedFileName = uploaded.name,
                        folderName = driveSettings.selectedFolderName,
                    )
                }
            } ?: return@launch

            actionRunner.state.update {
                it.copy(
                    statusMessage = "Enviado para o Google Drive (${outcome.folderName}): ${outcome.uploadedFileName}",
                )
            }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewExportViewModel(private val app: Application) : AndroidViewModel(app) {

    private val database = AppDatabase.get(app)
    private val dao = database.translations()
    private val bookDao = database.books()
    private val settings = ProviderSettings(app)

    private val jobIdFlow = MutableStateFlow<Long?>(null)
    private val filterController = ReviewFilterController()
    private val actionRunner = ReviewExportActionRunner()
    private val actionState = actionRunner.state
    private val chunkWriteMutexes = ConcurrentHashMap<Long, Mutex>()
    private val batchRunner = ReviewBatchRetranslationRunner(
        scope = viewModelScope,
        state = actionState,
        dispatcher = Dispatchers.IO,
    )

    private suspend fun <T> withChunkWriteLock(chunkId: Long, action: suspend () -> T): T {
        val mutex = chunkWriteMutexes.computeIfAbsent(chunkId) { Mutex() }
        return mutex.withLock { action() }
    }
    private val driveUploadController = ReviewDriveUploadController(
        scope = viewModelScope,
        actionRunner = actionRunner,
        ioDispatcher = Dispatchers.IO,
        createDriveGateway = {
            val driveSettings = GoogleDriveSettings(app)
            object : ReviewDriveGateway {
                override val isConnected: Boolean get() = driveSettings.isConnected
                override val selectedFolderName: String get() = driveSettings.selectedFolderName
                override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile =
                    driveSettings.uploadToConfiguredFolder(fileName, mimeType, file)
                override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile =
                    driveSettings.uploadToConfiguredFolder(fileName, mimeType, bytes)
            }
        },
    )

    private val observedDataFlow: Flow<DecodedChunksSnapshot> = jobIdFlow.flatMapLatest { jobId ->
        if (jobId == null) {
            flowOf(DecodedChunksSnapshot(isLoading = true))
        } else {
            val chunkMapper = ReviewChunkBlockMapper()
            var cachedBookPath: String? = null
            var cachedChapterTitles: Map<Int, String> = emptyMap()
            dao.observeChunksForJob(jobId)
                .distinctUntilChanged()
                .conflate()
                .mapLatest { chunks ->
                    val context = currentCoroutineContext()
                    val snapshot = chunkMapper.map(chunks) { context.ensureActive() }
                    val (currentJob, currentBook, chapterTitles) = withContext(Dispatchers.IO) {
                        val currentJob = dao.jobById(jobId)
                        val currentBook = currentJob?.let { bookDao.byId(it.bookId) }
                        val bookPath = currentBook?.privatePath
                        val titles = if (bookPath != null && bookPath == cachedBookPath) {
                            cachedChapterTitles
                        } else {
                            val resolved = bookPath?.let { resolveChapterTitlesFromFile(File(it)) } ?: emptyMap()
                            cachedBookPath = bookPath
                            cachedChapterTitles = resolved
                            resolved
                        }
                        Triple(currentJob, currentBook, titles)
                    }
                    val chapters = buildChapterOptions(snapshot.blocks, chapterTitles)
                    DecodedChunksSnapshot(
                        isLoading = false,
                        book = currentBook,
                        job = currentJob,
                        blocks = snapshot.blocks,
                        chapters = chapters,
                        chapterTitlesBySpine = chapterTitles,
                        totalBlocksCount = snapshot.totalBlocksCount,
                        translatedBlocksCount = snapshot.translatedBlocksCount,
                    )
                }
                .flowOn(Dispatchers.Default)
        }
    }

    private val filteredSnapshotFlow: Flow<FilteredReviewSnapshot> =
        filterController.filteredSnapshotFlow(observedDataFlow)

    val uiState: StateFlow<ReviewExportUiState> = combine(
        filteredSnapshotFlow,
        filterController.searchQueryFlow,
        filterController.filterFlow,
        filterController.selectedSpineIndexFlow,
        actionState,
    ) { filtered, rawSearchQuery, rawFilter, rawSelectedSpine, action ->
        val data = filtered.data
        ReviewExportUiState(
            isLoading = data.isLoading,
            book = data.book,
            job = data.job,
            blocks = data.blocks,
            filteredBlocks = filtered.filteredBlocks,
            chapters = data.chapters,
            chapterTitlesBySpine = data.chapterTitlesBySpine,
            searchQuery = rawSearchQuery,
            filter = rawFilter,
            selectedSpineIndex = rawSelectedSpine,
            totalBlocksCount = data.totalBlocksCount,
            translatedBlocksCount = data.translatedBlocksCount,
            exportMode = action.exportMode,
            isExporting = action.isExporting,
            exportProgressLabel = action.exportProgressLabel,
            retranslatingBlockKey = action.retranslatingBlockKey,
            batchRetranslate = action.batchRetranslate,
            exportReport = action.exportReport,
            exportReportMode = action.exportReportMode,
            statusMessage = action.statusMessage,
            errorMessage = action.errorMessage,
            blockFeedback = action.blockFeedback,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ReviewExportUiState(),
    )

    fun setExportMode(mode: EpubExportMode) {
        actionRunner.setExportMode(mode)
    }

    fun setSearchQuery(query: String) {
        filterController.setSearchQuery(query)
    }

    fun setFilter(filter: ReviewFilter) {
        filterController.setFilter(filter)
    }

    fun setSelectedSpineIndex(spineIndex: Int?) {
        filterController.setSelectedSpineIndex(spineIndex)
    }

    fun resetFilters() {
        filterController.resetFilters()
    }

    fun load(jobId: Long) {
        if (jobIdFlow.value == jobId) return
        batchRunner.reset()
        filterController.resetFilters()
        actionState.update { it.copy(errorMessage = null, blockFeedback = null) }
        jobIdFlow.value = jobId
    }

    fun saveEditedBlock(chunkId: Long, blockInChunkIndex: Int, newText: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runSuspendCatching {
                val saved = withChunkWriteLock(chunkId) {
                    val chunk = dao.chunkById(chunkId) ?: return@withChunkWriteLock false
                    val merged = mergeEditedBlock(
                        existingTranslatedText = chunk.translatedText,
                        blockCount = chunk.blockCount,
                        blockInChunkIndex = blockInChunkIndex,
                        newBlockText = newText,
                    ) ?: return@withChunkWriteLock false

                    val now = System.currentTimeMillis()
                    val targetJobId = uiState.value.job?.id ?: chunk.jobId
                    dao.saveEditedChunkAndSyncJob(
                        jobId = targetJobId,
                        chunkId = chunkId,
                        translatedText = merged.encodedText,
                        updatedAt = now,
                        markCompleted = merged.allBlocksTranslated,
                    )
                    batchRunner.markBlockManuallyEdited(ReviewBlockKey(chunkId, blockInChunkIndex))
                    true
                }
                if (!saved) return@launch

                actionRunner.emitBlockFeedback(
                    message = "Bloco atualizado com sucesso!",
                    isError = false,
                )
            }.onFailure { e ->
                actionRunner.emitBlockFeedback(
                    message = "Erro ao salvar alteração: ${e.message ?: e.javaClass.simpleName}",
                    isError = true,
                    retryAction = ReviewBlockRetryAction.SaveEditedBlock(
                        chunkId = chunkId,
                        blockInChunkIndex = blockInChunkIndex,
                        newText = newText,
                    ),
                )
            }
        }
    }

    private suspend fun resolveRetranslationContext(jobIdHint: Long? = null): ResolvedRetranslationContext {
        val currentJob = uiState.value.job
            ?: jobIdHint?.let { dao.jobById(it) }
            ?: jobIdFlow.value?.let { dao.jobById(it) }
            ?: error("Tradução não encontrada")

        val target = resolveRetranslationTarget(
            jobProviderName = currentJob.provider,
            jobModelId = currentJob.modelId,
            hasKey = settings::hasKey,
            lastProvider = settings.lastProvider,
            lastModel = settings::lastModel,
        ) ?: throw MissingCredentialException("Nenhum provedor configurado. Configure uma chave em Ajustes.")
        val provider = target.provider
        val model = target.model

        val client: ProviderClient = settings.client(provider)
            ?: throw MissingCredentialException("Credencial ausente ou sessão expirada para ${provider.label}")
        val glossaryIndex = Glossary.buildIndex(Glossary.parseSnapshot(currentJob.glossarySnapshot))
        val initialRejectedEfforts = settings.rejectedEfforts(provider, model)
        return ResolvedRetranslationContext(
            job = currentJob,
            provider = provider,
            client = client,
            model = model,
            glossaryIndex = glossaryIndex,
            initialRejectedEfforts = initialRejectedEfforts,
            onPersistRejectedEffort = { rejectedEffort ->
                settings.rejectEffort(provider, model, rejectedEffort)
                settings.rejectEffort(provider, model, "effort")
            },
        )
    }

    private suspend fun translateAndSaveSingleBlock(
        chunkId: Long,
        blockInChunkIndex: Int,
        preResolvedContext: ResolvedRetranslationContext? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val chunk = dao.chunkById(chunkId) ?: error("Bloco não encontrado (chunk $chunkId)")
        val count = maxOf(1, chunk.blockCount)
        if (blockInChunkIndex !in 0 until count) return@withContext false
        val initialBlockText = EpubExporter.decodeChunkBlocks(chunk.translatedText, count)
            ?.getOrNull(blockInChunkIndex)
            ?.trim()
            ?: ""

        val ctx = preResolvedContext ?: resolveRetranslationContext(chunk.jobId)
        val sourceBlocks = EpubExporter.decodeChunkBlocks(chunk.sourceText, chunk.blockCount)
        val originalBlock = sourceBlocks?.getOrNull(blockInChunkIndex) ?: chunk.sourceText

        val matched = ctx.glossaryIndex.matchTerms(originalBlock)
        val systemPrompt = Prompt.systemPrompt(
            glossary = matched,
            styleNotes = ctx.job.styleNotesSnapshot,
            customInstructions = ctx.job.customInstructionsSnapshot,
        )

        val textToSend = "⟦1⟧\n$originalBlock"
        val replyText = translateWithEffortFallback(
            ctx = ctx,
            systemPrompt = systemPrompt,
            textToSend = textToSend,
        )

        val decodedBlock = runSuspendCatching {
            Prompt.decode(replyText, 1).first()
        }.getOrElse {
            replyText.replace(Regex("^⟦1⟧\\s*"), "").trim()
        }

        // Persist completed translation even if cancellation arrived while the provider call was finishing.
        withContext(NonCancellable) {
            withChunkWriteLock(chunkId) {
                val latestChunk = dao.chunkById(chunkId) ?: return@withChunkWriteLock false
                val latestCount = maxOf(1, latestChunk.blockCount)
                val latestBlockText = EpubExporter.decodeChunkBlocks(latestChunk.translatedText, latestCount)
                    ?.getOrNull(blockInChunkIndex)
                    ?.trim()
                    ?: ""
                if (latestBlockText != initialBlockText) {
                    return@withChunkWriteLock true
                }
                val merged = mergeEditedBlock(
                    existingTranslatedText = latestChunk.translatedText,
                    blockCount = latestChunk.blockCount,
                    blockInChunkIndex = blockInChunkIndex,
                    newBlockText = decodedBlock,
                ) ?: return@withChunkWriteLock false

                val now = System.currentTimeMillis()
                dao.saveEditedChunkAndSyncJob(
                    jobId = ctx.job.id,
                    chunkId = chunkId,
                    translatedText = merged.encodedText,
                    updatedAt = now,
                    markCompleted = merged.allBlocksTranslated,
                )
                true
            }
        }
    }

    private suspend fun translateAndSaveChunkBlocks(
        chunkId: Long,
        blockIndices: List<Int>,
        preResolvedContext: ResolvedRetranslationContext? = null,
    ): BatchChunkRetranslationResult = withContext(Dispatchers.IO) {
        val ctx = preResolvedContext ?: resolveRetranslationContext()
        translateAndSaveChunkBlocksCore(
            chunkId = chunkId,
            blockIndices = blockIndices,
            ctx = ctx,
            loadChunk = dao::chunkById,
            saveChunk = { jobId, id, translatedText, updatedAt, markCompleted ->
                dao.saveEditedChunkAndSyncJob(
                    jobId = jobId,
                    chunkId = id,
                    translatedText = translatedText,
                    updatedAt = updatedAt,
                    markCompleted = markCompleted,
                )
            },
            withChunkWriteLock = { id, action -> withChunkWriteLock(id, action) },
            isBlockManuallyEdited = { id, idx ->
                batchRunner.isBlockManuallyEdited(ReviewBlockKey(id, idx))
            },
        )
    }

    fun retranslateBlock(chunkId: Long, blockInChunkIndex: Int) {
        if (actionState.value.batchRetranslate.isRunning || actionState.value.isExporting) return
        val blockKey = "$chunkId:$blockInChunkIndex"
        viewModelScope.launch {
            actionState.update { it.copy(retranslatingBlockKey = blockKey) }
            runSuspendCatching {
                val updated = translateAndSaveSingleBlock(
                    chunkId = chunkId,
                    blockInChunkIndex = blockInChunkIndex,
                )

                if (updated) {
                    actionRunner.emitBlockFeedback(
                        message = "Bloco retraduzido com sucesso!",
                        isError = false,
                        clearRetranslatingKey = true,
                    )
                } else {
                    actionState.update { it.copy(retranslatingBlockKey = null) }
                }
            }.onFailure { e ->
                val errorMessage = when (e) {
                    is ProviderError -> e.userMessage
                    else -> "Falha ao retraduzir: ${e.message ?: e.javaClass.simpleName}"
                }
                actionRunner.emitBlockFeedback(
                    message = errorMessage,
                    isError = true,
                    retryAction = ReviewBlockRetryAction.RetranslateBlock(
                        chunkId = chunkId,
                        blockInChunkIndex = blockInChunkIndex,
                    ),
                    clearRetranslatingKey = true,
                )
            }
        }
    }

    fun startBatchRetranslation(
        targets: List<ReviewBlockKey> = uiState.value.filteredBlocks.map { ReviewBlockKey(it.chunkId, it.blockInChunkIndex) },
    ) {
        var resolvedContext: ResolvedRetranslationContext? = null
        batchRunner.startByChunk(
            targets = targets,
            maxConcurrency = TranslationEngine.DEFAULT_MAX_CONCURRENCY,
            precheck = {
                resolvedContext = resolveRetranslationContext()
            },
            retranslateChunk = { chunkId, chunkBlocks ->
                translateAndSaveChunkBlocks(
                    chunkId = chunkId,
                    blockIndices = chunkBlocks.map { it.blockInChunkIndex },
                    preResolvedContext = resolvedContext,
                )
            },
        )
    }

    fun retryFailedBatchBlocks() {
        val failedTargets = actionState.value.batchRetranslate.failedBlockKeys
        if (failedTargets.isEmpty()) return
        startBatchRetranslation(failedTargets)
    }

    fun cancelBatchRetranslation() {
        batchRunner.cancel()
    }

    fun dismissBatchSummary() {
        batchRunner.dismissSummary()
    }

    fun consumeBlockFeedback(feedbackId: Long) {
        actionRunner.consumeBlockFeedback(feedbackId)
    }

    fun retryBlockFeedback(retryAction: ReviewBlockRetryAction) {
        when (retryAction) {
            is ReviewBlockRetryAction.SaveEditedBlock -> saveEditedBlock(
                chunkId = retryAction.chunkId,
                blockInChunkIndex = retryAction.blockInChunkIndex,
                newText = retryAction.newText,
            )
            is ReviewBlockRetryAction.RetranslateBlock -> retranslateBlock(
                chunkId = retryAction.chunkId,
                blockInChunkIndex = retryAction.blockInChunkIndex,
            )
        }
    }

    fun exportToUri(uri: Uri) {
        if (actionState.value.isExporting || actionState.value.batchRetranslate.isRunning) return
        val mode = actionState.value.exportMode
        viewModelScope.launch {
            val report = actionRunner.runExport(
                progressLabel = ReviewExportProgressLabels.EXPORT_EPUB,
                onError = { e -> "Falha ao salvar EPUB: ${e.message ?: e.javaClass.simpleName}" },
            ) {
                withContext(Dispatchers.IO) {
                    val book = uiState.value.book ?: error("Livro não carregado")
                    val job = uiState.value.job ?: error("Tradução não carregada")
                    val chunks = dao.chunksForJob(job.id)
                    EpubExportPipeline.withTempExport(
                        originalFile = File(book.privatePath),
                        exportsDir = ExportCacheDirs.review(app.cacheDir),
                        tempFileName = "tmp_export_${System.currentTimeMillis()}.epub",
                        chunks = chunks,
                        mode = mode,
                        onInvalidReport = { rep -> actionRunner.recordExportReport(report = rep, mode = mode) },
                    ) { tempOut, rep ->
                        app.contentResolver.openOutputStream(uri)?.use { outStream ->
                            tempOut.inputStream().use { inStream ->
                                inStream.copyTo(outStream)
                            }
                        } ?: error("Não foi possível salvar o arquivo no local escolhido")
                        rep
                    }
                }
            } ?: return@launch

            val exportedLabel = ReviewEpubExportNaming.exportedLabel(mode)
            val statusMsg = if (report.warnings.isNotEmpty()) {
                "$exportedLabel exportado com avisos: ${report.warnings.joinToString("; ")}"
            } else {
                "$exportedLabel exportado com sucesso!"
            }
            actionRunner.recordExportReport(
                report = report,
                mode = mode,
                statusMessage = statusMsg,
            )
        }
    }

    suspend fun prepareShareExport(): Pair<Uri, ExportValidationReport>? {
        val mode = actionState.value.exportMode
        val result = actionRunner.runExport(
            progressLabel = ReviewExportProgressLabels.PREPARE_SHARE,
            onError = { e -> "Falha ao preparar EPUB para compartilhar: ${e.message ?: e.javaClass.simpleName}" },
        ) {
            withContext(Dispatchers.IO) {
                val book = uiState.value.book ?: error("Livro não carregado")
                val job = uiState.value.job ?: error("Tradução não carregada")
                val chunks = dao.chunksForJob(job.id)
                val safeTitle = EpubExportPipeline.sanitizeTitle(book.title)
                val outFile = File(
                    ExportCacheDirs.review(app.cacheDir),
                    ReviewEpubExportNaming.fileName(safeTitle, mode),
                )

                val report = EpubExportPipeline.exportToFile(
                    originalFile = File(book.privatePath),
                    outputFile = outFile,
                    chunks = chunks,
                    mode = mode,
                )
                if (!report.valid) {
                    return@withContext Pair<Uri?, ExportValidationReport>(null, report)
                }
                val uri = FileProvider.getUriForFile(
                    app,
                    "${app.packageName}.fileprovider",
                    outFile,
                )
                Pair(uri, report)
            }
        } ?: return null

        val shareUri = result.first
        val report = result.second
        if (shareUri == null || !report.valid) {
            actionRunner.recordExportReport(
                report = report,
                mode = mode,
                errorMessage = "EPUB não aprovado na validação: ${report.issues.joinToString("; ")}",
            )
            return null
        }

        val statusMsg = if (report.warnings.isNotEmpty()) {
            "EPUB pronto para compartilhar (avisos: ${report.warnings.joinToString("; ")})"
        } else {
            "EPUB gerado e pronto para compartilhamento!"
        }
        actionRunner.recordExportReport(
            report = report,
            mode = mode,
            statusMessage = statusMsg,
        )
        return Pair(shareUri, report)
    }

    fun exportBookAsDocx(uri: Uri) {
        if (actionState.value.isExporting || actionState.value.batchRetranslate.isRunning) return
        viewModelScope.launch {
            val completed = actionRunner.runExport(
                progressLabel = ReviewExportProgressLabels.EXPORT_DOCX,
                onError = { e -> "Falha ao salvar DOCX: ${e.message ?: e.javaClass.simpleName}" },
            ) {
                withContext(Dispatchers.IO) {
                    val (fullText, bookTitle) = getFullBookTextAndTitle()
                    val docxBytes = TextExporter.toDocx(fullText, bookTitle)
                    app.contentResolver.openOutputStream(uri)?.use { outStream ->
                        outStream.write(docxBytes)
                    } ?: error("Não foi possível salvar o arquivo DOCX no local escolhido")
                }
                true
            } ?: return@launch

            if (completed) {
                actionState.update {
                    it.copy(
                        statusMessage = "Livro exportado em DOCX com sucesso!",
                    )
                }
            }
        }
    }

    fun exportBookAsPdf(uri: Uri) {
        if (actionState.value.isExporting || actionState.value.batchRetranslate.isRunning) return
        viewModelScope.launch {
            val completed = actionRunner.runExport(
                progressLabel = ReviewExportProgressLabels.EXPORT_PDF,
                onError = { e -> "Falha ao salvar PDF: ${e.message ?: e.javaClass.simpleName}" },
            ) {
                withContext(Dispatchers.IO) {
                    val (fullText, bookTitle) = getFullBookTextAndTitle()
                    app.contentResolver.openOutputStream(uri)?.use { outStream ->
                        PdfExporter.writeTo(fullText, outStream, bookTitle)
                    } ?: error("Não foi possível salvar o arquivo PDF no local escolhido")
                }
                true
            } ?: return@launch

            if (completed) {
                actionState.update {
                    it.copy(
                        statusMessage = "Livro exportado em PDF com sucesso!",
                    )
                }
            }
        }
    }

    fun uploadToDrive(format: String = "EPUB") {
        if (actionState.value.isExporting || actionState.value.batchRetranslate.isRunning) return
        val mode = actionState.value.exportMode

        driveUploadController.uploadToDrive(format) { driveSettings ->
            val book = uiState.value.book ?: error("Livro não carregado")
            val job = uiState.value.job ?: error("Tradução não carregada")
            val safeTitle = EpubExportPipeline.sanitizeTitle(book.title)

            when (format.uppercase()) {
                "EPUB" -> {
                    val chunks = dao.chunksForJob(job.id)
                    EpubExportPipeline.withTempExport(
                        originalFile = File(book.privatePath),
                        exportsDir = ExportCacheDirs.review(app.cacheDir),
                        tempFileName = "tmp_drive_${System.currentTimeMillis()}.epub",
                        chunks = chunks,
                        mode = mode,
                    ) { tempOut, _ ->
                        val fileName = ReviewEpubExportNaming.fileName(safeTitle, mode)
                        driveSettings.uploadToConfiguredFolder(fileName, "application/epub+zip", tempOut)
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
                    val exportsDir = ExportCacheDirs.review(app.cacheDir).apply { mkdirs() }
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
    }

    private suspend fun getFullBookTextAndTitle(): Pair<String, String?> {
        val book = uiState.value.book ?: error("Livro não carregado")
        val blocks = uiState.value.blocks
        val fullText = if (blocks.isNotEmpty()) {
            buildFullBookText(blocks)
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
