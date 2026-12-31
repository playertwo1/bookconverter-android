package io.github.playertwo1.bookconverter.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.core.metadata.parsePendingReview
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookAuthor
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentMode
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFilterPill
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.BookDeleteImpact
import io.github.playertwo1.bookconverter.ui.components.DeleteBookConfirmDialog
import io.github.playertwo1.bookconverter.ui.languageLabel
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.EditorialActionPillButton
import io.github.playertwo1.bookconverter.ui.theme.EditorialBookCover
import io.github.playertwo1.bookconverter.ui.theme.EditorialDivider
import io.github.playertwo1.bookconverter.ui.theme.EditorialEmptyState
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.EditorialStatusPill
import io.github.playertwo1.bookconverter.ui.theme.EditorialTone
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterCheckboxColors
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import androidx.compose.material3.Surface as M3Surface

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    onOpenBook: (Long) -> Unit,
    onOpenSeries: (Long) -> Unit = {},
    onBatchTranslate: (List<Long>) -> Unit = {},
    onReviewExport: (Long) -> Unit = {},
    onOpenActivity: () -> Unit = {},
    onOpenQuickTranslate: () -> Unit = {},
    onConvertPdf: () -> Unit = {},
    onOpenScannedPdf: () -> Unit = {},
    onOpenProviders: () -> Unit = {},
    restoreBannerMessage: String? = null,
    onDismissRestoreBanner: () -> Unit = {},
    externalMessage: String? = null,
    onConsumeExternalMessage: () -> Unit = {},
    vm: LibraryViewModel = viewModel(),
) {
    val bookItems by vm.bookItems.collectAsStateWithLifecycle()
    val visibleItems by vm.visibleBookItems.collectAsStateWithLifecycle()
    val authorsByBookId by vm.authorsByBookId.collectAsStateWithLifecycle()
    val seriesById by vm.seriesById.collectAsStateWithLifecycle()
    val viewMode by vm.viewMode.collectAsStateWithLifecycle()
    val authorGroups = if (viewMode == LibraryViewMode.AUTORES) {
        vm.authorGroups.collectAsStateWithLifecycle().value
    } else {
        emptyList()
    }
    val seriesGroups = if (viewMode == LibraryViewMode.SERIES) {
        vm.seriesGroups.collectAsStateWithLifecycle().value
    } else {
        emptyList()
    }
    val expandedAuthorKeys by vm.expandedAuthorKeys.collectAsStateWithLifecycle()
    val expandedSeriesKeys by vm.expandedSeriesKeys.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val messageSeverity by vm.messageSeverity.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val importProgress by vm.importProgress.collectAsStateWithLifecycle()
    val importActivatedSelection by vm.importActivatedSelection.collectAsStateWithLifecycle()
    val deletingBookId by vm.deletingBookId.collectAsStateWithLifecycle()
    val hasConfiguredProvider by vm.hasConfiguredProvider.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val enrichmentMode by vm.enrichmentMode.collectAsStateWithLifecycle()
    val retryingBookIds by vm.retryingBookIds.collectAsStateWithLifecycle()

    var pendingDeleteBookId by rememberSaveable { mutableStateOf<Long?>(null) }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    var headerMenuExpanded by remember { mutableStateOf(false) }
    var attentionIndex by rememberSaveable { mutableStateOf(0) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            vm.importMultiple(uris) { bookId ->
                vm.clearSelection()
                onOpenBook(bookId)
            }
        }
    }

    BackHandler(enabled = selection.active) {
        vm.clearSelection()
    }

    DisposableEffect(Unit) {
        onDispose {
            vm.clearSelection()
        }
    }

    LifecycleResumeEffect(vm) {
        vm.refreshProviderReadiness()
        onPauseOrDispose {}
    }

    LaunchedEffect(externalMessage) {
        if (!externalMessage.isNullOrBlank()) {
            vm.showMessage(externalMessage)
            onConsumeExternalMessage()
        }
    }

    val spacing = BookconverterTheme.spacing
    val colors = BookconverterTheme.colors
    val radii = BookconverterTheme.radii
    val typography = BookconverterTheme.typography
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()

    val recentListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val authorListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val seriesListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val activeListState = when (viewMode) {
        LibraryViewMode.RECENTES -> recentListState
        LibraryViewMode.AUTORES -> authorListState
        LibraryViewMode.SERIES -> seriesListState
    }
    val listAlpha = remember { Animatable(1f) }
    var lastAnimatedMode by remember { mutableStateOf(viewMode) }
    LaunchedEffect(viewMode, reducedMotion) {
        if (viewMode != lastAnimatedMode) {
            lastAnimatedMode = viewMode
            val duration = motion.durationOrZero(motion.stateChangeMs, reducedMotion)
            if (duration == 0) {
                listAlpha.snapTo(1f)
            } else {
                listAlpha.snapTo(0.25f)
                listAlpha.animateTo(1f, animationSpec = tween(durationMillis = duration))
            }
        }
    }

    val translatedCount = bookItems.count { it.hasCompletedTranslation }
    val pendingCount = bookItems.size - translatedCount
    val visibleIds = visibleItems.map { it.book.id }
    val allVisibleSelected = visibleIds.isNotEmpty() && visibleIds.all { selection.isSelected(it) }
    val hasActiveFilterOrSearch = filter != LibraryFilter.ALL || searchQuery.isNotBlank()

    AdaptiveInsetContainer(includeIme = false) {
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = activeListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = spacing.md,
                    end = spacing.md,
                    top = spacing.md,
                    bottom = if (selection.active) 176.dp else spacing.navBarClearance,
                ),
            ) {
                item(key = "library-header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    ) {
                        Text(
                            text = "Minha Biblioteca",
                            style = typography.editorialDisplay,
                            color = colors.textPrimary,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { heading() },
                        )
                        if (bookItems.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    val closing = searchExpanded || searchQuery.isNotEmpty()
                                    if (closing) vm.setSearchQuery("")
                                    searchExpanded = !closing
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = spacing.touchTarget, minHeight = spacing.touchTarget)
                                    .semantics {
                                        contentDescription = if (searchExpanded || searchQuery.isNotEmpty()) "Fechar busca" else "Buscar na biblioteca"
                                    },
                            ) {
                                Icon(
                                    imageVector = EditorialIcons.Search,
                                    contentDescription = null,
                                    tint = if (searchExpanded || searchQuery.isNotEmpty()) colors.accentText else colors.textPrimary,
                                )
                            }
                        }
                        Box {
                            IconButton(
                                onClick = { headerMenuExpanded = true },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = spacing.touchTarget, minHeight = spacing.touchTarget)
                                    .semantics { contentDescription = "Mais opções da biblioteca" },
                            ) {
                                Icon(
                                    imageVector = EditorialIcons.MoreVert,
                                    contentDescription = null,
                                    tint = colors.textPrimary,
                                )
                            }
                            DropdownMenu(
                                expanded = headerMenuExpanded,
                                onDismissRequest = { headerMenuExpanded = false },
                            ) {
                                if (bookItems.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(if (selection.active) "Cancelar seleção" else "Selecionar livros")
                                        },
                                        onClick = {
                                            headerMenuExpanded = false
                                            vm.toggleSelectionMode()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Converter PDF em EPUB") },
                                    onClick = {
                                        headerMenuExpanded = false
                                        onConvertPdf()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("PDF escaneado → PDF editável") },
                                    onClick = {
                                        headerMenuExpanded = false
                                        onOpenScannedPdf()
                                    },
                                )
                                if (!hasConfiguredProvider) {
                                    DropdownMenuItem(
                                        text = { Text("Configurar provedor de IA") },
                                        onClick = {
                                            headerMenuExpanded = false
                                            onOpenProviders()
                                        },
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(spacing.md))
                }

                restoreBannerMessage?.let { banner ->
                    item(key = "restore-banner") {
                        M3Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = spacing.md),
                            color = colors.surface,
                            shape = RoundedCornerShape(radii.card),
                            border = BorderStroke(1.dp, colors.positive.copy(alpha = 0.5f)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = spacing.md, top = spacing.xs, end = spacing.xs, bottom = spacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = banner,
                                    color = colors.positive,
                                    style = typography.authorText,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = onDismissRestoreBanner,
                                    modifier = Modifier.defaultMinSize(minHeight = spacing.touchTarget),
                                ) {
                                    Text("OK", color = colors.textPrimary)
                                }
                            }
                        }
                    }
                }

                item(key = "primary-actions") {
                    val currentImportProgress = importProgress
                    val importButtonLabel = when {
                        currentImportProgress != null ->
                            "Importando ${currentImportProgress.currentIndex} de ${currentImportProgress.total}…"
                        importing -> "Importando…"
                        else -> "Importar livro"
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(spacing.xs),
                    ) {
                        EditorialActionPillButton(
                            label = importButtonLabel,
                            icon = EditorialIcons.Add,
                            isPrimary = true,
                            enabled = !importing,
                            onClick = {
                                vm.clearMessage()
                                picker.launch(arrayOf("*/*"))
                            },
                        )
                        EditorialActionPillButton(
                            label = "Traduzir texto",
                            icon = EditorialIcons.Translate,
                            isPrimary = false,
                            onClick = onOpenQuickTranslate,
                        )
                    }
                }

                importProgress?.let { progress ->
                    item(key = "import-progress") {
                        M3Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = spacing.sm),
                            color = colors.surface,
                            shape = RoundedCornerShape(radii.card),
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = spacing.md, vertical = spacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = colors.accent,
                                    strokeWidth = 2.dp,
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "Importando ${progress.currentIndex} de ${progress.total}",
                                        color = colors.textPrimary,
                                        style = typography.sectionHeading,
                                    )
                                    if (progress.currentName.isNotBlank()) {
                                        Text(
                                            text = progress.currentName,
                                            color = colors.textSecondary,
                                            style = typography.metadataText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                message?.let { msg ->
                    item(key = "library-message") {
                        val (containerColor, contentColor, borderColor) = when (messageSeverity) {
                            LibraryBannerSeverity.ERROR -> Triple(
                                colors.dangerSoft,
                                colors.danger,
                                colors.danger.copy(alpha = 0.5f),
                            )
                            LibraryBannerSeverity.WARNING -> Triple(
                                colors.warningSoft,
                                colors.warning,
                                colors.warning.copy(alpha = 0.5f),
                            )
                            LibraryBannerSeverity.SUCCESS -> Triple(
                                colors.positiveSoft,
                                colors.positive,
                                colors.positive.copy(alpha = 0.5f),
                            )
                        }
                        M3Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = spacing.sm),
                            color = containerColor,
                            shape = RoundedCornerShape(radii.card),
                            border = BorderStroke(1.dp, borderColor),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = spacing.md, top = spacing.xs, end = spacing.xs, bottom = spacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = msg,
                                        color = contentColor,
                                        style = typography.authorText,
                                    )
                                    if (importActivatedSelection && selection.active) {
                                        Text(
                                            text = "Livros importados selecionados para tradução em lote. Use “Traduzir” abaixo ou toque em “Cancelar” para sair.",
                                            color = colors.textSecondary,
                                            style = typography.metadataText,
                                            modifier = Modifier.padding(top = spacing.xxs),
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = vm::clearMessage,
                                    modifier = Modifier
                                        .defaultMinSize(
                                            minWidth = spacing.touchTarget,
                                            minHeight = spacing.touchTarget,
                                        )
                                        .semantics { contentDescription = "Fechar aviso" },
                                ) {
                                    Text(
                                        "OK",
                                        color = colors.textPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }

                if (enrichmentMode == MetadataEnrichmentMode.UNDECIDED && bookItems.isNotEmpty()) {
                    item(key = "metadata-consent-banner") {
                        M3Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = spacing.sm),
                            color = colors.surface,
                            shape = RoundedCornerShape(radii.card),
                            border = BorderStroke(1.dp, colors.stroke),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(spacing.md),
                                verticalArrangement = Arrangement.spacedBy(spacing.xs),
                            ) {
                                Text(
                                    text = "Completar dados dos livros online?",
                                    style = typography.sectionHeading,
                                    color = colors.textPrimary,
                                )
                                Text(
                                    text = "ISBN, título e autor podem revelar hábitos de leitura. Arquivos, trechos, caminhos, conta Drive ou tokens de outros provedores nunca são enviados. Você pode mudar isso em Ajustes.",
                                    style = typography.metadataText,
                                    color = colors.textSecondary,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                                    verticalArrangement = Arrangement.spacedBy(spacing.xs),
                                ) {
                                    PrimaryButton(
                                        onClick = { vm.setEnrichmentMode(MetadataEnrichmentMode.ONLINE_AUTO) },
                                    ) {
                                        Text("Completar online")
                                    }
                                    AdaptiveOutlinedButton(
                                        onClick = { vm.setEnrichmentMode(MetadataEnrichmentMode.LOCAL_ONLY) },
                                    ) {
                                        Text("Só neste aparelho")
                                    }
                                }
                            }
                        }
                    }
                }

                val enrichmentAttentionItems = selectEnrichmentAttentionItems(bookItems)
                if (enrichmentAttentionItems.isNotEmpty()) {
                    item(key = "metadata-attention-banner") {
                        val safeIndex = attentionIndex.coerceIn(0, enrichmentAttentionItems.lastIndex)
                        if (safeIndex != attentionIndex) {
                            attentionIndex = safeIndex
                        }
                        val currentItem = enrichmentAttentionItems[safeIndex]
                        val currentStatus = EnrichmentStatus.fromStorage(currentItem.book.enrichmentStatus)
                        val review = remember(currentItem.book.pendingReviewJson) {
                            parsePendingReview(currentItem.book.pendingReviewJson)
                        }
                        val isRetrying = currentItem.book.id in retryingBookIds
                        val borderColor = when (currentStatus) {
                            EnrichmentStatus.NEEDS_REVIEW -> colors.warning.copy(alpha = 0.45f)
                            EnrichmentStatus.FAILED -> colors.danger.copy(alpha = 0.45f)
                            else -> colors.stroke
                        }
                        M3Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = spacing.sm),
                            color = colors.surface,
                            shape = RoundedCornerShape(radii.card),
                            border = BorderStroke(1.dp, borderColor),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(spacing.md),
                                verticalArrangement = Arrangement.spacedBy(spacing.xs),
                            ) {
                                if (enrichmentAttentionItems.size > 1) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        EditorialStatusPill(
                                            label = "${safeIndex + 1} de ${enrichmentAttentionItems.size}",
                                            tone = when (currentStatus) {
                                                EnrichmentStatus.NEEDS_REVIEW -> EditorialTone.Warning
                                                EnrichmentStatus.FAILED -> EditorialTone.Danger
                                                else -> EditorialTone.Neutral
                                            },
                                            icon = if (currentStatus == EnrichmentStatus.WAITING_NETWORK) {
                                                EditorialIcons.Clock
                                            } else {
                                                EditorialIcons.WarningCircle
                                            },
                                        )
                                        Spacer(Modifier.weight(1f))
                                        IconButton(
                                            onClick = { attentionIndex = (safeIndex - 1).coerceAtLeast(0) },
                                            enabled = safeIndex > 0,
                                            modifier = Modifier
                                                .defaultMinSize(
                                                    minWidth = spacing.touchTarget,
                                                    minHeight = spacing.touchTarget,
                                                )
                                                .semantics { contentDescription = "Item anterior" },
                                        ) {
                                            Icon(
                                                imageVector = EditorialIcons.ChevronLeft,
                                                contentDescription = null,
                                                tint = if (safeIndex > 0) colors.textPrimary else colors.textTertiary,
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                attentionIndex = (safeIndex + 1)
                                                    .coerceAtMost(enrichmentAttentionItems.lastIndex)
                                            },
                                            enabled = safeIndex < enrichmentAttentionItems.lastIndex,
                                            modifier = Modifier
                                                .defaultMinSize(
                                                    minWidth = spacing.touchTarget,
                                                    minHeight = spacing.touchTarget,
                                                )
                                                .semantics { contentDescription = "Próximo item" },
                                        ) {
                                            Icon(
                                                imageVector = EditorialIcons.ChevronRight,
                                                contentDescription = null,
                                                tint = if (safeIndex < enrichmentAttentionItems.lastIndex) {
                                                    colors.textPrimary
                                                } else {
                                                    colors.textTertiary
                                                },
                                            )
                                        }
                                    }
                                }
                                val headingText = when (currentStatus) {
                                    EnrichmentStatus.NEEDS_REVIEW -> "Revisar metadados: ${currentItem.book.title}"
                                    EnrichmentStatus.WAITING_NETWORK -> "Aguardando rede: ${currentItem.book.title}"
                                    EnrichmentStatus.FAILED -> "Falha ao buscar metadados: ${currentItem.book.title}"
                                    else -> currentItem.book.title
                                }
                                Text(
                                    text = headingText,
                                    style = typography.authorText,
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (currentStatus == EnrichmentStatus.NEEDS_REVIEW && review?.reason?.isNotBlank() == true) {
                                    Text(
                                        text = review.reason,
                                        style = typography.metadataText,
                                        color = colors.textSecondary,
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                                    verticalArrangement = Arrangement.spacedBy(spacing.xs),
                                ) {
                                    when (currentStatus) {
                                        EnrichmentStatus.NEEDS_REVIEW -> {
                                            AdaptiveOutlinedButton(onClick = { onOpenBook(currentItem.book.id) }) {
                                                Text("Revisar")
                                            }
                                            TextButton(
                                                onClick = { vm.dismissBookEnrichmentReview(currentItem.book.id) },
                                                modifier = Modifier.defaultMinSize(minHeight = spacing.touchTarget),
                                            ) {
                                                Text("Ignorar")
                                            }
                                        }
                                        EnrichmentStatus.FAILED -> {
                                            AdaptiveOutlinedButton(
                                                onClick = { vm.retryBookEnrichment(currentItem.book.id) },
                                                enabled = !isRetrying,
                                            ) {
                                                if (isRetrying) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(16.dp),
                                                        strokeWidth = 2.dp,
                                                        color = colors.accent,
                                                    )
                                                    Spacer(Modifier.width(spacing.xs))
                                                    Text("Tentando…")
                                                } else {
                                                    Text("Tentar de novo")
                                                }
                                            }
                                            TextButton(
                                                onClick = { vm.dismissBookEnrichmentReview(currentItem.book.id) },
                                                enabled = !isRetrying,
                                                modifier = Modifier.defaultMinSize(minHeight = spacing.touchTarget),
                                            ) {
                                                Text("Ignorar")
                                            }
                                        }
                                        EnrichmentStatus.WAITING_NETWORK -> {
                                            AdaptiveOutlinedButton(
                                                onClick = { vm.retryBookEnrichment(currentItem.book.id) },
                                                enabled = !isRetrying,
                                            ) {
                                                if (isRetrying) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(16.dp),
                                                        strokeWidth = 2.dp,
                                                        color = colors.accent,
                                                    )
                                                    Spacer(Modifier.width(spacing.xs))
                                                    Text("Tentando…")
                                                } else {
                                                    Text("Tentar agora")
                                                }
                                            }
                                            TextButton(
                                                onClick = { vm.dismissBookEnrichmentReview(currentItem.book.id) },
                                                enabled = !isRetrying,
                                                modifier = Modifier.defaultMinSize(minHeight = spacing.touchTarget),
                                            ) {
                                                Text("Ignorar")
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                            }
                        }
                    }
                }

                if (bookItems.isNotEmpty()) {
                    if (searchExpanded || searchQuery.isNotEmpty()) {
                        item(key = "library-search") {
                            Spacer(Modifier.height(spacing.md))
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = vm::setSearchQuery,
                                placeholder = { Text("Buscar por título ou autor") },
                                singleLine = true,
                                colors = bookconverterTextFieldColors(),
                                trailingIcon = if (searchQuery.isNotEmpty()) {
                                    {
                                        TextButton(
                                            onClick = { vm.setSearchQuery("") },
                                            modifier = Modifier.defaultMinSize(minHeight = spacing.touchTarget),
                                        ) {
                                            Text("Limpar", color = colors.accentText, style = typography.authorText)
                                        }
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = spacing.touchTarget),
                            )
                        }
                    }

                    item(key = "library-filters") {
                        Spacer(Modifier.height(spacing.md))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        ) {
                            AdaptiveFilterPill(
                                label = "Todos (${bookItems.size})",
                                selected = filter == LibraryFilter.ALL,
                                onClick = { vm.setFilter(LibraryFilter.ALL) },
                            )
                            AdaptiveFilterPill(
                                label = "Traduzidos ($translatedCount)",
                                selected = filter == LibraryFilter.TRANSLATED,
                                onClick = { vm.setFilter(LibraryFilter.TRANSLATED) },
                            )
                            AdaptiveFilterPill(
                                label = "Pendentes ($pendingCount)",
                                selected = filter == LibraryFilter.PENDING,
                                onClick = { vm.setFilter(LibraryFilter.PENDING) },
                            )
                        }
                    }

                    if (selection.active && visibleItems.isNotEmpty()) {
                        item(key = "selection-controls") {
                            Spacer(Modifier.height(spacing.xs))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                                verticalArrangement = Arrangement.spacedBy(spacing.xs),
                            ) {
                                AdaptiveOutlinedButton(
                                    onClick = {
                                        if (allVisibleSelected) {
                                            vm.deselectAllVisible(visibleIds.toSet())
                                        } else {
                                            vm.selectAllVisible(visibleIds)
                                        }
                                    },
                                    minHeight = spacing.touchTarget,
                                    shape = RoundedCornerShape(radii.control),
                                    contentPadding = PaddingValues(horizontal = spacing.sm, vertical = spacing.xs),
                                ) {
                                    Text(
                                        text = if (allVisibleSelected) "Desmarcar visíveis" else "Selecionar todos (${visibleItems.size})",
                                        style = typography.authorText,
                                    )
                                }
                                AdaptiveOutlinedButton(
                                    onClick = vm::clearSelection,
                                    minHeight = spacing.touchTarget,
                                    shape = RoundedCornerShape(radii.control),
                                    contentPadding = PaddingValues(horizontal = spacing.sm, vertical = spacing.xs),
                                ) {
                                    Text("Cancelar", style = typography.authorText)
                                }
                            }
                        }
                    }

                    item(key = "library-view-tabs") {
                        Spacer(Modifier.height(spacing.sm))
                        LibraryViewModeTabs(
                            selectedMode = viewMode,
                            onSelectMode = vm::setViewMode,
                        )
                        Spacer(Modifier.height(spacing.xs))
                    }

                    if (visibleItems.isEmpty()) {
                        item(key = "empty-filtered") {
                            val description = when {
                                searchQuery.isNotBlank() ->
                                    "Nenhum livro encontrado para “${searchQuery.trim()}”."
                                filter == LibraryFilter.TRANSLATED ->
                                    "Nenhum livro traduzido ainda."
                                filter == LibraryFilter.PENDING ->
                                    "Todos os livros já foram traduzidos."
                                else -> "Nenhum livro encontrado com os filtros atuais."
                            }
                            EditorialEmptyState(
                                icon = EditorialIcons.Search,
                                title = "Nenhum resultado",
                                description = description,
                                actionLabel = if (hasActiveFilterOrSearch) "Limpar filtros" else null,
                                onAction = if (hasActiveFilterOrSearch) vm::clearFilters else null,
                            )
                        }
                    } else {
                        when (viewMode) {
                            LibraryViewMode.RECENTES -> {
                                items(visibleItems, key = { "recent:${it.book.id}" }) { item ->
                                    val authorsText = formatAuthorsLabel(item, authorsByBookId)
                                    val series = item.book.seriesId?.let { seriesById[it] }
                                    val itemModifier = (if (reducedMotion) Modifier else Modifier.animateItem())
                                        .graphicsLayer { alpha = listAlpha.value }
                                    Column(modifier = itemModifier) {
                                        EditorialBookRow(
                                            item = item,
                                            authorsText = authorsText,
                                            seriesName = series?.name,
                                            deleting = deletingBookId == item.book.id,
                                            selectionMode = selection.active,
                                            selected = selection.isSelected(item.book.id),
                                            reducedMotion = reducedMotion,
                                            onOpen = onOpenBook,
                                            onToggleSelect = { vm.toggleBookSelection(item.book.id) },
                                            onLongPressSelect = { vm.enterSelectionMode(listOf(item.book.id)) },
                                            onReviewExport = onReviewExport,
                                            onOpenActivity = onOpenActivity,
                                            onRequestDelete = { pendingDeleteBookId = item.book.id },
                                        )
                                        EditorialDivider()
                                    }
                                }
                            }

                            LibraryViewMode.AUTORES -> {
                                items(authorGroups, key = { "author:${it.key}" }) { group ->
                                    val expanded = group.key in expandedAuthorKeys
                                    val itemModifier = (if (reducedMotion) Modifier else Modifier.animateItem())
                                        .graphicsLayer { alpha = listAlpha.value }
                                    AuthorGroupCard(
                                        group = group,
                                        expanded = expanded,
                                        reducedMotion = reducedMotion,
                                        onToggle = { vm.toggleAuthorExpanded(group.key) },
                                        modifier = itemModifier.padding(bottom = spacing.xs),
                                    ) {
                                        group.books.forEachIndexed { index, item ->
                                            // Row state (e.g. an open delete menu) must follow the book, not its position.
                                            key(item.book.id) {
                                                if (index > 0) {
                                                    EditorialDivider(modifier = Modifier.padding(horizontal = spacing.sm))
                                                }
                                                val authorsText = formatAuthorsLabel(item, authorsByBookId)
                                                val series = item.book.seriesId?.let { seriesById[it] }
                                                EditorialBookRow(
                                                    item = item,
                                                    authorsText = authorsText,
                                                    seriesName = series?.name,
                                                    deleting = deletingBookId == item.book.id,
                                                    selectionMode = selection.active,
                                                    selected = selection.isSelected(item.book.id),
                                                    reducedMotion = reducedMotion,
                                                    onOpen = onOpenBook,
                                                    onToggleSelect = { vm.toggleBookSelection(item.book.id) },
                                                    onLongPressSelect = { vm.enterSelectionMode(listOf(item.book.id)) },
                                                    onReviewExport = onReviewExport,
                                                    onOpenActivity = onOpenActivity,
                                                    onRequestDelete = { pendingDeleteBookId = item.book.id },
                                                    modifier = Modifier.padding(horizontal = spacing.sm),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            LibraryViewMode.SERIES -> {
                                items(seriesGroups, key = { "series:${it.key}" }) { group ->
                                    val expanded = group.key in expandedSeriesKeys
                                    val itemModifier = (if (reducedMotion) Modifier else Modifier.animateItem())
                                        .graphicsLayer { alpha = listAlpha.value }
                                    SeriesGroupCard(
                                        group = group,
                                        expanded = expanded,
                                        reducedMotion = reducedMotion,
                                        onToggle = { vm.toggleSeriesExpanded(group.key) },
                                        onOpenSeries = group.seriesId
                                            ?.takeUnless { group.isUnassigned }
                                            ?.let { seriesId -> { onOpenSeries(seriesId) } },
                                        modifier = itemModifier.padding(bottom = spacing.xs),
                                    ) {
                                        group.books.forEachIndexed { index, item ->
                                            // Row state (e.g. an open delete menu) must follow the book, not its position.
                                            key(item.book.id) {
                                                if (index > 0) {
                                                    EditorialDivider(modifier = Modifier.padding(horizontal = spacing.sm))
                                                }
                                                val authorsText = formatAuthorsLabel(item, authorsByBookId)
                                                SeriesVolumeRow(
                                                    item = item,
                                                    authorsText = authorsText,
                                                    showPosition = !group.isUnassigned,
                                                    deleting = deletingBookId == item.book.id,
                                                    selectionMode = selection.active,
                                                    selected = selection.isSelected(item.book.id),
                                                    reducedMotion = reducedMotion,
                                                    onOpen = onOpenBook,
                                                    onToggleSelect = { vm.toggleBookSelection(item.book.id) },
                                                    onLongPressSelect = { vm.enterSelectionMode(listOf(item.book.id)) },
                                                    onReviewExport = onReviewExport,
                                                    onOpenActivity = onOpenActivity,
                                                    onRequestDelete = { pendingDeleteBookId = item.book.id },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    item(key = "empty-library") {
                        Spacer(Modifier.height(spacing.md))
                        EditorialEmptyState(
                            icon = EditorialIcons.BookOpen,
                            title = "Sua biblioteca está vazia",
                            description = "Importe um livro EPUB, MOBI, AZW3, TXT ou Markdown sem DRM para organizar e traduzir.",
                            actionLabel = "Importar livro",
                            onAction = {
                                vm.clearMessage()
                                picker.launch(arrayOf("*/*"))
                            },
                        )
                        if (!hasConfiguredProvider) {
                            Spacer(Modifier.height(spacing.md))
                            M3Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = colors.surface,
                                shape = RoundedCornerShape(radii.card),
                                border = BorderStroke(1.dp, colors.stroke),
                            ) {
                                Column(
                                    modifier = Modifier.padding(spacing.md),
                                    verticalArrangement = Arrangement.spacedBy(spacing.xs),
                                ) {
                                    Text(
                                        text = "Configure um provedor de IA",
                                        color = colors.textPrimary,
                                        style = typography.sectionHeading,
                                    )
                                    Text(
                                        text = "Antes de traduzir seus livros, conecte sua conta do ChatGPT ou adicione uma chave de API.",
                                        color = colors.textSecondary,
                                        style = typography.authorText,
                                    )
                                    AdaptiveOutlinedButton(
                                        onClick = onOpenProviders,
                                        modifier = Modifier.fillMaxWidth(),
                                        minHeight = spacing.touchTarget,
                                        shape = RoundedCornerShape(radii.control),
                                        border = BorderStroke(1.dp, colors.accent),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = colors.accentSoft,
                                            contentColor = colors.accentText,
                                        ),
                                    ) {
                                        Text("Configurar provedor", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (selection.active) {
                SelectionActionBar(
                    selectedCount = selection.selectedCount,
                    onCancel = vm::clearSelection,
                    onTranslate = {
                        val ids = selection.selectedBookIds
                        if (ids.isNotEmpty()) {
                            vm.clearSelection()
                            onBatchTranslate(ids)
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = spacing.md, end = spacing.md, bottom = 84.dp),
                )
            }
        }
    }

    val pendingDeleteItem = pendingDeleteBookId?.let { targetId ->
        bookItems.firstOrNull { it.book.id == targetId }
    }
    if (pendingDeleteItem != null) {
        DeleteBookConfirmDialog(
            impact = BookDeleteImpact(
                bookId = pendingDeleteItem.book.id,
                bookTitle = pendingDeleteItem.book.title,
                sizeBytes = pendingDeleteItem.book.sizeBytes,
                totalTranslations = pendingDeleteItem.totalTranslations,
                activeOrQueuedTranslations = pendingDeleteItem.activeOrQueuedTranslations,
                belongsToSeries = pendingDeleteItem.book.seriesId != null,
            ),
            deleting = deletingBookId == pendingDeleteItem.book.id,
            onConfirm = {
                vm.deleteBook(pendingDeleteItem.book.id) {
                    pendingDeleteBookId = null
                }
            },
            onDismiss = { pendingDeleteBookId = null },
        )
    }
}

private fun formatAuthorsLabel(
    item: LibraryBookItem,
    authorsByBookId: Map<Long, List<BookAuthor>>,
): String {
    val structured = authorsByBookId[item.book.id]
        .orEmpty()
        .sortedBy { it.authorOrder }
        .mapNotNull { it.displayName.trim().takeIf { name -> name.isNotEmpty() } }
    if (structured.isNotEmpty()) {
        return structured.joinToString(", ")
    }
    return item.book.author?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN_AUTHOR_LABEL
}

@Composable
private fun LibraryViewModeTabs(
    selectedMode: LibraryViewMode,
    onSelectMode: (LibraryViewMode) -> Unit,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val typography = BookconverterTheme.typography

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
        ) {
            LibraryViewMode.entries.forEach { mode ->
                val selected = mode == selectedMode
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = spacing.touchTarget)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelectMode(mode) },
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = spacing.touchTarget - 2.dp)
                            .padding(horizontal = spacing.xs),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = mode.label,
                            style = typography.sectionHeading,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) colors.accentText else colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(if (selected) colors.accent else Color.Transparent),
                    )
                }
            }
        }
        EditorialDivider()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorialBookRow(
    item: LibraryBookItem,
    authorsText: String,
    seriesName: String?,
    deleting: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    reducedMotion: Boolean,
    onOpen: (Long) -> Unit,
    onToggleSelect: () -> Unit,
    onLongPressSelect: () -> Unit,
    onReviewExport: (Long) -> Unit,
    onOpenActivity: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val book = item.book
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val typography = BookconverterTheme.typography
    val actions = resolveBookRowActions(item)
    var menuExpanded by remember { mutableStateOf(false) }

    val rowBackground = if (selectionMode && selected) colors.accentSoft else Color.Transparent

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(rowBackground)
            .combinedClickable(
                enabled = !deleting,
                onClickLabel = if (selectionMode) {
                    if (selected) "Desmarcar ${book.title}" else "Selecionar ${book.title}"
                } else {
                    "Abrir detalhes de ${book.title}"
                },
                onLongClickLabel = "Selecionar livros",
                role = if (selectionMode) Role.Checkbox else Role.Button,
                onClick = { if (selectionMode) onToggleSelect() else onOpen(book.id) },
                onLongClick = { if (!selectionMode) onLongPressSelect() else onToggleSelect() },
            )
            .defaultMinSize(minHeight = spacing.touchTarget)
            .padding(vertical = spacing.sm),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                enabled = !deleting,
                colors = bookconverterCheckboxColors(),
                modifier = Modifier.padding(top = spacing.xs),
            )
        }

        EditorialBookCover(
            title = book.title,
            author = authorsText,
            coverPath = book.coverPath,
            reducedMotion = reducedMotion,
            modifier = Modifier.width(56.dp),
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(spacing.xxs),
        ) {
            Text(
                text = book.title,
                style = typography.bookTitle,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = authorsText,
                style = typography.authorText,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!seriesName.isNullOrBlank()) {
                val positionSuffix = book.seriesPosition?.trim()?.takeIf { it.isNotEmpty() }?.let { " · #$it" }.orEmpty()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xxs),
                ) {
                    Icon(
                        imageVector = EditorialIcons.SeriesLayers,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "$seriesName$positionSuffix",
                        style = typography.metadataText,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = listOfNotNull(book.format, sizeLabel(book.sizeBytes), languageLabel(book.language))
                    .joinToString(" · "),
                style = typography.metadataText,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BookTranslationProgressBlock(
                status = item.translationStatus,
                hasCompletedTranslation = item.hasCompletedTranslation,
            )
        }

        if (!selectionMode) {
            BookRowOverflowMenu(
                book = book,
                deleting = deleting,
                actions = actions,
                expanded = menuExpanded,
                onExpand = { menuExpanded = true },
                onDismiss = { menuExpanded = false },
                onOpen = { onOpen(book.id) },
                onReviewExport = onReviewExport,
                onOpenActivity = onOpenActivity,
                onSelect = onLongPressSelect,
                onRequestDelete = onRequestDelete,
            )
        }
    }
}

@Composable
private fun AuthorGroupCard(
    group: AuthorGroup,
    expanded: Boolean,
    reducedMotion: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val radii = BookconverterTheme.radii
    val typography = BookconverterTheme.typography
    val motion = BookconverterTheme.motion
    val expandMs = motion.durationOrZero(motion.expansionMs, reducedMotion)
    val shrinkMs = motion.durationOrZero(motion.stateChangeMs, reducedMotion)
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = expandMs),
        label = "author-chevron",
    )
    val borderColor by animateColorAsState(
        targetValue = if (expanded) colors.accent.copy(alpha = 0.55f) else colors.stroke,
        animationSpec = tween(durationMillis = expandMs),
        label = "author-card-border",
    )
    val countLabel = if (group.bookCount == 1) "1 livro" else "${group.bookCount} livros"

    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = RoundedCornerShape(radii.card),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = spacing.touchTarget)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Recolher ${group.displayName}" else "Expandir ${group.displayName}",
                        onClick = onToggle,
                    )
                    .semantics {
                        stateDescription = if (expanded) "Expandido" else "Recolhido"
                    }
                    .padding(horizontal = spacing.md, vertical = spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.displayName,
                        style = typography.sectionHeading,
                        color = if (group.isUnknown) colors.textSecondary else colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = countLabel,
                        style = typography.metadataText,
                        color = colors.textSecondary,
                    )
                }
                Icon(
                    imageVector = EditorialIcons.ChevronDown,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(rotation)
                        .clearAndSetSemantics {},
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(expandMs)) + fadeIn(tween(expandMs)),
                exit = shrinkVertically(tween(shrinkMs)) + fadeOut(tween(shrinkMs)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    EditorialDivider()
                    content()
                }
            }
        }
    }
}

@Composable
private fun SeriesGroupCard(
    group: SeriesGroup,
    expanded: Boolean,
    reducedMotion: Boolean,
    onToggle: () -> Unit,
    onOpenSeries: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val radii = BookconverterTheme.radii
    val typography = BookconverterTheme.typography
    val motion = BookconverterTheme.motion
    val expandMs = motion.durationOrZero(motion.expansionMs, reducedMotion)
    val shrinkMs = motion.durationOrZero(motion.stateChangeMs, reducedMotion)
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = expandMs),
        label = "series-chevron",
    )
    val borderColor by animateColorAsState(
        targetValue = if (expanded) colors.accent.copy(alpha = 0.55f) else colors.stroke,
        animationSpec = tween(durationMillis = expandMs),
        label = "series-card-border",
    )
    val countLabel = if (group.isUnassigned) {
        if (group.volumeCount == 1) "1 livro" else "${group.volumeCount} livros"
    } else {
        if (group.volumeCount == 1) "1 volume" else "${group.volumeCount} volumes"
    }

    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = RoundedCornerShape(radii.card),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = spacing.touchTarget)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Recolher ${group.name}" else "Expandir ${group.name}",
                        onClick = onToggle,
                    )
                    .semantics {
                        stateDescription = if (expanded) "Expandido" else "Recolhido"
                    }
                    .padding(
                        start = spacing.md,
                        end = if (onOpenSeries != null) spacing.xs else spacing.md,
                        top = spacing.sm,
                        bottom = spacing.sm,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                if (!group.isUnassigned) {
                    EditorialBookCover(
                        title = group.name,
                        author = group.author,
                        coverPath = group.coverPath,
                        reducedMotion = reducedMotion,
                        modifier = Modifier.width(40.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.name,
                        style = typography.sectionHeading,
                        color = if (group.isUnassigned) colors.textSecondary else colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = listOfNotNull(group.author, countLabel).joinToString(" · ")
                    Text(
                        text = meta,
                        style = typography.metadataText,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = EditorialIcons.ChevronDown,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(rotation)
                        .clearAndSetSemantics {},
                )
                if (onOpenSeries != null) {
                    IconButton(
                        onClick = onOpenSeries,
                        modifier = Modifier
                            .defaultMinSize(minWidth = spacing.touchTarget, minHeight = spacing.touchTarget)
                            .semantics {
                                contentDescription = "Abrir série ${group.name}"
                            },
                    ) {
                        Icon(
                            imageVector = EditorialIcons.ChevronRight,
                            contentDescription = null,
                            tint = colors.accentText,
                            modifier = Modifier
                                .size(20.dp)
                                .clearAndSetSemantics {},
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(expandMs)) + fadeIn(tween(expandMs)),
                exit = shrinkVertically(tween(shrinkMs)) + fadeOut(tween(shrinkMs)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    EditorialDivider()
                    content()
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SeriesVolumeRow(
    item: LibraryBookItem,
    authorsText: String,
    showPosition: Boolean,
    deleting: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    reducedMotion: Boolean,
    onOpen: (Long) -> Unit,
    onToggleSelect: () -> Unit,
    onLongPressSelect: () -> Unit,
    onReviewExport: (Long) -> Unit,
    onOpenActivity: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val book = item.book
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val typography = BookconverterTheme.typography
    val actions = resolveBookRowActions(item)
    var menuExpanded by remember { mutableStateOf(false) }

    val rowBackground = if (selectionMode && selected) colors.accentSoft else Color.Transparent
    val positionText = book.seriesPosition?.trim()?.takeIf { it.isNotEmpty() } ?: "—"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBackground)
            .combinedClickable(
                enabled = !deleting,
                onClickLabel = if (selectionMode) {
                    if (selected) "Desmarcar ${book.title}" else "Selecionar ${book.title}"
                } else {
                    "Abrir detalhes de ${book.title}"
                },
                onLongClickLabel = "Selecionar livros",
                role = if (selectionMode) Role.Checkbox else Role.Button,
                onClick = { if (selectionMode) onToggleSelect() else onOpen(book.id) },
                onLongClick = { if (!selectionMode) onLongPressSelect() else onToggleSelect() },
            )
            .defaultMinSize(minHeight = spacing.touchTarget)
            .padding(start = spacing.md, top = spacing.sm, bottom = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                enabled = !deleting,
                colors = bookconverterCheckboxColors(),
            )
        }
        if (showPosition) {
            Text(
                text = positionText,
                style = typography.tabularNumber,
                color = if (positionText == "—") colors.textTertiary else colors.accentText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(min = 32.dp, max = 68.dp),
            )
        }
        EditorialBookCover(
            title = book.title,
            author = authorsText,
            coverPath = book.coverPath,
            reducedMotion = reducedMotion,
            modifier = Modifier.width(44.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(spacing.xxs),
        ) {
            Text(
                text = book.title,
                style = typography.bookTitle,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = authorsText,
                style = typography.authorText,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BookTranslationProgressBlock(
                status = item.translationStatus,
                hasCompletedTranslation = item.hasCompletedTranslation,
            )
        }
        if (!selectionMode) {
            BookRowOverflowMenu(
                book = book,
                deleting = deleting,
                actions = actions,
                expanded = menuExpanded,
                onExpand = { menuExpanded = true },
                onDismiss = { menuExpanded = false },
                onOpen = { onOpen(book.id) },
                onReviewExport = onReviewExport,
                onOpenActivity = onOpenActivity,
                onSelect = onLongPressSelect,
                onRequestDelete = onRequestDelete,
            )
        }
    }
}

@Composable
private fun BookRowOverflowMenu(
    book: Book,
    deleting: Boolean,
    actions: BookRowActions,
    expanded: Boolean,
    onExpand: () -> Unit,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onReviewExport: (Long) -> Unit,
    onOpenActivity: () -> Unit,
    onSelect: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing

    Box {
        IconButton(
            onClick = onExpand,
            enabled = !deleting,
            modifier = Modifier
                .defaultMinSize(minWidth = spacing.touchTarget, minHeight = spacing.touchTarget)
                .semantics { contentDescription = "Ações para ${book.title}" },
        ) {
            Icon(
                imageVector = EditorialIcons.MoreVert,
                contentDescription = null,
                tint = colors.textSecondary,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
        ) {
            DropdownMenuItem(
                text = { Text("Abrir detalhes") },
                onClick = {
                    onDismiss()
                    onOpen()
                },
            )
            actions.reviewJobId?.let { reviewId ->
                DropdownMenuItem(
                    text = { Text("Revisar / Exportar") },
                    onClick = {
                        onDismiss()
                        onReviewExport(reviewId)
                    },
                )
            }
            if (actions.showOpenActivity) {
                DropdownMenuItem(
                    text = { Text("Ver atividade") },
                    onClick = {
                        onDismiss()
                        onOpenActivity()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Selecionar") },
                onClick = {
                    onDismiss()
                    onSelect()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = if (deleting) "Excluindo…" else "Excluir",
                        color = colors.danger,
                    )
                },
                enabled = !deleting,
                modifier = Modifier.semantics { contentDescription = "Excluir livro ${book.title}" },
                onClick = {
                    onDismiss()
                    onRequestDelete()
                },
            )
        }
    }
}

@Composable
private fun BookTranslationProgressBlock(
    status: BookTranslationStatus,
    hasCompletedTranslation: Boolean,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing

    val pillData: Triple<String, EditorialTone, androidx.compose.ui.graphics.vector.ImageVector> = when (status) {
        is BookTranslationStatus.Translated ->
            Triple("Traduzido", EditorialTone.Positive, EditorialIcons.CheckCircle)
        is BookTranslationStatus.InProgress -> {
            val label = if (hasCompletedTranslation) {
                "Traduzindo ${status.percent}% · Já traduzido"
            } else {
                "Traduzindo ${status.percent}%"
            }
            Triple(label, EditorialTone.Accent, EditorialIcons.Translate)
        }
        is BookTranslationStatus.Queued ->
            Triple("Na fila", EditorialTone.Accent, EditorialIcons.Clock)
        is BookTranslationStatus.Paused ->
            Triple("Pausado ${status.percent}%", EditorialTone.Warning, EditorialIcons.Pause)
        is BookTranslationStatus.Failed -> {
            val label = if (status.percent > 0) "Falhou · ${status.percent}%" else "Falhou"
            Triple(label, EditorialTone.Danger, EditorialIcons.WarningCircle)
        }
        is BookTranslationStatus.Cancelled -> {
            val label = if (status.percent > 0) "Cancelado · ${status.percent}%" else "Cancelado"
            Triple(label, EditorialTone.Neutral, EditorialIcons.WarningCircle)
        }
        BookTranslationStatus.NotTranslated -> return
    }

    Spacer(Modifier.height(spacing.xxs))
    EditorialStatusPill(
        label = pillData.first,
        tone = pillData.second,
        icon = pillData.third,
    )
    if (status is BookTranslationStatus.InProgress) {
        Spacer(Modifier.height(spacing.xxs + 2.dp))
        LinearProgressIndicator(
            progress = { (status.percent / 100f).coerceIn(0f, 1f) },
            color = colors.accent,
            trackColor = colors.field,
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(BookconverterTheme.radii.pill),
        )
    }
}

@Composable
private fun SelectionActionBar(
    selectedCount: Int,
    onCancel: () -> Unit,
    onTranslate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val radii = BookconverterTheme.radii
    val typography = BookconverterTheme.typography

    val countLabel = if (selectedCount == 1) "1 selecionado" else "$selectedCount selecionados"
    val translateLabel = if (selectedCount > 0) "Traduzir ($selectedCount)" else "Traduzir"
    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = RoundedCornerShape(radii.card),
        border = BorderStroke(1.dp, colors.accent),
        shadowElevation = BookconverterTheme.elevation.overlay,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.sm, vertical = spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = countLabel,
                    color = colors.textPrimary,
                    style = typography.sectionHeading,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = onCancel,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                ) {
                    Text(
                        text = "Limpar seleção",
                        color = colors.textSecondary,
                        style = typography.metadataText,
                    )
                }
            }
            PrimaryButton(
                onClick = onTranslate,
                enabled = selectedCount > 0,
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                shape = RoundedCornerShape(radii.control),
                contentPadding = PaddingValues(horizontal = spacing.md, vertical = spacing.xs),
            ) {
                Text(
                    text = translateLabel,
                    style = typography.sectionHeading,
                )
            }
        }
    }
}
