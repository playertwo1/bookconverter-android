package io.github.playertwo1.bookconverter.ui.series

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.MetadataNamedItem
import io.github.playertwo1.bookconverter.core.metadata.parseNamedItems
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookMetadataReviewSelection
import io.github.playertwo1.bookconverter.data.GlossaryEntry
import io.github.playertwo1.bookconverter.data.MemoryCategory
import io.github.playertwo1.bookconverter.data.MemoryStatus
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.SeriesMemoryEntry
import io.github.playertwo1.bookconverter.data.SeriesSummary
import io.github.playertwo1.bookconverter.data.formatNamedItemOrigin
import io.github.playertwo1.bookconverter.data.formatSourceAttribution
import io.github.playertwo1.bookconverter.data.hasLinkedMetadata
import io.github.playertwo1.bookconverter.data.suggestSeriesName
import io.github.playertwo1.bookconverter.ui.components.AdaptiveCheckboxRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSelectablePill
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSelectablePillGroup
import io.github.playertwo1.bookconverter.ui.library.SeriesVolumeComparator
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DangerButton
import io.github.playertwo1.bookconverter.ui.theme.DestructiveConfirmDialog
import io.github.playertwo1.bookconverter.ui.theme.EditorialBookCover
import io.github.playertwo1.bookconverter.ui.theme.EditorialDivider
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import androidx.compose.material3.Surface as M3Surface

internal fun handleSeriesDetailBack(
    isNotesModified: Boolean,
    isExtractingMemory: Boolean = false,
    onShowDiscardDialog: () -> Unit,
    onBack: () -> Unit,
) {
    if (isNotesModified || isExtractingMemory) {
        onShowDiscardDialog()
    } else {
        onBack()
    }
}

internal fun filterGlossaryEntries(
    entries: List<GlossaryEntry>,
    query: String,
): List<GlossaryEntry> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return entries
    return entries.filter { entry ->
        entry.sourceTerm.contains(trimmed, ignoreCase = true) ||
            entry.targetTerm.contains(trimmed, ignoreCase = true)
    }
}

@Composable
fun SeriesScreen(
    onOpenSeries: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
    vm: SeriesViewModel = viewModel(),
) {
    val seriesList by vm.seriesList.collectAsStateWithLifecycle()
    val allBooks by vm.allBooks.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val metadataLookupState by vm.metadataLookupState.collectAsStateWithLifecycle()

    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var pendingBookForSeries by remember { mutableStateOf<Book?>(null) }
    val unlinkedBooks = remember(allBooks) { allBooks.filter { it.seriesId == null } }
    val booksBySeriesId = remember(allBooks) {
        allBooks
            .filter { it.seriesId != null }
            .groupBy { it.seriesId!! }
            .mapValues { (_, list) -> list.sortedWith(SeriesVolumeComparator) }
    }
    var expandedSeriesIds by rememberSaveable(
        stateSaver = listSaver(
            save = { it.toList() },
            restore = { it.toSet() },
        ),
    ) { mutableStateOf(emptySet<Long>()) }

    SeriesListScreen(
        seriesList = seriesList,
        booksBySeriesId = booksBySeriesId,
        expandedSeriesIds = expandedSeriesIds,
        unlinkedBooks = unlinkedBooks,
        message = message,
        onDismissMessage = { vm.clearMessage() },
        onOpenCreate = {
            pendingBookForSeries = null
            showCreateDialog = true
        },
        onCreateFromBook = { book ->
            pendingBookForSeries = book
            showCreateDialog = true
        },
        onToggleSeriesExpand = { seriesId ->
            expandedSeriesIds = if (seriesId in expandedSeriesIds) {
                expandedSeriesIds - seriesId
            } else {
                expandedSeriesIds + seriesId
            }
        },
        onSelectSeries = onOpenSeries,
        modifier = modifier,
    )

    if (showCreateDialog) {
        val targetBook = pendingBookForSeries
        CreateSeriesDialog(
            initialName = targetBook?.let { suggestSeriesName(it.title) }.orEmpty(),
            initialAuthor = targetBook?.author.orEmpty(),
            allBooks = allBooks,
            initialBook = targetBook,
            lookupState = metadataLookupState,
            onSearchBookMetadata = vm::searchBookMetadata,
            onCancelBookMetadataSearch = vm::cancelBookMetadataSearch,
            onClearBookMetadataSearch = vm::clearBookMetadataSearch,
            onConfirm = { name, author, notes, summary, bookId, selection ->
                showCreateDialog = false
                pendingBookForSeries = null
                vm.clearBookMetadataSearch()
                vm.createSeries(
                    name = name,
                    author = author,
                    styleNotes = notes,
                    linkBookId = bookId ?: targetBook?.id,
                    summary = summary,
                    metadataSelection = selection,
                    onCreated = onOpenSeries,
                )
            },
            onDismiss = {
                showCreateDialog = false
                pendingBookForSeries = null
                vm.clearBookMetadataSearch()
            },
        )
    }
}

@Composable
fun SeriesDetailRoute(
    seriesId: Long,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    vm: SeriesViewModel = viewModel(),
) {
    LaunchedEffect(seriesId) {
        vm.selectSeries(seriesId)
    }

    val seriesLoadState by vm.selectedSeriesLoadState.collectAsStateWithLifecycle()
    val selectedGlossary by vm.selectedGlossary.collectAsStateWithLifecycle()
    val selectedMemoryEntries by vm.selectedMemoryEntries.collectAsStateWithLifecycle()
    val isExtractingMemory by vm.isExtractingMemory.collectAsStateWithLifecycle()
    val extractionProgress by vm.extractionProgress.collectAsStateWithLifecycle()
    val allBooks by vm.allBooks.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val metadataLookupState by vm.metadataLookupState.collectAsStateWithLifecycle()

    val exitDetail: () -> Unit = {
        vm.selectSeries(null)
        onBack()
    }

    val foundSeries = (seriesLoadState as? SeriesDetailLoadState.Found)?.series?.takeIf { it.id == seriesId }
    if (foundSeries != null) {
        val series = foundSeries
        SeriesDetailScreen(
            series = series,
            glossary = selectedGlossary,
            memoryEntries = selectedMemoryEntries,
            isExtractingMemory = isExtractingMemory,
            extractionProgress = extractionProgress,
            allBooks = allBooks,
            message = message,
            metadataLookupState = metadataLookupState,
            onDismissMessage = { vm.clearMessage() },
            onBack = exitDetail,
            onUpdateSeries = { id, name, author, notes, summary, keepSummary ->
                vm.updateSeries(id, name, author, notes, summary, keepSummary)
            },
            onDeleteSeries = { id -> vm.deleteSeries(id, onDeleted = exitDetail) },
            onToggleBook = { book -> vm.toggleBookSeries(book, series.id) },
            onSaveTerm = { entryId, src, tgt, notes ->
                vm.saveGlossaryEntry(entryId, series.id, src, tgt, notes)
            },
            onDeleteTerm = { entryId -> vm.deleteGlossaryEntry(entryId, series.id) },
            onImportTxt = { uri -> vm.importGlossaryTxt(series.id, uri) },
            onExportTxt = { uri -> vm.exportGlossaryTxt(series.id, uri) },
            onExtractMemory = { book -> vm.extractMemoryFromBook(series.id, book) },
            onCancelExtraction = { vm.cancelMemoryExtraction() },
            onApproveProposal = { entryId, editedTarget -> vm.approveProposal(entryId, editedTarget) },
            onRejectProposal = { entryId -> vm.rejectProposal(entryId) },
            onDeleteMemoryEntry = { entryId -> vm.deleteMemoryEntry(entryId) },
            onUpdateMemoryEntry = { entryId, newTarget -> vm.updateMemoryEntry(entryId, newTarget) },
            onSearchBookMetadata = vm::searchBookMetadata,
            onCancelBookMetadataSearch = vm::cancelBookMetadataSearch,
            onClearBookMetadataSearch = vm::clearBookMetadataSearch,
            onUnlinkMetadata = { bookId -> vm.unlinkMetadata(series.id, bookId) },
            onApplyBookAndSeriesMetadata = { bookId, selection ->
                vm.applyBookAndSeriesMetadata(series.id, bookId, selection)
            },
            modifier = modifier,
        )
    } else {
        BackHandler(onBack = exitDetail)
        AdaptiveInsetContainer(modifier = modifier) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(BookconverterTheme.colors.surface)
                            .border(1.dp, BookconverterTheme.colors.stroke, CircleShape)
                            .clickable(role = Role.Button, onClickLabel = "Voltar", onClick = exitDetail)
                            .semantics { contentDescription = "Voltar" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "‹",
                            fontSize = 26.sp,
                            color = BookconverterTheme.colors.textPrimary,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "Série",
                        fontFamily = Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = BookconverterTheme.colors.textPrimary,
                    )
                }
                if (seriesLoadState is SeriesDetailLoadState.Missing) {
                    MissingSeriesCard(onBack = exitDetail)
                } else {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = BookconverterTheme.colors.accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun MissingSeriesCard(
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
                text = "Série não encontrada",
                fontFamily = Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = BookconverterTheme.colors.textPrimary,
            )
            Text(
                text = "Esta série foi removida ou não está mais disponível no aparelho. Volte às séries para escolher outra ou criar uma nova.",
                style = MaterialTheme.typography.bodyMedium,
                color = BookconverterTheme.colors.textSecondary,
            )
            Spacer(Modifier.height(4.dp))
            PrimaryButton(
                onClick = onBack,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = "Voltar às séries" },
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Voltar às séries", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SeriesListScreen(
    seriesList: List<SeriesSummary>,
    booksBySeriesId: Map<Long, List<Book>>,
    expandedSeriesIds: Set<Long>,
    unlinkedBooks: List<Book>,
    message: String?,
    onDismissMessage: () -> Unit,
    onOpenCreate: () -> Unit,
    onCreateFromBook: (Book) -> Unit,
    onToggleSeriesExpand: (Long) -> Unit,
    onSelectSeries: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotionEnabled()
    AdaptiveInsetContainer(modifier = modifier) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 96.dp),
        ) {
            item {
                Text(
                    text = "Séries",
                    style = MaterialTheme.typography.displaySmall,
                    color = BookconverterTheme.colors.textPrimary,
                )
                Text(
                    text = "Organize sagas, notas de estilo e glossários compartilhados.",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
                )
            }

            item {
                PrimaryButton(
                    onClick = onOpenCreate,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 56.dp,
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text("+ Nova série", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(16.dp))
            }

            message?.let { msg ->
                item {
                    MessageBanner(message = msg, onDismiss = onDismissMessage)
                }
            }

            if (seriesList.isNotEmpty()) {
                item {
                    Text(
                        text = "Suas Séries",
                        color = BookconverterTheme.colors.textPrimary,
                        fontFamily = Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
                items(seriesList, key = { it.series.id }) { summary ->
                    val seriesBooks = booksBySeriesId[summary.series.id].orEmpty()
                    SeriesCard(
                        summary = summary,
                        books = seriesBooks,
                        expanded = summary.series.id in expandedSeriesIds,
                        reducedMotion = reducedMotion,
                        onToggleExpand = { onToggleSeriesExpand(summary.series.id) },
                        onClick = { onSelectSeries(summary.series.id) },
                    )
                }
            } else {
                item {
                    M3Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = BookconverterTheme.colors.surface,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "Nenhuma série cadastrada",
                                color = BookconverterTheme.colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Crie uma série para manter a consistência de termos e estilo entre múltiplos livros da mesma saga.",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
            }

            if (unlinkedBooks.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = "Livros sem série",
                        color = BookconverterTheme.colors.textPrimary,
                        fontFamily = Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                    )
                    Text(
                        text = "Crie uma série aproveitando título e autor do livro.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
                    )
                }
                items(unlinkedBooks, key = { "unlinked-${it.id}" }) { book ->
                    M3Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                        color = BookconverterTheme.colors.surface,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 64.dp)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = book.title,
                                    color = BookconverterTheme.colors.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta = listOfNotNull(book.author, book.format).joinToString(" · ")
                                if (meta.isNotEmpty()) {
                                    Text(
                                        text = meta,
                                        color = BookconverterTheme.colors.textSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            OutlinedButton(
                                onClick = { onCreateFromBook(book) },
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            ) {
                                Text("Criar série", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SeriesCard(
    summary: SeriesSummary,
    books: List<Book>,
    expanded: Boolean,
    reducedMotion: Boolean,
    onToggleExpand: () -> Unit,
    onClick: () -> Unit,
) {
    val series = summary.series
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val motion = BookconverterTheme.motion
    val expandMs = motion.durationOrZero(motion.expansionMs, reducedMotion)
    val shrinkMs = motion.durationOrZero(motion.stateChangeMs, reducedMotion)
    val borderColor by animateColorAsState(
        targetValue = if (expanded) colors.accent.copy(alpha = 0.55f) else colors.stroke,
        animationSpec = tween(durationMillis = expandMs),
        label = "series-tab-card-border",
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = expandMs),
        label = "series-tab-chevron",
    )
    val representativeCoverPath = remember(books) {
        books.firstNotNullOfOrNull { it.coverPath?.takeIf { path -> path.isNotBlank() } }
    }
    val booksText = when (summary.bookCount) {
        0 -> "Nenhum livro"
        1 -> "1 livro"
        else -> "${summary.bookCount} livros"
    }
    val termsText = when (summary.termCount) {
        0 -> "Sem termos"
        1 -> "1 termo"
        else -> "${summary.termCount} termos"
    }

    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = "Abrir série", role = Role.Button, onClick = onClick),
        color = colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .defaultMinSize(minHeight = 72.dp)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                EditorialBookCover(
                    title = series.name,
                    author = series.author,
                    coverPath = representativeCoverPath,
                    reducedMotion = reducedMotion,
                    modifier = Modifier.width(44.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = series.name,
                        color = colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!series.author.isNullOrBlank()) {
                        Text(
                            text = series.author,
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "$booksText · $termsText",
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.accentSoft)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "v${series.glossaryVersion}",
                                color = colors.accentText,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                if (books.isNotEmpty()) {
                    IconButton(
                        onClick = onToggleExpand,
                        modifier = Modifier
                            .defaultMinSize(minWidth = spacing.touchTarget, minHeight = spacing.touchTarget)
                            .semantics {
                                contentDescription = if (expanded) "Recolher volumes de ${series.name}" else "Expandir volumes de ${series.name}"
                                stateDescription = if (expanded) "Expandido" else "Recolhido"
                            },
                    ) {
                        Icon(
                            imageVector = EditorialIcons.ChevronDown,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier
                                .size(20.dp)
                                .rotate(chevronRotation)
                                .clearAndSetSemantics {},
                        )
                    }
                }
                Text(
                    "›",
                    color = colors.textSecondary,
                    fontSize = 22.sp,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .clearAndSetSemantics {},
                )
            }
            AnimatedVisibility(
                visible = expanded && books.isNotEmpty(),
                enter = expandVertically(tween(expandMs)) + fadeIn(tween(expandMs)),
                exit = shrinkVertically(tween(shrinkMs)) + fadeOut(tween(shrinkMs)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    EditorialDivider()
                    books.forEachIndexed { index, book ->
                        if (index > 0) {
                            EditorialDivider(modifier = Modifier.padding(horizontal = spacing.md))
                        }
                        val positionText = book.seriesPosition?.trim()?.takeIf { it.isNotEmpty() } ?: "—"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = spacing.md, vertical = spacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                        ) {
                            Text(
                                text = positionText,
                                style = BookconverterTheme.typography.tabularNumber,
                                color = if (positionText == "—") colors.textTertiary else colors.accentText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(min = 28.dp, max = 56.dp),
                            )
                            EditorialBookCover(
                                title = book.title,
                                author = book.author,
                                coverPath = book.coverPath,
                                reducedMotion = reducedMotion,
                                modifier = Modifier.width(36.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = book.title,
                                    color = colors.textPrimary,
                                    style = BookconverterTheme.typography.bookTitle,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!book.author.isNullOrBlank()) {
                                    Text(
                                        text = book.author,
                                        color = colors.textSecondary,
                                        style = BookconverterTheme.typography.metadataText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeriesDetailScreen(
    series: Series,
    glossary: List<GlossaryEntry>,
    memoryEntries: List<SeriesMemoryEntry>,
    isExtractingMemory: Boolean,
    extractionProgress: String?,
    allBooks: List<Book>,
    message: String?,
    metadataLookupState: BookMetadataLookupUiState,
    onDismissMessage: () -> Unit,
    onBack: () -> Unit,
    onUpdateSeries: (Long, String, String?, String, String?, Boolean) -> Unit,
    onDeleteSeries: (Long) -> Unit,
    onToggleBook: (Book) -> Unit,
    onSaveTerm: (Long, String, String, String?) -> Unit,
    onDeleteTerm: (Long) -> Unit,
    onImportTxt: (Uri) -> Unit,
    onExportTxt: (Uri) -> Unit,
    onExtractMemory: (Book) -> Unit,
    onCancelExtraction: () -> Unit,
    onApproveProposal: (Long, String?) -> Unit,
    onRejectProposal: (Long) -> Unit,
    onDeleteMemoryEntry: (Long) -> Unit,
    onUpdateMemoryEntry: (Long, String) -> Unit,
    onSearchBookMetadata: (String, String, String) -> Unit,
    onCancelBookMetadataSearch: () -> Unit,
    onClearBookMetadataSearch: () -> Unit,
    onUnlinkMetadata: (Long?) -> Unit,
    onApplyBookAndSeriesMetadata: (Long?, BookMetadataReviewSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    var unlinkBookId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showUnlinkMetadata by rememberSaveable { mutableStateOf(false) }
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var showLinkBooksDialog by rememberSaveable { mutableStateOf(false) }
    var showMetadataLookup by rememberSaveable { mutableStateOf(false) }
    var lookupInitialBookId by rememberSaveable { mutableStateOf<Long?>(null) }
    var termIdToEdit by rememberSaveable { mutableStateOf<Long?>(null) }
    var termIdToDelete by rememberSaveable { mutableStateOf<Long?>(null) }
    var showAddTermDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteSeriesDialog by rememberSaveable { mutableStateOf(false) }
    var showDiscardNotesDialog by rememberSaveable { mutableStateOf(false) }

    var showPickBookDialog by rememberSaveable { mutableStateOf(false) }
    var entryIdToEdit by rememberSaveable { mutableStateOf<Long?>(null) }
    var memoryEntryIdToDelete by rememberSaveable { mutableStateOf<Long?>(null) }
    var memoryFilter by rememberSaveable { mutableStateOf("PENDING") }
    var glossaryQuery by rememberSaveable(series.id) { mutableStateOf("") }
    var selectedTab by rememberSaveable(series.id) { mutableStateOf(SeriesDetailTab.OVERVIEW) }

    var notesText by rememberSaveable(series.id, series.styleNotes) { mutableStateOf(series.styleNotes) }
    val isNotesModified = notesText != series.styleNotes
    val handleBack: () -> Unit = {
        handleSeriesDetailBack(
            isNotesModified = isNotesModified,
            isExtractingMemory = isExtractingMemory,
            onShowDiscardDialog = { showDiscardNotesDialog = true },
            onBack = onBack,
        )
    }
    BackHandler(onBack = handleBack)

    val snackbarHostState = remember { SnackbarHostState() }
    val pinnedErrorMessage = message?.takeIf(::isSeriesErrorMessage)
    val transientSnackbarMessage = message?.takeUnless(::isSeriesErrorMessage)
    LaunchedEffect(transientSnackbarMessage) {
        val msg = transientSnackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = msg,
            actionLabel = "OK",
            duration = SnackbarDuration.Short,
        )
        onDismissMessage()
    }

    val linkedBooks = remember(allBooks, series.id) {
        allBooks
            .filter { it.seriesId == series.id }
            .sortedWith(SeriesVolumeComparator)
    }
    val filteredGlossary = remember(glossary, glossaryQuery) {
        filterGlossaryEntries(glossary, glossaryQuery)
    }
    val pendingCount = remember(memoryEntries) { memoryEntries.count { it.status == MemoryStatus.PENDING } }
    val approvedCount = remember(memoryEntries) { memoryEntries.count { it.status == MemoryStatus.APPROVED } }
    val allCount = memoryEntries.size
    val filteredEntries = remember(memoryEntries, memoryFilter) {
        when (memoryFilter) {
            "PENDING" -> memoryEntries.filter { it.status == MemoryStatus.PENDING }
            "APPROVED" -> memoryEntries.filter { it.status == MemoryStatus.APPROVED }
            else -> memoryEntries
        }
    }
    val seriesCharacters = remember(series.charactersJson) { parseNamedItems(series.charactersJson) }
    val seriesLocations = remember(series.locationsJson) { parseNamedItems(series.locationsJson) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportTxt(uri)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) onExportTxt(uri)
    }

    AdaptiveInsetContainer(modifier = modifier) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Pinned Header, Section Tabs, and Persistent Error Banner
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(BookconverterTheme.colors.surface)
                                .border(1.dp, BookconverterTheme.colors.stroke, CircleShape)
                                .clickable(role = Role.Button, onClickLabel = "Voltar", onClick = handleBack)
                                .semantics { contentDescription = "Voltar" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "‹",
                                fontSize = 26.sp,
                                color = BookconverterTheme.colors.textPrimary,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("Série", color = BookconverterTheme.colors.textSecondary, fontSize = 11.sp)
                            Text(
                                text = series.name,
                                fontFamily = Serif,
                                color = BookconverterTheme.colors.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            if (!series.author.isNullOrBlank()) {
                                Text(
                                    text = series.author,
                                    color = BookconverterTheme.colors.textSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        OutlinedButton(
                            onClick = { showRenameDialog = true },
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text("Editar", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    AdaptiveSelectablePillGroup(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SeriesDetailTab.entries.forEach { tab ->
                            AdaptiveSelectablePill(
                                label = tab.label,
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                contentDescription = "Seção ${tab.label}",
                                fontSize = 12.sp,
                                selectedTextColor = BookconverterTheme.colors.accentText,
                                selectedFontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    pinnedErrorMessage?.let { errorMsg ->
                        SeriesPinnedErrorBanner(
                            message = errorMsg,
                            onDismiss = onDismissMessage,
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 96.dp),
                ) {
                    if (selectedTab == SeriesDetailTab.OVERVIEW) {
                        // Resumo breve, personagens, locais e atribuição da série (quando salvos)
                        val seriesAttribution = formatSourceAttribution(
                            metadataSourcesJson = series.metadataSourcesJson,
                            charactersJson = series.charactersJson,
                            locationsJson = series.locationsJson,
                        )
                        if (!series.summary.isNullOrBlank() || seriesCharacters.isNotEmpty() || seriesLocations.isNotEmpty() || seriesAttribution != null) {
                            item {
                                M3Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 16.dp),
                                    color = BookconverterTheme.colors.surface,
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                ) {
                                    Column(Modifier.padding(16.dp)) {
                                        Text(
                                            text = "Sobre a série",
                                            fontFamily = Serif,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 18.sp,
                                            color = BookconverterTheme.colors.textPrimary,
                                        )
                                        if (!series.summary.isNullOrBlank()) {
                                            Text(
                                                text = series.summary,
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 13.sp,
                                                modifier = Modifier.padding(top = 6.dp),
                                            )
                                        }
                                        if (seriesCharacters.isNotEmpty()) {
                                            SavedNamedItemsBlock(
                                                title = "Personagens (${seriesCharacters.size})",
                                                items = seriesCharacters,
                                            )
                                        }
                                        if (seriesLocations.isNotEmpty()) {
                                            SavedNamedItemsBlock(
                                                title = "Locais (${seriesLocations.size})",
                                                items = seriesLocations,
                                            )
                                        }
                                        if (seriesAttribution != null) {
                                            Text(
                                                text = seriesAttribution,
                                                color = BookconverterTheme.colors.textTertiary,
                                                fontSize = 11.sp,
                                                modifier = Modifier.padding(top = 8.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Section: Notas de Estilo
                        item {
                            M3Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 16.dp),
                                color = BookconverterTheme.colors.surface,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Text(
                                        text = "Notas de estilo",
                                        fontFamily = Serif,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 18.sp,
                                        color = BookconverterTheme.colors.textPrimary,
                                    )
                                    Text(
                                        text = "Orientações e diretrizes de tom enviadas ao modelo de tradução.",
                                        color = BookconverterTheme.colors.textSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
                                    )
                                    OutlinedTextField(
                                        value = notesText,
                                        onValueChange = { notesText = it },
                                        placeholder = {
                                            Text("Ex: Tom medieval solene. Manter títulos nobiliárquicos em inglês...")
                                        },
                                        minLines = 3,
                                        maxLines = 8,
                                        colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        Button(
                                            onClick = { onUpdateSeries(series.id, series.name, series.author, notesText, null, true) },
                                            enabled = isNotesModified,
                                            colors = ButtonDefaults.buttonColors(containerColor = BookconverterTheme.colors.accent),
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                        ) {
                                            Text("Salvar notas", fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                        }

                        // Section: Livros da Série
                        item(key = "linked-books-header") {
                            M3Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = if (linkedBooks.isEmpty()) 16.dp else 8.dp),
                                color = BookconverterTheme.colors.surface,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = "Livros da série",
                                                fontFamily = Serif,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp,
                                                color = BookconverterTheme.colors.textPrimary,
                                            )
                                            Text(
                                                text = "${linkedBooks.size} ${if (linkedBooks.size == 1) "livro vinculado" else "livros vinculados"}",
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 12.sp,
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = { showLinkBooksDialog = true },
                                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                        ) {
                                            Text("+ Vincular", fontSize = 13.sp)
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedButton(
                                        onClick = {
                                            onClearBookMetadataSearch()
                                            lookupInitialBookId = linkedBooks.firstOrNull()?.id
                                            showMetadataLookup = true
                                        },
                                        border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp),
                                    ) {
                                        Text(
                                            if (series.hasLinkedMetadata()) "Corrigir informações do livro" else "Buscar informações do livro",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    if (series.hasLinkedMetadata()) {
                                        TextButton(
                                            onClick = {
                                                unlinkBookId = null
                                                showUnlinkMetadata = true
                                            },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                        ) {
                                            Text("Desvincular informações da série")
                                        }
                                    }
                                    if (linkedBooks.isEmpty()) {
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            text = "Nenhum livro vinculado a esta série. Vincule livros importados da sua biblioteca para compartilhar o glossário e estilo.",
                                            color = BookconverterTheme.colors.textTertiary,
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }
                        }
                        if (linkedBooks.isNotEmpty()) {
                            items(linkedBooks, key = { "linked-book-${it.id}" }) { book ->
                                val bookCharacters = remember(book.charactersJson) { parseNamedItems(book.charactersJson) }
                                val bookLocations = remember(book.locationsJson) { parseNamedItems(book.locationsJson) }
                                val bookAttr = remember(book.metadataSourcesJson, book.charactersJson, book.locationsJson) {
                                    formatSourceAttribution(
                                        metadataSourcesJson = book.metadataSourcesJson,
                                        charactersJson = book.charactersJson,
                                        locationsJson = book.locationsJson,
                                    )
                                }
                                M3Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                    color = BookconverterTheme.colors.surface,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            val positionText = book.seriesPosition?.trim()?.takeIf { it.isNotEmpty() } ?: "—"
                                            Text(
                                                text = positionText,
                                                style = BookconverterTheme.typography.tabularNumber,
                                                color = if (positionText == "—") {
                                                    BookconverterTheme.colors.textTertiary
                                                } else {
                                                    BookconverterTheme.colors.accentText
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(min = 24.dp, max = 52.dp),
                                            )
                                            EditorialBookCover(
                                                title = book.title,
                                                author = book.author,
                                                coverPath = book.coverPath,
                                                modifier = Modifier.width(40.dp),
                                            )
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    text = book.title,
                                                    color = BookconverterTheme.colors.textPrimary,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                val details = listOfNotNull(
                                                    book.author,
                                                    book.publishedDate,
                                                    book.publisher,
                                                    book.isbn?.let { "ISBN $it" },
                                                    book.format,
                                                    sizeLabel(book.sizeBytes),
                                                ).joinToString(" · ")
                                                Text(details, color = BookconverterTheme.colors.textSecondary, fontSize = 12.sp)
                                            }
                                            TextButton(
                                                onClick = { onToggleBook(book) },
                                                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            ) {
                                                Text("Desvincular", fontSize = 12.sp)
                                            }
                                        }
                                        if (book.hasLinkedMetadata()) {
                                            TextButton(
                                                onClick = {
                                                    unlinkBookId = book.id
                                                    showUnlinkMetadata = true
                                                },
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            ) {
                                                Text("Desvincular informações")
                                            }
                                        }
                                        if (!book.summary.isNullOrBlank()) {
                                            Text(
                                                text = book.summary,
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 12.sp,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(top = 6.dp),
                                            )
                                        }
                                        if (bookCharacters.isNotEmpty()) {
                                            Text(
                                                text = "Personagens: ${bookCharacters.joinToString(", ") { it.name }}",
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 11.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(top = 4.dp),
                                            )
                                        }
                                        if (bookLocations.isNotEmpty()) {
                                            Text(
                                                text = "Locais: ${bookLocations.joinToString(", ") { it.name }}",
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 11.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                        }
                                        if (bookAttr != null) {
                                            Text(
                                                text = bookAttr,
                                                color = BookconverterTheme.colors.textTertiary,
                                                fontSize = 11.sp,
                                                modifier = Modifier.padding(top = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            item(key = "linked-books-spacer") {
                                Spacer(Modifier.height(8.dp))
                            }
                        }

                        // Section: Zona de Perigo (Excluir Série)
                        item {
                            M3Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 24.dp),
                                color = BookconverterTheme.colors.surface,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Text(
                                        text = "Zona de Perigo",
                                        fontFamily = Serif,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp,
                                        color = BookconverterTheme.colors.danger,
                                    )
                                    Text(
                                        text = "A exclusão apagará o glossário e as notas de estilo desta série. Os livros da sua biblioteca NÃO serão apagados.",
                                        color = BookconverterTheme.colors.textSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
                                    )
                                    OutlinedButton(
                                        onClick = { showDeleteSeriesDialog = true },
                                        border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.danger),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp),
                                    ) {
                                        Text("Excluir série", fontSize = 14.sp)
                                    }
                                }
                            }
                        }
                    }

                    if (selectedTab == SeriesDetailTab.GLOSSARY) {
                        // Section: Glossário
                        item(key = "glossary-header") {
                            M3Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = if (filteredGlossary.isEmpty()) 16.dp else 8.dp),
                                color = BookconverterTheme.colors.surface,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = "Glossário",
                                                    fontFamily = Serif,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 18.sp,
                                                    color = BookconverterTheme.colors.textPrimary,
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(999.dp))
                                                        .background(BookconverterTheme.colors.accentSoft)
                                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                                ) {
                                                    Text(
                                                        text = "v${series.glossaryVersion}",
                                                        color = BookconverterTheme.colors.accentText,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "${glossary.size} ${if (glossary.size == 1) "termo cadastrado" else "termos cadastrados"}",
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 12.sp,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            onClick = { showAddTermDialog = true },
                                            colors = ButtonDefaults.buttonColors(containerColor = BookconverterTheme.colors.accent),
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        ) {
                                            Text("+ Termo", fontSize = 12.sp, maxLines = 2)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                importLauncher.launch(arrayOf("text/plain", "*/*"))
                                            },
                                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        ) {
                                            Text("Importar .txt", fontSize = 12.sp, maxLines = 2)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                val filename = "${sanitizeFileName(series.name)}_glossario.txt"
                                                exportLauncher.launch(filename)
                                            },
                                            enabled = glossary.isNotEmpty(),
                                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        ) {
                                            Text("Exportar .txt", fontSize = 12.sp, maxLines = 2)
                                        }
                                    }
                                    if (glossary.isNotEmpty() || glossaryQuery.isNotEmpty()) {
                                        Spacer(Modifier.height(12.dp))
                                        OutlinedTextField(
                                            value = glossaryQuery,
                                            onValueChange = { glossaryQuery = it },
                                            label = { Text("Buscar no glossário") },
                                            placeholder = { Text("Filtrar por termo original ou tradução…") },
                                            singleLine = true,
                                            trailingIcon = if (glossaryQuery.isNotEmpty()) {
                                                {
                                                    TextButton(
                                                        onClick = { glossaryQuery = "" },
                                                        modifier = Modifier
                                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                            .semantics { contentDescription = "Limpar busca do glossário" },
                                                        colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                                                    ) {
                                                        Text("✕", fontSize = 14.sp, modifier = Modifier.clearAndSetSemantics {})
                                                    }
                                                }
                                            } else {
                                                null
                                            },
                                            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    if (glossary.isEmpty()) {
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            text = "Nenhum termo cadastrado. Adicione termos manualmente ou importe um arquivo .txt compatível com desktop (Original → Traduzido).",
                                            color = BookconverterTheme.colors.textTertiary,
                                            fontSize = 13.sp,
                                        )
                                    } else if (filteredGlossary.isEmpty()) {
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            text = "Nenhum termo encontrado para \"${glossaryQuery.trim()}\".",
                                            color = BookconverterTheme.colors.textTertiary,
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }
                        }
                        if (filteredGlossary.isNotEmpty()) {
                            items(filteredGlossary, key = { "glossary-${it.id}" }) { entry ->
                                M3Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                    color = BookconverterTheme.colors.surface,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            val textPrimary = BookconverterTheme.colors.textPrimary
                                            val accentText = BookconverterTheme.colors.accentText
                                            Text(
                                                text = buildAnnotatedString {
                                                    withStyle(SpanStyle(color = textPrimary, fontWeight = FontWeight.SemiBold)) {
                                                        append(entry.sourceTerm)
                                                    }
                                                    withStyle(SpanStyle(color = accentText, fontWeight = FontWeight.Bold)) {
                                                        append(" → ")
                                                    }
                                                    withStyle(SpanStyle(color = textPrimary)) {
                                                        append(entry.targetTerm)
                                                    }
                                                },
                                                fontSize = 14.sp,
                                            )
                                            if (!entry.notes.isNullOrBlank()) {
                                                Text(
                                                    text = entry.notes,
                                                    color = BookconverterTheme.colors.textSecondary,
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.padding(top = 2.dp),
                                                )
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            TextButton(
                                                onClick = { termIdToEdit = entry.id },
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                                            ) {
                                                Text("Editar", fontSize = 12.sp)
                                            }
                                            TextButton(
                                                onClick = { termIdToDelete = entry.id },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .semantics { contentDescription = "Excluir termo" },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
                                            ) {
                                                Text("✕", fontSize = 14.sp)
                                            }
                                        }
                                    }
                                }
                            }
                            item(key = "glossary-spacer") {
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                    }

                    if (selectedTab == SeriesDetailTab.MEMORY) {
                        // Section: Memória por IA (D2)
                        item(key = "memory-header") {
                            M3Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = if (filteredEntries.isEmpty()) 16.dp else 8.dp),
                                color = BookconverterTheme.colors.surface,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = "Memória por IA",
                                                fontFamily = Serif,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp,
                                                color = BookconverterTheme.colors.textPrimary,
                                            )
                                            Text(
                                                text = "Extraia termos, personagens e estilo de livros da biblioteca com IA.",
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                        }
                                    }

                                    Spacer(Modifier.height(12.dp))

                                    Button(
                                        onClick = { showPickBookDialog = true },
                                        enabled = !isExtractingMemory,
                                        colors = ButtonDefaults.buttonColors(containerColor = BookconverterTheme.colors.accent),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp),
                                    ) {
                                        Text(
                                            text = if (isExtractingMemory) "Extraindo com IA…" else "+ Extrair de um livro",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }

                                    if (isExtractingMemory) {
                                        Spacer(Modifier.height(12.dp))
                                        M3Surface(
                                            color = BookconverterTheme.colors.field,
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, BookconverterTheme.colors.accent.copy(alpha = 0.5f)),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(20.dp),
                                                    color = BookconverterTheme.colors.accent,
                                                    strokeWidth = 2.dp,
                                                )
                                                Spacer(Modifier.width(12.dp))
                                                Text(
                                                    text = extractionProgress ?: "Analisando livro com IA…",
                                                    color = BookconverterTheme.colors.textPrimary,
                                                    fontSize = 13.sp,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                TextButton(
                                                    onClick = onCancelExtraction,
                                                    colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                ) {
                                                    Text("Cancelar", fontSize = 12.sp)
                                                }
                                            }
                                        }
                                    }

                                    Spacer(Modifier.height(16.dp))

                                    AdaptiveSelectablePillGroup(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        val filterOptions = listOf(
                                            "PENDING" to "Pendentes ($pendingCount)",
                                            "APPROVED" to "Aprovados ($approvedCount)",
                                            "ALL" to "Todos ($allCount)",
                                        )
                                        filterOptions.forEach { (key, label) ->
                                            AdaptiveSelectablePill(
                                                label = label,
                                                selected = memoryFilter == key,
                                                onClick = { memoryFilter = key },
                                                contentDescription = "Filtro $label",
                                                fontSize = 12.sp,
                                                selectedTextColor = BookconverterTheme.colors.accentText,
                                                selectedFontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }

                                    if (filteredEntries.isEmpty()) {
                                        Spacer(Modifier.height(16.dp))
                                        val emptyMsg = when {
                                            memoryEntries.isEmpty() -> "Nenhuma proposta de memória extraída ainda. Toque em \"+ Extrair de um livro\" para que a IA analise personagens, termos e estilo a partir de qualquer livro importado."
                                            memoryFilter == "PENDING" -> "Nenhuma proposta pendente de revisão."
                                            memoryFilter == "APPROVED" -> "Nenhuma proposta aprovada nesta série."
                                            else -> "Nenhuma entrada encontrada."
                                        }
                                        Text(
                                            text = emptyMsg,
                                            color = BookconverterTheme.colors.textTertiary,
                                            fontSize = 13.sp,
                                            modifier = Modifier.padding(vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                        if (filteredEntries.isNotEmpty()) {
                            items(filteredEntries, key = { "memory-${it.id}" }) { entry ->
                                M3Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 10.dp),
                                    color = BookconverterTheme.colors.surface,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(BookconverterTheme.colors.accentSoft)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = memoryCategoryLabel(entry.category),
                                                    color = BookconverterTheme.colors.accentText,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                            val (statusBg, statusColor) = when (entry.status) {
                                                MemoryStatus.APPROVED -> BookconverterTheme.colors.positiveSoft to BookconverterTheme.colors.positive
                                                MemoryStatus.REJECTED -> BookconverterTheme.colors.dangerSoft to BookconverterTheme.colors.danger
                                                else -> BookconverterTheme.colors.warningSoft to BookconverterTheme.colors.warning
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(statusBg)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = memoryStatusLabel(entry.status),
                                                    color = statusColor,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                            Spacer(Modifier.width(2.dp))
                                            Text(
                                                text = "· ${entry.sourceBookTitle}",
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }

                                        Spacer(Modifier.height(8.dp))

                                        val textPrimary = BookconverterTheme.colors.textPrimary
                                        val accentText = BookconverterTheme.colors.accentText
                                        Text(
                                            text = buildAnnotatedString {
                                                withStyle(SpanStyle(color = textPrimary, fontWeight = FontWeight.SemiBold)) {
                                                    append(entry.sourceTerm)
                                                }
                                                withStyle(SpanStyle(color = accentText, fontWeight = FontWeight.Bold)) {
                                                    append(" → ")
                                                }
                                                withStyle(SpanStyle(color = textPrimary)) {
                                                    append(entry.targetTerm)
                                                }
                                            },
                                            fontSize = 15.sp,
                                        )

                                        if (!entry.notes.isNullOrBlank()) {
                                            Text(
                                                text = entry.notes,
                                                color = BookconverterTheme.colors.textSecondary,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                        }

                                        Spacer(Modifier.height(8.dp))
                                        M3Surface(
                                            color = BookconverterTheme.colors.field,
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Column(Modifier.padding(10.dp)) {
                                                Text(
                                                    text = "Trecho original em \"${entry.sourceBookTitle}\":",
                                                    color = BookconverterTheme.colors.textTertiary,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                                Spacer(Modifier.height(3.dp))
                                                Text(
                                                    text = "“${entry.excerpt}”",
                                                    color = BookconverterTheme.colors.textSecondary,
                                                    fontSize = 12.sp,
                                                    fontStyle = FontStyle.Italic,
                                                )
                                            }
                                        }

                                        if (!entry.conflictWarning.isNullOrBlank()) {
                                            Spacer(Modifier.height(8.dp))
                                            M3Surface(
                                                color = BookconverterTheme.colors.danger.copy(alpha = 0.12f),
                                                shape = RoundedCornerShape(8.dp),
                                                border = BorderStroke(1.dp, BookconverterTheme.colors.danger.copy(alpha = 0.45f)),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text("⚠", color = BookconverterTheme.colors.danger, fontSize = 13.sp)
                                                    Text(
                                                        text = entry.conflictWarning,
                                                        color = BookconverterTheme.colors.danger,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Medium,
                                                    )
                                                }
                                            }
                                        }

                                        Spacer(Modifier.height(10.dp))
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                            itemVerticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (entry.status == MemoryStatus.PENDING) {
                                                Button(
                                                    onClick = { onApproveProposal(entry.id, null) },
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = BookconverterTheme.colors.positive,
                                                        contentColor = BookconverterTheme.colors.onPositive,
                                                    ),
                                                    shape = RoundedCornerShape(8.dp),
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                ) {
                                                    Text("Aprovar", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                                }
                                                OutlinedButton(
                                                    onClick = { entryIdToEdit = entry.id },
                                                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                                    shape = RoundedCornerShape(8.dp),
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                ) {
                                                    Text("Editar", fontSize = 13.sp)
                                                }
                                                TextButton(
                                                    onClick = { onRejectProposal(entry.id) },
                                                    colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                ) {
                                                    Text("Rejeitar", fontSize = 13.sp)
                                                }
                                            } else if (entry.status == MemoryStatus.APPROVED) {
                                                OutlinedButton(
                                                    onClick = { entryIdToEdit = entry.id },
                                                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                                    shape = RoundedCornerShape(8.dp),
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                ) {
                                                    Text("Editar tradução", fontSize = 12.sp)
                                                }
                                            } else if (entry.status == MemoryStatus.REJECTED) {
                                                OutlinedButton(
                                                    onClick = { onApproveProposal(entry.id, null) },
                                                    border = BorderStroke(1.dp, BookconverterTheme.colors.positive),
                                                    shape = RoundedCornerShape(8.dp),
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.positive),
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                ) {
                                                    Text("Reconsiderar", fontSize = 12.sp)
                                                }
                                            }

                                            TextButton(
                                                onClick = { memoryEntryIdToDelete = entry.id },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .semantics { contentDescription = "Excluir proposta de memória" },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
                                            ) {
                                                Text("✕", fontSize = 14.sp)
                                            }
                                        }
                                    }
                                }
                            }
                            item(key = "memory-spacer") {
                                Spacer(Modifier.height(6.dp))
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
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = BookconverterTheme.colors.surface,
                    contentColor = BookconverterTheme.colors.textPrimary,
                    actionColor = BookconverterTheme.colors.accentText,
                    dismissActionContentColor = BookconverterTheme.colors.textSecondary,
                )
            }
        }
    }

    if (showUnlinkMetadata) {
        AlertDialog(
            onDismissRequest = { showUnlinkMetadata = false },
            containerColor = BookconverterTheme.colors.surface,
            titleContentColor = BookconverterTheme.colors.textPrimary,
            textContentColor = BookconverterTheme.colors.textSecondary,
            title = { Text("Desvincular informações") },
            text = {
                val target = if (unlinkBookId == null) "da série" else "do livro"
                Text("Remover os dados da busca $target? O título do livro e o nome da série permanecem, assim como dados manuais e termos do glossário.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUnlinkMetadata = false
                        onUnlinkMetadata(unlinkBookId)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                ) { Text("Desvincular informações") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showUnlinkMetadata = false },
                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                ) { Text("Cancelar") }
            },
        )
    }

    if (showRenameDialog) {
        EditSeriesDialog(
            series = series,
            currentName = series.name,
            currentAuthor = series.author.orEmpty(),
            currentSummary = series.summary.orEmpty(),
            allBooks = allBooks,
            initialBook = linkedBooks.firstOrNull(),
            lookupState = metadataLookupState,
            onSearchBookMetadata = onSearchBookMetadata,
            onCancelBookMetadataSearch = onCancelBookMetadataSearch,
            onClearBookMetadataSearch = onClearBookMetadataSearch,
            onApplyMetadata = onApplyBookAndSeriesMetadata,
            onConfirm = { newName, newAuthor, newSummary ->
                showRenameDialog = false
                onClearBookMetadataSearch()
                onUpdateSeries(series.id, newName, newAuthor, series.styleNotes, newSummary, false)
            },
            onDismiss = {
                showRenameDialog = false
                onClearBookMetadataSearch()
            },
        )
    }

    if (showMetadataLookup) {
        val initialBook = remember(allBooks, lookupInitialBookId, linkedBooks) {
            allBooks.firstOrNull { it.id == lookupInitialBookId } ?: linkedBooks.firstOrNull()
        }
        BookMetadataLookupDialog(
            books = allBooks,
            initialBook = initialBook,
            existingSeries = series,
            lookupState = metadataLookupState,
            onSearch = onSearchBookMetadata,
            onCancelSearch = onCancelBookMetadataSearch,
            onConfirm = { targetBook, selection ->
                showMetadataLookup = false
                onClearBookMetadataSearch()
                onApplyBookAndSeriesMetadata(targetBook?.id, selection)
            },
            onDismiss = {
                showMetadataLookup = false
                onClearBookMetadataSearch()
            },
        )
    }

    if (showLinkBooksDialog) {
        LinkBooksDialog(
            series = series,
            allBooks = allBooks,
            onToggleBook = onToggleBook,
            onDismiss = { showLinkBooksDialog = false },
        )
    }

    if (showAddTermDialog) {
        AddEditTermDialog(
            initialEntry = null,
            onSave = { src, tgt, notes ->
                showAddTermDialog = false
                onSaveTerm(0L, src, tgt, notes)
            },
            onDismiss = { showAddTermDialog = false },
        )
    }

    termIdToEdit?.let { entryId ->
        val entry = glossary.firstOrNull { it.id == entryId }
        if (entry != null) {
            AddEditTermDialog(
                initialEntry = entry,
                onSave = { src, tgt, notes ->
                    termIdToEdit = null
                    onSaveTerm(entry.id, src, tgt, notes)
                },
                onDismiss = { termIdToEdit = null },
            )
        }
    }

    if (showDiscardNotesDialog) {
        val dialogTitle = when {
            isExtractingMemory && isNotesModified -> "Sair da série?"
            isExtractingMemory -> "Cancelar extração de memória?"
            else -> "Descartar alterações?"
        }
        val dialogBody = when {
            isExtractingMemory && isNotesModified ->
                "A extração de memória por IA está em andamento e você tem alterações não salvas nas notas de estilo. Sair cancelará a extração e descartará as alterações."
            isExtractingMemory ->
                "Uma extração de memória por IA está em andamento. Se você sair agora, a extração será cancelada."
            else ->
                "Você tem alterações não salvas nas notas de estilo. Deseja descartá-las e sair?"
        }
        val confirmText = when {
            isExtractingMemory && isNotesModified -> "Cancelar extração e sair"
            isExtractingMemory -> "Cancelar e sair"
            else -> "Descartar"
        }
        AlertDialog(
            onDismissRequest = { showDiscardNotesDialog = false },
            containerColor = BookconverterTheme.colors.surface,
            titleContentColor = BookconverterTheme.colors.textPrimary,
            textContentColor = BookconverterTheme.colors.textSecondary,
            shape = RoundedCornerShape(16.dp),
            title = {
                Text(
                    text = dialogTitle,
                    fontFamily = Serif,
                    fontWeight = FontWeight.Bold,
                    color = BookconverterTheme.colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = dialogBody,
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                DangerButton(
                    onClick = {
                        showDiscardNotesDialog = false
                        if (isExtractingMemory) {
                            onCancelExtraction()
                        }
                        onBack()
                    },
                ) {
                    Text(confirmText, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDiscardNotesDialog = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                ) {
                    Text(if (isExtractingMemory) "Continuar na série" else "Continuar editando")
                }
            },
        )
    }

    if (showDeleteSeriesDialog) {
        DeleteSeriesDialog(
            seriesName = series.name,
            onConfirm = {
                showDeleteSeriesDialog = false
                onDeleteSeries(series.id)
            },
            onDismiss = { showDeleteSeriesDialog = false },
        )
    }

    if (showPickBookDialog) {
        PickBookForExtractionDialog(
            allBooks = allBooks,
            onSelectBook = { book ->
                showPickBookDialog = false
                onExtractMemory(book)
            },
            onDismiss = { showPickBookDialog = false },
        )
    }

    termIdToDelete?.let { entryId ->
        val entry = glossary.firstOrNull { it.id == entryId }
        if (entry != null) {
            DestructiveConfirmDialog(
                title = "Excluir termo do glossário?",
                message = "Deseja excluir o termo \"${entry.sourceTerm} → ${entry.targetTerm}\" do glossário?",
                secondaryMessage = "Esta exclusão é permanente e o termo deixará de ser aplicado nas próximas traduções desta série.",
                confirmLabel = "Excluir termo",
                onConfirm = {
                    termIdToDelete = null
                    onDeleteTerm(entry.id)
                },
                onDismiss = { termIdToDelete = null },
            )
        }
    }

    memoryEntryIdToDelete?.let { entryId ->
        val entry = memoryEntries.firstOrNull { it.id == entryId }
        if (entry != null) {
            val entryText = if (entry.targetTerm.isNotBlank()) {
                "${entry.sourceTerm} → ${entry.targetTerm}"
            } else {
                entry.sourceTerm
            }
            DestructiveConfirmDialog(
                title = "Excluir entrada de memória?",
                message = "Deseja excluir a entrada de memória \"$entryText\"?",
                secondaryMessage = "Esta exclusão é permanente e não pode ser desfeita.",
                confirmLabel = "Excluir",
                onConfirm = {
                    memoryEntryIdToDelete = null
                    onDeleteMemoryEntry(entry.id)
                },
                onDismiss = { memoryEntryIdToDelete = null },
            )
        }
    }

    entryIdToEdit?.let { entryId ->
        val entry = memoryEntries.firstOrNull { it.id == entryId }
        if (entry != null) {
            EditMemoryProposalDialog(
                entry = entry,
                onApproveWithEdit = { id, editedTarget ->
                    entryIdToEdit = null
                    onApproveProposal(id, editedTarget)
                },
                onUpdateOnly = { id, newTarget ->
                    entryIdToEdit = null
                    onUpdateMemoryEntry(id, newTarget)
                },
                onDismiss = { entryIdToEdit = null },
            )
        }
    }
}

@Composable
private fun SeriesPinnedErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    M3Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = BookconverterTheme.colors.danger.copy(alpha = 0.14f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.danger.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "!",
                color = BookconverterTheme.colors.danger,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Text(
                text = message,
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Fechar", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun MessageBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    M3Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = BookconverterTheme.colors.field,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = message,
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 13.sp,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
            )
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = "Fechar", onClick = onDismiss)
                    .semantics { contentDescription = "Fechar aviso" }
                    .padding(4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("✕", color = BookconverterTheme.colors.textSecondary, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun CreateSeriesDialog(
    initialName: String = "",
    initialAuthor: String = "",
    allBooks: List<Book> = emptyList(),
    initialBook: Book? = null,
    lookupState: BookMetadataLookupUiState = BookMetadataLookupUiState(),
    onSearchBookMetadata: (String, String, String) -> Unit = { _, _, _ -> },
    onCancelBookMetadataSearch: () -> Unit = {},
    onClearBookMetadataSearch: () -> Unit = {},
    onConfirm: (
        name: String,
        author: String?,
        styleNotes: String,
        summary: String?,
        targetBookId: Long?,
        metadataSelection: BookMetadataReviewSelection?,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var author by rememberSaveable(initialAuthor) { mutableStateOf(initialAuthor) }
    var styleNotes by rememberSaveable { mutableStateOf("") }
    var summary by rememberSaveable { mutableStateOf("") }
    var showError by rememberSaveable { mutableStateOf(false) }
    var showLookup by rememberSaveable { mutableStateOf(false) }
    var pendingTargetBookId by rememberSaveable(initialBook?.id) { mutableStateOf(initialBook?.id) }
    var pendingSelection by remember { mutableStateOf<BookMetadataReviewSelection?>(null) }

    AdaptiveFormDialog(
        title = "Nova série",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    if (name.isNotBlank()) {
                        onConfirm(
                            name.trim(),
                            author.trim().ifEmpty { null },
                            styleNotes.trim(),
                            summary.trim().ifEmpty { null },
                            pendingTargetBookId,
                            pendingSelection,
                        )
                    } else {
                        showError = true
                    }
                },
            ) {
                Text("Criar")
            }
        },
    ) {
        OutlinedButton(
            onClick = {
                onClearBookMetadataSearch()
                showLookup = true
            },
            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
        ) {
            Text("Buscar informações do livro", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        if (pendingSelection != null) {
            val sel = pendingSelection!!
            val sourcesLine = sel.allContributingSources.joinToString(", ") { it.displayName }
            val extras = listOfNotNull(
                sel.characters.size.takeIf { it > 0 }?.let { "$it pers." },
                sel.locations.size.takeIf { it > 0 }?.let { "$it locais" },
            ).joinToString(", ")
            val suffix = listOfNotNull(
                sourcesLine.takeIf { it.isNotEmpty() },
                extras.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
            Text(
                text = if (suffix.isNotEmpty()) {
                    "Dados prontos para aplicar ao criar ($suffix)."
                } else {
                    "Dados prontos para aplicar ao criar."
                },
                color = BookconverterTheme.colors.positive,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                showError = false
            },
            label = { Text("Nome da série") },
            placeholder = { Text("Ex: O Senhor dos Anéis") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && name.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = author,
            onValueChange = { author = it },
            label = { Text("Autor (opcional)") },
            placeholder = { Text("Ex: J.R.R. Tolkien") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = summary,
            onValueChange = { summary = it },
            label = { Text("Resumo breve da série (opcional)") },
            placeholder = { Text("Resumo curto sobre a saga...") },
            minLines = 2,
            maxLines = 4,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = styleNotes,
            onValueChange = { styleNotes = it },
            label = { Text("Notas de estilo (opcional)") },
            placeholder = { Text("Ex: Tom épico e arcaico...") },
            minLines = 2,
            maxLines = 4,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        if (showError) {
            Text(
                text = "O nome da série é obrigatório.",
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (showLookup) {
        val currentBook = remember(allBooks, pendingTargetBookId, initialBook) {
            allBooks.firstOrNull { it.id == pendingTargetBookId } ?: initialBook
        }
        BookMetadataLookupDialog(
            books = allBooks,
            initialBook = currentBook,
            existingSeries = null,
            currentSeriesName = name,
            currentSeriesAuthor = author,
            currentSeriesSummary = summary,
            lookupState = lookupState,
            onSearch = onSearchBookMetadata,
            onCancelSearch = onCancelBookMetadataSearch,
            onConfirm = { chosenBook, selection ->
                showLookup = false
                onClearBookMetadataSearch()
                pendingTargetBookId = chosenBook?.id
                pendingSelection = selection
                selection.appliedValue(MetadataField.SERIES_NAME)?.let { name = it }
                selection.appliedValue(MetadataField.AUTHOR)?.let { author = it }
                selection.appliedValue(MetadataField.SERIES_SUMMARY)?.let { summary = it }
                showError = false
            },
            onDismiss = {
                showLookup = false
                onClearBookMetadataSearch()
            },
        )
    }
}

@Composable
private fun EditSeriesDialog(
    series: Series,
    currentName: String,
    currentAuthor: String,
    currentSummary: String,
    allBooks: List<Book>,
    initialBook: Book?,
    lookupState: BookMetadataLookupUiState,
    onSearchBookMetadata: (String, String, String) -> Unit,
    onCancelBookMetadataSearch: () -> Unit,
    onClearBookMetadataSearch: () -> Unit,
    onApplyMetadata: (Long?, BookMetadataReviewSelection) -> Unit,
    onConfirm: (newName: String, newAuthor: String?, newSummary: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(series.id, currentName) { mutableStateOf(currentName) }
    var author by rememberSaveable(series.id, currentAuthor) { mutableStateOf(currentAuthor) }
    var summary by rememberSaveable(series.id, currentSummary) { mutableStateOf(currentSummary) }
    var showError by rememberSaveable { mutableStateOf(false) }
    var showLookup by rememberSaveable { mutableStateOf(false) }

    AdaptiveFormDialog(
        title = "Editar série",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    if (name.isNotBlank()) {
                        onConfirm(
                            name.trim(),
                            author.trim().ifEmpty { null },
                            summary.trim().ifEmpty { null },
                        )
                    } else {
                        showError = true
                    }
                },
            ) {
                Text("Salvar")
            }
        },
    ) {
        OutlinedButton(
            onClick = {
                onClearBookMetadataSearch()
                showLookup = true
            },
            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
        ) {
            Text("Buscar informações do livro", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                showError = false
            },
            label = { Text("Nome da série") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && name.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = author,
            onValueChange = { author = it },
            label = { Text("Autor (opcional)") },
            placeholder = { Text("Ex: J.R.R. Tolkien") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = summary,
            onValueChange = { summary = it },
            label = { Text("Resumo breve da série (opcional)") },
            minLines = 2,
            maxLines = 4,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        if (showError) {
            Text(
                text = "O nome da série não pode ser vazio.",
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (showLookup) {
        BookMetadataLookupDialog(
            books = allBooks,
            initialBook = initialBook,
            existingSeries = series,
            currentSeriesName = name,
            currentSeriesAuthor = author,
            currentSeriesSummary = summary,
            lookupState = lookupState,
            onSearch = onSearchBookMetadata,
            onCancelSearch = onCancelBookMetadataSearch,
            onConfirm = { chosenBook, selection ->
                showLookup = false
                onClearBookMetadataSearch()
                selection.appliedValue(MetadataField.SERIES_NAME)?.let { name = it }
                selection.appliedValue(MetadataField.AUTHOR)?.let { author = it }
                selection.appliedValue(MetadataField.SERIES_SUMMARY)?.let { summary = it }
                showError = false
                onApplyMetadata(chosenBook?.id, selection)
            },
            onDismiss = {
                showLookup = false
                onClearBookMetadataSearch()
            },
        )
    }
}

@Composable
private fun LinkBooksDialog(
    series: Series,
    allBooks: List<Book>,
    onToggleBook: (Book) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        title = {
            Text(
                text = "Vincular livros à série",
                fontFamily = Serif,
                fontWeight = FontWeight.Bold,
                color = BookconverterTheme.colors.textPrimary,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                Text(
                    text = "Selecione os livros que pertencem a \"${series.name}\":",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                if (allBooks.isEmpty()) {
                    Text(
                        text = "Nenhum livro importado na biblioteca.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                        items(allBooks, key = { it.id }) { book ->
                            val isLinked = book.seriesId == series.id
                            val isLinkedOther = book.seriesId != null && book.seriesId != series.id
                            AdaptiveCheckboxRow(
                                checked = isLinked,
                                onCheckedChange = { onToggleBook(book) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentPadding = PaddingValues(8.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = book.title,
                                        color = BookconverterTheme.colors.textPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val statusNote = when {
                                        isLinked -> "Vinculado a esta série"
                                        isLinkedOther -> "Vinculado a outra série (será movido)"
                                        else -> "Não vinculado a nenhuma série"
                                    }
                                    Text(
                                        text = statusNote,
                                        color = if (isLinked) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textTertiary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = BookconverterTheme.colors.accent),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Concluir")
            }
        },
    )
}

@Composable
private fun AddEditTermDialog(
    initialEntry: GlossaryEntry?,
    onSave: (source: String, target: String, notes: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var source by rememberSaveable(initialEntry?.id) { mutableStateOf(initialEntry?.sourceTerm.orEmpty()) }
    var target by rememberSaveable(initialEntry?.id) { mutableStateOf(initialEntry?.targetTerm.orEmpty()) }
    var notes by rememberSaveable(initialEntry?.id) { mutableStateOf(initialEntry?.notes.orEmpty()) }
    var showError by rememberSaveable(initialEntry?.id) { mutableStateOf(false) }

    AdaptiveFormDialog(
        title = if (initialEntry == null) "Novo termo" else "Editar termo",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    if (source.isNotBlank() && target.isNotBlank()) {
                        onSave(source.trim(), target.trim(), notes.trim().ifEmpty { null })
                    } else {
                        showError = true
                    }
                },
            ) {
                Text("Salvar")
            }
        },
    ) {
        OutlinedTextField(
            value = source,
            onValueChange = {
                source = it
                showError = false
            },
            label = { Text("Termo original (source)") },
            placeholder = { Text("Ex: Golden Snitch") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && source.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = target,
            onValueChange = {
                target = it
                showError = false
            },
            label = { Text("Tradução (target)") },
            placeholder = { Text("Ex: Pomo de Ouro") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && target.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            label = { Text("Notas / Contexto (opcional)") },
            placeholder = { Text("Ex: Objeto de Quadribol") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        if (showError) {
            Text(
                text = "Preencha o termo original e a tradução.",
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun DeleteSeriesDialog(
    seriesName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        title = {
            Text(
                text = "Excluir série?",
                fontFamily = Serif,
                fontWeight = FontWeight.Bold,
                color = BookconverterTheme.colors.danger,
            )
        },
        text = {
            Text(
                text = "Tem certeza de que deseja excluir a série \"$seriesName\"?\n\nAs notas de estilo e todo o glossário serão apagados permanentemente.\n\nOs livros da sua biblioteca NÃO serão apagados e continuarão intactos.",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 14.sp,
            )
        },
        confirmButton = {
            DangerButton(onClick = onConfirm) {
                Text("Excluir série")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Cancelar")
            }
        },
    )
}

@Composable
private fun PickBookForExtractionDialog(
    allBooks: List<Book>,
    onSelectBook: (Book) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        title = {
            Text(
                text = "Extrair memória de um livro",
                fontFamily = Serif,
                fontWeight = FontWeight.Bold,
                color = BookconverterTheme.colors.textPrimary,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                Text(
                    text = "Escolha um livro da sua biblioteca (original, traduzido no PC ou em português) para extrair termos, personagens e estilo via IA:",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                if (allBooks.isEmpty()) {
                    Text(
                        text = "Nenhum livro importado na biblioteca.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(allBooks, key = { it.id }) { book ->
                            M3Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = "Selecionar ${book.title}",
                                        onClick = { onSelectBook(book) },
                                    ),
                                color = BookconverterTheme.colors.field,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 56.dp)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = book.title,
                                            color = BookconverterTheme.colors.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val details = listOfNotNull(book.author, book.format, sizeLabel(book.sizeBytes))
                                            .joinToString(" · ")
                                        Text(
                                            text = details,
                                            color = BookconverterTheme.colors.textSecondary,
                                            fontSize = 12.sp,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "›",
                                        color = BookconverterTheme.colors.accentText,
                                        fontSize = 20.sp,
                                        modifier = Modifier.clearAndSetSemantics {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Cancelar")
            }
        },
    )
}

@Composable
private fun EditMemoryProposalDialog(
    entry: SeriesMemoryEntry,
    onApproveWithEdit: (Long, String) -> Unit,
    onUpdateOnly: (Long, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var target by rememberSaveable(entry.id) { mutableStateOf(entry.targetTerm) }
    var showError by rememberSaveable { mutableStateOf(false) }

    AdaptiveFormDialog(
        title = if (entry.status == MemoryStatus.PENDING) "Editar e aprovar proposta" else "Editar tradução",
        onDismissRequest = onDismiss,
        confirmButton = {
            if (entry.status == MemoryStatus.PENDING) {
                PrimaryButton(
                    onClick = {
                        if (target.isNotBlank()) {
                            onApproveWithEdit(entry.id, target.trim())
                        } else {
                            showError = true
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BookconverterTheme.colors.positive,
                        contentColor = BookconverterTheme.colors.onPositive,
                    ),
                ) {
                    Text("Aprovar", fontWeight = FontWeight.SemiBold)
                }
            } else {
                PrimaryButton(
                    onClick = {
                        if (target.isNotBlank()) {
                            onUpdateOnly(entry.id, target.trim())
                        } else {
                            showError = true
                        }
                    },
                ) {
                    Text("Salvar")
                }
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(BookconverterTheme.colors.accentSoft)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = memoryCategoryLabel(entry.category),
                    color = BookconverterTheme.colors.accentText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = entry.sourceBookTitle,
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Original: ${entry.sourceTerm}",
            color = BookconverterTheme.colors.textPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = target,
            onValueChange = {
                target = it
                showError = false
            },
            label = { Text("Tradução (pt-BR)") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && target.isBlank(),
        )
        if (showError) {
            Text(
                text = "A tradução não pode ficar vazia.",
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        M3Surface(
            color = BookconverterTheme.colors.field,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(10.dp)) {
                Text(
                    text = "Trecho original em \"${entry.sourceBookTitle}\":",
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "“${entry.excerpt}”",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 12.sp,
                    fontStyle = FontStyle.Italic,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun memoryCategoryLabel(category: String): String = when (category) {
    MemoryCategory.TERM -> "Termo"
    MemoryCategory.CHARACTER -> "Personagem"
    MemoryCategory.PAIR -> "Par EN↔PT"
    else -> category
}

private fun memoryStatusLabel(status: String): String = when (status) {
    MemoryStatus.PENDING -> "Pendente"
    MemoryStatus.APPROVED -> "Aprovado"
    MemoryStatus.REJECTED -> "Rejeitado"
    else -> status
}

@Composable
private fun SavedNamedItemsBlock(
    title: String,
    items: List<MetadataNamedItem>,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        items.forEach { item ->
            val origin = formatNamedItemOrigin(item)
            val aliasPart = item.aliases.takeIf { it.isNotEmpty() }?.joinToString(", ")
            val detail = listOfNotNull(
                aliasPart?.let { "também: $it" },
                item.description?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(BookconverterTheme.colors.field)
                    .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "${item.name} ($origin)",
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun sanitizeFileName(name: String): String {
    val clean = name.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('_')
    return if (clean.isEmpty()) "glossario" else clean
}
