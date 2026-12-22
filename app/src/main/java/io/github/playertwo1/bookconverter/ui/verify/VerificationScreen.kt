package io.github.playertwo1.bookconverter.ui.verify

import android.app.Application
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.epub.Verification
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.data.suggestSeriesName
import io.github.playertwo1.bookconverter.ui.PtBr
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.BookDeleteImpact
import io.github.playertwo1.bookconverter.ui.components.DeleteBookConfirmDialog
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.languageLabel
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors

@Composable
fun VerificationScreen(
    bookId: Long,
    onBack: () -> Unit,
    onStartTranslation: (Long) -> Unit,
    onReviewExport: (Long) -> Unit = {},
    onOpenActivity: () -> Unit = {},
    onBookDeleted: (String) -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as Application
    val vm: VerificationViewModel = viewModel(key = "verify-$bookId") { VerificationViewModel(app, bookId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val deleting by vm.deleting.collectAsStateWithLifecycle()
    val deleteError by vm.deleteError.collectAsStateWithLifecycle()

    AdaptiveInsetContainer {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(role = Role.Button, onClickLabel = "Voltar", onClick = onBack)
                    .semantics { contentDescription = "Voltar" },
                contentAlignment = Alignment.Center,
            ) {
                Text("‹", fontSize = 28.sp, color = BookconverterTheme.colors.textPrimary)
            }
            Text("Verificação do arquivo", fontSize = 17.sp, color = BookconverterTheme.colors.textPrimary, fontWeight = FontWeight.SemiBold)
        }
        when (val s = state) {
            is VerifyState.Loading -> Column(
                Modifier.fillMaxWidth().padding(top = 96.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = BookconverterTheme.colors.accent)
                Spacer(Modifier.height(12.dp))
                Text("Verificando…", color = BookconverterTheme.colors.textSecondary)
            }
            is VerifyState.Failed -> M3Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp),
                shape = RoundedCornerShape(16.dp),
                color = BookconverterTheme.colors.dangerSoft,
                border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = s.message,
                        color = BookconverterTheme.colors.danger,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PrimaryButton(
                            onClick = vm::retry,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                text = "Tentar novamente",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                        }
                        AdaptiveOutlinedButton(
                            onClick = onBack,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                text = "Voltar",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            is VerifyState.Ready -> ReadyContent(
                book = s.book,
                v = s.v,
                series = s.series,
                jobs = s.jobs,
                deleting = deleting,
                deleteError = deleteError,
                onStartTranslation = onStartTranslation,
                onReviewExport = onReviewExport,
                onOpenActivity = onOpenActivity,
                onCreateSeries = vm::createSeriesForBook,
                onDeleteBook = { onFinished ->
                    vm.deleteBook(onDeleted = onBookDeleted, onFinished = onFinished)
                },
            )
        }
        }
    }
}

@Composable
private fun ReadyContent(
    book: Book,
    v: Verification,
    series: Series?,
    jobs: List<TranslationJob>,
    deleting: Boolean,
    deleteError: String?,
    onStartTranslation: (Long) -> Unit,
    onReviewExport: (Long) -> Unit,
    onOpenActivity: () -> Unit,
    onCreateSeries: (String, String?) -> Unit,
    onDeleteBook: (onFinished: () -> Unit) -> Unit,
) {
    var showCreateSeriesDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    var showDeleteBookDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    Spacer(Modifier.height(16.dp))
    Card {
        Box(Modifier.size(8.dp).clip(CircleShape).background(BookconverterTheme.colors.accent))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                book.title,
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(book.author, book.format, sizeLabel(book.sizeBytes), languageLabel(book.language))
                    .joinToString(" · "),
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 13.sp,
            )
        }
    }
    Text(
        "Verificações",
        color = BookconverterTheme.colors.textPrimary,
        fontFamily = Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        modifier = Modifier.padding(top = 24.dp, bottom = 12.dp),
    )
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
    if (jobs.isNotEmpty()) {
        Text(
            "Traduções",
            color = BookconverterTheme.colors.textPrimary,
            fontFamily = Serif,
            fontWeight = FontWeight.Bold,
            fontSize = 24.sp,
            modifier = Modifier.padding(top = 24.dp, bottom = 12.dp),
        )
        jobs.forEach { job ->
            BookTranslationJobCard(
                job = job,
                onReviewExport = { onReviewExport(job.id) },
                onOpenActivity = onOpenActivity,
            )
        }
    }
    PrimaryButton(
        onClick = { onStartTranslation(book.id) },
        modifier = Modifier.padding(top = 16.dp).fillMaxWidth(),
        minHeight = 56.dp,
        shape = RoundedCornerShape(16.dp),
    ) {
        Text("Nova tradução", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
    if (series == null) {
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = { showCreateSeriesDialog = true },
            enabled = !deleting,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
        ) {
            Text("Criar série com este livro", fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
    }
    Spacer(Modifier.height(24.dp))

    // Section: Zona de Perigo (Excluir Livro)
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
                text = "A exclusão removerá este livro da biblioteca, apagará o arquivo armazenado e todas as traduções associadas.",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
            )
            deleteError?.let { errorMsg ->
                Text(
                    text = errorMsg,
                    color = BookconverterTheme.colors.danger,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
            OutlinedButton(
                onClick = { showDeleteBookDialog = true },
                enabled = !deleting,
                border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.danger),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                    .semantics { contentDescription = "Excluir livro ${book.title}" },
            ) {
                Text(if (deleting) "Excluindo…" else "Excluir livro", fontSize = 14.sp)
            }
        }
    }

    if (showCreateSeriesDialog) {
        CreateBookSeriesDialog(
            initialName = suggestSeriesName(book.title),
            initialAuthor = book.author.orEmpty(),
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
            .padding(bottom = 8.dp),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "${job.provider} · ${job.modelId}",
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = progressDetail,
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                }
                TranslationJobStatusBadge(status = job.status)
            }

            val showReview = job.blockDone > 0
            val showActivity = !isCompleted
            if (showReview || showActivity) {
                Spacer(Modifier.height(12.dp))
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
                            shape = RoundedCornerShape(12.dp),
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
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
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
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = BookconverterTheme.colors.field,
                                contentColor = BookconverterTheme.colors.textPrimary,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = "Ver atividade",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationJobStatusBadge(status: String) {
    val badge: Triple<String, Color, Color> = when (status) {
        JobStatus.RUNNING -> Triple("Traduzindo…", BookconverterTheme.colors.accentSoft, BookconverterTheme.colors.accentText)
        JobStatus.WAITING_BATCH -> Triple("Aguardando Batch", BookconverterTheme.colors.accentSoft, BookconverterTheme.colors.accentText)
        JobStatus.WAITING_NETWORK -> Triple("Sem conexão", BookconverterTheme.colors.warningSoft, BookconverterTheme.colors.warning)
        JobStatus.WAITING_RATE_LIMIT -> Triple("Aguardando API", BookconverterTheme.colors.warningSoft, BookconverterTheme.colors.warning)
        JobStatus.PAUSED -> Triple("Pausado", BookconverterTheme.colors.field, BookconverterTheme.colors.textSecondary)
        JobStatus.PAUSED_BUDGET -> Triple("Teto atingido", BookconverterTheme.colors.dangerSoft, BookconverterTheme.colors.danger)
        JobStatus.QUEUED -> Triple("Na fila", BookconverterTheme.colors.field, BookconverterTheme.colors.textSecondary)
        JobStatus.COMPLETED -> Triple("Concluído", BookconverterTheme.colors.positiveSoft, BookconverterTheme.colors.positive)
        JobStatus.FAILED -> Triple("Falhou", BookconverterTheme.colors.dangerSoft, BookconverterTheme.colors.danger)
        JobStatus.CANCELLED -> Triple("Cancelado", BookconverterTheme.colors.field, BookconverterTheme.colors.textSecondary)
        else -> Triple(status, BookconverterTheme.colors.field, BookconverterTheme.colors.textSecondary)
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(badge.second)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = badge.first,
            color = badge.third,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CheckCard(ok: Boolean, title: String, detail: String) {
    Card(Modifier.padding(bottom = 8.dp).semantics(mergeDescendants = true) {}) {
        // The symbol differs too, so the state does not rely on colour alone.
        Text(
            if (ok) "✓" else "!",
            color = if (ok) BookconverterTheme.colors.positive else BookconverterTheme.colors.danger,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = BookconverterTheme.colors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Row(
            Modifier.defaultMinSize(minHeight = 64.dp).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}
