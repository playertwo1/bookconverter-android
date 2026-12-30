package io.github.playertwo1.bookconverter.ui.verify

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.epub.Verification
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.PendingMetadataReview
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookCoverManager
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.resolveAuthorNames
import io.github.playertwo1.bookconverter.data.suggestSeriesName
import io.github.playertwo1.bookconverter.ui.PtBr
import io.github.playertwo1.bookconverter.ui.components.AdaptiveCheckboxRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.BookDeleteImpact
import io.github.playertwo1.bookconverter.ui.components.DeleteBookConfirmDialog
import io.github.playertwo1.bookconverter.ui.components.JobStatusBadge
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.languageLabel
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.EditorialActionPillButton
import io.github.playertwo1.bookconverter.ui.theme.EditorialBookCover
import io.github.playertwo1.bookconverter.ui.theme.EditorialDivider
import io.github.playertwo1.bookconverter.ui.theme.EditorialErrorBanner
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.EditorialSectionHeader
import io.github.playertwo1.bookconverter.ui.theme.EditorialStatusPill
import io.github.playertwo1.bookconverter.ui.theme.EditorialTone
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import androidx.compose.material3.Surface as M3Surface

@Composable
fun VerificationScreen(
    bookId: Long,
    onBack: () -> Unit,
    onStartTranslation: (Long) -> Unit,
    onReviewExport: (Long) -> Unit = {},
    onOpenActivity: () -> Unit = {},
    onOpenSeries: (Long) -> Unit = {},
    onBookDeleted: (String) -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as Application
    val vm: VerificationViewModel = viewModel(key = "verify-$bookId") { VerificationViewModel(app, bookId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val allSeries by vm.allSeries.collectAsStateWithLifecycle()
    val deleting by vm.deleting.collectAsStateWithLifecycle()
    val deleteError by vm.deleteError.collectAsStateWithLifecycle()
    val enrichmentBusy by vm.enrichmentBusy.collectAsStateWithLifecycle()
    val enrichmentError by vm.enrichmentError.collectAsStateWithLifecycle()

    val spacing = BookconverterTheme.spacing
    val colors = BookconverterTheme.colors

    AdaptiveInsetContainer {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.md),
        ) {
            when (val s = state) {
                is VerifyState.Loading -> {
                    DetailTopBar(onBack = onBack)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 96.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(color = colors.accent)
                        Spacer(Modifier.height(spacing.sm))
                        Text(
                            "Verificando…",
                            color = colors.textSecondary,
                            style = BookconverterTheme.typography.authorText,
                        )
                    }
                }
                is VerifyState.Failed -> {
                    DetailTopBar(onBack = onBack)
                    Spacer(Modifier.height(spacing.md))
                    EditorialErrorBanner(
                        message = s.message,
                        actionLabel = "Tentar novamente",
                        onAction = vm::retry,
                    )
                    Spacer(Modifier.height(spacing.sm))
                    EditorialActionPillButton(
                        label = "Voltar",
                        onClick = onBack,
                        isPrimary = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is VerifyState.Ready -> ReadyContent(
                    book = s.book,
                    v = s.v,
                    series = s.series,
                    allSeries = allSeries,
                    jobs = s.jobs,
                    authors = s.authors,
                    enrichmentStatus = s.enrichmentStatus,
                    pendingReview = s.pendingReview,
                    enrichmentBusy = enrichmentBusy,
                    enrichmentError = enrichmentError,
                    deleting = deleting,
                    deleteError = deleteError,
                    onBack = onBack,
                    onStartTranslation = onStartTranslation,
                    onReviewExport = onReviewExport,
                    onOpenActivity = onOpenActivity,
                    onOpenSeries = onOpenSeries,
                    onLinkToSeries = vm::linkBookToSeries,
                    onCreateSeries = vm::createSeriesForBook,
                    onApplyPendingReview = vm::applyPendingReview,
                    onDismissPendingReview = vm::dismissPendingReview,
                    onRetryEnrichment = vm::retryEnrichment,
                    onDeleteBook = { onFinished ->
                        vm.deleteBook(onDeleted = onBookDeleted, onFinished = onFinished)
                    },
                )
            }
        }
    }
}

@Composable
private fun DetailTopBar(
    onBack: () -> Unit,
    completedJobId: Long? = null,
    onReviewExport: (Long) -> Unit = {},
    hasSeries: Boolean = true,
    deleting: Boolean = false,
    onStartTranslation: () -> Unit = {},
    onRequestCreateSeries: () -> Unit = {},
    onRequestDelete: () -> Unit = {},
    showActions: Boolean = false,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .defaultMinSize(minWidth = spacing.touchTarget, minHeight = spacing.touchTarget)
                .semantics { contentDescription = "Voltar" },
        ) {
            Icon(
                imageVector = EditorialIcons.ArrowBack,
                contentDescription = null,
                tint = colors.textPrimary,
            )
        }
        Spacer(Modifier.weight(1f))
        if (showActions) {
            if (completedJobId != null) {
                IconButton(
                    onClick = { onReviewExport(completedJobId) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = spacing.touchTarget, minHeight = spacing.touchTarget)
                        .semantics { contentDescription = "Revisar e exportar tradução" },
                ) {
                    Icon(
                        imageVector = EditorialIcons.Share,
                        contentDescription = null,
                        tint = colors.textPrimary,
                    )
                }
            }
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier
                        .defaultMinSize(minWidth = spacing.touchTarget, minHeight = spacing.touchTarget)
                        .semantics { contentDescription = "Mais opções do livro" },
                ) {
                    Icon(
                        imageVector = EditorialIcons.MoreVert,
                        contentDescription = null,
                        tint = colors.textPrimary,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Nova tradução") },
                        onClick = {
                            menuExpanded = false
                            onStartTranslation()
                        },
                    )
                    if (!hasSeries) {
                        DropdownMenuItem(
                            text = { Text("Vincular a uma série") },
                            enabled = !deleting,
                            onClick = {
                                menuExpanded = false
                                onRequestCreateSeries()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (deleting) "Excluindo…" else "Excluir livro",
                                color = colors.danger,
                            )
                        },
                        enabled = !deleting,
                        onClick = {
                            menuExpanded = false
                            onRequestDelete()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadyContent(
    book: Book,
    v: Verification,
    series: Series?,
    allSeries: List<Series>,
    jobs: List<TranslationJob>,
    authors: List<String>,
    enrichmentStatus: EnrichmentStatus,
    pendingReview: PendingMetadataReview?,
    enrichmentBusy: Boolean,
    enrichmentError: String?,
    deleting: Boolean,
    deleteError: String?,
    onBack: () -> Unit,
    onStartTranslation: (Long) -> Unit,
    onReviewExport: (Long) -> Unit,
    onOpenActivity: () -> Unit,
    onOpenSeries: (Long) -> Unit,
    onLinkToSeries: (Long) -> Unit,
    onCreateSeries: (String, String?) -> Unit,
    onApplyPendingReview: (Set<MetadataField>) -> Unit,
    onDismissPendingReview: () -> Unit,
    onRetryEnrichment: () -> Unit,
    onDeleteBook: (onFinished: () -> Unit) -> Unit,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val typography = BookconverterTheme.typography
    val reducedMotion = rememberReducedMotionEnabled()

    var showLinkSeriesSheet by rememberSaveable(book.id) { mutableStateOf(false) }
    var showCreateSeriesDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    var showDeleteBookDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    var checksExpanded by rememberSaveable(book.id) { mutableStateOf(false) }

    val authorsDisplay = remember(authors, book.author) {
        resolveAuthorNames(book.author, authors)
            .joinToString(", ")
    }
    val completedJob = remember(jobs) {
        jobs.firstOrNull { it.status == JobStatus.COMPLETED }
    }
    val activeOrPausedJob = remember(jobs) {
        jobs.firstOrNull { it.status in JobStatus.RUNNABLE_STATUSES || it.status in JobStatus.PAUSED_STATUSES }
    }
    val summaryText = remember(book.summary) { BookCoverManager.resolveSummaryText(book) }
    val summarySourceLabel = remember(book.summary, book.fieldSourcesJson, book.metadataSourcesJson) {
        BookCoverManager.resolveSummarySourceLabel(book)
    }
    val metadataSourceLabels = remember(
        book.coverSource,
        book.titleIsProvisional,
        book.fieldSourcesJson,
        book.metadataSourcesJson,
    ) {
        BookCoverManager.resolveMetadataSourceLabels(book)
    }

    DetailTopBar(
        onBack = onBack,
        completedJobId = completedJob?.id,
        onReviewExport = onReviewExport,
        hasSeries = series != null,
        deleting = deleting,
        onStartTranslation = { onStartTranslation(book.id) },
        onRequestCreateSeries = { showLinkSeriesSheet = true },
        onRequestDelete = { showDeleteBookDialog = true },
        showActions = true,
    )

    // Centered 2:3 cover
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = spacing.xs, bottom = spacing.lg),
        contentAlignment = Alignment.Center,
    ) {
        EditorialBookCover(
            title = book.title,
            author = authorsDisplay.ifBlank { null },
            coverPath = book.coverPath,
            reducedMotion = reducedMotion,
            cornerRadius = BookconverterTheme.radii.card,
            contentDescription = "Capa de ${book.title}",
            modifier = Modifier
                .widthIn(max = 176.dp)
                .fillMaxWidth(),
        )
    }

    // Editorial title, authors, series + volume
    Text(
        text = book.title,
        style = typography.editorialTitle,
        color = colors.textPrimary,
        modifier = Modifier.semantics { heading() },
    )
    if (authorsDisplay.isNotBlank()) {
        Spacer(Modifier.height(spacing.xxs))
        Text(
            text = authorsDisplay,
            style = typography.authorText,
            color = colors.textSecondary,
        )
    }
    if (series != null) {
        Spacer(Modifier.height(spacing.md))
        val seriesLine = buildString {
            append(series.name)
            val pos = book.seriesPosition?.trim()?.takeIf { it.isNotEmpty() }
            if (pos != null) {
                append(" · Livro ")
                append(pos)
            }
        }
        M3Surface(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = spacing.touchTarget)
                .clip(BookconverterTheme.radii.pill)
                .clickable(
                    role = Role.Button,
                    onClickLabel = "Abrir série ${series.name}",
                    onClick = { onOpenSeries(series.id) },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = "Abrir série $seriesLine"
                },
            color = colors.accentSoft,
            shape = BookconverterTheme.radii.pill,
            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.25f)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacing.md, vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                Icon(
                    imageVector = EditorialIcons.SeriesLayers,
                    contentDescription = null,
                    tint = colors.accentText,
                    modifier = Modifier
                        .size(20.dp)
                        .clearAndSetSemantics {},
                )
                Text(
                    text = seriesLine,
                    style = typography.authorText,
                    color = colors.accentText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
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

    val showMetadataReviewCard = enrichmentStatus == EnrichmentStatus.NEEDS_REVIEW ||
        enrichmentStatus == EnrichmentStatus.FAILED ||
        enrichmentStatus == EnrichmentStatus.WAITING_NETWORK
    if (showMetadataReviewCard) {
        Spacer(Modifier.height(spacing.md))
        MetadataReviewCard(
            bookId = book.id,
            enrichmentStatus = enrichmentStatus,
            pendingReview = pendingReview,
            busy = enrichmentBusy,
            errorMessage = enrichmentError,
            onApplySelected = onApplyPendingReview,
            onDismiss = onDismissPendingReview,
            onRetry = onRetryEnrichment,
        )
    }

    EditorialDivider(modifier = Modifier.padding(vertical = spacing.md))

    // Synopsis section
    EditorialSectionHeader(
        title = "Resumo",
        trailingText = summarySourceLabel?.let { "Fonte: $it" },
    )
    Spacer(Modifier.height(spacing.xs))
    Text(
        text = summaryText,
        style = typography.authorText,
        color = if (book.summary.isNullOrBlank()) colors.textTertiary else colors.textPrimary,
    )
    if (metadataSourceLabels.isNotEmpty()) {
        Spacer(Modifier.height(spacing.xs))
        Text(
            text = "Fontes dos metadados: ${metadataSourceLabels.joinToString(" · ")}",
            style = typography.captionText,
            color = colors.textTertiary,
        )
    }

    Spacer(Modifier.height(spacing.md))

    // Compact metadata row + translation status pill
    val metadataLine = listOfNotNull(
        book.format,
        sizeLabel(book.sizeBytes),
        languageLabel(book.language),
        book.isbn?.trim()?.takeIf { it.isNotEmpty() }?.let { "ISBN $it" },
    ).joinToString(" · ")

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        Text(
            text = metadataLine,
            style = typography.metadataText,
            color = colors.textSecondary,
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = spacing.sm)
                .align(Alignment.CenterVertically),
        )
        DetailTranslationStatusPill(jobs = jobs)
    }

    Spacer(Modifier.height(spacing.md))

    // Primary indigo pill CTA
    val (primaryLabel, primaryIcon, primaryClick) = when {
        activeOrPausedJob != null -> Triple(
            "Continuar tradução",
            EditorialIcons.Translate,
            onOpenActivity,
        )
        completedJob != null -> Triple(
            "Revisar e exportar",
            EditorialIcons.CheckCircle,
            { onReviewExport(completedJob.id) },
        )
        else -> Triple(
            "Traduzir livro",
            EditorialIcons.Translate,
            { onStartTranslation(book.id) },
        )
    }
    EditorialActionPillButton(
        label = primaryLabel,
        icon = primaryIcon,
        isPrimary = true,
        onClick = primaryClick,
        modifier = Modifier.fillMaxWidth(),
    )

    if (activeOrPausedJob != null || completedJob != null) {
        Spacer(Modifier.height(spacing.xs))
        EditorialActionPillButton(
            label = "Nova tradução",
            icon = EditorialIcons.Add,
            isPrimary = false,
            onClick = { onStartTranslation(book.id) },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (series == null) {
        Spacer(Modifier.height(spacing.xs))
        EditorialActionPillButton(
            label = "Vincular a uma série",
            icon = EditorialIcons.SeriesLayers,
            isPrimary = false,
            enabled = !deleting,
            onClick = { showLinkSeriesSheet = true },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    EditorialDivider(modifier = Modifier.padding(vertical = spacing.md))

    // Verification & chapters summary
    val allChecksOk = v.tocEntries > 0 && v.tocBroken == 0 && v.coverage >= Verification.MIN_COVERAGE
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = spacing.touchTarget)
            .clip(RoundedCornerShape(BookconverterTheme.radii.control))
            .clickable(
                role = Role.Button,
                onClickLabel = if (checksExpanded) "Recolher verificações" else "Expandir verificações",
            ) { checksExpanded = !checksExpanded }
            .padding(vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "Verificações do arquivo",
                style = typography.sectionHeading,
                color = colors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "${count(v.spineDocs)} capítulos · " +
                    if (allChecksOk) "Estrutura pronta para tradução" else "Verifique os detalhes abaixo",
                style = typography.metadataText,
                color = colors.textSecondary,
            )
        }
        Icon(
            imageVector = if (checksExpanded) EditorialIcons.ChevronDown else EditorialIcons.ChevronRight,
            contentDescription = null,
            tint = colors.textSecondary,
        )
    }

    AnimatedVisibility(
        visible = checksExpanded,
        enter = expandVertically(tween(BookconverterTheme.motion.durationOrZero(BookconverterTheme.motion.expansionMs, reducedMotion))),
        exit = shrinkVertically(tween(BookconverterTheme.motion.durationOrZero(BookconverterTheme.motion.expansionMs, reducedMotion))),
    ) {
        Column(
            modifier = Modifier.padding(top = spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            CheckCard(
                ok = true,
                title = "Formato reconhecido",
                detail = "EPUB ${v.version.orEmpty()} sem proteção".replace("  ", " "),
            )
            CheckCard(
                ok = v.tocEntries > 0 && v.tocBroken == 0,
                title = "Estrutura detectada",
                detail = "${count(v.spineDocs)} documentos na ordem de leitura · " +
                    (if (v.tocEntries > 0) "índice com ${count(v.tocEntries)} entradas" else "sem índice") +
                    (if (v.tocBroken > 0) " · ${v.tocBroken} link(s) quebrado(s)" else ""),
            )
            CheckCard(
                ok = v.coverage >= Verification.MIN_COVERAGE,
                title = "Texto extraível",
                detail = "${count(v.blocks)} blocos · ${count(v.chars)} caracteres · cobertura " +
                    String.format(PtBr, "%.1f%%", v.coverage * 100),
            )
            CheckCard(
                ok = true,
                title = "Direitos de acesso",
                detail = if (v.obfuscatedFonts) "Sem DRM · fontes ofuscadas (permitido)" else "Sem DRM detectado",
            )
            if (series != null) {
                CheckCard(
                    ok = true,
                    title = "Série vinculada",
                    detail = listOfNotNull(series.name, series.author?.takeIf { it.isNotBlank() }).joinToString(" · "),
                )
            }
        }
    }

    if (jobs.isNotEmpty()) {
        Spacer(Modifier.height(spacing.md))
        EditorialSectionHeader(title = "Traduções")
        Spacer(Modifier.height(spacing.xs))
        jobs.forEach { job ->
            BookTranslationJobCard(
                job = job,
                onReviewExport = { onReviewExport(job.id) },
                onOpenActivity = onOpenActivity,
            )
        }
    }

    Spacer(Modifier.height(spacing.lg))

    // Section: Zona de Perigo (Excluir Livro)
    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = spacing.xl),
        color = colors.surface,
        shape = RoundedCornerShape(BookconverterTheme.radii.card),
        border = BorderStroke(1.dp, colors.stroke),
    ) {
        Column(Modifier.padding(spacing.md)) {
            Text(
                text = "Zona de Perigo",
                style = typography.sectionHeading,
                color = colors.danger,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "A exclusão removerá este livro da biblioteca, apagará o arquivo armazenado e todas as traduções associadas.",
                color = colors.textSecondary,
                style = typography.metadataText,
                modifier = Modifier.padding(top = spacing.xxs, bottom = spacing.sm),
            )
            deleteError?.let { errorMsg ->
                Text(
                    text = errorMsg,
                    color = colors.danger,
                    style = typography.metadataText,
                    modifier = Modifier.padding(bottom = spacing.xs),
                )
            }
            OutlinedButton(
                onClick = { showDeleteBookDialog = true },
                enabled = !deleting,
                border = BorderStroke(1.dp, colors.danger),
                shape = RoundedCornerShape(BookconverterTheme.radii.control),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.danger),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                    .semantics { contentDescription = "Excluir livro ${book.title}" },
            ) {
                Text(
                    text = if (deleting) "Excluindo…" else "Excluir livro",
                    style = typography.authorText,
                )
            }
        }
    }

    if (showLinkSeriesSheet) {
        LinkBookToSeriesSheet(
            existingSeries = allSeries,
            onSelectSeries = { seriesId ->
                showLinkSeriesSheet = false
                onLinkToSeries(seriesId)
            },
            onCreateNewSeries = {
                showLinkSeriesSheet = false
                showCreateSeriesDialog = true
            },
            onDismiss = { showLinkSeriesSheet = false },
        )
    }

    if (showCreateSeriesDialog) {
        CreateBookSeriesDialog(
            initialName = suggestSeriesName(book.title),
            initialAuthor = authorsDisplay.ifBlank { book.author.orEmpty() },
            onConfirm = { name, author ->
                showCreateSeriesDialog = false
                onCreateSeries(name, author)
            },
            onDismiss = { showCreateSeriesDialog = false },
        )
    }

    if (showDeleteBookDialog) {
        DeleteBookConfirmDialog(
            impact = BookDeleteImpact(
                bookId = book.id,
                bookTitle = book.title,
                sizeBytes = book.sizeBytes,
                totalTranslations = jobs.size,
                activeOrQueuedTranslations = jobs.count { it.status in JobStatus.RUNNABLE_STATUSES },
                belongsToSeries = series != null || book.seriesId != null,
            ),
            deleting = deleting,
            onConfirm = {
                onDeleteBook { showDeleteBookDialog = false }
            },
            onDismiss = { showDeleteBookDialog = false },
        )
    }
}

/** Same precedence the library list uses in `resolveBookTranslationStatus`. */
internal fun jobForStatusPill(jobs: List<TranslationJob>): TranslationJob? = jobs.firstOrNull { it.status in JobStatus.IN_PROGRESS_STATUSES }
    ?: jobs.firstOrNull { it.status == JobStatus.QUEUED }
    ?: jobs.firstOrNull { it.status == JobStatus.COMPLETED }
    ?: jobs.firstOrNull { it.status in JobStatus.PAUSED_STATUSES }
    ?: jobs.firstOrNull()

@Composable
private fun DetailTranslationStatusPill(jobs: List<TranslationJob>) {
    val latest = jobForStatusPill(jobs)
    val (label, tone, icon: ImageVector) = when {
        latest != null && latest.status == JobStatus.COMPLETED ->
            Triple("Traduzido", EditorialTone.Positive, EditorialIcons.CheckCircle)
        latest != null && latest.status in JobStatus.IN_PROGRESS_STATUSES -> {
            val pct = if (latest.blockTotal > 0) ((latest.blockDone * 100) / latest.blockTotal).coerceIn(0, 100) else 0
            Triple("Traduzindo $pct%", EditorialTone.Accent, EditorialIcons.Translate)
        }
        latest != null && latest.status == JobStatus.QUEUED ->
            Triple("Na fila", EditorialTone.Accent, EditorialIcons.Clock)
        latest != null && latest.status in JobStatus.PAUSED_STATUSES -> {
            val pct = if (latest.blockTotal > 0) ((latest.blockDone * 100) / latest.blockTotal).coerceIn(0, 100) else 0
            Triple("Pausado $pct%", EditorialTone.Warning, EditorialIcons.Pause)
        }
        latest != null && latest.status == JobStatus.FAILED ->
            Triple("Falhou", EditorialTone.Danger, EditorialIcons.WarningCircle)
        latest != null && latest.status == JobStatus.CANCELLED ->
            Triple("Cancelado", EditorialTone.Neutral, EditorialIcons.WarningCircle)
        else ->
            Triple("Não traduzido", EditorialTone.Neutral, EditorialIcons.BookOpen)
    }

    EditorialStatusPill(label = label, tone = tone, icon = icon)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkBookToSeriesSheet(
    existingSeries: List<Series>,
    onSelectSeries: (Long) -> Unit,
    onCreateNewSeries: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val typography = BookconverterTheme.typography

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.xl)
                .padding(bottom = spacing.xl),
        ) {
            Text(
                text = "Vincular a uma série",
                style = typography.sectionHeading,
                color = colors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(spacing.xxs))
            Text(
                text = if (existingSeries.isNotEmpty()) {
                    "Escolha uma série existente ou crie uma nova para este livro."
                } else {
                    "Nenhuma série cadastrada ainda. Crie uma nova série para organizar volumes e glossário."
                },
                style = typography.metadataText,
                color = colors.textSecondary,
            )
            if (existingSeries.isNotEmpty()) {
                Spacer(Modifier.height(spacing.sm))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                ) {
                    items(existingSeries, key = { it.id }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = spacing.touchTarget)
                                .clip(RoundedCornerShape(BookconverterTheme.radii.control))
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "Vincular à série ${item.name}",
                                    onClick = { onSelectSeries(item.id) },
                                )
                                .padding(horizontal = spacing.xs, vertical = spacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                        ) {
                            Icon(
                                imageVector = EditorialIcons.SeriesLayers,
                                contentDescription = null,
                                tint = colors.accentText,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clearAndSetSemantics {},
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = typography.sectionHeading,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                item.author?.trim()?.takeIf { it.isNotEmpty() }?.let { author ->
                                    Text(
                                        text = author,
                                        style = typography.metadataText,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Icon(
                                imageVector = EditorialIcons.ChevronRight,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clearAndSetSemantics {},
                            )
                        }
                    }
                }
                EditorialDivider(modifier = Modifier.padding(vertical = spacing.sm))
            } else {
                Spacer(Modifier.height(spacing.md))
            }
            EditorialActionPillButton(
                label = "Criar nova série",
                icon = EditorialIcons.Add,
                isPrimary = existingSeries.isEmpty(),
                onClick = onCreateNewSeries,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CreateBookSeriesDialog(
    initialName: String,
    initialAuthor: String,
    onConfirm: (String, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var author by rememberSaveable(initialAuthor) { mutableStateOf(initialAuthor) }
    var showError by rememberSaveable { mutableStateOf(false) }

    val fieldColors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field)

    AdaptiveFormDialog(
        title = "Nova série",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    if (name.isNotBlank()) {
                        onConfirm(name.trim(), author.trim().ifEmpty { null })
                    } else {
                        showError = true
                    }
                },
            ) {
                Text("Criar")
            }
        },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                showError = false
            },
            label = { Text("Nome da série") },
            singleLine = true,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
            isError = showError && name.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = author,
            onValueChange = { author = it },
            label = { Text("Autor (opcional)") },
            singleLine = true,
            colors = fieldColors,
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookTranslationJobCard(
    job: TranslationJob,
    onReviewExport: () -> Unit,
    onOpenActivity: () -> Unit,
) {
    val isCompleted = job.status == JobStatus.COMPLETED
    val borderColor = if (isCompleted) {
        BookconverterTheme.colors.positive.copy(alpha = 0.35f)
    } else {
        BookconverterTheme.colors.stroke
    }
    val progressDetail = when (job.status) {
        JobStatus.COMPLETED -> "${count(job.blockTotal)} blocos concluídos"
        else -> "${count(job.blockDone)} / ${count(job.blockTotal)} blocos"
    }

    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = BookconverterTheme.spacing.xs),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(BookconverterTheme.radii.card),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(Modifier.padding(BookconverterTheme.spacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "${job.provider} · ${job.modelId}",
                        color = BookconverterTheme.colors.textPrimary,
                        style = BookconverterTheme.typography.sectionHeading,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = progressDetail,
                        color = BookconverterTheme.colors.textSecondary,
                        style = BookconverterTheme.typography.metadataText,
                    )
                }
                JobStatusBadge(status = job.status)
            }

            val showReview = job.blockDone > 0
            val showActivity = !isCompleted
            if (showReview || showActivity) {
                Spacer(Modifier.height(BookconverterTheme.spacing.sm))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showReview) {
                        AdaptiveOutlinedButton(
                            onClick = onReviewExport,
                            modifier = Modifier.semantics {
                                contentDescription = "Revisar ou exportar tradução ${job.modelId}"
                            },
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            shape = RoundedCornerShape(BookconverterTheme.radii.control),
                            border = BorderStroke(
                                1.dp,
                                if (isCompleted) BookconverterTheme.colors.positive.copy(alpha = 0.45f) else BookconverterTheme.colors.stroke,
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isCompleted) BookconverterTheme.colors.positiveSoft else BookconverterTheme.colors.field,
                                contentColor = if (isCompleted) BookconverterTheme.colors.positive else BookconverterTheme.colors.textPrimary,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = "Revisar / Exportar",
                                style = BookconverterTheme.typography.authorText,
                            )
                        }
                    }
                    if (showActivity) {
                        AdaptiveOutlinedButton(
                            onClick = onOpenActivity,
                            modifier = Modifier.semantics {
                                contentDescription = "Ver atividade da tradução ${job.modelId}"
                            },
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            shape = RoundedCornerShape(BookconverterTheme.radii.control),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = BookconverterTheme.colors.field,
                                contentColor = BookconverterTheme.colors.textPrimary,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = "Ver atividade",
                                style = BookconverterTheme.typography.authorText,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetadataReviewCard(
    bookId: Long,
    enrichmentStatus: EnrichmentStatus,
    pendingReview: PendingMetadataReview?,
    busy: Boolean,
    errorMessage: String?,
    onApplySelected: (Set<MetadataField>) -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val typography = BookconverterTheme.typography
    val diffs = pendingReview?.diffs.orEmpty()
    var selectedFields by remember(bookId, pendingReview?.revision, diffs) {
        mutableStateOf(diffs.map { it.field }.toSet())
    }

    val borderColor = when (enrichmentStatus) {
        EnrichmentStatus.FAILED -> colors.danger.copy(alpha = 0.45f)
        else -> colors.warning.copy(alpha = 0.45f)
    }
    val iconTint = when (enrichmentStatus) {
        EnrichmentStatus.FAILED -> colors.danger
        else -> colors.warning
    }
    val headerIcon = when (enrichmentStatus) {
        EnrichmentStatus.WAITING_NETWORK -> EditorialIcons.Clock
        else -> EditorialIcons.WarningCircle
    }
    val titleText = when (enrichmentStatus) {
        EnrichmentStatus.NEEDS_REVIEW -> "Revisar metadados"
        EnrichmentStatus.FAILED -> "Falha ao buscar metadados"
        EnrichmentStatus.WAITING_NETWORK -> "Aguardando rede"
        else -> "Revisar metadados"
    }
    val subtitleText = when (enrichmentStatus) {
        EnrichmentStatus.NEEDS_REVIEW -> pendingReview?.reason?.takeIf { it.isNotBlank() }
            ?: "Encontramos sugestões online. Selecione os campos que deseja aplicar."
        EnrichmentStatus.FAILED ->
            "Não foi possível concluir a busca online de metadados. Você pode tentar novamente ou ignorar."
        EnrichmentStatus.WAITING_NETWORK ->
            "Sem conexão no momento. Você pode tentar agora ou ignorar esta sugestão."
        else -> ""
    }

    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.surface,
        shape = RoundedCornerShape(BookconverterTheme.radii.card),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.md),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                Icon(
                    imageVector = headerIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(spacing.xxs),
                ) {
                    Text(
                        text = titleText,
                        style = typography.sectionHeading,
                        color = colors.textPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (subtitleText.isNotBlank()) {
                        Text(
                            text = subtitleText,
                            style = typography.metadataText,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            if (enrichmentStatus == EnrichmentStatus.NEEDS_REVIEW && diffs.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    EditorialDivider()
                    diffs.forEachIndexed { index, diff ->
                        val checked = diff.field in selectedFields
                        val currentLabel = diff.localValue?.trim()?.takeIf { it.isNotEmpty() } ?: "—"
                        val comparisonText = buildAnnotatedString {
                            withStyle(SpanStyle(color = colors.textSecondary)) {
                                append("Atual: ")
                            }
                            withStyle(SpanStyle(color = colors.textTertiary)) {
                                append(currentLabel)
                                append(" → ")
                            }
                            withStyle(SpanStyle(color = colors.textSecondary)) {
                                append("Sugestão: ")
                            }
                            withStyle(SpanStyle(color = colors.textPrimary, fontWeight = FontWeight.Medium)) {
                                append(diff.proposedValue)
                            }
                        }
                        AdaptiveCheckboxRow(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                selectedFields = if (isChecked) {
                                    selectedFields + diff.field
                                } else {
                                    selectedFields - diff.field
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(vertical = spacing.xs),
                            spacing = spacing.xs,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = diff.field.labelPtBr,
                                        style = typography.authorText,
                                        color = colors.textPrimary,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = spacing.xs),
                                    )
                                    Text(
                                        text = diff.source.displayName,
                                        style = typography.captionText,
                                        color = colors.textTertiary,
                                    )
                                }
                                Text(
                                    text = comparisonText,
                                    style = typography.metadataText,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (index < diffs.lastIndex) {
                            EditorialDivider()
                        }
                    }
                    EditorialDivider()
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = typography.metadataText,
                    color = colors.danger,
                )
            }

            if (enrichmentStatus == EnrichmentStatus.NEEDS_REVIEW && diffs.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PrimaryButton(
                        onClick = { onApplySelected(selectedFields) },
                        enabled = !busy && selectedFields.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.onAccent,
                            )
                            Spacer(Modifier.width(spacing.xs))
                            Text("Aplicando…")
                        } else {
                            Text("Aplicar selecionados")
                        }
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        modifier = Modifier.defaultMinSize(minHeight = spacing.touchTarget),
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.textSecondary),
                    ) {
                        Text("Ignorar")
                    }
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    val retryLabel = if (enrichmentStatus == EnrichmentStatus.WAITING_NETWORK) {
                        "Tentar agora"
                    } else {
                        "Tentar de novo"
                    }
                    AdaptiveOutlinedButton(
                        onClick = onRetry,
                        enabled = !busy,
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent,
                            )
                            Spacer(Modifier.width(spacing.xs))
                            Text("Tentando…")
                        } else {
                            Text(retryLabel)
                        }
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        modifier = Modifier.defaultMinSize(minHeight = spacing.touchTarget),
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.textSecondary),
                    ) {
                        Text("Ignorar")
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckCard(ok: Boolean, title: String, detail: String) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        color = colors.surface,
        shape = RoundedCornerShape(BookconverterTheme.radii.control),
        border = BorderStroke(1.dp, colors.stroke),
    ) {
        Row(
            modifier = Modifier.padding(spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Icon(
                imageVector = if (ok) EditorialIcons.CheckCircle else EditorialIcons.WarningCircle,
                contentDescription = if (ok) "Aprovado" else "Com problema",
                tint = if (ok) colors.positive else colors.danger,
                modifier = Modifier.size(20.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    style = BookconverterTheme.typography.authorText,
                )
                Text(
                    text = detail,
                    color = colors.textSecondary,
                    style = BookconverterTheme.typography.metadataText,
                )
            }
        }
    }
}
