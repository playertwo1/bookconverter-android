package io.github.playertwo1.bookconverter.ui.review

import android.app.Application
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.ChunkStatus
import io.github.playertwo1.bookconverter.data.EpubExportPipeline
import io.github.playertwo1.bookconverter.data.label
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFilterPill
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSelectableOptionRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveToggleChip
import io.github.playertwo1.bookconverter.ui.components.AdaptiveTwoColumnRow
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import io.github.playertwo1.bookconverter.ui.translate.Models
import io.github.playertwo1.bookconverter.ui.translate.ProviderPrivacyNotice
import io.github.playertwo1.bookconverter.ui.translate.TranslationEffortSection
import io.github.playertwo1.bookconverter.ui.translate.TranslationModelPickerSheet
import io.github.playertwo1.bookconverter.ui.translate.TranslationModelSection
import io.github.playertwo1.bookconverter.ui.translate.TranslationProviderSection
import kotlinx.coroutines.launch
import androidx.compose.material3.Surface as M3Surface

internal enum class ReviewExportTab(val label: String) {
    REVISAR("Revisar"),
    EXPORTAR("Exportar"),
}

internal data class ReviewBlockEditDraft(
    val chunkId: Long,
    val blockInChunkIndex: Int,
    val globalIndex: Int,
    val originalText: String,
    val isUntranslated: Boolean,
    val initialTranslatedText: String,
)

internal fun createReviewBlockEditDraft(item: ReviewBlockItem): ReviewBlockEditDraft {
    val translated = item.translatedText?.takeIf { it.isNotBlank() }
    return ReviewBlockEditDraft(
        chunkId = item.chunkId,
        blockInChunkIndex = item.blockInChunkIndex,
        globalIndex = item.globalIndex,
        originalText = item.originalText,
        isUntranslated = translated == null,
        initialTranslatedText = translated.orEmpty(),
    )
}

private class ReviewSnackbarVisuals(
    override val message: String,
    override val actionLabel: String?,
    override val withDismissAction: Boolean,
    override val duration: SnackbarDuration,
    val isError: Boolean,
) : SnackbarVisuals

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReviewExportScreen(
    jobId: Long,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenProviders: () -> Unit = onOpenSettings,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val vm: ReviewExportViewModel = viewModel(key = "review-$jobId") {
        ReviewExportViewModel(context.applicationContext as Application).apply {
            load(jobId)
        }
    }

    LaunchedEffect(jobId) {
        vm.load(jobId)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.refreshDriveConnectionStatus()
        vm.refreshRetranslationProviders()
    }

    val uiState by vm.uiState.collectAsStateWithLifecycle()

    val safeTitle = remember(uiState.book?.title) {
        EpubExportPipeline.sanitizeTitle(uiState.book?.title)
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/epub+zip"),
    ) { uri ->
        if (uri != null) {
            vm.exportToUri(uri)
        }
    }

    val createDocxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    ) { uri ->
        if (uri != null) {
            vm.exportBookAsDocx(uri)
        }
    }

    val createPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri ->
        if (uri != null) {
            vm.exportBookAsPdf(uri)
        }
    }

    ReviewExportContent(
        uiState = uiState,
        onBack = onBack,
        onOpenSettings = onOpenSettings,
        onOpenProviders = onOpenProviders,
        onSetExportMode = vm::setExportMode,
        onSetBilingualPlacement = vm::setBilingualPlacement,
        onSetBilingualPreset = vm::setBilingualPreset,
        onSetBilingualOriginalColor = vm::setBilingualOriginalColor,
        onSetBilingualTranslatedColor = vm::setBilingualTranslatedColor,
        onSetBilingualCustomCss = vm::setBilingualCustomCss,
        onResetBilingualStyle = vm::resetBilingualStyle,
        onSaveEpub = {
            createDocumentLauncher.launch(
                ReviewEpubExportNaming.fileName(safeTitle, uiState.exportMode),
            )
        },
        onShareEpub = {
            coroutineScope.launch {
                val shareMode = uiState.exportMode
                val shareResult = vm.prepareShareExport()
                if (shareResult != null) {
                    val (uri, _) = shareResult
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/epub+zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(
                        sendIntent,
                        ReviewEpubExportNaming.shareChooserTitle(shareMode),
                    ).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(chooser)
                }
            }
        },
        onUploadToDrive = vm::uploadToDrive,
        onExportDocx = { createDocxLauncher.launch("$safeTitle-pt-BR.docx") },
        onExportPdf = { createPdfLauncher.launch("$safeTitle-pt-BR.pdf") },
        onClearStatusMessage = vm::clearStatusMessage,
        onClearErrorMessage = vm::clearErrorMessage,
        onSearchQueryChange = vm::setSearchQuery,
        onSetFilter = vm::setFilter,
        onSetSelectedSpineIndex = vm::setSelectedSpineIndex,
        onResetFilters = vm::resetFilters,
        onSaveEditedBlock = vm::saveEditedBlock,
        onRetranslateBlock = vm::retranslateBlock,
        onStartBatchRetranslation = vm::startBatchRetranslation,
        onRetryFailedBatchBlocks = vm::retryFailedBatchBlocks,
        onCancelBatchRetranslation = vm::cancelBatchRetranslation,
        onDismissBatchSummary = vm::dismissBatchSummary,
        onConsumeBlockFeedback = vm::consumeBlockFeedback,
        onRetryBlockFeedback = vm::retryBlockFeedback,
        onOpenFindAndReplace = vm::openFindAndReplace,
        onDismissFindAndReplace = vm::dismissFindAndReplace,
        onFindQueryChange = vm::updateFindQuery,
        onReplaceTextChange = vm::updateReplaceText,
        onFindUseRegexChange = vm::setFindUseRegex,
        onFindMatchCaseChange = vm::setFindMatchCase,
        onFindWholeWordChange = vm::setFindWholeWord,
        onFindScopeChange = vm::setFindScope,
        onApplyFindAndReplace = vm::applyFindAndReplace,
        onUndoFindAndReplace = vm::undoLastFindAndReplace,
        onOpenRetranslationEnginePicker = vm::openRetranslationEnginePicker,
        onSelectRetranslationProvider = vm::selectRetranslationProvider,
        onRetryRetranslationModels = vm::retryRetranslationModels,
        onSelectRetranslationModel = vm::selectRetranslationModel,
        onSelectRetranslationEffort = vm::selectRetranslationEffort,
        onResetRetranslationEngine = vm::resetRetranslationEngineToJobDefault,
        onAcceptRetranslationConsent = vm::acceptRetranslationConsent,
        onDismissRetranslationConsent = vm::dismissRetranslationConsent,
        modifier = modifier,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReviewExportContent(
    uiState: ReviewExportUiState,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenProviders: () -> Unit = onOpenSettings,
    onSetExportMode: (EpubExportMode) -> Unit = {},
    onSetBilingualPlacement: (BilingualPlacement) -> Unit = {},
    onSetBilingualPreset: (BilingualStylePreset) -> Unit = {},
    onSetBilingualOriginalColor: (String?) -> Unit = {},
    onSetBilingualTranslatedColor: (String?) -> Unit = {},
    onSetBilingualCustomCss: (String) -> Unit = {},
    onResetBilingualStyle: () -> Unit = {},
    onSaveEpub: () -> Unit = {},
    onShareEpub: () -> Unit = {},
    onUploadToDrive: (String) -> Unit = {},
    onExportDocx: () -> Unit = {},
    onExportPdf: () -> Unit = {},
    onClearStatusMessage: () -> Unit = {},
    onClearErrorMessage: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onSetFilter: (ReviewFilter) -> Unit = {},
    onSetSelectedSpineIndex: (Int?) -> Unit = {},
    onResetFilters: () -> Unit = {},
    onSaveEditedBlock: (chunkId: Long, blockInChunkIndex: Int, newText: String) -> Unit = { _, _, _ -> },
    onRetranslateBlock: (chunkId: Long, blockInChunkIndex: Int) -> Unit = { _, _ -> },
    onStartBatchRetranslation: (List<ReviewBlockKey>) -> Unit = {},
    onRetryFailedBatchBlocks: () -> Unit = {},
    onCancelBatchRetranslation: () -> Unit = {},
    onDismissBatchSummary: () -> Unit = {},
    onConsumeBlockFeedback: (Long) -> Unit = {},
    onRetryBlockFeedback: (ReviewBlockRetryAction) -> Unit = {},
    onOpenFindAndReplace: () -> Unit = {},
    onDismissFindAndReplace: () -> Unit = {},
    onFindQueryChange: (String) -> Unit = {},
    onReplaceTextChange: (String) -> Unit = {},
    onFindUseRegexChange: (Boolean) -> Unit = {},
    onFindMatchCaseChange: (Boolean) -> Unit = {},
    onFindWholeWordChange: (Boolean) -> Unit = {},
    onFindScopeChange: (FindReplaceScope) -> Unit = {},
    onApplyFindAndReplace: () -> Unit = {},
    onUndoFindAndReplace: () -> Unit = {},
    onOpenRetranslationEnginePicker: () -> Unit = {},
    onSelectRetranslationProvider: (Provider) -> Unit = {},
    onRetryRetranslationModels: () -> Unit = {},
    onSelectRetranslationModel: (String) -> Unit = {},
    onSelectRetranslationEffort: (String?) -> Unit = {},
    onResetRetranslationEngine: () -> Unit = {},
    onAcceptRetranslationConsent: () -> Unit = {},
    onDismissRetranslationConsent: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.blockFeedback?.id) {
        val feedback = uiState.blockFeedback
        if (feedback == null) {
            snackbarHostState.currentSnackbarData?.dismiss()
            return@LaunchedEffect
        }
        val actionLabel = when (feedback.retryAction) {
            null -> null
            ReviewBlockRetryAction.UndoFindAndReplace -> "Desfazer"
            else -> "Tentar novamente"
        }
        val duration = when {
            feedback.isError -> SnackbarDuration.Long
            feedback.retryAction is ReviewBlockRetryAction.UndoFindAndReplace -> SnackbarDuration.Long
            else -> SnackbarDuration.Short
        }
        val result = snackbarHostState.showSnackbar(
            ReviewSnackbarVisuals(
                message = feedback.message,
                actionLabel = actionLabel,
                withDismissAction = true,
                duration = duration,
                isError = feedback.isError,
            ),
        )
        onConsumeBlockFeedback(feedback.id)
        if (result == SnackbarResult.ActionPerformed && feedback.retryAction != null) {
            onRetryBlockFeedback(feedback.retryAction)
        }
    }

    var activeTab by rememberSaveable { mutableStateOf(ReviewExportTab.REVISAR) }
    var filtersExpanded by rememberSaveable { mutableStateOf(false) }
    var showBilingualStyleDialog by rememberSaveable { mutableStateOf(false) }
    var showChapterDialog by rememberSaveable { mutableStateOf(false) }
    var showEnginePickerSheet by rememberSaveable { mutableStateOf(false) }
    var pendingBatchTargets by remember { mutableStateOf<List<ReviewBlockKey>?>(null) }

    var editingChunkId by rememberSaveable { mutableStateOf<Long?>(null) }
    var editingBlockIndex by rememberSaveable { mutableIntStateOf(0) }
    var editingGlobalIndex by rememberSaveable { mutableIntStateOf(0) }
    var editingOriginalText by rememberSaveable { mutableStateOf("") }
    var editingIsUntranslated by rememberSaveable { mutableStateOf(false) }
    var editingInitialText by rememberSaveable { mutableStateOf("") }
    var editingText by rememberSaveable { mutableStateOf("") }
    var showDiscardEditConfirm by rememberSaveable { mutableStateOf(false) }

    val selectedChapterTitle = remember(uiState.selectedSpineIndex, uiState.chapterTitlesBySpine) {
        uiState.selectedSpineIndex?.let { spineIdx ->
            chapterLabelFor(spineIdx, uiState.chapterTitlesBySpine)
        }
    }
    val exportActionsEnabled = !uiState.isBusy

    AdaptiveInsetContainer(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Pinned Top Bar
            ReviewTopBar(
                uiState = uiState,
                onBack = onBack,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )

            if (uiState.isLoading) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = 96.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = BookconverterTheme.colors.accent)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Carregando blocos…",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 14.sp,
                    )
                }
            } else if (isReviewResourceMissing(uiState)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                ) {
                    MissingReviewResourceCard(
                        copy = missingReviewResourceCopy(
                            jobMissing = uiState.job == null,
                            bookMissing = uiState.book == null,
                        ),
                        onBack = onBack,
                    )
                }
            } else {
                // Pinned Two-Tab Switcher (Revisar / Exportar)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .selectableGroup()
                        .testTag("review_export_tabs"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdaptiveFilterPill(
                        label = ReviewExportTab.REVISAR.label,
                        selected = activeTab == ReviewExportTab.REVISAR,
                        onClick = { activeTab = ReviewExportTab.REVISAR },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("review_tab_revisar"),
                        shape = RoundedCornerShape(12.dp),
                        unselectedContainerColor = BookconverterTheme.colors.field,
                        selectedContentColor = BookconverterTheme.colors.textPrimary,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    )
                    AdaptiveFilterPill(
                        label = ReviewExportTab.EXPORTAR.label,
                        selected = activeTab == ReviewExportTab.EXPORTAR,
                        onClick = { activeTab = ReviewExportTab.EXPORTAR },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("review_tab_exportar"),
                        shape = RoundedCornerShape(12.dp),
                        unselectedContainerColor = BookconverterTheme.colors.field,
                        selectedContentColor = BookconverterTheme.colors.textPrimary,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    )
                }

                Spacer(Modifier.height(BookconverterTheme.spacing.xs))

                val reviewListState = rememberLazyListState()
                val tabStateHolder = rememberSaveableStateHolder()
                val motion = BookconverterTheme.motion
                val reducedMotion = rememberReducedMotionEnabled()

                Crossfade(
                    targetState = activeTab,
                    animationSpec = tween(
                        durationMillis = motion.durationOrZero(motion.stateChangeMs, reducedMotion),
                    ),
                    label = "review-export-tab-crossfade",
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { currentTab ->
                    tabStateHolder.SaveableStateProvider("review-tab-${currentTab.name}") {
                        when (currentTab) {
                            ReviewExportTab.REVISAR -> Column(Modifier.fillMaxSize()) {
                                // Pinned Compact Review Toolbar
                                ReviewPinnedToolbar(
                                    uiState = uiState,
                                    selectedChapterTitle = selectedChapterTitle,
                                    filtersExpanded = filtersExpanded,
                                    onToggleFilters = { filtersExpanded = !filtersExpanded },
                                    onSearchQueryChange = onSearchQueryChange,
                                    onSetFilter = onSetFilter,
                                    onOpenChapterDialog = { showChapterDialog = true },
                                    onOpenFindAndReplace = onOpenFindAndReplace,
                                    onUndoFindAndReplace = onUndoFindAndReplace,
                                    onOpenEnginePicker = {
                                        if (!uiState.isBusy) {
                                            onOpenRetranslationEnginePicker()
                                            showEnginePickerSheet = true
                                        }
                                    },
                                )

                                HorizontalDivider(color = BookconverterTheme.colors.stroke)

                                LazyColumn(
                                    state = reviewListState,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .testTag("review_blocks_list"),
                                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 88.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    // Match count summary, reset action & bulk retranslate action
                                    if (uiState.totalBlocksCount > 0) {
                                        item(key = "filter_summary") {
                                            val filteredCount = uiState.filteredBlocks.size
                                            val canStartBatch = filteredCount > 0 && !uiState.isBusy
                                            val hasChapterOrSearchFilter = uiState.selectedSpineIndex != null || uiState.searchQuery.isNotBlank()

                                            Column(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = "Mostrando $filteredCount de ${uiState.totalBlocksCount} blocos",
                                                        fontSize = 13.sp,
                                                        color = BookconverterTheme.colors.textSecondary,
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .padding(end = 8.dp),
                                                    )
                                                    if (uiState.hasActiveFilters) {
                                                        TextButton(
                                                            onClick = onResetFilters,
                                                            modifier = Modifier
                                                                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                                                                .semantics { contentDescription = "Limpar todos os filtros" },
                                                        ) {
                                                            Text(
                                                                text = "Limpar filtros",
                                                                color = BookconverterTheme.colors.accentText,
                                                                fontSize = 13.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                            )
                                                        }
                                                    }
                                                }

                                                if (canStartBatch) {
                                                    val buttonLabel = batchRetranslateButtonLabel(
                                                        filter = uiState.filter,
                                                        count = filteredCount,
                                                        hasChapterOrSearchFilter = hasChapterOrSearchFilter,
                                                    )
                                                    val buttonContentDescription = if (filteredCount == 1) {
                                                        "Retraduzir 1 bloco filtrado"
                                                    } else {
                                                        "Retraduzir $filteredCount blocos filtrados em lote"
                                                    }
                                                    AdaptiveOutlinedButton(
                                                        onClick = {
                                                            val targets = uiState.filteredBlocks.map {
                                                                ReviewBlockKey(it.chunkId, it.blockInChunkIndex)
                                                            }
                                                            if (targets.size > 1) {
                                                                pendingBatchTargets = targets
                                                            } else {
                                                                onStartBatchRetranslation(targets)
                                                            }
                                                        },
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .semantics { contentDescription = buttonContentDescription },
                                                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                                        border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                                                        colors = ButtonDefaults.outlinedButtonColors(
                                                            containerColor = BookconverterTheme.colors.accentSoft,
                                                            contentColor = BookconverterTheme.colors.accentText,
                                                        ),
                                                        shape = RoundedCornerShape(10.dp),
                                                    ) {
                                                        Text(
                                                            text = buttonLabel,
                                                            color = BookconverterTheme.colors.accentText,
                                                            fontSize = 13.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            textAlign = TextAlign.Center,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // Inline batch retranslation progress / summary banner
                                    val batchState = uiState.batchRetranslate
                                    if (batchState.isRunning || batchState.isFinished) {
                                        item(key = "batch_retranslate_banner") {
                                            BatchRetranslateBanner(
                                                state = batchState,
                                                retryEnabled = !uiState.isBusy,
                                                onCancel = onCancelBatchRetranslation,
                                                onRetryFailed = onRetryFailedBatchBlocks,
                                                onDismiss = onDismissBatchSummary,
                                            )
                                        }
                                    }

                                    // Blocks list
                                    if (uiState.filteredBlocks.isEmpty()) {
                                        item(key = "empty_blocks") {
                                            val hasSearchOrChapterFilter = uiState.searchQuery.isNotBlank() || uiState.selectedSpineIndex != null
                                            val emptyMessage = when {
                                                uiState.searchQuery.isNotBlank() && uiState.selectedSpineIndex != null ->
                                                    "Nenhum bloco encontrado neste capítulo para \"${uiState.searchQuery.trim()}\"."
                                                uiState.searchQuery.isNotBlank() ->
                                                    "Nenhum bloco encontrado para \"${uiState.searchQuery.trim()}\"."
                                                uiState.selectedSpineIndex != null ->
                                                    "Nenhum bloco encontrado neste capítulo com o filtro selecionado."
                                                uiState.filter == ReviewFilter.PENDENTES -> "Nenhum bloco pendente!"
                                                uiState.filter == ReviewFilter.TRADUZIDOS -> "Nenhum bloco traduzido ainda."
                                                else -> "Nenhum bloco disponível."
                                            }
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 40.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                Text(
                                                    text = emptyMessage,
                                                    color = BookconverterTheme.colors.textSecondary,
                                                    fontSize = 14.sp,
                                                )
                                                if (hasSearchOrChapterFilter || uiState.hasActiveFilters) {
                                                    TextButton(
                                                        onClick = onResetFilters,
                                                        modifier = Modifier
                                                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                                                            .semantics { contentDescription = "Limpar filtros e mostrar todos os blocos" },
                                                    ) {
                                                        Text(
                                                            text = "Limpar filtros",
                                                            color = BookconverterTheme.colors.accentText,
                                                            fontWeight = FontWeight.SemiBold,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        items(
                                            items = uiState.filteredBlocks,
                                            key = { "${it.chunkId}_${it.blockInChunkIndex}" },
                                        ) { blockItem ->
                                            val blockKey = "${blockItem.chunkId}:${blockItem.blockInChunkIndex}"
                                            val isBlockRetranslating = uiState.retranslatingBlockKey == blockKey ||
                                                uiState.batchRetranslate.activeBlockKey == blockKey
                                            val canRetranslateBlock = !isBlockRetranslating && !uiState.isBusy
                                            val canEditBlock = !uiState.isBusy
                                            ReviewBlockCard(
                                                item = blockItem,
                                                chapterLabel = chapterLabelFor(blockItem.spineIndex, uiState.chapterTitlesBySpine),
                                                isRetranslating = isBlockRetranslating,
                                                editEnabled = canEditBlock,
                                                retranslateEnabled = canRetranslateBlock,
                                                onEdit = {
                                                    if (uiState.isBusy) return@ReviewBlockCard
                                                    val draft = createReviewBlockEditDraft(blockItem)
                                                    editingChunkId = draft.chunkId
                                                    editingBlockIndex = draft.blockInChunkIndex
                                                    editingGlobalIndex = draft.globalIndex
                                                    editingOriginalText = draft.originalText
                                                    editingIsUntranslated = draft.isUntranslated
                                                    editingInitialText = draft.initialTranslatedText
                                                    editingText = draft.initialTranslatedText
                                                    showDiscardEditConfirm = false
                                                },
                                                onRetranslate = {
                                                    onRetranslateBlock(blockItem.chunkId, blockItem.blockInChunkIndex)
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            ReviewExportTab.EXPORTAR -> Column(Modifier.fillMaxSize()) {
                                HorizontalDivider(color = BookconverterTheme.colors.stroke)

                                ExportTabContent(
                                    uiState = uiState,
                                    exportActionsEnabled = exportActionsEnabled,
                                    onSetExportMode = onSetExportMode,
                                    onOpenBilingualStyle = { showBilingualStyleDialog = true },
                                    onSaveEpub = onSaveEpub,
                                    onShareEpub = onShareEpub,
                                    onUploadToDrive = onUploadToDrive,
                                    onExportDocx = onExportDocx,
                                    onExportPdf = onExportPdf,
                                    onOpenSettings = onOpenSettings,
                                    onClearStatusMessage = onClearStatusMessage,
                                    onClearErrorMessage = onClearErrorMessage,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
                .testTag("review_snackbar_host"),
        ) { data ->
            val isError = (data.visuals as? ReviewSnackbarVisuals)?.isError == true
            Snackbar(
                snackbarData = data,
                containerColor = BookconverterTheme.colors.surface,
                contentColor = BookconverterTheme.colors.textPrimary,
                actionColor = if (isError) {
                    BookconverterTheme.colors.danger
                } else {
                    BookconverterTheme.colors.accentText
                },
                dismissActionContentColor = BookconverterTheme.colors.textSecondary,
            )
        }

        // Bilingual Style Dialog
        if (showBilingualStyleDialog && uiState.exportMode == EpubExportMode.BILINGUAL) {
            BilingualStyleDialog(
                style = uiState.bilingualStyle,
                enabled = exportActionsEnabled,
                onSelectPlacement = onSetBilingualPlacement,
                onSelectPreset = onSetBilingualPreset,
                onSelectOriginalColor = onSetBilingualOriginalColor,
                onSelectTranslatedColor = onSetBilingualTranslatedColor,
                onCustomCssChange = onSetBilingualCustomCss,
                onReset = onResetBilingualStyle,
                onDismiss = { showBilingualStyleDialog = false },
            )
        }

        // Find and Replace Dialog
        if (uiState.findReplace.isOpen) {
            FindAndReplaceDialog(
                state = uiState.findReplace,
                selectedChapterTitle = selectedChapterTitle,
                canApply = !uiState.isBusy &&
                    uiState.findReplace.patternError == null &&
                    uiState.findReplace.affectedBlockCount > 0,
                chapterTitlesBySpine = uiState.chapterTitlesBySpine,
                onFindQueryChange = onFindQueryChange,
                onReplaceTextChange = onReplaceTextChange,
                onUseRegexChange = onFindUseRegexChange,
                onMatchCaseChange = onFindMatchCaseChange,
                onWholeWordChange = onFindWholeWordChange,
                onScopeChange = onFindScopeChange,
                onApply = onApplyFindAndReplace,
                onDismiss = onDismissFindAndReplace,
            )
        }

        // Chapter Selector Dialog
        if (showChapterDialog) {
            AdaptiveFormDialog(
                title = "Selecionar capítulo",
                onDismissRequest = { showChapterDialog = false },
                confirmButton = {
                    TextButton(
                        onClick = { showChapterDialog = false },
                        modifier = Modifier
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .semantics { contentDescription = "Fechar seletor de capítulos" },
                    ) {
                        Text("Fechar", color = BookconverterTheme.colors.accentText, fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = null,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdaptiveSelectableOptionRow(
                        label = "Todos os capítulos (${uiState.totalBlocksCount})",
                        selected = uiState.selectedSpineIndex == null,
                        onClick = {
                            onSetSelectedSpineIndex(null)
                            showChapterDialog = false
                        },
                    )
                    uiState.chapters.forEach { chapter ->
                        AdaptiveSelectableOptionRow(
                            label = "${chapter.title} (${chapter.blockCount})",
                            selected = uiState.selectedSpineIndex == chapter.spineIndex,
                            onClick = {
                                onSetSelectedSpineIndex(chapter.spineIndex)
                                showChapterDialog = false
                            },
                        )
                    }
                }
            }
        }

        // Batch Retranslate Confirmation Dialog
        pendingBatchTargets?.let { targets ->
            val scopeDescription = describeActiveFilterScope(
                filter = uiState.filter,
                selectedChapterTitle = selectedChapterTitle,
                searchQuery = uiState.searchQuery,
            )
            AlertDialog(
                onDismissRequest = { pendingBatchTargets = null },
                containerColor = BookconverterTheme.colors.surface,
                titleContentColor = BookconverterTheme.colors.textPrimary,
                textContentColor = BookconverterTheme.colors.textSecondary,
                shape = RoundedCornerShape(16.dp),
                title = {
                    Text(
                        text = "Retraduzir ${targets.size} blocos?",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 18.sp,
                    )
                },
                text = {
                    val engine = uiState.retranslationEngine
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Escopo ativo: $scopeDescription",
                            color = BookconverterTheme.colors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (engine.isOverridden) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field,
                                )
                                .border(
                                    1.dp,
                                    if (engine.isOverridden) BookconverterTheme.colors.accent else BookconverterTheme.colors.stroke,
                                    RoundedCornerShape(10.dp),
                                )
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (engine.isOverridden) "Motor personalizado" else "Motor da tradução",
                                    color = BookconverterTheme.colors.textTertiary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = engine.compactLabel(),
                                    color = BookconverterTheme.colors.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(
                                onClick = {
                                    if (!uiState.isBusy) {
                                        onOpenRetranslationEnginePicker()
                                        showEnginePickerSheet = true
                                    }
                                },
                                enabled = !uiState.isBusy,
                                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            ) {
                                Text(
                                    text = "Alterar",
                                    color = BookconverterTheme.colors.accentText,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        Text(
                            text = "Os ${targets.size} blocos serão retraduzidos em sequência. Cada bloco concluído é salvo automaticamente e você pode cancelar a qualquer momento.",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                        )
                    }
                },
                confirmButton = {
                    PrimaryButton(
                        onClick = {
                            if (uiState.isBusy) return@PrimaryButton
                            pendingBatchTargets = null
                            onStartBatchRetranslation(targets)
                        },
                        enabled = !uiState.isBusy,
                        modifier = Modifier.semantics {
                            contentDescription = "Confirmar retradução em lote de ${targets.size} blocos"
                        },
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text("Retraduzir", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { pendingBatchTargets = null },
                        modifier = Modifier
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .semantics { contentDescription = "Cancelar confirmação de retradução em lote" },
                    ) {
                        Text("Cancelar", color = BookconverterTheme.colors.textSecondary)
                    }
                },
            )
        }

        // Retranslation Engine Picker Sheet
        if (showEnginePickerSheet && !isReviewResourceMissing(uiState)) {
            RetranslationEnginePickerSheet(
                engine = uiState.retranslationEngine,
                enabled = !uiState.isBusy,
                onSelectProvider = onSelectRetranslationProvider,
                onRetryModels = onRetryRetranslationModels,
                onSelectModel = onSelectRetranslationModel,
                onSelectEffort = onSelectRetranslationEffort,
                onResetToJobDefault = onResetRetranslationEngine,
                onOpenProviders = {
                    showEnginePickerSheet = false
                    onOpenProviders()
                },
                onDismiss = { showEnginePickerSheet = false },
            )
        }

        // Provider privacy consent dialog when switching to an unconsented provider
        uiState.retranslationEngine.pendingConsentProvider?.let { consentProvider ->
            AlertDialog(
                onDismissRequest = onDismissRetranslationConsent,
                containerColor = BookconverterTheme.colors.surface,
                titleContentColor = BookconverterTheme.colors.textPrimary,
                textContentColor = BookconverterTheme.colors.textSecondary,
                shape = RoundedCornerShape(16.dp),
                title = {
                    Text(
                        text = "Enviar trechos para ${consentProvider.label}?",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 18.sp,
                    )
                },
                text = {
                    Column {
                        Text(
                            text = "Os blocos selecionados serão enviados diretamente para ${consentProvider.label} para retradução. O BookConverter não armazena nem intermedeia seu texto.",
                            fontSize = 14.sp,
                            color = BookconverterTheme.colors.textSecondary,
                        )
                        ProviderPrivacyNotice(provider = consentProvider)
                    }
                },
                confirmButton = {
                    PrimaryButton(
                        onClick = onAcceptRetranslationConsent,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text("Continuar", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onDismissRetranslationConsent,
                        modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                    ) {
                        Text("Cancelar", color = BookconverterTheme.colors.textSecondary)
                    }
                },
            )
        }

        // Edit Dialog
        if (editingChunkId != null && !isReviewResourceMissing(uiState)) {
            val hasUnsavedChanges = editingText != editingInitialText
            val requestDismissEditor: () -> Unit = {
                if (hasUnsavedChanges) {
                    showDiscardEditConfirm = true
                } else {
                    editingChunkId = null
                    showDiscardEditConfirm = false
                }
            }
            AdaptiveFormDialog(
                title = "Editar Bloco #$editingGlobalIndex",
                onDismissRequest = requestDismissEditor,
                properties = DialogProperties(dismissOnClickOutside = !hasUnsavedChanges),
                confirmButton = {
                    PrimaryButton(
                        onClick = {
                            if (uiState.isBusy) return@PrimaryButton
                            editingChunkId?.let { chunkId ->
                                onSaveEditedBlock(chunkId, editingBlockIndex, editingText)
                            }
                            editingChunkId = null
                            showDiscardEditConfirm = false
                        },
                        enabled = !uiState.isBusy,
                        modifier = Modifier
                            .semantics { contentDescription = "Salvar edição do bloco" },
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text("Salvar", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = requestDismissEditor,
                        modifier = Modifier
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .semantics { contentDescription = "Cancelar edição do bloco" },
                    ) {
                        Text("Cancelar", color = BookconverterTheme.colors.textSecondary)
                    }
                },
            ) {
                if (editingIsUntranslated) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(BookconverterTheme.colors.warningSoft)
                            .border(1.dp, BookconverterTheme.colors.warning, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "Bloco pendente · ainda não traduzido",
                            fontSize = 12.sp,
                            color = BookconverterTheme.colors.warning,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Text(
                    text = "ORIGINAL",
                    fontSize = 11.sp,
                    color = BookconverterTheme.colors.textTertiary,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp,
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(BookconverterTheme.colors.field)
                        .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(8.dp))
                        .padding(10.dp)
                        .semantics(mergeDescendants = true) {}
                        .testTag("edit_dialog_original_text"),
                ) {
                    Text(
                        text = editingOriginalText,
                        fontSize = 13.sp,
                        color = BookconverterTheme.colors.textPrimary,
                        lineHeight = 18.sp,
                    )
                }
                if (editingIsUntranslated && editingOriginalText.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    AdaptiveOutlinedButton(
                        onClick = { editingText = editingOriginalText },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Copiar texto original para o campo de tradução" },
                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "Copiar original para o editor",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Ajuste o texto traduzido (pt-BR):",
                    fontSize = 12.sp,
                    color = BookconverterTheme.colors.textSecondary,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = editingText,
                    onValueChange = { editingText = it },
                    placeholder = {
                        Text(
                            text = if (editingIsUntranslated) {
                                "Digite a tradução em pt-BR…"
                            } else {
                                "Texto traduzido (pt-BR)…"
                            },
                            fontSize = 13.sp,
                            color = BookconverterTheme.colors.textTertiary,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 220.dp)
                        .testTag("edit_dialog_translation_field"),
                    colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
                    shape = RoundedCornerShape(10.dp),
                )
            }

            if (showDiscardEditConfirm) {
                AlertDialog(
                    onDismissRequest = { showDiscardEditConfirm = false },
                    containerColor = BookconverterTheme.colors.surface,
                    shape = RoundedCornerShape(16.dp),
                    title = {
                        Text(
                            text = "Descartar alterações?",
                            color = BookconverterTheme.colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                        )
                    },
                    text = {
                        Text(
                            text = "Você editou o texto deste bloco. Se sair agora, as alterações não salvas serão perdidas.",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 14.sp,
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showDiscardEditConfirm = false
                                editingChunkId = null
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BookconverterTheme.colors.danger,
                                contentColor = BookconverterTheme.colors.onDanger,
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                                .semantics { contentDescription = "Descartar alterações do bloco" },
                        ) {
                            Text("Descartar", fontWeight = FontWeight.SemiBold)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { showDiscardEditConfirm = false },
                            modifier = Modifier
                                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                                .semantics { contentDescription = "Continuar editando o bloco" },
                        ) {
                            Text("Continuar editando", color = BookconverterTheme.colors.textSecondary)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ReviewTopBar(
    uiState: ReviewExportUiState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("review_top_bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "Voltar", onClick = onBack)
                .semantics { contentDescription = "Voltar" },
            contentAlignment = Alignment.Center,
        ) {
            Text("‹", fontSize = 28.sp, color = BookconverterTheme.colors.textPrimary, fontWeight = FontWeight.Bold)
        }

        Spacer(Modifier.width(8.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = uiState.book?.title ?: "Revisão e Exportação",
                style = MaterialTheme.typography.titleMedium,
                color = BookconverterTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!uiState.book?.author.isNullOrBlank()) {
                Text(
                    text = uiState.book?.author.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = BookconverterTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (!uiState.isLoading && !isReviewResourceMissing(uiState) && uiState.totalBlocksCount > 0) {
            val total = uiState.totalBlocksCount
            val translated = uiState.translatedBlocksCount
            val percentage = ((translated.toFloat() / total.toFloat()) * 100).toInt()
            val isComplete = translated >= total
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isComplete) BookconverterTheme.colors.positiveSoft else BookconverterTheme.colors.accentSoft)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("review_top_bar_progress"),
            ) {
                Text(
                    text = "$translated/$total · $percentage%",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isComplete) BookconverterTheme.colors.positive else BookconverterTheme.colors.accentText,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewPinnedToolbar(
    uiState: ReviewExportUiState,
    selectedChapterTitle: String?,
    filtersExpanded: Boolean,
    onToggleFilters: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSetFilter: (ReviewFilter) -> Unit,
    onOpenChapterDialog: () -> Unit,
    onOpenFindAndReplace: () -> Unit,
    onUndoFindAndReplace: () -> Unit,
    onOpenEnginePicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canModifyBlocks = !uiState.isBusy
    val isChapterSelected = uiState.selectedSpineIndex != null
    val hasStatusFilter = uiState.filter != ReviewFilter.TODOS
    val pendingCount = (uiState.totalBlocksCount - uiState.translatedBlocksCount).coerceAtLeast(0)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 10.dp)
            .testTag("review_pinned_toolbar"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = uiState.searchQuery,
            onValueChange = onSearchQueryChange,
            singleLine = true,
            placeholder = {
                Text(
                    text = "Buscar no original ou na tradução…",
                    fontSize = 13.sp,
                    color = BookconverterTheme.colors.textTertiary,
                )
            },
            trailingIcon = if (uiState.searchQuery.isNotEmpty()) {
                {
                    Box(
                        modifier = Modifier
                            .size(AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .clickable(role = Role.Button, onClickLabel = "Limpar busca") {
                                onSearchQueryChange("")
                            }
                            .semantics { contentDescription = "Limpar busca" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "✕",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }
            } else {
                null
            },
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                .testTag("review_search_field")
                .semantics { contentDescription = "Buscar blocos por palavra-chave" },
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (uiState.chapters.isNotEmpty()) {
                AdaptiveOutlinedButton(
                    onClick = onOpenChapterDialog,
                    modifier = Modifier
                        .widthIn(max = 180.dp)
                        .testTag("review_chapter_selector_button")
                        .semantics {
                            contentDescription = if (selectedChapterTitle != null) {
                                "Filtrar por capítulo. Selecionado: $selectedChapterTitle"
                            } else {
                                "Filtrar por capítulo. Todos os capítulos"
                            }
                        },
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isChapterSelected) BookconverterTheme.colors.accent else BookconverterTheme.colors.stroke,
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isChapterSelected) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field,
                        contentColor = BookconverterTheme.colors.textPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = if (selectedChapterTitle != null) {
                            "$selectedChapterTitle ▾"
                        } else {
                            "Capítulos (${uiState.chapters.size}) ▾"
                        },
                        color = if (isChapterSelected) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (isChapterSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val engine = uiState.retranslationEngine
            val engineLabel = engine.compactLabel()
            AdaptiveOutlinedButton(
                onClick = onOpenEnginePicker,
                enabled = canModifyBlocks,
                modifier = Modifier
                    .widthIn(max = 240.dp)
                    .testTag("review_engine_picker_button")
                    .semantics {
                        contentDescription = if (engine.isOverridden) {
                            "Motor de retradução personalizado: $engineLabel. Toque para alterar"
                        } else {
                            "Motor de retradução: $engineLabel. Toque para alterar"
                        }
                    },
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (engine.isOverridden) BookconverterTheme.colors.accent else BookconverterTheme.colors.stroke,
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (engine.isOverridden) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field,
                    contentColor = if (engine.isOverridden) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "$engineLabel ▾",
                    color = if (engine.isOverridden) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (engine.isOverridden) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            AdaptiveOutlinedButton(
                onClick = onOpenFindAndReplace,
                enabled = canModifyBlocks && uiState.translatedBlocksCount > 0,
                modifier = Modifier
                    .testTag("review_find_replace_button")
                    .semantics { contentDescription = "Localizar e substituir" },
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = BookconverterTheme.colors.field,
                    contentColor = BookconverterTheme.colors.textPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Substituir",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (uiState.findReplace.canUndoLastApply) {
                AdaptiveOutlinedButton(
                    onClick = onUndoFindAndReplace,
                    enabled = canModifyBlocks,
                    modifier = Modifier.testTag("review_undo_find_replace_button"),
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = BookconverterTheme.colors.accentSoft,
                        contentColor = BookconverterTheme.colors.accentText,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Desfazer",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            val filterToggleLabel = when (uiState.filter) {
                ReviewFilter.TODOS -> "Filtros"
                ReviewFilter.PENDENTES -> "Pendentes"
                ReviewFilter.TRADUZIDOS -> "Traduzidos"
            }
            val filterHighlight = filtersExpanded || hasStatusFilter
            AdaptiveOutlinedButton(
                onClick = onToggleFilters,
                modifier = Modifier
                    .testTag("review_filters_toggle")
                    .semantics {
                        contentDescription = "Filtros de status"
                        stateDescription = if (filtersExpanded) "Expandido" else "Recolhido"
                    },
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (filterHighlight) BookconverterTheme.colors.accent else BookconverterTheme.colors.stroke,
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (filterHighlight) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field,
                    contentColor = BookconverterTheme.colors.textPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "$filterToggleLabel ${if (filtersExpanded) "▴" else "▾"}",
                    color = if (filterHighlight) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (filterHighlight) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }

        if (filtersExpanded) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .testTag("review_filter_pills_row"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AdaptiveFilterPill(
                    label = "Todos (${uiState.totalBlocksCount})",
                    selected = uiState.filter == ReviewFilter.TODOS,
                    onClick = { onSetFilter(ReviewFilter.TODOS) },
                    shape = RoundedCornerShape(12.dp),
                    unselectedContainerColor = BookconverterTheme.colors.field,
                    selectedContentColor = BookconverterTheme.colors.textPrimary,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                )

                AdaptiveFilterPill(
                    label = "Pendentes ($pendingCount)",
                    selected = uiState.filter == ReviewFilter.PENDENTES,
                    onClick = { onSetFilter(ReviewFilter.PENDENTES) },
                    shape = RoundedCornerShape(12.dp),
                    unselectedContainerColor = BookconverterTheme.colors.field,
                    selectedContentColor = BookconverterTheme.colors.textPrimary,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                )

                AdaptiveFilterPill(
                    label = "Traduzidos (${uiState.translatedBlocksCount})",
                    selected = uiState.filter == ReviewFilter.TRADUZIDOS,
                    onClick = { onSetFilter(ReviewFilter.TRADUZIDOS) },
                    shape = RoundedCornerShape(12.dp),
                    unselectedContainerColor = BookconverterTheme.colors.field,
                    selectedContentColor = BookconverterTheme.colors.textPrimary,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ExportTabContent(
    uiState: ReviewExportUiState,
    exportActionsEnabled: Boolean,
    onSetExportMode: (EpubExportMode) -> Unit,
    onOpenBilingualStyle: () -> Unit,
    onSaveEpub: () -> Unit,
    onShareEpub: () -> Unit,
    onUploadToDrive: (String) -> Unit,
    onExportDocx: () -> Unit,
    onExportPdf: () -> Unit,
    onOpenSettings: () -> Unit,
    onClearStatusMessage: () -> Unit,
    onClearErrorMessage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.testTag("review_export_list"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "export_card") {
            M3Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = BookconverterTheme.colors.surface,
                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = "Exportar tradução",
                        style = MaterialTheme.typography.titleMedium,
                        color = BookconverterTheme.colors.textPrimary,
                    )

                    Spacer(Modifier.height(10.dp))

                    val total = uiState.totalBlocksCount
                    val translated = uiState.translatedBlocksCount
                    val progressFraction = if (total > 0) translated.toFloat() / total.toFloat() else 0f
                    val percentage = (progressFraction * 100).toInt()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$translated / $total blocos",
                            fontSize = 13.sp,
                            color = BookconverterTheme.colors.textSecondary,
                        )
                        Text(
                            text = "$percentage%",
                            fontSize = 13.sp,
                            color = if (progressFraction >= 1f) BookconverterTheme.colors.positive else BookconverterTheme.colors.accentText,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Spacer(Modifier.height(8.dp))

                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = BookconverterTheme.colors.accent,
                        trackColor = BookconverterTheme.colors.field,
                    )

                    Spacer(Modifier.height(16.dp))

                    // EPUB Subsection
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "EPUB",
                            style = MaterialTheme.typography.titleSmall,
                            color = BookconverterTheme.colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(BookconverterTheme.colors.accentSoft)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = ReviewEpubExportNaming.badgeLabel(uiState.exportMode),
                                fontSize = 11.sp,
                                color = BookconverterTheme.colors.accentText,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    Text(
                        text = "O modo de idioma se aplica apenas à exportação em EPUB.",
                        fontSize = 12.sp,
                        color = BookconverterTheme.colors.textSecondary,
                    )

                    Spacer(Modifier.height(10.dp))

                    AdaptiveTwoColumnRow(
                        modifier = Modifier.selectableGroup(),
                        first = { itemModifier ->
                            AdaptiveFilterPill(
                                label = "Apenas pt-BR",
                                selected = uiState.exportMode == EpubExportMode.MONOLINGUAL,
                                onClick = { onSetExportMode(EpubExportMode.MONOLINGUAL) },
                                enabled = exportActionsEnabled,
                                modifier = itemModifier,
                                shape = RoundedCornerShape(10.dp),
                                unselectedContainerColor = BookconverterTheme.colors.field,
                                selectedContentColor = BookconverterTheme.colors.textPrimary,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            )
                        },
                        second = { itemModifier ->
                            AdaptiveFilterPill(
                                label = "Bilíngue",
                                selected = uiState.exportMode == EpubExportMode.BILINGUAL,
                                onClick = { onSetExportMode(EpubExportMode.BILINGUAL) },
                                enabled = exportActionsEnabled,
                                modifier = itemModifier,
                                shape = RoundedCornerShape(10.dp),
                                unselectedContainerColor = BookconverterTheme.colors.field,
                                selectedContentColor = BookconverterTheme.colors.textPrimary,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            )
                        },
                    )

                    Spacer(Modifier.height(12.dp))

                    val saveEpubLabel = ReviewEpubExportNaming.saveButtonLabel(uiState.exportMode)
                    val saveEpubDescription = ReviewEpubExportNaming.saveContentDescription(uiState.exportMode)
                    val shareEpubLabel = ReviewEpubExportNaming.shareButtonLabel(uiState.exportMode)
                    val shareEpubDescription = ReviewEpubExportNaming.shareContentDescription(uiState.exportMode)
                    val driveEpubLabel = ReviewEpubExportNaming.driveButtonLabel(uiState.exportMode)
                    val driveEpubDescription = ReviewEpubExportNaming.driveContentDescription(uiState.exportMode)

                    AdaptiveTwoColumnRow(
                        first = { itemModifier ->
                            PrimaryButton(
                                onClick = onSaveEpub,
                                modifier = itemModifier
                                    .testTag("export_save_epub_button")
                                    .semantics { contentDescription = saveEpubDescription },
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                shape = RoundedCornerShape(10.dp),
                                enabled = exportActionsEnabled,
                            ) {
                                Text(
                                    text = saveEpubLabel,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        },
                        second = { itemModifier ->
                            AdaptiveOutlinedButton(
                                onClick = onShareEpub,
                                modifier = itemModifier
                                    .testTag("export_share_epub_button")
                                    .semantics { contentDescription = shareEpubDescription },
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                                shape = RoundedCornerShape(10.dp),
                                enabled = exportActionsEnabled,
                            ) {
                                Text(
                                    text = shareEpubLabel,
                                    color = BookconverterTheme.colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        },
                    )

                    if (uiState.exportMode == EpubExportMode.BILINGUAL) {
                        Spacer(Modifier.height(10.dp))
                        BilingualStyleSummaryRow(
                            style = uiState.bilingualStyle,
                            enabled = exportActionsEnabled,
                            onOpenEditor = onOpenBilingualStyle,
                        )
                    }

                    if (uiState.isDriveConnected) {
                        Spacer(Modifier.height(10.dp))
                        AdaptiveOutlinedButton(
                            onClick = { onUploadToDrive("EPUB") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_drive_epub_button")
                                .semantics { contentDescription = driveEpubDescription },
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                            shape = RoundedCornerShape(10.dp),
                            enabled = exportActionsEnabled,
                        ) {
                            Text(
                                text = driveEpubLabel,
                                color = BookconverterTheme.colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider(color = BookconverterTheme.colors.stroke)
                    Spacer(Modifier.height(14.dp))

                    // pt-BR Only Subsection (DOCX & PDF)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Outros formatos",
                            style = MaterialTheme.typography.titleSmall,
                            color = BookconverterTheme.colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(BookconverterTheme.colors.field)
                                .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Apenas pt-BR",
                                fontSize = 11.sp,
                                color = BookconverterTheme.colors.textSecondary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    Text(
                        text = "DOCX e PDF exportam sempre apenas a tradução em pt-BR.",
                        fontSize = 12.sp,
                        color = BookconverterTheme.colors.textSecondary,
                    )

                    Spacer(Modifier.height(10.dp))

                    AdaptiveTwoColumnRow(
                        first = { itemModifier ->
                            AdaptiveOutlinedButton(
                                onClick = onExportDocx,
                                modifier = itemModifier.semantics {
                                    contentDescription = "Exportar DOCX apenas em pt-BR"
                                },
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                                shape = RoundedCornerShape(10.dp),
                                enabled = exportActionsEnabled,
                            ) {
                                Text(
                                    text = "Exportar DOCX",
                                    color = BookconverterTheme.colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        },
                        second = { itemModifier ->
                            AdaptiveOutlinedButton(
                                onClick = onExportPdf,
                                modifier = itemModifier.semantics {
                                    contentDescription = "Exportar PDF apenas em pt-BR"
                                },
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                                shape = RoundedCornerShape(10.dp),
                                enabled = exportActionsEnabled,
                            ) {
                                Text(
                                    text = "Exportar PDF",
                                    color = BookconverterTheme.colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        },
                    )

                    if (uiState.isDriveConnected) {
                        Spacer(Modifier.height(10.dp))
                        AdaptiveOutlinedButton(
                            onClick = { onUploadToDrive("PDF") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_drive_pdf_button")
                                .semantics { contentDescription = "Enviar PDF apenas em pt-BR para o Google Drive" },
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                            shape = RoundedCornerShape(10.dp),
                            enabled = exportActionsEnabled,
                        ) {
                            Text(
                                text = "Enviar PDF p/ Drive",
                                color = BookconverterTheme.colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                            )
                        }
                    } else {
                        Spacer(Modifier.height(16.dp))
                        HorizontalDivider(color = BookconverterTheme.colors.stroke)
                        Spacer(Modifier.height(14.dp))
                        GoogleDriveDisconnectedPrompt(
                            enabled = exportActionsEnabled,
                            onOpenSettings = onOpenSettings,
                        )
                    }

                    if (uiState.isExporting) {
                        Spacer(Modifier.height(14.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = BookconverterTheme.colors.accent,
                                strokeWidth = 2.dp,
                            )
                            Text(
                                text = uiState.exportProgressLabel ?: "Exportando…",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 13.sp,
                            )
                        }
                    }

                    // Validation Report Banner
                    uiState.exportReport?.let { report ->
                        val reportMode = uiState.exportReportMode ?: uiState.exportMode
                        Spacer(Modifier.height(14.dp))
                        if (report.valid) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(BookconverterTheme.colors.positiveSoft)
                                    .border(1.dp, BookconverterTheme.colors.positive, RoundedCornerShape(8.dp))
                                    .padding(12.dp),
                            ) {
                                Text(
                                    text = ReviewEpubExportNaming.validationBannerText(reportMode, report),
                                    color = BookconverterTheme.colors.positive,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(BookconverterTheme.colors.dangerSoft)
                                    .border(1.dp, BookconverterTheme.colors.danger, RoundedCornerShape(8.dp))
                                    .padding(12.dp),
                            ) {
                                Text(
                                    text = "Aviso na validação do EPUB: ${report.issues.joinToString("; ")}",
                                    color = BookconverterTheme.colors.danger,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Status message banner
        uiState.statusMessage?.let { status ->
            item(key = "status_banner") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(BookconverterTheme.colors.positiveSoft)
                        .border(1.dp, BookconverterTheme.colors.positive, RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(status, color = BookconverterTheme.colors.positive, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clickable(role = Role.Button, onClickLabel = "Fechar") { onClearStatusMessage() }
                                .semantics { contentDescription = "Fechar mensagem de status" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("✕", color = BookconverterTheme.colors.positive, fontSize = 14.sp)
                        }
                    }
                }
            }
        }

        // Error message banner
        uiState.errorMessage?.let { error ->
            item(key = "error_banner") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(BookconverterTheme.colors.dangerSoft)
                        .border(1.dp, BookconverterTheme.colors.danger, RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(error, color = BookconverterTheme.colors.danger, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clickable(role = Role.Button, onClickLabel = "Fechar") { onClearErrorMessage() }
                                .semantics { contentDescription = "Fechar mensagem de erro" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("✕", color = BookconverterTheme.colors.danger, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GoogleDriveDisconnectedPrompt(
    enabled: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("drive_disconnected_prompt")
            .clip(RoundedCornerShape(10.dp))
            .background(BookconverterTheme.colors.field.copy(alpha = 0.65f))
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Google Drive não conectado",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = BookconverterTheme.colors.textPrimary,
        )
        Text(
            text = "Conecte sua conta do Google Drive em Ajustes para enviar arquivos EPUB e PDF diretamente.",
            fontSize = 12.sp,
            color = BookconverterTheme.colors.textSecondary,
        )
        AdaptiveOutlinedButton(
            onClick = onOpenSettings,
            enabled = enabled,
            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = BookconverterTheme.colors.accentSoft,
                contentColor = BookconverterTheme.colors.accentText,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("drive_open_settings_button")
                .semantics { contentDescription = "Abrir Ajustes para conectar o Google Drive" },
        ) {
            Text(
                text = "Conectar em Ajustes",
                color = BookconverterTheme.colors.accentText,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun MissingReviewResourceCard(
    copy: MissingReviewResourceCopy,
    onBack: () -> Unit,
) {
    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp),
        shape = RoundedCornerShape(16.dp),
        color = BookconverterTheme.colors.surface,
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = copy.title,
                style = MaterialTheme.typography.titleMedium,
                color = BookconverterTheme.colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = copy.message,
                style = MaterialTheme.typography.bodyMedium,
                color = BookconverterTheme.colors.textSecondary,
            )
            Spacer(Modifier.height(4.dp))
            PrimaryButton(
                onClick = onBack,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = copy.actionLabel },
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(copy.actionLabel, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

internal data class MissingReviewResourceCopy(
    val title: String,
    val message: String,
    val actionLabel: String = "Voltar à biblioteca",
)

internal fun isReviewResourceMissing(state: ReviewExportUiState): Boolean = !state.isLoading && (state.job == null || state.book == null)

internal fun missingReviewResourceCopy(
    jobMissing: Boolean,
    bookMissing: Boolean,
): MissingReviewResourceCopy = if (jobMissing) {
    MissingReviewResourceCopy(
        title = "Tradução não encontrada",
        message = "Esta tradução foi removida ou não está mais disponível no aparelho. Volte à biblioteca para abrir outro livro ou iniciar uma nova tradução.",
    )
} else if (bookMissing) {
    MissingReviewResourceCopy(
        title = "Livro não encontrado",
        message = "O livro associado a esta tradução foi removido ou não está mais disponível no aparelho. Volte à biblioteca para escolher outro título.",
    )
} else {
    MissingReviewResourceCopy(
        title = "Registro indisponível",
        message = "Não foi possível carregar os dados desta tradução. Volte à biblioteca para continuar.",
    )
}

@Composable
private fun BatchRetranslateBanner(
    state: BatchRetranslateState,
    retryEnabled: Boolean,
    onCancel: () -> Unit,
    onRetryFailed: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = BookconverterTheme.colors
    if (state.isRunning) {
        val progress = if (state.totalCount > 0) {
            (state.completedCount.toFloat() / state.totalCount.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val countLabel = "${state.completedCount} de ${state.totalCount} blocos"
        M3Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.accent),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Retraduzindo em lote…",
                        color = colors.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    )
                    Text(
                        text = countLabel,
                        color = colors.accentText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .semantics {
                            contentDescription = "Progresso da retradução em lote: $countLabel"
                        },
                    color = colors.accent,
                    trackColor = colors.field,
                )

                if (state.hasFailures) {
                    Text(
                        text = "${state.failedBlockKeys.size} falha(s) registrada(s) até o momento.",
                        color = colors.warning,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                AdaptiveOutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Cancelar retradução em lote" },
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    border = BorderStroke(1.dp, colors.danger),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.dangerSoft,
                        contentColor = colors.danger,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = "Cancelar",
                        color = colors.danger,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    } else if (state.isFinished) {
        val isError = state.fatalErrorMessage != null
        val isWarning = !isError && (state.hasFailures || state.cancelled)
        val containerColor = when {
            isError -> colors.dangerSoft
            isWarning -> colors.warningSoft
            else -> colors.positiveSoft
        }
        val borderColor = when {
            isError -> colors.danger
            isWarning -> colors.warning
            else -> colors.positive
        }
        val contentColor = borderColor
        val summaryText = batchRetranslateSummaryText(state)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(containerColor)
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = summaryText,
                        color = contentColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(role = Role.Button, onClickLabel = "Fechar") { onDismiss() }
                            .semantics { contentDescription = "Fechar resumo da retradução em lote" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("✕", color = contentColor, fontSize = 14.sp)
                    }
                }

                if (state.hasFailures) {
                    PrimaryButton(
                        onClick = onRetryFailed,
                        enabled = retryEnabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = "Tentar novamente os ${state.failedBlockKeys.size} blocos que falharam"
                            },
                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(
                            text = "Tentar falhos novamente",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewBlockCard(
    item: ReviewBlockItem,
    chapterLabel: String,
    isRetranslating: Boolean,
    editEnabled: Boolean,
    retranslateEnabled: Boolean,
    onEdit: () -> Unit,
    onRetranslate: () -> Unit,
) {
    val isTranslated = !item.translatedText.isNullOrBlank()

    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = BookconverterTheme.colors.surface,
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header: Block Index, Chapter Label, and Status Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Bloco #${item.globalIndex}",
                        fontSize = 14.sp,
                        color = BookconverterTheme.colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = "· $chapterLabel",
                        fontSize = 12.sp,
                        color = BookconverterTheme.colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (isTranslated) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(BookconverterTheme.colors.positiveSoft)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "Traduzido",
                            fontSize = 11.sp,
                            color = BookconverterTheme.colors.positive,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                } else if (item.status == ChunkStatus.FAILED.name) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(BookconverterTheme.colors.dangerSoft)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "Falhou",
                            fontSize = 11.sp,
                            color = BookconverterTheme.colors.danger,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(BookconverterTheme.colors.warningSoft)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "Pendente",
                            fontSize = 11.sp,
                            color = BookconverterTheme.colors.warning,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Original Block Section
            Text(
                text = "ORIGINAL",
                fontSize = 11.sp,
                color = BookconverterTheme.colors.textTertiary,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            )
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(BookconverterTheme.colors.field)
                    .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(8.dp))
                    .padding(12.dp),
            ) {
                Text(
                    text = item.originalText,
                    fontSize = 13.sp,
                    color = BookconverterTheme.colors.textPrimary,
                    lineHeight = 18.sp,
                )
            }

            Spacer(Modifier.height(10.dp))

            // pt-BR Translation Section
            Text(
                text = "TRADUÇÃO (PT-BR)",
                fontSize = 11.sp,
                color = BookconverterTheme.colors.textTertiary,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            )
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(BookconverterTheme.colors.field)
                    .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(8.dp))
                    .padding(12.dp),
            ) {
                if (isTranslated) {
                    Text(
                        text = item.translatedText.orEmpty(),
                        fontSize = 13.sp,
                        color = BookconverterTheme.colors.textPrimary,
                        lineHeight = 18.sp,
                    )
                } else if (!item.errorMessage.isNullOrBlank()) {
                    Text(
                        text = "Falha na tradução: ${item.errorMessage}",
                        fontSize = 13.sp,
                        color = BookconverterTheme.colors.danger,
                        lineHeight = 18.sp,
                    )
                } else {
                    Text(
                        text = "(Bloco ainda não traduzido)",
                        fontSize = 13.sp,
                        color = BookconverterTheme.colors.textTertiary,
                        fontStyle = FontStyle.Italic,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Action Buttons Row (stacks vertically on narrow widths or large font scale)
            AdaptiveTwoColumnRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 10.dp,
                first = { itemModifier ->
                    AdaptiveOutlinedButton(
                        onClick = onEdit,
                        enabled = editEnabled,
                        modifier = itemModifier
                            .semantics { contentDescription = "Editar bloco #${item.globalIndex}" },
                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text("Editar", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                },
                second = { itemModifier ->
                    PrimaryButton(
                        onClick = onRetranslate,
                        modifier = itemModifier
                            .semantics { contentDescription = "Retraduzir bloco #${item.globalIndex}" },
                        shape = RoundedCornerShape(8.dp),
                        enabled = retranslateEnabled,
                    ) {
                        if (isRetranslating) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = BookconverterTheme.colors.textTertiary,
                                )
                                Text("Retraduzindo…", fontSize = 12.sp)
                            }
                        } else {
                            Text("Retraduzir", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindAndReplaceDialog(
    state: FindReplaceState,
    selectedChapterTitle: String?,
    canApply: Boolean,
    chapterTitlesBySpine: Map<Int, String>,
    onFindQueryChange: (String) -> Unit,
    onReplaceTextChange: (String) -> Unit,
    onUseRegexChange: (Boolean) -> Unit,
    onMatchCaseChange: (Boolean) -> Unit,
    onWholeWordChange: (Boolean) -> Unit,
    onScopeChange: (FindReplaceScope) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    AdaptiveFormDialog(
        title = "Localizar e substituir",
        onDismissRequest = {
            if (!state.isApplying) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = !state.isApplying,
            dismissOnClickOutside = !state.isApplying,
        ),
        confirmButton = {
            PrimaryButton(
                onClick = onApply,
                enabled = canApply,
                modifier = Modifier.testTag("find_replace_apply_button"),
            ) {
                if (state.isApplying) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = BookconverterTheme.colors.textTertiary,
                        )
                        Text("Aplicando…", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Text(
                        text = if (state.totalMatches > 0) {
                            "Aplicar (${state.totalMatches})"
                        } else {
                            "Aplicar"
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.isApplying,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                Text("Cancelar", color = BookconverterTheme.colors.textSecondary)
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Altera apenas o texto traduzido, preservando tags HTML e formatação inline.",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 12.sp,
            )

            OutlinedTextField(
                value = state.findQuery,
                onValueChange = onFindQueryChange,
                label = { Text("Localizar") },
                placeholder = { Text("Termo ou padrão…") },
                singleLine = true,
                isError = state.patternError != null,
                colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            )

            OutlinedTextField(
                value = state.replaceText,
                onValueChange = onReplaceTextChange,
                label = { Text("Substituir por") },
                placeholder = { Text("Novo texto (pode ficar vazio)") },
                singleLine = true,
                colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            )

            // Match options (independent checkboxes)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AdaptiveToggleChip(
                    label = "Diferenciar maiúsculas",
                    checked = state.matchCase,
                    onCheckedChange = onMatchCaseChange,
                    enabled = !state.isApplying,
                    singleLine = false,
                )
                AdaptiveToggleChip(
                    label = "Palavra inteira",
                    checked = state.wholeWord,
                    onCheckedChange = onWholeWordChange,
                    enabled = !state.isApplying,
                    singleLine = false,
                )
                AdaptiveToggleChip(
                    label = "Regex",
                    checked = state.useRegex,
                    onCheckedChange = onUseRegexChange,
                    enabled = !state.isApplying,
                    singleLine = false,
                )
            }

            // Scope selector
            if (selectedChapterTitle != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Escopo",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AdaptiveFilterPill(
                            label = "Capítulo atual",
                            selected = state.scope == FindReplaceScope.CURRENT_CHAPTER,
                            onClick = { onScopeChange(FindReplaceScope.CURRENT_CHAPTER) },
                            shape = RoundedCornerShape(10.dp),
                            unselectedContainerColor = BookconverterTheme.colors.field,
                            selectedContentColor = BookconverterTheme.colors.textPrimary,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        )
                        AdaptiveFilterPill(
                            label = "Livro inteiro",
                            selected = state.scope == FindReplaceScope.ALL_BOOK,
                            onClick = { onScopeChange(FindReplaceScope.ALL_BOOK) },
                            shape = RoundedCornerShape(10.dp),
                            unselectedContainerColor = BookconverterTheme.colors.field,
                            selectedContentColor = BookconverterTheme.colors.textPrimary,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            // Validation error or match count summary
            val patternError = state.patternError
            if (patternError != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(BookconverterTheme.colors.dangerSoft)
                        .border(1.dp, BookconverterTheme.colors.danger, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                ) {
                    Text(
                        text = patternError,
                        color = BookconverterTheme.colors.danger,
                        fontSize = 12.sp,
                    )
                }
            } else if (state.findQuery.isNotEmpty()) {
                Text(
                    text = if (state.totalMatches == 0) {
                        "Nenhuma ocorrência encontrada nos blocos traduzidos."
                    } else {
                        "${state.totalMatches} ocorrência(s) em ${state.affectedBlockCount} bloco(s)"
                    },
                    color = if (state.totalMatches > 0) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            // Live preview list (rendered directly inside AdaptiveFormDialog's single scroll container)
            if (state.previewItems.isNotEmpty()) {
                val visiblePreview = state.previewItems.take(FIND_REPLACE_MAX_PREVIEW_ITEMS)
                val overflowCount = (state.affectedBlockCount - visiblePreview.size).coerceAtLeast(0)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    visiblePreview.forEach { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(BookconverterTheme.colors.field)
                                .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "#${item.globalIndex} · ${chapterLabelFor(item.spineIndex, chapterTitlesBySpine)} (${item.matchCount}×)",
                                color = BookconverterTheme.colors.textTertiary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Antes: ${item.beforeSnippet}",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Depois: ${item.afterSnippet}",
                                color = BookconverterTheme.colors.positive,
                                fontSize = 12.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (overflowCount > 0) {
                        Text(
                            text = "+ $overflowCount bloco(s) adicional(is) serão atualizados ao aplicar.",
                            color = BookconverterTheme.colors.textTertiary,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RetranslationEnginePickerSheet(
    engine: ReviewRetranslationEngineState,
    enabled: Boolean,
    onSelectProvider: (Provider) -> Unit,
    onRetryModels: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectEffort: (String?) -> Unit,
    onResetToJobDefault: () -> Unit,
    onOpenProviders: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showModelPicker by rememberSaveable { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 28.dp),
        ) {
            item(key = "engine_picker_content") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Motor de retradução",
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 22.sp,
                        fontFamily = Serif,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Aplica-se apenas às retraduções desta sessão de revisão, sem alterar o histórico da tradução original.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )

                    TranslationProviderSection(
                        availableProviders = engine.availableProviders,
                        selectedProvider = engine.activeProvider,
                        onSelectProvider = onSelectProvider,
                        onOpenProviders = onOpenProviders,
                        enabled = enabled,
                    )

                    if (engine.activeProvider != null) {
                        TranslationModelSection(
                            models = engine.models,
                            selectedModel = engine.activeModel,
                            onRetryModels = onRetryModels,
                            onOpenModelPicker = { showModelPicker = true },
                            enabled = enabled,
                        )

                        TranslationEffortSection(
                            selectedEffort = engine.activeEffort,
                            rejectedEfforts = engine.rejectedEfforts,
                            onSelectEffort = onSelectEffort,
                            enabled = enabled,
                            helperText = "Se o modelo rejeitar o esforço escolhido, a retradução tenta novamente automaticamente sem esse parâmetro.",
                        )
                    }

                    if (engine.isOverridden) {
                        Spacer(Modifier.height(16.dp))
                        AdaptiveOutlinedButton(
                            onClick = onResetToJobDefault,
                            enabled = enabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("review_engine_reset_default_button"),
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = BookconverterTheme.colors.accentSoft,
                                contentColor = BookconverterTheme.colors.accentText,
                            ),
                        ) {
                            Text(
                                text = "Restaurar padrão da tradução",
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    PrimaryButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Concluir", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    if (showModelPicker && engine.models is Models.Ready) {
        TranslationModelPickerSheet(
            modelIds = engine.models.ids,
            selectedModel = engine.activeModel,
            onSelectModel = onSelectModel,
            onDismiss = { showModelPicker = false },
        )
    }
}
