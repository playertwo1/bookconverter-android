package io.github.playertwo1.bookconverter.ui.review

import android.app.Application
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.core.epub.BookTextAssembler
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.epub.ExportValidationReport
import io.github.playertwo1.bookconverter.core.epub.HtmlTextReplacer
import io.github.playertwo1.bookconverter.core.epub.PatternValidationResult
import io.github.playertwo1.bookconverter.core.epub.TextReplaceOptions
import io.github.playertwo1.bookconverter.core.epub.TocEntry
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.fetchModels
import io.github.playertwo1.bookconverter.core.provider.resolveSavedOrFallbackModel
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.TextExporter
import io.github.playertwo1.bookconverter.core.translate.TranslationPromptAssembler
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BulkChunkUpdate
import io.github.playertwo1.bookconverter.data.ChunkReplaceSnapshot
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.DriveNotConnectedException
import io.github.playertwo1.bookconverter.data.DriveUploadGateway
import io.github.playertwo1.bookconverter.data.EpubExportPipeline
import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import io.github.playertwo1.bookconverter.data.GoogleDriveSettings
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.LoadedTranslationJobContext
import io.github.playertwo1.bookconverter.data.PdfExporter
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.TranslationCacheContext
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.TranslationJobContextLoader
import io.github.playertwo1.bookconverter.data.asUploadGateway
import io.github.playertwo1.bookconverter.data.shortLabel
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import io.github.playertwo1.bookconverter.ui.translate.Models
import io.github.playertwo1.bookconverter.ui.translate.ProviderModelLoader
import io.github.playertwo1.bookconverter.ui.translate.availableProviders
import io.github.playertwo1.bookconverter.ui.translate.resolveListedModel
import io.github.playertwo1.bookconverter.ui.translate.translationEffortLabel
import io.github.playertwo1.bookconverter.worker.TranslationRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
    val errorMessage: String? = null,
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

    data object UndoFindAndReplace : ReviewBlockRetryAction
}

enum class FindReplaceScope {
    CURRENT_CHAPTER,
    ALL_BOOK,
}

data class FindReplacePreviewItem(
    val chunkId: Long,
    val blockInChunkIndex: Int,
    val globalIndex: Int,
    val spineIndex: Int,
    val matchCount: Int,
    val beforeSnippet: String,
    val afterSnippet: String,
    val updatedHtml: String,
)

data class FindReplaceState(
    val isOpen: Boolean = false,
    val findQuery: String = "",
    val replaceText: String = "",
    val useRegex: Boolean = false,
    val matchCase: Boolean = false,
    val wholeWord: Boolean = false,
    val scope: FindReplaceScope = FindReplaceScope.ALL_BOOK,
    val patternError: String? = null,
    val totalMatches: Int = 0,
    val affectedBlockCount: Int = 0,
    val previewItems: List<FindReplacePreviewItem> = emptyList(),
    val isApplying: Boolean = false,
    val canUndoLastApply: Boolean = false,
    val lastUndoSummary: String? = null,
)

internal data class ChunkUndoSnapshot(
    val chunkId: Long,
    val previousTranslatedText: String?,
    val previousStatus: String,
)

internal data class FindReplaceUndoCheckpoint(
    val jobId: Long,
    val summary: String,
    val snapshots: List<ChunkUndoSnapshot>,
)

internal data class FindReplacePreviewResult(
    val patternError: String? = null,
    val totalMatches: Int = 0,
    val affectedBlockCount: Int = 0,
    val previewItems: List<FindReplacePreviewItem> = emptyList(),
    val matchedBlocks: List<ReviewBlockItem> = emptyList(),
)

internal const val FIND_REPLACE_MAX_PREVIEW_ITEMS = 30

internal fun normalizeFindReplaceScope(
    scope: FindReplaceScope,
    selectedSpineIndex: Int?,
): FindReplaceScope = if (scope == FindReplaceScope.CURRENT_CHAPTER && selectedSpineIndex == null) {
    FindReplaceScope.ALL_BOOK
} else {
    scope
}

internal fun computeFindReplacePreview(
    blocks: List<ReviewBlockItem>,
    findQuery: String,
    replaceText: String,
    options: TextReplaceOptions,
    scope: FindReplaceScope,
    selectedSpineIndex: Int?,
    maxPreviewItems: Int = Int.MAX_VALUE,
    includeUpdatedHtml: Boolean = maxPreviewItems == Int.MAX_VALUE,
    checkCancelled: () -> Unit = {},
): FindReplacePreviewResult = when (val compiled = HtmlTextReplacer.compilePattern(findQuery, options)) {
    PatternValidationResult.Empty -> FindReplacePreviewResult()
    is PatternValidationResult.Invalid -> FindReplacePreviewResult(patternError = compiled.errorMessage)
    is PatternValidationResult.Valid -> {
        val previewItems = mutableListOf<FindReplacePreviewItem>()
        val matchedBlocks = mutableListOf<ReviewBlockItem>()
        var totalMatches = 0
        var affectedBlockCount = 0
        for (block in blocks) {
            checkCancelled()
            if (scope == FindReplaceScope.CURRENT_CHAPTER && selectedSpineIndex != null && block.spineIndex != selectedSpineIndex) {
                continue
            }
            val translated = block.translatedText?.takeIf { it.isNotBlank() } ?: continue
            val capturePreview = previewItems.size < maxPreviewItems
            val replaced = HtmlTextReplacer.replaceInHtml(
                html = translated,
                regex = compiled.regex,
                replacement = replaceText,
                useRegexReplacement = options.useRegex,
                includeUpdatedHtml = includeUpdatedHtml && capturePreview,
            )
            if (replaced.matchCount > 0) {
                totalMatches += replaced.matchCount
                affectedBlockCount++
                matchedBlocks.add(block)
                if (capturePreview) {
                    previewItems.add(
                        FindReplacePreviewItem(
                            chunkId = block.chunkId,
                            blockInChunkIndex = block.blockInChunkIndex,
                            globalIndex = block.globalIndex,
                            spineIndex = block.spineIndex,
                            matchCount = replaced.matchCount,
                            beforeSnippet = replaced.beforePlainText,
                            afterSnippet = replaced.afterPlainText,
                            updatedHtml = replaced.updatedHtml,
                        ),
                    )
                }
            }
        }
        FindReplacePreviewResult(
            patternError = null,
            totalMatches = totalMatches,
            affectedBlockCount = affectedBlockCount,
            previewItems = previewItems,
            matchedBlocks = matchedBlocks,
        )
    }
}

internal fun recomputeFindReplaceState(
    state: FindReplaceState,
    blocks: List<ReviewBlockItem>,
    selectedSpineIndex: Int?,
    maxPreviewItems: Int = Int.MAX_VALUE,
    includeUpdatedHtml: Boolean = maxPreviewItems == Int.MAX_VALUE,
    checkCancelled: () -> Unit = {},
): FindReplaceState {
    val effectiveScope = normalizeFindReplaceScope(state.scope, selectedSpineIndex)
    val preview = computeFindReplacePreview(
        blocks = blocks,
        findQuery = state.findQuery,
        replaceText = state.replaceText,
        options = TextReplaceOptions(
            useRegex = state.useRegex,
            matchCase = state.matchCase,
            wholeWord = state.wholeWord,
        ),
        scope = effectiveScope,
        selectedSpineIndex = selectedSpineIndex,
        maxPreviewItems = maxPreviewItems,
        includeUpdatedHtml = includeUpdatedHtml,
        checkCancelled = checkCancelled,
    )
    return state.copy(
        scope = effectiveScope,
        patternError = preview.patternError,
        totalMatches = preview.totalMatches,
        affectedBlockCount = preview.affectedBlockCount,
        previewItems = preview.previewItems,
    )
}

internal class ReviewFindReplaceController(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ReviewActionState>,
    private val currentJobId: () -> Long?,
    private val emitFeedback: (
        message: String,
        isError: Boolean,
        retryAction: ReviewBlockRetryAction?,
    ) -> Unit,
    private val debounceMs: Long = REVIEW_SEARCH_DEBOUNCE_MS,
    private val previewDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onPreviewEvaluated: () -> Unit = {},
    private val onPreviewBlockVisited: () -> Unit = {},
) {
    private data class PreviewMatchCacheKey(
        val findQuery: String,
        val useRegex: Boolean,
        val matchCase: Boolean,
        val wholeWord: Boolean,
        val scope: FindReplaceScope,
        val selectedSpineIndex: Int?,
    )

    private class PreviewMatchCacheEntry(
        val blocks: List<ReviewBlockItem>,
        val key: PreviewMatchCacheKey,
        val matchedBlocks: List<ReviewBlockItem>,
    )

    @Volatile
    internal var lastUndoCheckpoint: FindReplaceUndoCheckpoint? = null
        private set

    @Volatile
    private var cachedPreviewMatches: PreviewMatchCacheEntry? = null

    private var previewJob: Job? = null
    private var activeOperationJob: Job? = null
    private val runGeneration = AtomicLong(0L)
    private val previewGeneration = AtomicLong(0L)

    private fun buildCacheKey(
        findReplace: FindReplaceState,
        selectedSpineIndex: Int?,
    ): PreviewMatchCacheKey = PreviewMatchCacheKey(
        findQuery = findReplace.findQuery,
        useRegex = findReplace.useRegex,
        matchCase = findReplace.matchCase,
        wholeWord = findReplace.wholeWord,
        scope = normalizeFindReplaceScope(findReplace.scope, selectedSpineIndex),
        selectedSpineIndex = selectedSpineIndex,
    )

    private fun resolveApplyCandidateBlocks(
        snapshotFindReplace: FindReplaceState,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
    ): List<ReviewBlockItem> {
        val cached = cachedPreviewMatches ?: return blocks
        val key = buildCacheKey(snapshotFindReplace, selectedSpineIndex)
        return if (cached.blocks === blocks && cached.key == key) {
            cached.matchedBlocks
        } else {
            blocks
        }
    }

    private fun isStillCurrent(generation: Long, expectedJobId: Long): Boolean = runGeneration.get() == generation && currentJobId() == expectedJobId

    private inline fun updateStateIfCurrent(
        generation: Long,
        expectedJobId: Long,
        transform: (ReviewActionState) -> ReviewActionState,
    ) {
        state.update { current ->
            if (!isStillCurrent(generation, expectedJobId)) current else transform(current)
        }
    }

    private fun cancelPendingPreview() {
        previewGeneration.incrementAndGet()
        previewJob?.cancel()
        previewJob = null
    }

    private fun FindReplaceState.clearedPreview(): FindReplaceState = copy(
        patternError = null,
        totalMatches = 0,
        affectedBlockCount = 0,
        previewItems = emptyList(),
    )

    private fun schedulePreview(
        snapshotState: FindReplaceState,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
        debounce: Boolean,
    ) {
        previewJob?.cancel()
        val generation = runGeneration.get()
        val myPreviewGeneration = previewGeneration.incrementAndGet()

        if (snapshotState.findQuery.isEmpty()) {
            cachedPreviewMatches = null
            previewJob = null
            return
        }

        previewJob = scope.launch(previewDispatcher) {
            if (debounce && debounceMs > 0L) {
                delay(debounceMs)
            }
            val context = currentCoroutineContext()
            context.ensureActive()
            if (runGeneration.get() != generation || previewGeneration.get() != myPreviewGeneration) {
                return@launch
            }
            onPreviewEvaluated()
            val effectiveScope = normalizeFindReplaceScope(snapshotState.scope, selectedSpineIndex)
            val preview = computeFindReplacePreview(
                blocks = blocks,
                findQuery = snapshotState.findQuery,
                replaceText = snapshotState.replaceText,
                options = TextReplaceOptions(
                    useRegex = snapshotState.useRegex,
                    matchCase = snapshotState.matchCase,
                    wholeWord = snapshotState.wholeWord,
                ),
                scope = effectiveScope,
                selectedSpineIndex = selectedSpineIndex,
                maxPreviewItems = FIND_REPLACE_MAX_PREVIEW_ITEMS,
                includeUpdatedHtml = false,
                checkCancelled = {
                    context.ensureActive()
                    onPreviewBlockVisited()
                },
            )
            context.ensureActive()
            state.update { current ->
                if (runGeneration.get() != generation ||
                    previewGeneration.get() != myPreviewGeneration ||
                    current.findReplace.isApplying
                ) {
                    current
                } else {
                    cachedPreviewMatches = if (preview.patternError == null) {
                        PreviewMatchCacheEntry(
                            blocks = blocks,
                            key = buildCacheKey(snapshotState, selectedSpineIndex),
                            matchedBlocks = preview.matchedBlocks,
                        )
                    } else {
                        null
                    }
                    current.copy(
                        findReplace = current.findReplace.copy(
                            scope = effectiveScope,
                            patternError = preview.patternError,
                            totalMatches = preview.totalMatches,
                            affectedBlockCount = preview.affectedBlockCount,
                            previewItems = preview.previewItems,
                        ),
                    )
                }
            }
        }
    }

    fun open(
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
        fallbackSearchQuery: String,
    ) {
        val defaultScope = if (selectedSpineIndex != null) {
            FindReplaceScope.CURRENT_CHAPTER
        } else {
            FindReplaceScope.ALL_BOOK
        }
        lateinit var updatedFindReplace: FindReplaceState
        state.update { current ->
            val seededQuery = current.findReplace.findQuery.ifEmpty { fallbackSearchQuery }
            val next = current.findReplace.copy(
                isOpen = true,
                findQuery = seededQuery,
                scope = defaultScope,
            ).let { if (seededQuery.isEmpty()) it.clearedPreview() else it }
            updatedFindReplace = next
            current.copy(findReplace = next)
        }
        schedulePreview(
            snapshotState = updatedFindReplace,
            blocks = blocks,
            selectedSpineIndex = selectedSpineIndex,
            debounce = false,
        )
    }

    fun dismiss() {
        if (state.value.findReplace.isApplying) return
        cancelPendingPreview()
        state.update { it.copy(findReplace = it.findReplace.copy(isOpen = false)) }
    }

    fun updateFindQuery(
        query: String,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
    ) {
        updateOptions(
            blocks = blocks,
            selectedSpineIndex = selectedSpineIndex,
            debounce = true,
        ) { it.copy(findQuery = query) }
    }

    fun updateReplaceText(
        text: String,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
    ) {
        updateOptions(
            blocks = blocks,
            selectedSpineIndex = selectedSpineIndex,
            debounce = true,
        ) { it.copy(replaceText = text) }
    }

    fun setUseRegex(
        enabled: Boolean,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
    ) {
        updateOptions(
            blocks = blocks,
            selectedSpineIndex = selectedSpineIndex,
            debounce = false,
        ) { it.copy(useRegex = enabled) }
    }

    fun setMatchCase(
        enabled: Boolean,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
    ) {
        updateOptions(
            blocks = blocks,
            selectedSpineIndex = selectedSpineIndex,
            debounce = false,
        ) { it.copy(matchCase = enabled) }
    }

    fun setWholeWord(
        enabled: Boolean,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
    ) {
        updateOptions(
            blocks = blocks,
            selectedSpineIndex = selectedSpineIndex,
            debounce = false,
        ) { it.copy(wholeWord = enabled) }
    }

    fun setScope(
        scopeOption: FindReplaceScope,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
    ) {
        val effectiveScope = if (scopeOption == FindReplaceScope.CURRENT_CHAPTER && selectedSpineIndex == null) {
            FindReplaceScope.ALL_BOOK
        } else {
            scopeOption
        }
        updateOptions(
            blocks = blocks,
            selectedSpineIndex = selectedSpineIndex,
            debounce = false,
        ) { it.copy(scope = effectiveScope) }
    }

    private fun updateOptions(
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
        debounce: Boolean,
        transform: (FindReplaceState) -> FindReplaceState,
    ) {
        if (state.value.findReplace.isApplying) return
        lateinit var updatedFindReplace: FindReplaceState
        state.update { current ->
            val transformed = transform(current.findReplace)
            val normalizedScope = if (transformed.scope == FindReplaceScope.CURRENT_CHAPTER && selectedSpineIndex == null) {
                FindReplaceScope.ALL_BOOK
            } else {
                transformed.scope
            }
            val next = transformed.copy(scope = normalizedScope)
                .let { if (it.findQuery.isEmpty()) it.clearedPreview() else it }
            updatedFindReplace = next
            current.copy(findReplace = next)
        }
        schedulePreview(
            snapshotState = updatedFindReplace,
            blocks = blocks,
            selectedSpineIndex = selectedSpineIndex,
            debounce = debounce,
        )
    }

    fun apply(
        targetJobId: Long,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
        loadChunksById: suspend (jobId: Long, chunkIds: Set<Long>) -> Map<Long, ChunkReplaceSnapshot>,
        persistUpdates: suspend (jobId: Long, updates: List<BulkChunkUpdate>, updatedAt: Long) -> Unit,
    ): Boolean {
        if (activeOperationJob?.isActive == true) {
            return false
        }
        val activeJobId = currentJobId()
        if (activeJobId != null && activeJobId != targetJobId) {
            return false
        }

        var acquired = false
        lateinit var snapshotFindReplace: FindReplaceState
        state.update { current ->
            if (current.isBusy) {
                acquired = false
                current
            } else {
                acquired = true
                snapshotFindReplace = current.findReplace
                current.copy(findReplace = current.findReplace.copy(isApplying = true))
            }
        }
        if (!acquired) return false

        cancelPendingPreview()
        val generation = runGeneration.get()

        activeOperationJob = scope.launch {
            try {
                runSuspendCatching {
                    executeApply(
                        generation = generation,
                        targetJobId = targetJobId,
                        snapshotFindReplace = snapshotFindReplace,
                        blocks = blocks,
                        selectedSpineIndex = selectedSpineIndex,
                        loadChunksById = loadChunksById,
                        persistUpdates = persistUpdates,
                    )
                }.onFailure { e ->
                    if (!isStillCurrent(generation, targetJobId)) return@onFailure
                    updateStateIfCurrent(generation, targetJobId) {
                        it.copy(findReplace = it.findReplace.copy(isApplying = false))
                    }
                    if (isStillCurrent(generation, targetJobId)) {
                        emitFeedback(
                            "Falha ao aplicar substituição: ${e.message ?: e.javaClass.simpleName}",
                            true,
                            null,
                        )
                    }
                }
            } finally {
                updateStateIfCurrent(generation, targetJobId) {
                    if (it.findReplace.isApplying) {
                        it.copy(findReplace = it.findReplace.copy(isApplying = false))
                    } else {
                        it
                    }
                }
            }
        }
        return true
    }

    private suspend fun executeApply(
        generation: Long,
        targetJobId: Long,
        snapshotFindReplace: FindReplaceState,
        blocks: List<ReviewBlockItem>,
        selectedSpineIndex: Int?,
        loadChunksById: suspend (jobId: Long, chunkIds: Set<Long>) -> Map<Long, ChunkReplaceSnapshot>,
        persistUpdates: suspend (jobId: Long, updates: List<BulkChunkUpdate>, updatedAt: Long) -> Unit,
    ) {
        val candidateBlocks = resolveApplyCandidateBlocks(snapshotFindReplace, blocks, selectedSpineIndex)
        val freshState = withContext(previewDispatcher) {
            val context = currentCoroutineContext()
            recomputeFindReplaceState(
                state = snapshotFindReplace,
                blocks = candidateBlocks,
                selectedSpineIndex = selectedSpineIndex,
                checkCancelled = {
                    context.ensureActive()
                    onPreviewBlockVisited()
                },
            )
        }
        if (!isStillCurrent(generation, targetJobId)) return
        if (freshState.patternError != null || freshState.previewItems.isEmpty()) {
            updateStateIfCurrent(generation, targetJobId) {
                it.copy(
                    findReplace = freshState.copy(
                        isApplying = false,
                        previewItems = freshState.previewItems.take(FIND_REPLACE_MAX_PREVIEW_ITEMS),
                    ),
                )
            }
            return
        }

        updateStateIfCurrent(generation, targetJobId) {
            it.copy(
                findReplace = freshState.copy(
                    isApplying = true,
                    previewItems = freshState.previewItems.take(FIND_REPLACE_MAX_PREVIEW_ITEMS),
                ),
            )
        }

        val affectedChunkIds = freshState.previewItems.mapTo(LinkedHashSet()) { it.chunkId }
        val (updates, snapshots) = withContext(ioDispatcher) {
            val chunksById = loadChunksById(targetJobId, affectedChunkIds)
            buildBulkChunkUpdatesForReplace(chunksById, freshState.previewItems)
        }
        if (!isStillCurrent(generation, targetJobId)) return
        if (updates.isEmpty()) {
            updateStateIfCurrent(generation, targetJobId) {
                it.copy(findReplace = it.findReplace.copy(isApplying = false, isOpen = false))
            }
        } else {
            val now = System.currentTimeMillis()
            withContext(ioDispatcher) {
                persistUpdates(targetJobId, updates, now)
            }
            if (isStillCurrent(generation, targetJobId)) {
                commitApplySuccess(
                    generation = generation,
                    targetJobId = targetJobId,
                    freshState = freshState,
                    snapshots = snapshots,
                )
            }
        }
    }

    private fun commitApplySuccess(
        generation: Long,
        targetJobId: Long,
        freshState: FindReplaceState,
        snapshots: List<ChunkUndoSnapshot>,
    ) {
        cachedPreviewMatches = null
        val summary = "${freshState.totalMatches} ocorrência(s) substituída(s) em ${freshState.affectedBlockCount} bloco(s)."
        lastUndoCheckpoint = FindReplaceUndoCheckpoint(
            jobId = targetJobId,
            summary = summary,
            snapshots = snapshots,
        )
        if (isStillCurrent(generation, targetJobId)) {
            emitFeedback(
                summary,
                false,
                ReviewBlockRetryAction.UndoFindAndReplace,
            )
        }
        updateStateIfCurrent(generation, targetJobId) {
            it.copy(
                findReplace = it.findReplace.copy(
                    isOpen = false,
                    isApplying = false,
                    totalMatches = 0,
                    affectedBlockCount = 0,
                    previewItems = emptyList(),
                    canUndoLastApply = true,
                    lastUndoSummary = summary,
                ),
            )
        }
    }

    fun undo(
        currentUiJobId: Long?,
        persistRestore: suspend (jobId: Long, updates: List<BulkChunkUpdate>, updatedAt: Long) -> Unit,
    ): Boolean {
        if (activeOperationJob?.isActive == true) {
            return false
        }
        val checkpoint = lastUndoCheckpoint ?: return false
        if (currentUiJobId != null && currentUiJobId != checkpoint.jobId) return false
        val activeJobId = currentJobId()
        if (activeJobId != null && activeJobId != checkpoint.jobId) return false

        var acquired = false
        state.update { current ->
            if (current.isBusy) {
                acquired = false
                current
            } else {
                acquired = true
                current.copy(findReplace = current.findReplace.copy(isApplying = true))
            }
        }
        if (!acquired) return false

        cancelPendingPreview()
        val generation = runGeneration.get()
        val expectedJobId = checkpoint.jobId

        activeOperationJob = scope.launch {
            try {
                runSuspendCatching {
                    val now = System.currentTimeMillis()
                    val restoreUpdates = checkpoint.snapshots.map { snap ->
                        BulkChunkUpdate(
                            chunkId = snap.chunkId,
                            translatedText = snap.previousTranslatedText,
                            status = snap.previousStatus,
                        )
                    }
                    withContext(ioDispatcher) {
                        persistRestore(expectedJobId, restoreUpdates, now)
                    }
                    if (!isStillCurrent(generation, expectedJobId)) return@runSuspendCatching

                    lastUndoCheckpoint = null
                    updateStateIfCurrent(generation, expectedJobId) {
                        it.copy(
                            findReplace = it.findReplace.copy(
                                isApplying = false,
                                canUndoLastApply = false,
                                lastUndoSummary = null,
                            ),
                        )
                    }
                    if (isStillCurrent(generation, expectedJobId)) {
                        emitFeedback(
                            "Substituição desfeita (${restoreUpdates.size} grupo(s) restaurado(s)).",
                            false,
                            null,
                        )
                    }
                }.onFailure { e ->
                    if (!isStillCurrent(generation, expectedJobId)) return@onFailure
                    updateStateIfCurrent(generation, expectedJobId) {
                        it.copy(findReplace = it.findReplace.copy(isApplying = false))
                    }
                    if (isStillCurrent(generation, expectedJobId)) {
                        emitFeedback(
                            "Falha ao desfazer substituição: ${e.message ?: e.javaClass.simpleName}",
                            true,
                            null,
                        )
                    }
                }
            } finally {
                updateStateIfCurrent(generation, expectedJobId) {
                    if (it.findReplace.isApplying) {
                        it.copy(findReplace = it.findReplace.copy(isApplying = false))
                    } else {
                        it
                    }
                }
            }
        }
        return true
    }

    fun invalidateUndoCheckpoint(expectedJobId: Long? = null) {
        val checkpoint = lastUndoCheckpoint
        if (expectedJobId != null && checkpoint != null && checkpoint.jobId != expectedJobId) {
            return
        }
        lastUndoCheckpoint = null
        state.update { current ->
            val clearUndoFeedback = current.blockFeedback?.retryAction == ReviewBlockRetryAction.UndoFindAndReplace
            val nextFindReplace = if (current.findReplace.canUndoLastApply || current.findReplace.lastUndoSummary != null) {
                current.findReplace.copy(
                    canUndoLastApply = false,
                    lastUndoSummary = null,
                )
            } else {
                current.findReplace
            }
            if (nextFindReplace === current.findReplace && !clearUndoFeedback) {
                current
            } else {
                current.copy(
                    findReplace = nextFindReplace,
                    blockFeedback = if (clearUndoFeedback) null else current.blockFeedback,
                )
            }
        }
    }

    fun reset() {
        runGeneration.incrementAndGet()
        previewGeneration.incrementAndGet()
        previewJob?.cancel()
        previewJob = null
        activeOperationJob?.cancel()
        activeOperationJob = null
        lastUndoCheckpoint = null
        cachedPreviewMatches = null
        state.update { it.copy(findReplace = FindReplaceState()) }
    }
}

internal fun buildBulkChunkUpdatesForReplace(
    chunksById: Map<Long, ChunkReplaceSnapshot>,
    previewItems: List<FindReplacePreviewItem>,
): Pair<List<BulkChunkUpdate>, List<ChunkUndoSnapshot>> {
    if (previewItems.isEmpty()) return Pair(emptyList(), emptyList())

    val grouped = previewItems.groupBy { it.chunkId }
    val updates = mutableListOf<BulkChunkUpdate>()
    val snapshots = mutableListOf<ChunkUndoSnapshot>()

    for ((chunkId, items) in grouped) {
        val chunk = chunksById[chunkId] ?: continue
        val count = maxOf(1, chunk.blockCount)
        val existingBlocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, count)
        val replacementsByIndex = items.associateBy { it.blockInChunkIndex }
        val updatedBlocks = (0 until count).map { idx ->
            val replacement = replacementsByIndex[idx]
            if (replacement != null) {
                replacement.updatedHtml.trim()
            } else {
                existingBlocks?.getOrNull(idx)?.trim() ?: ""
            }
        }
        val allTranslated = updatedBlocks.all { it.isNotBlank() }
        val encoded = if (updatedBlocks.any { it.isNotBlank() }) {
            EpubExporter.encodeEditedBlocks(updatedBlocks)
        } else {
            null
        }
        if (encoded == chunk.translatedText) continue

        snapshots.add(
            ChunkUndoSnapshot(
                chunkId = chunkId,
                previousTranslatedText = chunk.translatedText,
                previousStatus = chunk.status,
            ),
        )
        updates.add(
            BulkChunkUpdate(
                chunkId = chunkId,
                translatedText = encoded,
                status = if (allTranslated) ChunkStatus.COMPLETED else chunk.status,
            ),
        )
    }

    return Pair(updates, snapshots)
}

data class ReviewBlockFeedback(
    val id: Long,
    val message: String,
    val isError: Boolean,
    val retryAction: ReviewBlockRetryAction? = null,
)

data class ReviewRetranslationEngineState(
    val availableProviders: List<Provider> = emptyList(),
    val overrideProvider: Provider? = null,
    val overrideModel: String? = null,
    val overrideEffort: String? = null,
    val hasOverrideEffort: Boolean = false,
    val models: Models = Models.Idle,
    val rejectedEfforts: Set<String> = emptySet(),
    val activeProvider: Provider? = null,
    val activeModel: String? = null,
    val activeEffort: String? = null,
    val isOverridden: Boolean = false,
    val pendingConsentProvider: Provider? = null,
) {
    fun compactLabel(): String {
        val provider = activeProvider ?: return "Motor: configurar"
        val model = activeModel?.takeIf { it.isNotBlank() } ?: "modelo"
        val effortSuffix = activeEffort?.let { " · ${translationEffortLabel(it)}" }.orEmpty()
        return "${provider.shortLabel} · $model$effortSuffix"
    }
}

internal data class RetranslationEngineOverrideState(
    val availableProviders: List<Provider> = emptyList(),
    val overrideProvider: Provider? = null,
    val overrideModel: String? = null,
    val overrideEffort: String? = null,
    val hasOverrideEffort: Boolean = false,
    val modelsProvider: Provider? = null,
    val models: Models = Models.Idle,
    val pendingConsentProvider: Provider? = null,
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
    val appliedSearchQuery: String? = null,
    val filter: ReviewFilter = ReviewFilter.TODOS,
    val selectedSpineIndex: Int? = null,
    val totalBlocksCount: Int = 0,
    val translatedBlocksCount: Int = 0,
    val exportMode: EpubExportMode = EpubExportMode.MONOLINGUAL,
    val bilingualStyle: BilingualStyleConfig = BilingualStyleConfig(),
    val isExporting: Boolean = false,
    val exportProgressLabel: String? = null,
    val retranslatingBlockKey: String? = null,
    val batchRetranslate: BatchRetranslateState = BatchRetranslateState(),
    val exportReport: ExportValidationReport? = null,
    val exportReportMode: EpubExportMode? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val blockFeedback: ReviewBlockFeedback? = null,
    val findReplace: FindReplaceState = FindReplaceState(),
    val isSavingEdit: Boolean = false,
    val isDriveConnected: Boolean = false,
    val retranslationEngine: ReviewRetranslationEngineState = ReviewRetranslationEngineState(),
) {
    val hasActiveFilters: Boolean
        get() = filter != ReviewFilter.TODOS || selectedSpineIndex != null || searchQuery.isNotBlank()

    val effectiveSearchQuery: String
        get() = appliedSearchQuery ?: searchQuery

    val isSearchFilterPending: Boolean
        get() = appliedSearchQuery != null && appliedSearchQuery != searchQuery

    val isBackgroundTranslationActive: Boolean
        get() = job?.status in JobStatus.RUNNABLE_STATUSES

    val isBusy: Boolean
        get() = when {
            isExporting -> true
            batchRetranslate.isRunning -> true
            retranslatingBlockKey != null -> true
            findReplace.isApplying -> true
            isSavingEdit -> true
            else -> false
        }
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
    val appliedSearchQuery: String = "",
)

internal const val REVIEW_SEARCH_DEBOUNCE_MS = 200L

internal data class RetranslationTarget(
    val provider: Provider,
    val model: String,
    val effort: String? = null,
) {
    fun matchesJob(job: TranslationJob): Boolean = provider.name == job.provider.trim() && model.trim() == job.modelId.trim()

    fun matchesProviderAndModel(other: RetranslationTarget): Boolean = provider == other.provider && model.trim() == other.model.trim()
}

/**
 * Tracks per-chunk block retranslation targets so multi-block chunks only write to
 * `TranslationCache` when every block in the chunk was produced by the same provider and model.
 */
internal class ChunkRetranslationProvenanceTracker {
    private val lock = Any()
    private val blockTargetsByChunk = HashMap<Long, MutableMap<Int, RetranslationTarget>>()

    fun clear() {
        synchronized(lock) {
            blockTargetsByChunk.clear()
        }
    }

    fun recordAndResolveCacheContext(
        jobContext: LoadedTranslationJobContext,
        chunkId: Long,
        blockCount: Int,
        blockInChunkIndex: Int,
        target: RetranslationTarget,
    ): TranslationCacheContext? {
        val count = maxOf(1, blockCount)
        if (blockInChunkIndex !in 0 until count) return null
        val isUniform = synchronized(lock) {
            val perBlock = blockTargetsByChunk.getOrPut(chunkId) { HashMap(count) }
            perBlock[blockInChunkIndex] = target
            if (target.matchesJob(jobContext.job)) {
                // Blocks not recorded in this session originate from the job's provider/model.
                perBlock.entries.all { (idx, recorded) -> idx !in 0 until count || recorded.matchesProviderAndModel(target) }
            } else {
                // Fallback/override provider/model: only cache when all blocks in the chunk use this target.
                (0 until count).all { idx -> perBlock[idx]?.matchesProviderAndModel(target) == true }
            }
        }
        if (!isUniform) return null
        return jobContext.toCacheContext(
            provider = target.provider.name,
            modelId = target.model,
        )
    }
}

internal data class ResolvedRetranslationContext(
    val jobContext: LoadedTranslationJobContext,
    val target: RetranslationTarget,
    val client: ProviderClient,
    val promptAssembler: TranslationPromptAssembler,
    val hasExplicitEffort: Boolean = false,
    val precedingContextByChunkId: Map<Long, String?> = emptyMap(),
) {
    val job: TranslationJob get() = jobContext.job
    val provider: Provider get() = target.provider
    val model: String get() = target.model
}

internal suspend fun executeSingleBlockRetranslation(
    chunkId: Long,
    blockInChunkIndex: Int,
    ctx: ResolvedRetranslationContext,
    provenanceTracker: ChunkRetranslationProvenanceTracker = ChunkRetranslationProvenanceTracker(),
    loadChunk: suspend (Long) -> TranslationChunk?,
    rejectedEffortsFor: (Provider, String) -> Set<String>,
    onRejectEffort: (Provider, String, String) -> Unit,
    saveEditedChunk: suspend (
        jobId: Long,
        chunkId: Long,
        translatedText: String?,
        updatedAt: Long,
        markCompleted: Boolean,
        cacheContext: TranslationCacheContext?,
    ) -> Unit,
    nowProvider: () -> Long = System::currentTimeMillis,
): Boolean {
    val chunk = loadChunk(chunkId) ?: error("Bloco não encontrado (chunk $chunkId)")
    val count = maxOf(1, chunk.blockCount)
    if (blockInChunkIndex !in 0 until count) return false
    if (!isChunkOwnedByJob(chunk.jobId, ctx.job.id)) return false

    val sourceBlocks = EpubExporter.decodeChunkBlocks(chunk.sourceText, chunk.blockCount)
    val originalBlock = sourceBlocks?.getOrNull(blockInChunkIndex) ?: chunk.sourceText
    val textToSend = "⟦1⟧\n$originalBlock"
    val precedingContext = ctx.precedingContextByChunkId[chunkId]
    val systemPrompt = ctx.promptAssembler.systemPromptFor(
        sourceText = textToSend,
        precedingContext = precedingContext,
    )

    val rejectedEfforts = rejectedEffortsFor(ctx.provider, ctx.model)
    val requestedEffort = if (ctx.hasExplicitEffort) {
        ctx.target.effort
    } else {
        ctx.target.effort ?: (ctx.job.effort ?: "medium")
    }
    var effort = requestedEffort?.takeUnless {
        rejectedEfforts.contains(it) || rejectedEfforts.contains("effort")
    }

    val reply = try {
        ctx.client.translate(
            model = ctx.model,
            system = systemPrompt,
            text = textToSend,
            effort = effort,
        )
    } catch (e: ProviderError) {
        if (e.kind == ErrorKind.EFFORT_REJECTED && effort != null) {
            val rejectedEffort = effort
            effort = null
            onRejectEffort(ctx.provider, ctx.model, rejectedEffort)
            onRejectEffort(ctx.provider, ctx.model, "effort")
            ctx.client.translate(
                model = ctx.model,
                system = systemPrompt,
                text = textToSend,
                effort = null,
            )
        } else {
            throw e
        }
    }

    val decodedBlock = runSuspendCatching {
        Prompt.decode(reply.text, 1).first()
    }.getOrElse {
        reply.text.replace(Regex("^⟦1⟧\\s*"), "").trim()
    }

    // Persist completed translation even if cancellation arrived while the provider call was finishing.
    return withContext(NonCancellable) {
        val latestChunk = loadChunk(chunkId) ?: chunk
        if (!isChunkOwnedByJob(latestChunk.jobId, ctx.job.id)) return@withContext false
        val merged = mergeEditedBlock(
            existingTranslatedText = latestChunk.translatedText,
            blockCount = latestChunk.blockCount,
            blockInChunkIndex = blockInChunkIndex,
            newBlockText = decodedBlock,
        ) ?: return@withContext false

        val now = nowProvider()
        val cacheContext = provenanceTracker.recordAndResolveCacheContext(
            jobContext = ctx.jobContext,
            chunkId = chunkId,
            blockCount = latestChunk.blockCount,
            blockInChunkIndex = blockInChunkIndex,
            target = ctx.target,
        )
        saveEditedChunk(
            ctx.job.id,
            chunkId,
            merged.encodedText,
            now,
            merged.allBlocksTranslated,
            cacheContext,
        )
        true
    }
}

internal fun resolveRetranslationTarget(
    jobProviderName: String,
    jobModelId: String?,
    hasKey: (Provider) -> Boolean,
    lastProvider: Provider?,
    lastModel: (Provider) -> String?,
    jobEffort: String? = null,
    overrideProvider: Provider? = null,
    overrideModel: String? = null,
    overrideEffort: String? = null,
    hasOverrideEffort: Boolean = false,
): RetranslationTarget? {
    val jobProvider = runCatching { Provider.valueOf(jobProviderName) }.getOrNull()
    val effectiveOverrideProvider = overrideProvider?.takeIf(hasKey)
    val provider = effectiveOverrideProvider
        ?: jobProvider?.takeIf(hasKey)
        ?: lastProvider?.takeIf(hasKey)
        ?: Provider.entries.firstOrNull(hasKey)
        ?: return null
    val cleanedOverrideModel = overrideModel?.trim()?.takeIf { it.isNotEmpty() }
    val preferredModel = when {
        cleanedOverrideModel != null && (overrideProvider == null || provider == effectiveOverrideProvider) -> cleanedOverrideModel
        jobProvider != null && provider == jobProvider -> jobModelId
        else -> null
    }
    val model = resolveSavedOrFallbackModel(
        provider = provider,
        preferredModel = preferredModel,
        savedModel = lastModel(provider),
    )
    val effectiveEffort = if (hasOverrideEffort) overrideEffort else jobEffort
    return RetranslationTarget(provider = provider, model = model, effort = effectiveEffort)
}

internal fun resolveReviewRetranslationEngineState(
    job: TranslationJob?,
    overrideState: RetranslationEngineOverrideState,
    hasKey: (Provider) -> Boolean,
    lastProvider: Provider?,
    lastModel: (Provider) -> String?,
    rejectedEffortsFor: (Provider, String) -> Set<String>,
): ReviewRetranslationEngineState {
    val defaultTarget = job?.let {
        resolveRetranslationTarget(
            jobProviderName = it.provider,
            jobModelId = it.modelId,
            hasKey = hasKey,
            lastProvider = lastProvider,
            lastModel = lastModel,
            jobEffort = it.effort,
        )
    }
    val activeTarget = job?.let {
        resolveRetranslationTarget(
            jobProviderName = it.provider,
            jobModelId = it.modelId,
            hasKey = hasKey,
            lastProvider = lastProvider,
            lastModel = lastModel,
            jobEffort = it.effort,
            overrideProvider = overrideState.overrideProvider,
            overrideModel = overrideState.overrideModel,
            overrideEffort = overrideState.overrideEffort,
            hasOverrideEffort = overrideState.hasOverrideEffort,
        )
    }
    val isOverridden = activeTarget != null &&
        defaultTarget != null &&
        (
            activeTarget.provider != defaultTarget.provider ||
                activeTarget.model.trim() != defaultTarget.model.trim() ||
                (overrideState.hasOverrideEffort && activeTarget.effort != defaultTarget.effort)
            )
    val rejected = if (activeTarget != null) {
        rejectedEffortsFor(activeTarget.provider, activeTarget.model)
    } else {
        emptySet()
    }
    val models = if (activeTarget != null && overrideState.modelsProvider == activeTarget.provider) {
        overrideState.models
    } else {
        Models.Idle
    }
    return ReviewRetranslationEngineState(
        availableProviders = overrideState.availableProviders,
        overrideProvider = overrideState.overrideProvider,
        overrideModel = overrideState.overrideModel,
        overrideEffort = overrideState.overrideEffort,
        hasOverrideEffort = overrideState.hasOverrideEffort,
        models = models,
        rejectedEfforts = rejected,
        activeProvider = activeTarget?.provider,
        activeModel = activeTarget?.model,
        activeEffort = activeTarget?.effort,
        isOverridden = isOverridden,
        pendingConsentProvider = overrideState.pendingConsentProvider,
    )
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

internal fun buildFullBookText(blocks: List<ReviewBlockItem>): String = blocks
    .asSequence()
    .filter { it.spineIndex >= 0 }
    .mapNotNull { item ->
        val translated = item.translatedText
            ?.let(BookTextAssembler::htmlToPlainText)
            ?.takeIf { it.isNotBlank() }
        val text = translated ?: BookTextAssembler.htmlToPlainText(item.originalText)
        text.takeIf { it.isNotEmpty() }
    }
    .joinToString("\n\n")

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
    ): Flow<FilteredReviewSnapshot> = combine(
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
            appliedSearchQuery = debouncedQuery,
        )
    }.flowOn(filterDispatcher)
}

internal data class ReviewActionState(
    val exportMode: EpubExportMode = EpubExportMode.MONOLINGUAL,
    val bilingualStyle: BilingualStyleConfig = BilingualStyleConfig(),
    val isExporting: Boolean = false,
    val exportProgressLabel: String? = null,
    val retranslatingBlockKey: String? = null,
    val batchRetranslate: BatchRetranslateState = BatchRetranslateState(),
    val exportReport: ExportValidationReport? = null,
    val exportReportMode: EpubExportMode? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val blockFeedback: ReviewBlockFeedback? = null,
    val findReplace: FindReplaceState = FindReplaceState(),
    val isSavingEdit: Boolean = false,
    val isDriveConnected: Boolean = false,
) {
    val isBusy: Boolean
        get() = when {
            isExporting -> true
            batchRetranslate.isRunning -> true
            retranslatingBlockKey != null -> true
            findReplace.isApplying -> true
            isSavingEdit -> true
            else -> false
        }
}

internal class MissingCredentialException(message: String) : Exception(message)

internal fun isFatalCredentialError(error: Throwable): Boolean = when (error) {
    is MissingCredentialException -> true
    is ProviderError ->
        error.kind == ErrorKind.INVALID_KEY ||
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

internal data class PendingBatchRetranslateRequest(
    val targets: List<ReviewBlockKey>,
    val isRetranslateAll: Boolean,
    val scopeDescription: String,
)

internal fun batchRetranslateButtonLabel(
    filter: ReviewFilter,
    count: Int,
    hasChapterOrSearchFilter: Boolean,
): String = when {
    count <= 1 -> "Retraduzir 1 bloco"
    filter == ReviewFilter.TODOS && !hasChapterOrSearchFilter -> "Retraduzir tudo ($count)"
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

internal class ReviewBatchRetranslationRunner(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ReviewActionState>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var batchJob: Job? = null
    private val runGeneration = AtomicLong(0L)

    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null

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
        var acquired = false
        state.update { current ->
            if (current.isBusy) {
                acquired = false
                current
            } else {
                acquired = true
                current.copy(
                    errorMessage = null,
                    statusMessage = null,
                    batchRetranslate = BatchRetranslateState(
                        isRunning = true,
                        completedCount = 0,
                        succeededCount = 0,
                        totalCount = snapshot.size,
                        activeBlockKey = null,
                        failedBlockKeys = emptyList(),
                        cancelled = false,
                        fatalErrorMessage = null,
                    ),
                )
            }
        }
        if (!acquired) return false

        val generation = runGeneration.incrementAndGet()
        val runCancelled = AtomicBoolean(false)
        activeCancelFlag = runCancelled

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
                updateStateIfCurrent(generation) {
                    it.copy(
                        batchRetranslate = BatchRetranslateState(
                            isRunning = false,
                            completedCount = completedCount,
                            succeededCount = succeededCount,
                            totalCount = snapshot.size,
                            activeBlockKey = null,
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
        batchJob?.cancel()
        batchJob = null
        state.update {
            it.copy(batchRetranslate = BatchRetranslateState())
        }
    }
}

internal fun isChunkOwnedByJob(chunkJobId: Long, expectedJobId: Long): Boolean = chunkJobId == expectedJobId

internal class ReviewSingleBlockRetranslationRunner(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ReviewActionState>,
    private val emitFeedback: (
        message: String,
        isError: Boolean,
        retryAction: ReviewBlockRetryAction?,
        clearRetranslatingKey: Boolean,
    ) -> Unit,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var activeJob: Job? = null
    private val runGeneration = AtomicLong(0L)

    private inline fun updateStateIfCurrent(
        generation: Long,
        transform: (ReviewActionState) -> ReviewActionState,
    ) {
        state.update { current ->
            if (runGeneration.get() != generation) current else transform(current)
        }
    }

    fun start(
        chunkId: Long,
        blockInChunkIndex: Int,
        execute: suspend () -> Boolean,
    ): Boolean {
        val blockKey = "$chunkId:$blockInChunkIndex"
        var acquired = false
        state.update { current ->
            if (current.isBusy) {
                acquired = false
                current
            } else {
                acquired = true
                current.copy(retranslatingBlockKey = blockKey)
            }
        }
        if (!acquired) return false
        val generation = runGeneration.incrementAndGet()

        activeJob = scope.launch(dispatcher) {
            try {
                runSuspendCatching {
                    val updated = execute()
                    if (runGeneration.get() != generation) return@runSuspendCatching
                    if (updated) {
                        emitFeedback(
                            "Bloco retraduzido com sucesso!",
                            false,
                            null,
                            true,
                        )
                    } else {
                        updateStateIfCurrent(generation) { it.copy(retranslatingBlockKey = null) }
                    }
                }.onFailure { e ->
                    if (runGeneration.get() != generation) return@onFailure
                    val errorMessage = when (e) {
                        is ProviderError -> e.userMessage
                        else -> "Falha ao retraduzir: ${e.message ?: e.javaClass.simpleName}"
                    }
                    emitFeedback(
                        errorMessage,
                        true,
                        ReviewBlockRetryAction.RetranslateBlock(
                            chunkId = chunkId,
                            blockInChunkIndex = blockInChunkIndex,
                        ),
                        true,
                    )
                }
            } finally {
                updateStateIfCurrent(generation) {
                    if (it.retranslatingBlockKey == blockKey) {
                        it.copy(retranslatingBlockKey = null)
                    } else {
                        it
                    }
                }
            }
        }
        return true
    }

    fun reset() {
        runGeneration.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        state.update { it.copy(retranslatingBlockKey = null) }
    }
}

internal class ReviewBlockEditSaveRunner(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ReviewActionState>,
    private val emitFeedback: (
        message: String,
        isError: Boolean,
        retryAction: ReviewBlockRetryAction?,
    ) -> Unit,
    private val onSaved: () -> Unit = {},
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private var activeJob: Job? = null
    private val runGeneration = AtomicLong(0L)

    private inline fun updateStateIfCurrent(
        generation: Long,
        transform: (ReviewActionState) -> ReviewActionState,
    ) {
        state.update { current ->
            if (runGeneration.get() != generation) current else transform(current)
        }
    }

    fun start(
        chunkId: Long,
        blockInChunkIndex: Int,
        newText: String,
        save: suspend () -> Boolean,
    ): Boolean {
        var acquired = false
        state.update { current ->
            if (current.isBusy) {
                acquired = false
                current
            } else {
                acquired = true
                current.copy(isSavingEdit = true)
            }
        }
        if (!acquired) return false

        val generation = runGeneration.incrementAndGet()
        activeJob = scope.launch(dispatcher) {
            try {
                runSuspendCatching {
                    val saved = save()
                    if (runGeneration.get() != generation) return@runSuspendCatching
                    if (saved) {
                        onSaved()
                        updateStateIfCurrent(generation) { it.copy(isSavingEdit = false) }
                        emitFeedback(
                            "Bloco atualizado com sucesso!",
                            false,
                            null,
                        )
                    } else {
                        updateStateIfCurrent(generation) { it.copy(isSavingEdit = false) }
                    }
                }.onFailure { e ->
                    if (runGeneration.get() != generation) return@onFailure
                    updateStateIfCurrent(generation) { it.copy(isSavingEdit = false) }
                    emitFeedback(
                        "Erro ao salvar alteração: ${e.message ?: e.javaClass.simpleName}",
                        true,
                        ReviewBlockRetryAction.SaveEditedBlock(
                            chunkId = chunkId,
                            blockInChunkIndex = blockInChunkIndex,
                            newText = newText,
                        ),
                    )
                }
            } finally {
                updateStateIfCurrent(generation) {
                    if (it.isSavingEdit) {
                        it.copy(isSavingEdit = false)
                    } else {
                        it
                    }
                }
            }
        }
        return true
    }

    fun reset() {
        runGeneration.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        state.update { it.copy(isSavingEdit = false) }
    }
}

internal object ReviewEpubExportNaming {
    fun fileName(safeTitle: String, mode: EpubExportMode): String = EpubExportPipeline.epubFileName(safeTitle, mode)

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

    fun uploadToDrive(format: String): String = "Enviando ${format.uppercase()} ao Drive…"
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
        var acquired = false
        state.update { current ->
            if (current.isBusy) {
                acquired = false
                current
            } else {
                acquired = true
                current.copy(
                    isExporting = true,
                    exportProgressLabel = progressLabel,
                    errorMessage = null,
                )
            }
        }
        if (!acquired) return null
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

    fun setBilingualStyle(style: BilingualStyleConfig) {
        state.update { it.copy(bilingualStyle = style) }
    }

    fun setDriveConnected(connected: Boolean) {
        state.update { it.copy(isDriveConnected = connected) }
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
): MergedChunkBlocks? {
    val count = maxOf(1, blockCount)
    if (blockInChunkIndex !in 0 until count) return null
    val existingBlocks = EpubExporter.decodeChunkBlocks(existingTranslatedText, count)
    val blocks = (0 until count).map { i ->
        if (i == blockInChunkIndex) {
            newBlockText.trim()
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

internal data class ReviewDriveUploadOutcome(
    val uploadedFileName: String,
    val folderName: String,
)

internal class ReviewDriveUploadController(
    private val scope: CoroutineScope,
    private val actionRunner: ReviewExportActionRunner,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val createDriveGateway: () -> DriveUploadGateway,
) {
    private var refreshJob: Job? = null

    fun refreshConnectionStatus(): Job {
        refreshJob?.cancel()
        return scope.launch {
            val connected = withContext(ioDispatcher) {
                runSuspendCatching { createDriveGateway().isConnected }.getOrDefault(false)
            }
            actionRunner.setDriveConnected(connected)
        }.also { refreshJob = it }
    }

    fun uploadToDrive(
        format: String,
        performUpload: suspend (DriveUploadGateway) -> DriveUploadedFile,
    ): Job? {
        if (actionRunner.state.value.isBusy) return null
        return scope.launch {
            val outcome = actionRunner.runExport(
                progressLabel = ReviewExportProgressLabels.uploadToDrive(format),
                onError = { e ->
                    if (e is DriveNotConnectedException) {
                        e.message ?: "Conecte o Google Drive em Ajustes primeiro."
                    } else {
                        "Falha ao enviar para o Google Drive: ${e.message ?: e.javaClass.simpleName}"
                    }
                },
            ) {
                withContext(ioDispatcher) {
                    val driveSettings = createDriveGateway()
                    val connected = driveSettings.isConnected
                    actionRunner.setDriveConnected(connected)
                    if (!connected) {
                        throw DriveNotConnectedException()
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
    private val seriesDao = database.series()
    private val settings = ProviderSettings(app)
    private val retranslationProvenance = ChunkRetranslationProvenanceTracker()

    private val jobIdFlow = MutableStateFlow<Long?>(null)
    private val engineOverrideFlow = MutableStateFlow(
        RetranslationEngineOverrideState(
            availableProviders = availableProviders(settings::hasKey),
        ),
    )
    private val retranslationModelLoader = ProviderModelLoader(
        scope = viewModelScope,
        listModelsForProvider = { provider -> settings.client(provider)?.let { fetchModels(it) } },
    )
    private var pendingConsentAction: (() -> Unit)? = null
    private val filterController = ReviewFilterController()
    private val actionRunner = ReviewExportActionRunner(
        state = MutableStateFlow(
            ReviewActionState(bilingualStyle = settings.bilingualStyleConfig),
        ),
    )
    private val actionState = actionRunner.state
    private val findReplaceController = ReviewFindReplaceController(
        scope = viewModelScope,
        state = actionState,
        currentJobId = { jobIdFlow.value },
        emitFeedback = { message, isError, retryAction ->
            actionRunner.emitBlockFeedback(
                message = message,
                isError = isError,
                retryAction = retryAction,
            )
        },
        debounceMs = REVIEW_SEARCH_DEBOUNCE_MS,
        previewDispatcher = Dispatchers.Default,
        ioDispatcher = Dispatchers.IO,
    )
    private val batchRunner = ReviewBatchRetranslationRunner(
        scope = viewModelScope,
        state = actionState,
        dispatcher = Dispatchers.IO,
    )
    private val singleBlockRunner = ReviewSingleBlockRetranslationRunner(
        scope = viewModelScope,
        state = actionState,
        emitFeedback = { message, isError, retryAction, clearRetranslatingKey ->
            actionRunner.emitBlockFeedback(
                message = message,
                isError = isError,
                retryAction = retryAction,
                clearRetranslatingKey = clearRetranslatingKey,
            )
        },
        dispatcher = Dispatchers.IO,
    )
    private val editSaveRunner = ReviewBlockEditSaveRunner(
        scope = viewModelScope,
        state = actionState,
        emitFeedback = { message, isError, retryAction ->
            actionRunner.emitBlockFeedback(
                message = message,
                isError = isError,
                retryAction = retryAction,
            )
        },
        dispatcher = Dispatchers.IO,
    )
    private val driveUploadController = ReviewDriveUploadController(
        scope = viewModelScope,
        actionRunner = actionRunner,
        ioDispatcher = Dispatchers.IO,
        createDriveGateway = { GoogleDriveSettings(app).asUploadGateway() },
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
        combine(actionState, engineOverrideFlow, ::Pair),
    ) { filtered, rawSearchQuery, rawFilter, rawSelectedSpine, (action, engineOverride) ->
        val data = filtered.data
        val retranslationEngine = resolveReviewRetranslationEngineState(
            job = data.job,
            overrideState = engineOverride,
            hasKey = settings::hasKey,
            lastProvider = settings.lastProvider,
            lastModel = settings::lastModel,
            rejectedEffortsFor = settings::rejectedEfforts,
        )
        ReviewExportUiState(
            isLoading = data.isLoading,
            book = data.book,
            job = data.job,
            blocks = data.blocks,
            filteredBlocks = filtered.filteredBlocks,
            chapters = data.chapters,
            chapterTitlesBySpine = data.chapterTitlesBySpine,
            searchQuery = rawSearchQuery,
            appliedSearchQuery = filtered.appliedSearchQuery,
            filter = rawFilter,
            selectedSpineIndex = rawSelectedSpine,
            totalBlocksCount = data.totalBlocksCount,
            translatedBlocksCount = data.translatedBlocksCount,
            exportMode = action.exportMode,
            bilingualStyle = action.bilingualStyle,
            isExporting = action.isExporting,
            exportProgressLabel = action.exportProgressLabel,
            retranslatingBlockKey = action.retranslatingBlockKey,
            batchRetranslate = action.batchRetranslate,
            exportReport = action.exportReport,
            exportReportMode = action.exportReportMode,
            statusMessage = action.statusMessage,
            errorMessage = action.errorMessage,
            blockFeedback = action.blockFeedback,
            findReplace = action.findReplace,
            isSavingEdit = action.isSavingEdit,
            isDriveConnected = action.isDriveConnected,
            retranslationEngine = retranslationEngine,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ReviewExportUiState(),
    )

    init {
        refreshDriveConnectionStatus()
    }

    fun refreshDriveConnectionStatus() {
        driveUploadController.refreshConnectionStatus()
    }

    fun setExportMode(mode: EpubExportMode) {
        actionRunner.setExportMode(mode)
    }

    private fun updateBilingualStyle(transform: (BilingualStyleConfig) -> BilingualStyleConfig) {
        val updated = transform(actionState.value.bilingualStyle)
        actionRunner.setBilingualStyle(updated)
        settings.bilingualStyleConfig = updated
    }

    fun setBilingualPlacement(placement: BilingualPlacement) {
        updateBilingualStyle { it.copy(placement = placement) }
    }

    fun setBilingualPreset(preset: BilingualStylePreset) {
        updateBilingualStyle { it.copy(preset = preset) }
    }

    fun setBilingualOriginalColor(colorHex: String?) {
        updateBilingualStyle { it.copy(originalColorHex = colorHex) }
    }

    fun setBilingualTranslatedColor(colorHex: String?) {
        updateBilingualStyle { it.copy(translatedColorHex = colorHex) }
    }

    fun setBilingualCustomCss(customCss: String) {
        updateBilingualStyle { it.copy(customCss = customCss) }
    }

    fun setBilingualColumnGapPercent(columnGapPercent: Int) {
        val clamped = BilingualStyleConfig.clampColumnGapPercent(columnGapPercent)
        updateBilingualStyle { it.copy(columnGapPercent = clamped) }
    }

    fun resetBilingualStyle() {
        val defaultStyle = BilingualStyleConfig()
        actionRunner.setBilingualStyle(defaultStyle)
        settings.resetBilingualStyleConfig()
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
        refreshDriveConnectionStatus()
        refreshRetranslationProviders()
        if (jobIdFlow.value == jobId) return
        retranslationModelLoader.cancel()
        pendingConsentAction = null
        batchRunner.reset()
        singleBlockRunner.reset()
        editSaveRunner.reset()
        retranslationProvenance.clear()
        findReplaceController.reset()
        filterController.resetFilters()
        engineOverrideFlow.value = RetranslationEngineOverrideState(
            availableProviders = availableProviders(settings::hasKey),
        )
        actionState.update {
            it.copy(
                errorMessage = null,
                blockFeedback = null,
                retranslatingBlockKey = null,
                isSavingEdit = false,
                findReplace = FindReplaceState(),
            )
        }
        jobIdFlow.value = jobId
    }

    fun refreshRetranslationProviders() {
        val available = availableProviders(settings::hasKey)
        engineOverrideFlow.update { current ->
            val keepOverrideProvider = current.overrideProvider?.takeIf { it in available }
            current.copy(
                availableProviders = available,
                overrideProvider = keepOverrideProvider,
                overrideModel = if (keepOverrideProvider == current.overrideProvider) current.overrideModel else null,
            )
        }
    }

    fun openRetranslationEnginePicker() {
        refreshRetranslationProviders()
        val engine = uiState.value.retranslationEngine
        val activeProvider = engine.activeProvider ?: return
        val currentOverride = engineOverrideFlow.value
        val needsFetch = currentOverride.modelsProvider != activeProvider ||
            currentOverride.models is Models.Idle ||
            currentOverride.models is Models.Failed
        if (needsFetch) {
            fetchRetranslationModels(activeProvider, preferredModel = engine.activeModel)
        }
    }

    fun selectRetranslationProvider(provider: Provider) {
        if (uiState.value.isBusy) return
        if (!settings.hasKey(provider)) return
        val job = uiState.value.job
        val jobProvider = job?.let { runCatching { Provider.valueOf(it.provider) }.getOrNull() }
        val preferredModel = if (jobProvider == provider) {
            job.modelId
        } else {
            settings.lastModel(provider)
        }
        engineOverrideFlow.update { current ->
            val rejected = preferredModel?.let { settings.rejectedEfforts(provider, it) }.orEmpty()
            val cleanedEffort = current.overrideEffort?.takeUnless { it in rejected || "effort" in rejected }
            current.copy(
                overrideProvider = provider,
                overrideModel = preferredModel,
                overrideEffort = cleanedEffort,
                modelsProvider = provider,
                models = Models.Loading,
            )
        }
        fetchRetranslationModels(provider, preferredModel = preferredModel)
    }

    fun retryRetranslationModels() {
        if (uiState.value.isBusy) return
        val engine = uiState.value.retranslationEngine
        val activeProvider = engine.activeProvider ?: return
        fetchRetranslationModels(activeProvider, preferredModel = engine.activeModel)
    }

    fun selectRetranslationModel(model: String) {
        if (uiState.value.isBusy) return
        val cleaned = model.trim()
        if (cleaned.isEmpty()) return
        val activeProvider = uiState.value.retranslationEngine.activeProvider
        val rejected = activeProvider?.let { settings.rejectedEfforts(it, cleaned) }.orEmpty()
        engineOverrideFlow.update { current ->
            val cleanedEffort = current.overrideEffort?.takeUnless { it in rejected || "effort" in rejected }
            current.copy(
                overrideModel = cleaned,
                overrideEffort = cleanedEffort,
            )
        }
    }

    fun selectRetranslationEffort(effort: String?) {
        if (uiState.value.isBusy) return
        engineOverrideFlow.update { current ->
            current.copy(
                overrideEffort = effort,
                hasOverrideEffort = true,
            )
        }
    }

    fun resetRetranslationEngineToJobDefault() {
        if (uiState.value.isBusy) return
        retranslationModelLoader.cancel()
        val available = availableProviders(settings::hasKey)
        engineOverrideFlow.value = RetranslationEngineOverrideState(availableProviders = available)
        val job = uiState.value.job ?: return
        val defaultTarget = resolveRetranslationTarget(
            jobProviderName = job.provider,
            jobModelId = job.modelId,
            hasKey = settings::hasKey,
            lastProvider = settings.lastProvider,
            lastModel = settings::lastModel,
            jobEffort = job.effort,
        ) ?: return
        fetchRetranslationModels(defaultTarget.provider, preferredModel = defaultTarget.model)
    }

    fun acceptRetranslationConsent() {
        val provider = engineOverrideFlow.value.pendingConsentProvider ?: return
        settings.setConsented(provider)
        val pending = pendingConsentAction
        pendingConsentAction = null
        engineOverrideFlow.update { it.copy(pendingConsentProvider = null) }
        pending?.invoke()
    }

    fun dismissRetranslationConsent() {
        pendingConsentAction = null
        engineOverrideFlow.update { it.copy(pendingConsentProvider = null) }
    }

    private fun fetchRetranslationModels(provider: Provider, preferredModel: String?) {
        retranslationModelLoader.load(
            provider = provider,
            isStillCurrent = { engineOverrideFlow.value.modelsProvider == provider },
            onLoading = {
                engineOverrideFlow.update { it.copy(modelsProvider = provider, models = Models.Loading) }
            },
            onResult = { result ->
                when (result) {
                    is Models.Ready -> {
                        val ids = result.ids
                        val savedModel = settings.lastModel(provider)
                        engineOverrideFlow.update { current ->
                            if (current.modelsProvider != provider) return@update current
                            val chosenModel = resolveListedModel(
                                ids = ids,
                                preferredModel = preferredModel,
                                savedModel = savedModel,
                                fallbackToFirst = true,
                            ) ?: current.overrideModel
                            val shouldSetOverrideModel = current.overrideProvider != null ||
                                (chosenModel != null && chosenModel != uiState.value.job?.modelId)
                            current.copy(
                                modelsProvider = provider,
                                models = result,
                                overrideModel = if (shouldSetOverrideModel) chosenModel else current.overrideModel,
                            )
                        }
                    }
                    is Models.Failed -> {
                        engineOverrideFlow.update { current ->
                            if (current.modelsProvider != provider) return@update current
                            current.copy(
                                modelsProvider = provider,
                                models = result,
                            )
                        }
                    }
                    Models.Idle, Models.Loading -> Unit
                }
            },
        )
    }

    private fun runWithRetranslationConsent(action: () -> Unit) {
        val activeProvider = uiState.value.retranslationEngine.activeProvider
        if (activeProvider != null && !settings.consented(activeProvider)) {
            pendingConsentAction = action
            engineOverrideFlow.update { it.copy(pendingConsentProvider = activeProvider) }
            return
        }
        action()
    }

    private suspend fun buildCacheContext(job: TranslationJob?): TranslationCacheContext? {
        if (job == null) return null
        val book = bookDao.byId(job.bookId)
        val series = job.seriesId?.let { seriesDao.byId(it) }
        return TranslationCacheContext.fromJob(job, book, series)
    }

    fun openFindAndReplace() {
        val currentUi = uiState.value
        findReplaceController.open(
            blocks = currentUi.blocks,
            selectedSpineIndex = currentUi.selectedSpineIndex,
            fallbackSearchQuery = currentUi.searchQuery,
        )
    }

    fun dismissFindAndReplace() {
        findReplaceController.dismiss()
    }

    fun updateFindQuery(query: String) {
        val currentUi = uiState.value
        findReplaceController.updateFindQuery(
            query = query,
            blocks = currentUi.blocks,
            selectedSpineIndex = currentUi.selectedSpineIndex,
        )
    }

    fun updateReplaceText(text: String) {
        val currentUi = uiState.value
        findReplaceController.updateReplaceText(
            text = text,
            blocks = currentUi.blocks,
            selectedSpineIndex = currentUi.selectedSpineIndex,
        )
    }

    fun setFindUseRegex(enabled: Boolean) {
        val currentUi = uiState.value
        findReplaceController.setUseRegex(
            enabled = enabled,
            blocks = currentUi.blocks,
            selectedSpineIndex = currentUi.selectedSpineIndex,
        )
    }

    fun setFindMatchCase(enabled: Boolean) {
        val currentUi = uiState.value
        findReplaceController.setMatchCase(
            enabled = enabled,
            blocks = currentUi.blocks,
            selectedSpineIndex = currentUi.selectedSpineIndex,
        )
    }

    fun setFindWholeWord(enabled: Boolean) {
        val currentUi = uiState.value
        findReplaceController.setWholeWord(
            enabled = enabled,
            blocks = currentUi.blocks,
            selectedSpineIndex = currentUi.selectedSpineIndex,
        )
    }

    fun setFindScope(scope: FindReplaceScope) {
        val currentUi = uiState.value
        findReplaceController.setScope(
            scopeOption = scope,
            blocks = currentUi.blocks,
            selectedSpineIndex = currentUi.selectedSpineIndex,
        )
    }

    fun applyFindAndReplace() {
        val currentUi = uiState.value
        val targetJob = currentUi.job ?: return
        findReplaceController.apply(
            targetJobId = targetJob.id,
            blocks = currentUi.blocks,
            selectedSpineIndex = currentUi.selectedSpineIndex,
            loadChunksById = { jobId, chunkIds -> dao.chunkReplaceSnapshotsByIds(jobId, chunkIds) },
            persistUpdates = { jobId, updates, updatedAt ->
                val cacheContext = buildCacheContext(targetJob)
                val precedingContextByChunkId = TranslationRunner.loadPrecedingContextsForJob(dao, targetJob)
                dao.applyBulkChunkUpdatesAndSyncJob(
                    jobId = jobId,
                    updates = updates,
                    updatedAt = updatedAt,
                    cacheContext = cacheContext,
                    precedingContextByChunkId = precedingContextByChunkId,
                )
            },
        )
    }

    fun undoLastFindAndReplace() {
        val currentJob = uiState.value.job
        findReplaceController.undo(
            currentUiJobId = currentJob?.id,
            persistRestore = { jobId, restoreUpdates, updatedAt ->
                val job = currentJob ?: dao.jobById(jobId)
                val cacheContext = buildCacheContext(job)
                val precedingContextByChunkId = if (job != null) {
                    TranslationRunner.loadPrecedingContextsForJob(dao, job)
                } else {
                    emptyMap()
                }
                dao.applyBulkChunkUpdatesAndSyncJob(
                    jobId = jobId,
                    updates = restoreUpdates,
                    updatedAt = updatedAt,
                    cacheContext = cacheContext,
                    precedingContextByChunkId = precedingContextByChunkId,
                )
            },
        )
    }

    fun saveEditedBlock(chunkId: Long, blockInChunkIndex: Int, newText: String) {
        editSaveRunner.start(
            chunkId = chunkId,
            blockInChunkIndex = blockInChunkIndex,
            newText = newText,
            save = {
                val chunk = dao.chunkById(chunkId) ?: return@start false
                val merged = mergeEditedBlock(
                    existingTranslatedText = chunk.translatedText,
                    blockCount = chunk.blockCount,
                    blockInChunkIndex = blockInChunkIndex,
                    newBlockText = newText,
                ) ?: return@start false

                val now = System.currentTimeMillis()
                val targetJob = uiState.value.job ?: dao.jobById(chunk.jobId)
                val targetJobId = targetJob?.id ?: chunk.jobId
                val cacheContext = buildCacheContext(targetJob)
                val precedingContext = if (targetJob != null && targetJob.useSlidingWindowContext) {
                    TranslationRunner.resolvePrecedingContextForChunk(
                        dao = dao,
                        jobId = targetJobId,
                        chunkIndex = chunk.chunkIndex,
                        spineIndex = chunk.spineIndex,
                        paragraphLimit = targetJob.slidingWindowParagraphLimit,
                    )
                } else {
                    null
                }
                dao.saveEditedChunkAndSyncJob(
                    jobId = targetJobId,
                    chunkId = chunkId,
                    translatedText = merged.encodedText,
                    updatedAt = now,
                    markCompleted = merged.allBlocksTranslated,
                    cacheContext = cacheContext,
                    precedingContext = precedingContext,
                )
                findReplaceController.invalidateUndoCheckpoint(expectedJobId = targetJobId)
                true
            },
        )
    }

    private suspend fun resolveRetranslationContext(jobIdHint: Long? = null): ResolvedRetranslationContext {
        val currentJob = uiState.value.job
            ?: jobIdHint?.let { dao.jobById(it) }
            ?: jobIdFlow.value?.let { dao.jobById(it) }
            ?: error("Tradução não encontrada")

        val overrideState = engineOverrideFlow.value
        val target = resolveRetranslationTarget(
            jobProviderName = currentJob.provider,
            jobModelId = currentJob.modelId,
            hasKey = settings::hasKey,
            lastProvider = settings.lastProvider,
            lastModel = settings::lastModel,
            jobEffort = currentJob.effort,
            overrideProvider = overrideState.overrideProvider,
            overrideModel = overrideState.overrideModel,
            overrideEffort = overrideState.overrideEffort,
            hasOverrideEffort = overrideState.hasOverrideEffort,
        ) ?: throw MissingCredentialException("Nenhum provedor configurado. Configure uma chave em Ajustes.")

        val client: ProviderClient = settings.client(target.provider)
            ?: throw MissingCredentialException("Credencial ausente ou sessão expirada para ${target.provider.label}")
        val jobContext = TranslationJobContextLoader.load(
            job = currentJob,
            bookDao = bookDao,
            seriesDao = seriesDao,
            preloadedBook = uiState.value.book,
        )
        val precedingContextByChunkId = TranslationRunner.loadPrecedingContextsForJob(dao, currentJob)
        return ResolvedRetranslationContext(
            jobContext = jobContext,
            target = target,
            client = client,
            promptAssembler = jobContext.createPromptAssembler(),
            hasExplicitEffort = overrideState.hasOverrideEffort,
            precedingContextByChunkId = precedingContextByChunkId,
        )
    }

    private suspend fun translateAndSaveSingleBlock(
        chunkId: Long,
        blockInChunkIndex: Int,
        preResolvedContext: ResolvedRetranslationContext? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val ctx = preResolvedContext ?: run {
            val chunk = dao.chunkById(chunkId) ?: error("Bloco não encontrado (chunk $chunkId)")
            resolveRetranslationContext(chunk.jobId)
        }
        executeSingleBlockRetranslation(
            chunkId = chunkId,
            blockInChunkIndex = blockInChunkIndex,
            ctx = ctx,
            provenanceTracker = retranslationProvenance,
            loadChunk = dao::chunkById,
            rejectedEffortsFor = settings::rejectedEfforts,
            onRejectEffort = settings::rejectEffort,
            saveEditedChunk = { jobId, id, translatedText, updatedAt, markCompleted, cacheContext ->
                dao.saveEditedChunkAndSyncJob(
                    jobId = jobId,
                    chunkId = id,
                    translatedText = translatedText,
                    updatedAt = updatedAt,
                    markCompleted = markCompleted,
                    cacheContext = cacheContext,
                    precedingContext = ctx.precedingContextByChunkId[id],
                )
                findReplaceController.invalidateUndoCheckpoint(expectedJobId = jobId)
            },
        )
    }

    fun retranslateBlock(chunkId: Long, blockInChunkIndex: Int) {
        runWithRetranslationConsent {
            singleBlockRunner.start(
                chunkId = chunkId,
                blockInChunkIndex = blockInChunkIndex,
                execute = {
                    translateAndSaveSingleBlock(
                        chunkId = chunkId,
                        blockInChunkIndex = blockInChunkIndex,
                    )
                },
            )
        }
    }

    fun startRetranslateAll() {
        val allTargets = uiState.value.blocks.map { ReviewBlockKey(it.chunkId, it.blockInChunkIndex) }
        if (allTargets.isEmpty()) return
        startBatchRetranslation(allTargets)
    }

    fun startBatchRetranslation(
        targets: List<ReviewBlockKey> = uiState.value.filteredBlocks.map { ReviewBlockKey(it.chunkId, it.blockInChunkIndex) },
    ) {
        if (uiState.value.isBackgroundTranslationActive) return
        runWithRetranslationConsent {
            var resolvedContext: ResolvedRetranslationContext? = null
            batchRunner.start(
                targets = targets,
                precheck = {
                    val activeJobId = uiState.value.job?.id ?: jobIdFlow.value
                    val latestJob = activeJobId?.let { dao.jobById(it) } ?: uiState.value.job
                    if (latestJob?.status in JobStatus.RUNNABLE_STATUSES) {
                        error("Pause ou aguarde a tradução em andamento antes de retraduzir em lote.")
                    }
                    resolvedContext = resolveRetranslationContext()
                },
                retranslateSingle = { target ->
                    translateAndSaveSingleBlock(
                        chunkId = target.chunkId,
                        blockInChunkIndex = target.blockInChunkIndex,
                        preResolvedContext = resolvedContext,
                    )
                },
            )
        }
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
            ReviewBlockRetryAction.UndoFindAndReplace -> undoLastFindAndReplace()
        }
    }

    fun exportToUri(uri: Uri) {
        if (actionState.value.isBusy) return
        val mode = actionState.value.exportMode
        val bilingualStyle = actionState.value.bilingualStyle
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
                        bilingualStyle = bilingualStyle,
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
        if (actionState.value.isBusy) return null
        val mode = actionState.value.exportMode
        val bilingualStyle = actionState.value.bilingualStyle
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
                    bilingualStyle = bilingualStyle,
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
        if (actionState.value.isBusy) return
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
        if (actionState.value.isBusy) return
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
        if (actionState.value.isBusy) return
        val mode = actionState.value.exportMode
        val bilingualStyle = actionState.value.bilingualStyle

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
                        bilingualStyle = bilingualStyle,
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
                    PdfExporter.withTempPdf(
                        exportsDir = ExportCacheDirs.review(app.cacheDir),
                        text = fullText,
                        title = bookTitle,
                    ) { tempOut ->
                        val fileName = "$safeTitle-pt-BR.pdf"
                        driveSettings.uploadToConfiguredFolder(fileName, "application/pdf", tempOut)
                    }
                }
                else -> error("Formato não suportado para Google Drive: $format")
            }
        }
    }

    private suspend fun getFullBookTextAndTitle(): Pair<String, String?> = withContext(Dispatchers.IO) {
        val book = uiState.value.book ?: error("Livro não carregado")
        val blocks = uiState.value.blocks
        val job = uiState.value.job
        val chunks = when {
            job != null -> dao.chunksForJob(job.id)
            blocks.isNotEmpty() -> emptyList()
            else -> error("Tradução não carregada")
        }
        val sourceFile = if (job != null && book.privatePath.isNotBlank()) {
            File(book.privatePath)
        } else {
            null
        }
        val fullText = assembleFullBookText(
            sourceEpubFile = sourceFile,
            chunks = chunks,
            loadedBlocks = blocks,
        )
        Pair(fullText, book.title.takeIf { it.isNotBlank() })
    }

    fun clearStatusMessage() {
        actionState.update { it.copy(statusMessage = null) }
    }

    fun clearErrorMessage() {
        actionState.update { it.copy(errorMessage = null) }
    }
}
