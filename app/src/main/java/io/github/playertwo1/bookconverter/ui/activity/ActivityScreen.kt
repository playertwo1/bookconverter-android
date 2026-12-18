package io.github.playertwo1.bookconverter.ui.activity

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.worker.TranslationWorker
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DangerButton
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif
import io.github.playertwo1.bookconverter.ui.theme.WarningBanner

@Composable
fun ActivityScreen(
    modifier: Modifier = Modifier,
    onReviewExport: (Long) -> Unit = {},
    vm: ActivityViewModel = viewModel(),
) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    var pendingJobId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingActionType by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingBookTitle by rememberSaveable { mutableStateOf<String?>(null) }

    AdaptiveInsetContainer(modifier = modifier, includeIme = false) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 96.dp),
        ) {
        item {
            Text("Atividade", style = MaterialTheme.typography.displaySmall, color = BookconverterTheme.colors.textPrimary)
            Spacer(Modifier.height(20.dp))
        }

        if (uiState.isEmpty) {
            item {
                EmptyActivityView()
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
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = BookconverterTheme.colors.textPrimary,
        fontFamily = Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        modifier = Modifier.padding(top = 12.dp, bottom = 12.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveJobCard(
    job: JobWithBook,
    onPause: () -> Unit,
    onResume: (clearBudget: Boolean) -> Unit,
    onCancel: () -> Unit,
    onReviewExport: () -> Unit = {},
) {
    val percent = if (job.blockTotal > 0) (job.blockDone * 100 / job.blockTotal) else 0
    val progress = if (job.blockTotal > 0) job.blockDone.toFloat() / job.blockTotal.toFloat() else 0f
    val totalTokens = job.inputTokens + job.outputTokens

    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(Modifier.padding(16.dp)) {
            // Header: Title, author & Status Badge
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = job.bookTitle,
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    job.bookAuthor?.takeIf { it.isNotBlank() }?.let { author ->
                        Text(author, color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                    }
                    Text(
                        "${job.provider} · ${job.modelId}",
                        color = BookconverterTheme.colors.textTertiary,
                        fontSize = 12.sp,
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
                    StatusBadge(status = job.status)
                }
            }

            Spacer(Modifier.height(16.dp))

            // Progress bar
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = BookconverterTheme.colors.accent,
                trackColor = BookconverterTheme.colors.field,
            )

            Spacer(Modifier.height(8.dp))

            // Progress text: Blocks and Tokens
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${count(job.blockDone)} / ${count(job.blockTotal)} blocos · $percent%",
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                val budget = job.tokenBudget
                val tokenText = if (budget != null) {
                    "${count(totalTokens)} / ${count(budget)} teto"
                } else {
                    "${count(totalTokens)} tokens"
                }
                Text(tokenText, color = BookconverterTheme.colors.textSecondary, fontSize = 12.sp)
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
                        message = if (job.executionMode == "BATCH" && job.remoteBatchId == null) {
                            "Nada foi enviado. " + TranslationWorker.BATCH_CEILING_REASON
                        } else {
                            "O teto de ${count(budget)} tokens foi atingido. Seu progresso foi salvo com segurança. Você pode continuar sem limite de orçamento ou cancelar."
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
                JobStatus.WAITING_RATE_LIMIT -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onPause,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BookconverterTheme.colors.field,
                                contentColor = BookconverterTheme.colors.textPrimary,
                            ),
                        ) {
                            Text("Pausar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(12.dp),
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
                            Text("Retomar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.danger),
                        ) {
                            Text("Cancelar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                JobStatus.PAUSED_BUDGET -> {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PrimaryButton(
                            onClick = { onResume(true) },
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        ) {
                            Text("Continuar sem teto", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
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

@Composable
private fun HistoryJobCard(
    job: JobWithBook,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onReviewExport: () -> Unit = {},
) {
    val totalTokens = job.inputTokens + job.outputTokens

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
                    StatusBadge(status = job.status)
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
                    job.failureReason?.takeIf { it.isNotBlank() }?.let { reason ->
                        Text(
                            "Motivo: $reason",
                            color = BookconverterTheme.colors.danger,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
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

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (job.status == JobStatus.FAILED || job.status == JobStatus.CANCELLED) {
                    TextButton(
                        onClick = onResume,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Retomar", color = BookconverterTheme.colors.accentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(8.dp))
                }
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Excluir", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(status: String) {
    val (label, bg, fg) = when (status) {
        JobStatus.RUNNING -> Triple("Traduzindo…", BookconverterTheme.colors.accentSoft, BookconverterTheme.colors.accentText)
        JobStatus.WAITING_BATCH -> Triple("Aguardando Batch", BookconverterTheme.colors.accentSoft, BookconverterTheme.colors.accentText)
        JobStatus.WAITING_NETWORK -> Triple("Sem conexão", BookconverterTheme.colors.warningSoft, BookconverterTheme.colors.warning)
        JobStatus.WAITING_RATE_LIMIT -> Triple("Aguardando API", BookconverterTheme.colors.warningSoft, BookconverterTheme.colors.warning)
        JobStatus.PAUSED -> Triple("Pausado", BookconverterTheme.colors.field, BookconverterTheme.colors.textSecondary)
        JobStatus.PAUSED_BUDGET -> Triple("Teto atingido", BookconverterTheme.colors.dangerSoft, BookconverterTheme.colors.danger)
        JobStatus.QUEUED -> Triple("Na fila", BookconverterTheme.colors.field, BookconverterTheme.colors.textSecondary)
        JobStatus.COMPLETED -> Triple("Concluído", BookconverterTheme.colors.positiveSoft, BookconverterTheme.colors.positive)
        JobStatus.FAILED -> Triple("Falhou", BookconverterTheme.colors.dangerSoft, BookconverterTheme.colors.danger)
        JobStatus.CANCELLED -> Triple("Cancelado", BookconverterTheme.colors.field, BookconverterTheme.colors.textTertiary)
        else -> Triple(status, BookconverterTheme.colors.field, BookconverterTheme.colors.textSecondary)
    }

    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun BatchPill() {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(BookconverterTheme.colors.accentSoft)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "Batch",
            color = BookconverterTheme.colors.accentText,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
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
private fun EmptyActivityView() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 72.dp, bottom = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(BookconverterTheme.colors.field),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(16.dp).clip(CircleShape).background(BookconverterTheme.colors.accent))
        }
        Spacer(Modifier.height(20.dp))
        Text(
            "Nenhuma tradução ativa",
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Inicie a tradução de um livro na Biblioteca para acompanhar a fila, progresso e histórico aqui.",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 32.dp),
        )
    }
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
                if (isDelete) "Excluir registro de tradução?"
                else "Cancelar tradução?"
            )
        },
        text = {
            Column {
                Text(
                    if (isDelete)
                        "Deseja realmente excluir o registro da tradução de \"$bookTitle\"?"
                    else
                        "Deseja realmente cancelar a tradução de \"$bookTitle\"?",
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
