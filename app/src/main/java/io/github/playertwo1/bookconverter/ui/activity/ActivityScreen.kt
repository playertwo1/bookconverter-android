package io.github.playertwo1.bookconverter.ui.activity

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.JobStatusBadge
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DangerButton
import io.github.playertwo1.bookconverter.ui.theme.EditorialEmptyState
import io.github.playertwo1.bookconverter.ui.theme.EditorialErrorBanner
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.EditorialSectionHeader
import io.github.playertwo1.bookconverter.ui.theme.EditorialStatusPill
import io.github.playertwo1.bookconverter.ui.theme.EditorialTone
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.WarningBanner
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import io.github.playertwo1.bookconverter.worker.TranslationWorker
import androidx.compose.material3.Surface as M3Surface

@Composable
fun ActivityScreen(
    modifier: Modifier = Modifier,
    onReviewExport: (Long) -> Unit = {},
    onOpenProviders: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onStartNewTranslation: (Long) -> Unit = {},
    vm: ActivityViewModel = viewModel(),
) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    var pendingJobId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingActionType by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingBookTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var budgetDialogJobId by rememberSaveable { mutableStateOf<Long?>(null) }

    AdaptiveInsetContainer(modifier = modifier, includeIme = false) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 96.dp),
        ) {
            item {
                Text(
                    text = "Atividade",
                    style = BookconverterTheme.typography.editorialDisplay,
                    color = BookconverterTheme.colors.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(BookconverterTheme.spacing.xxs))
                Text(
                    text = "Acompanhe as conversões, traduções e processamentos em andamento.",
                    style = BookconverterTheme.typography.authorText,
                    color = BookconverterTheme.colors.textSecondary,
                )
                Spacer(Modifier.height(BookconverterTheme.spacing.lg))
            }

            uiState.feedback?.let { banner ->
                item {
                    ActivityFeedbackBannerCard(
                        banner = banner,
                        onDismiss = { vm.dismissFeedback() },
                    )
                }
            }

            if (uiState.isEmpty) {
                item {
                    EmptyActivityView(onOpenLibrary = onOpenLibrary)
                }
            } else {
                // 1. Active / In Progress Section
                if (uiState.activeJobs.isNotEmpty()) {
                    item {
                        SectionHeader("Em andamento")
                    }
                    items(uiState.activeJobs, key = { it.id }) { job ->
                        ActiveJobCard(
                            job = job,
                            onPause = { vm.pauseJob(job.id) },
                            onResume = { clearBudget -> vm.resumeJob(job.id, clearBudget) },
                            onRetryNow = { vm.retryJobNow(isBatchCheck = job.status == JobStatus.WAITING_BATCH) },
                            onIncreaseBudget = { budgetDialogJobId = job.id },
                            onReconfigure = { onStartNewTranslation(job.bookId) },
                            onCancel = {
                                pendingJobId = job.id
                                pendingActionType = "cancel"
                                pendingBookTitle = job.bookTitle
                            },
                            onReviewExport = { onReviewExport(job.id) },
                        )
                        Spacer(Modifier.height(16.dp))
                    }
                }

                // 2. Queue Section
                if (uiState.queuedJobs.isNotEmpty()) {
                    item {
                        SectionHeader("Fila de espera (${uiState.queuedJobs.size})")
                    }
                    itemsIndexed(uiState.queuedJobs, key = { _, job -> job.id }) { index, job ->
                        QueuedJobCard(
                            position = index + 1,
                            job = job,
                            onCancel = {
                                pendingJobId = job.id
                                pendingActionType = "cancel"
                                pendingBookTitle = job.bookTitle
                            },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }

                // 3. History Section
                if (uiState.historyJobs.isNotEmpty()) {
                    item {
                        SectionHeader("Histórico")
                    }
                    items(uiState.historyJobs, key = { it.id }) { job ->
                        HistoryJobCard(
                            job = job,
                            onResume = { vm.resumeJob(job.id) },
                            onOpenProviders = onOpenProviders,
                            onStartNewTranslation = { onStartNewTranslation(job.bookId) },
                            onDelete = {
                                pendingJobId = job.id
                                pendingActionType = "delete"
                                pendingBookTitle = job.bookTitle
                            },
                            onReviewExport = { onReviewExport(job.id) },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }

    val budgetDialogJob = budgetDialogJobId?.let { id ->
        uiState.activeJobs.firstOrNull { it.id == id && it.status == JobStatus.PAUSED_BUDGET }
    }
    if (budgetDialogJob != null) {
        IncreaseBudgetDialog(
            job = budgetDialogJob,
            onConfirm = { newBudget ->
                vm.resumeJobWithBudget(budgetDialogJob.id, newBudget)
                budgetDialogJobId = null
            },
            onDismiss = { budgetDialogJobId = null },
        )
    }

    val currentJobId = pendingJobId
    val currentActionType = pendingActionType
    if (currentJobId != null && currentActionType != null) {
        val isDelete = currentActionType == "delete"
        ConfirmActionDialog(
            bookTitle = pendingBookTitle ?: "",
            isDelete = isDelete,
            onConfirm = {
                if (isDelete) {
                    vm.deleteJob(currentJobId)
                } else {
                    vm.cancelJob(currentJobId)
                }
                pendingJobId = null
                pendingActionType = null
                pendingBookTitle = null
            },
            onDismiss = {
                pendingJobId = null
                pendingActionType = null
                pendingBookTitle = null
            },
        )
    }
}

@Composable
private fun ActivityFeedbackBannerCard(
    banner: ActivityFeedbackBanner,
    onDismiss: () -> Unit,
) {
    val accentColor = if (banner.isError) BookconverterTheme.colors.danger else BookconverterTheme.colors.positive
    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 10.dp, end = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = banner.message,
                color = accentColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                Text("OK", color = BookconverterTheme.colors.textPrimary)
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    EditorialSectionHeader(
        title = title,
        modifier = Modifier.padding(
            top = BookconverterTheme.spacing.sm,
            bottom = BookconverterTheme.spacing.sm,
        ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveJobCard(
    job: JobWithBook,
    onPause: () -> Unit,
    onResume: (clearBudget: Boolean) -> Unit,
    onRetryNow: () -> Unit,
    onIncreaseBudget: () -> Unit,
    onReconfigure: () -> Unit,
    onCancel: () -> Unit,
    onReviewExport: () -> Unit = {},
) {
    val percent = if (job.blockTotal > 0) (job.blockDone * 100 / job.blockTotal) else 0
    val progress = if (job.blockTotal > 0) job.blockDone.toFloat() / job.blockTotal.toFloat() else 0f
    val totalTokens = job.inputTokens + job.outputTokens
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = motion.durationOrZero(motion.stateChangeMs, reducedMotion)),
        label = "activity-job-progress",
    )
    val phaseAnnouncement = when (job.status) {
        JobStatus.RUNNING -> "Tradução em andamento"
        JobStatus.WAITING_BATCH -> "Aguardando lote na nuvem"
        JobStatus.WAITING_NETWORK -> "Aguardando conexão com a internet"
        JobStatus.WAITING_RATE_LIMIT -> "Aguardando limite de requisições"
        JobStatus.PAUSED -> "Tradução pausada"
        JobStatus.PAUSED_BUDGET -> "Tradução pausada pelo teto de tokens"
        else -> ""
    }

    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(BookconverterTheme.radii.card),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(Modifier.padding(BookconverterTheme.spacing.md)) {
            // Header: Title, author & Status Badge
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f).padding(end = BookconverterTheme.spacing.xs)) {
                    Text(
                        text = job.bookTitle,
                        color = BookconverterTheme.colors.textPrimary,
                        style = BookconverterTheme.typography.bookTitle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    job.bookAuthor?.takeIf { it.isNotBlank() }?.let { author ->
                        Text(
                            text = author,
                            color = BookconverterTheme.colors.textSecondary,
                            style = BookconverterTheme.typography.authorText,
                        )
                    }
                    Text(
                        "${job.provider} · ${job.modelId}",
                        color = BookconverterTheme.colors.textTertiary,
                        style = BookconverterTheme.typography.metadataText,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (job.executionMode == "BATCH") {
                        BatchPill()
                    }
                    Box(
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                            if (phaseAnnouncement.isNotEmpty()) {
                                contentDescription = phaseAnnouncement
                            }
                        },
                    ) {
                        JobStatusBadge(status = job.status)
                    }
                }
            }

            Spacer(Modifier.height(BookconverterTheme.spacing.md))

            Text(
                text = "$percent%",
                color = BookconverterTheme.colors.accentText,
                style = BookconverterTheme.typography.tabularNumber.copy(fontSize = 20.sp, lineHeight = 24.sp),
            )

            Spacer(Modifier.height(BookconverterTheme.spacing.xs))

            // Progress bar
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = BookconverterTheme.colors.accent,
                trackColor = BookconverterTheme.colors.field,
            )

            Spacer(Modifier.height(BookconverterTheme.spacing.xs))

            // Progress text: Blocks and Tokens
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${count(job.blockDone)} / ${count(job.blockTotal)} blocos",
                    color = BookconverterTheme.colors.textPrimary,
                    style = BookconverterTheme.typography.tabularNumber,
                )
                val budget = job.tokenBudget
                val tokenText = if (budget != null) {
                    "${count(totalTokens)} / ${count(budget)} teto"
                } else {
                    "${count(totalTokens)} tokens"
                }
                Text(
                    tokenText,
                    color = BookconverterTheme.colors.textSecondary,
                    style = BookconverterTheme.typography.metadataText,
                )
            }

            // Alert banner if waiting or paused budget
            when (job.status) {
                JobStatus.WAITING_BATCH -> {
                    Spacer(Modifier.height(12.dp))
                    AlertBanner(
                        message = "Lote enviado para processamento econômico na nuvem. Você pode fechar o app; a fila verifica automaticamente.",
                        containerColor = BookconverterTheme.colors.accentSoft,
                        contentColor = BookconverterTheme.colors.accentText,
                    )
                }
                JobStatus.WAITING_NETWORK -> {
                    Spacer(Modifier.height(12.dp))
                    WarningBanner(
                        message = "Sem conexão com a internet. A tradução será retomada automaticamente assim que a conexão voltar.",
                    )
                }
                JobStatus.WAITING_RATE_LIMIT -> {
                    Spacer(Modifier.height(12.dp))
                    val reason = job.failureReason?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: ""
                    WarningBanner(
                        message = "Limite de requisições do provedor atingido. Aguardando intervalo para retomar.$reason",
                    )
                }
                JobStatus.PAUSED_BUDGET -> {
                    Spacer(Modifier.height(12.dp))
                    val budget = job.tokenBudget ?: 0L
                    AlertBanner(
                        message = if (isBatchBudgetBlocked(job)) {
                            "Nada foi enviado. " + TranslationWorker.BATCH_CEILING_REASON
                        } else {
                            "O teto de ${count(budget)} tokens foi atingido. Seu progresso foi salvo com segurança. Você pode aumentar o teto, continuar sem limite ou cancelar."
                        },
                        isWarning = false,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Action Buttons
            when (job.status) {
                JobStatus.RUNNING,
                JobStatus.WAITING_BATCH,
                JobStatus.WAITING_NETWORK,
                JobStatus.WAITING_RATE_LIMIT,
                -> {
                    if (job.status != JobStatus.RUNNING) {
                        val immediateLabel = if (job.status == JobStatus.WAITING_BATCH) {
                            "Verificar agora"
                        } else {
                            "Tentar agora"
                        }
                        PrimaryButton(
                            onClick = onRetryNow,
                            modifier = Modifier.fillMaxWidth(),
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        ) {
                            Text(immediateLabel, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onPause,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            shape = RoundedCornerShape(BookconverterTheme.radii.control),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BookconverterTheme.colors.field,
                                contentColor = BookconverterTheme.colors.textPrimary,
                            ),
                        ) {
                            Icon(
                                imageVector = EditorialIcons.Pause,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Pausar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            shape = RoundedCornerShape(BookconverterTheme.radii.control),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.danger),
                        ) {
                            Text("Cancelar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                JobStatus.PAUSED -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PrimaryButton(
                            onClick = { onResume(false) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = EditorialIcons.Play,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Retomar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.danger),
                        ) {
                            Text("Cancelar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                JobStatus.PAUSED_BUDGET -> {
                    val batchBlocked = isBatchBudgetBlocked(job)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (batchBlocked) {
                            PrimaryButton(
                                onClick = { onResume(true) },
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            ) {
                                Text("Continuar sem teto", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                            AdaptiveOutlinedButton(
                                onClick = onReconfigure,
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Reconfigurar", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            PrimaryButton(
                                onClick = onIncreaseBudget,
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            ) {
                                Text("Aumentar teto", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                            AdaptiveOutlinedButton(
                                onClick = { onResume(true) },
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Continuar sem teto", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        AdaptiveOutlinedButton(
                            onClick = onCancel,
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.danger),
                        ) {
                            Text("Cancelar", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (job.blockDone > 0) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onReviewExport,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                ) {
                    Text("Revisar / Exportar", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun QueuedJobCard(
    position: Int,
    job: JobWithBook,
    onCancel: () -> Unit,
) {
    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(BookconverterTheme.colors.field),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "#$position",
                    color = BookconverterTheme.colors.accentText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    job.bookTitle,
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "${job.provider} · ${job.modelId} · ${count(job.blockTotal)} blocos",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (job.executionMode == "BATCH") {
                        BatchPill()
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            TextButton(
                onClick = onCancel,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = "Cancelar tradução de ${job.bookTitle}" },
            ) {
                Text("Cancelar", color = BookconverterTheme.colors.danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryJobCard(
    job: JobWithBook,
    onResume: () -> Unit,
    onOpenProviders: () -> Unit,
    onStartNewTranslation: () -> Unit,
    onDelete: () -> Unit,
    onReviewExport: () -> Unit = {},
) {
    val totalTokens = job.inputTokens + job.outputTokens
    val recovery = remember(job.status, job.executionMode, job.provider, job.failureReason) {
        classifyFailedJobRecovery(job)
    }

    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        job.bookTitle,
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    job.bookAuthor?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = BookconverterTheme.colors.textSecondary, fontSize = 12.sp)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (job.executionMode == "BATCH") {
                        BatchPill()
                    }
                    JobStatusBadge(status = job.status)
                }
            }

            Spacer(Modifier.height(8.dp))

            when (job.status) {
                JobStatus.COMPLETED -> {
                    Text(
                        "${count(job.blockTotal)} blocos concluídos · ${count(totalTokens)} tokens",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
                JobStatus.FAILED -> {
                    Text(
                        "${count(job.blockDone)} / ${count(job.blockTotal)} blocos processados",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                    )
                    recovery?.guidance?.let { guidance ->
                        Spacer(Modifier.height(8.dp))
                        AlertBanner(
                            message = guidance,
                            isWarning = false,
                        )
                    }
                    job.failureReason?.takeIf { it.isNotBlank() }?.let { reason ->
                        Spacer(Modifier.height(BookconverterTheme.spacing.xs))
                        EditorialErrorBanner(message = "Motivo: $reason")
                    }
                }
                else -> {
                    Text(
                        "${count(job.blockDone)} / ${count(job.blockTotal)} blocos processados · ${count(totalTokens)} tokens",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            if (job.blockDone > 0) {
                if (job.status == JobStatus.COMPLETED) {
                    PrimaryButton(
                        onClick = onReviewExport,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Revisar / Exportar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Button(
                        onClick = onReviewExport,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BookconverterTheme.colors.field,
                            contentColor = BookconverterTheme.colors.textPrimary,
                        ),
                    ) {
                        Text("Revisar / Exportar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    recovery?.kind == FailedJobRecoveryKind.CREDENTIAL -> {
                        PrimaryButton(
                            onClick = onOpenProviders,
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        ) {
                            Text("Abrir provedores", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(
                            onClick = onResume,
                            modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                        ) {
                            Text("Retomar", color = BookconverterTheme.colors.accentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    recovery?.kind == FailedJobRecoveryKind.UNSUPPORTED_BATCH -> {
                        PrimaryButton(
                            onClick = onStartNewTranslation,
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        ) {
                            Text("Nova tradução", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    job.status == JobStatus.FAILED || job.status == JobStatus.CANCELLED -> {
                        TextButton(
                            onClick = onResume,
                            modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                        ) {
                            Text("Retomar", color = BookconverterTheme.colors.accentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                ) {
                    Text("Excluir", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun BatchPill() {
    EditorialStatusPill(
        label = "Batch",
        tone = EditorialTone.Accent,
        icon = EditorialIcons.CloudDone,
    )
}

@Composable
private fun AlertBanner(
    message: String,
    isWarning: Boolean = false,
    containerColor: Color = if (isWarning) BookconverterTheme.colors.warningSoft else BookconverterTheme.colors.dangerSoft,
    contentColor: Color = if (isWarning) BookconverterTheme.colors.warning else BookconverterTheme.colors.danger,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(containerColor)
            .padding(12.dp),
    ) {
        Text(
            text = message,
            color = contentColor,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
}

@Composable
private fun EmptyActivityView(
    onOpenLibrary: () -> Unit,
) {
    EditorialEmptyState(
        icon = EditorialIcons.ActivityBolt,
        title = "Nenhuma tradução ativa",
        description = "Inicie a tradução de um livro na Biblioteca para acompanhar a fila, progresso e histórico aqui.",
        actionLabel = "Ir para Biblioteca",
        onAction = onOpenLibrary,
        modifier = Modifier.padding(top = BookconverterTheme.spacing.xl),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IncreaseBudgetDialog(
    job: JobWithBook,
    onConfirm: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val usedTokens = job.inputTokens + job.outputTokens
    val presets = remember(usedTokens, job.tokenBudget) {
        budgetIncrementPresets(usedTokens = usedTokens, currentBudget = job.tokenBudget)
    }
    var budgetInput by rememberSaveable(job.id) {
        mutableStateOf(presets.first().targetBudget.toString())
    }
    val validation = validateNewTokenBudget(budgetInput, usedTokens)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        titleContentColor = BookconverterTheme.colors.textPrimary,
        textContentColor = BookconverterTheme.colors.textSecondary,
        title = {
            Text("Aumentar teto de tokens")
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Defina um novo teto acima de ${count(usedTokens)} tokens já usados em \"${job.bookTitle}\".",
                    fontSize = 14.sp,
                    color = BookconverterTheme.colors.textPrimary,
                )
                job.tokenBudget?.let { current ->
                    Text(
                        text = "Teto atual: ${count(current)} tokens",
                        fontSize = 12.sp,
                        color = BookconverterTheme.colors.textSecondary,
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    presets.forEach { preset ->
                        AdaptiveOutlinedButton(
                            onClick = { budgetInput = preset.targetBudget.toString() },
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(preset.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                OutlinedTextField(
                    value = budgetInput,
                    onValueChange = { next -> budgetInput = next.filter(Char::isDigit) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Novo teto de tokens") },
                    isError = validation is BudgetValidationResult.Invalid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = bookconverterTextFieldColors(),
                )
                if (validation is BudgetValidationResult.Invalid) {
                    Text(
                        text = validation.message,
                        color = BookconverterTheme.colors.danger,
                        fontSize = 12.sp,
                    )
                }
            }
        },
        confirmButton = {
            PrimaryButton(
                onClick = {
                    if (validation is BudgetValidationResult.Valid) {
                        onConfirm(validation.newBudget)
                    }
                },
                enabled = validation is BudgetValidationResult.Valid,
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
            ) {
                Text("Salvar e retomar", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                Text("Cancelar", color = BookconverterTheme.colors.textSecondary)
            }
        },
    )
}

@Composable
private fun ConfirmActionDialog(
    bookTitle: String,
    isDelete: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        titleContentColor = BookconverterTheme.colors.textPrimary,
        textContentColor = BookconverterTheme.colors.textSecondary,
        title = {
            Text(
                if (isDelete) {
                    "Excluir registro de tradução?"
                } else {
                    "Cancelar tradução?"
                },
            )
        },
        text = {
            Column {
                Text(
                    if (isDelete) {
                        "Deseja realmente excluir o registro da tradução de \"$bookTitle\"?"
                    } else {
                        "Deseja realmente cancelar a tradução de \"$bookTitle\"?"
                    },
                    fontSize = 14.sp,
                    color = BookconverterTheme.colors.textPrimary,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "O livro original na Biblioteca será mantido intacto.",
                    fontSize = 13.sp,
                    color = BookconverterTheme.colors.textSecondary,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
        confirmButton = {
            DangerButton(onClick = onConfirm) {
                Text(if (isDelete) "Excluir" else "Cancelar tradução")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Voltar", color = BookconverterTheme.colors.textSecondary)
            }
        },
    )
}
