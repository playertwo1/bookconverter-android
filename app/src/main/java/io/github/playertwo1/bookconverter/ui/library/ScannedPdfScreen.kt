package io.github.playertwo1.bookconverter.ui.library

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.data.ScannedPageStatus
import io.github.playertwo1.bookconverter.ui.components.AdaptiveCheckboxRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSelectableChip
import io.github.playertwo1.bookconverter.ui.components.AdaptiveToggleChip
import io.github.playertwo1.bookconverter.ui.theme.BookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DestructiveConfirmDialog
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors

/**
 * Tela stateless do fluxo "PDF escaneado → PDF editável".
 * Não toca em ViewModel, Context ou persistência: todo estado entra por [uiState]/[previewBitmap]
 * e toda intenção sai por [onEvent] ou pelos callbacks de SAF/compartilhamento.
 */
@Composable
fun ScannedPdfScreen(
    uiState: ScannedPdfUiState,
    previewBitmap: Bitmap?,
    onBack: () -> Unit,
    onPickPdf: () -> Unit,
    onExportToSaf: () -> Unit,
    onSharePdf: () -> Unit,
    onEvent: (ScannedPdfEvent) -> Unit,
) {
    var showExitTranscribingDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(uiState.step) {
        if (uiState.step != ScannedPdfStep.TRANSCRIBING) {
            showExitTranscribingDialog = false
        }
    }

    val handleBack = {
        if (uiState.step == ScannedPdfStep.TRANSCRIBING) {
            showExitTranscribingDialog = true
        } else {
            onBack()
        }
    }

    BackHandler(onBack = handleBack)

    AdaptiveInsetContainer {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
        TopBar(title = "PDF escaneado → PDF editável", onBack = handleBack)
        Spacer(Modifier.height(8.dp))

        uiState.errorMessage?.let { message ->
            ScannedBanner(
                text = message,
                color = BookconverterTheme.colors.danger,
                onDismiss = { onEvent(ScannedPdfEvent.ClearError) },
            )
        }
        uiState.statusText?.let { status ->
            ScannedBanner(text = status, color = BookconverterTheme.colors.textSecondary)
        }

        when (uiState.step) {
            ScannedPdfStep.SELECT_PDF -> SelectPdfStep(uiState = uiState, onPickPdf = onPickPdf)
            ScannedPdfStep.CONFIGURE -> ConfigureStep(uiState = uiState, onEvent = onEvent)
            ScannedPdfStep.TRANSCRIBING -> TranscribingStep(uiState = uiState, onEvent = onEvent)
            ScannedPdfStep.REVIEW -> ReviewStep(
                uiState = uiState,
                previewBitmap = previewBitmap,
                onExportToSaf = onExportToSaf,
                onSharePdf = onSharePdf,
                onEvent = onEvent,
            )
            ScannedPdfStep.EXPORTED -> ExportedStep(
                uiState = uiState,
                onBack = onBack,
                onExportToSaf = onExportToSaf,
                onSharePdf = onSharePdf,
                onEvent = onEvent,
            )
        }
        Spacer(Modifier.height(24.dp))
        }
    }

    if (showExitTranscribingDialog && uiState.step == ScannedPdfStep.TRANSCRIBING) {
        DestructiveConfirmDialog(
            title = "Cancelar transcrição e sair?",
            message = "A transcrição ainda está em andamento. Se sair agora, o envio será interrompido.",
            secondaryMessage = "As páginas já concluídas serão preservadas para retomada.",
            confirmLabel = "Cancelar e sair",
            dismissLabel = "Continuar",
            onConfirm = {
                showExitTranscribingDialog = false
                onEvent(ScannedPdfEvent.CancelProcessing)
                onBack()
            },
            onDismiss = { showExitTranscribingDialog = false },
        )
    }
}

// ---------------------------------------------------------------------------
// Passos
// ---------------------------------------------------------------------------

@Composable
private fun SelectPdfStep(uiState: ScannedPdfUiState, onPickPdf: () -> Unit) {
    ScannedCard {
        SectionTitle("Como funciona")
        BodyText(
            "O app lê o PDF escolhido no seletor de arquivos sem alterar o arquivo original. " +
                "As páginas selecionadas são transcritas pelo ChatGPT/Codex com o login OAuth da sua conta, " +
                "e o app gera um novo PDF com texto editável.",
        )
        Spacer(Modifier.height(12.dp))
        WarningText(
            "Páginas complexas (tabelas, figuras, colunas, notas) são reconstrução textual, " +
                "não cópia visual perfeita. Revise cada página antes de salvar.",
        )
        Spacer(Modifier.height(8.dp))
        WarningText(
            "Não envie documentos restritos ou de clientes: as imagens das páginas selecionadas " +
                "são enviadas para a OpenAI.",
        )
    }
    Spacer(Modifier.height(16.dp))
    ScannedButton(
        label = "Escolher PDF escaneado",
        modifier = Modifier.fillMaxWidth(),
        enabled = !uiState.isBusy,
        onClick = onPickPdf,
    )
}

@Composable
private fun ConfigureStep(uiState: ScannedPdfUiState, onEvent: (ScannedPdfEvent) -> Unit) {
    val selectedCount = uiState.pages.count { it.selected }
    val readyModels = (uiState.modelsState as? ScannedPdfModelsState.Ready)?.models.orEmpty()
    val hasSelectedReadyModel = uiState.selectedModel != null && uiState.selectedModel in readyModels
    val canSend = uiState.codexConnected &&
        hasSelectedReadyModel &&
        uiState.externalConsentChecked &&
        uiState.quotaConsentChecked &&
        !uiState.isBusy

    ScannedCard {
        SectionTitle(uiState.displayName.ifBlank { "PDF selecionado" })
        BodyText(if (uiState.pageCount == 1) "1 página" else "${uiState.pageCount} páginas")
    }
    Spacer(Modifier.height(16.dp))

    ScannedCard {
        SectionTitle("Documento")
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = uiState.title,
            onValueChange = { onEvent(ScannedPdfEvent.SetTitle(it)) },
            label = { Text("Título do PDF") },
            singleLine = true,
            enabled = !uiState.isBusy,
            colors = bookconverterTextFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(16.dp))

    ScannedCard {
        SectionTitle("Agente de transcrição")
        BodyText("Codex (ChatGPT OAuth)")
        Text(
            if (uiState.codexConnected) {
                "Conectado como ${uiState.codexAccount ?: "conta ChatGPT"}"
            } else {
                "Não conectado"
            },
            color = if (uiState.codexConnected) BookconverterTheme.colors.positive else BookconverterTheme.colors.textSecondary,
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (!uiState.codexConnected) {
            Spacer(Modifier.height(12.dp))
            ScannedButton(
                label = "Conectar ChatGPT/Codex em Ajustes",
                modifier = Modifier.fillMaxWidth(),
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.OpenProviders) },
            )
        }
    }
    Spacer(Modifier.height(16.dp))

    ScannedCard {
        SectionTitle("Modelo")
        if (!uiState.codexConnected) {
            BodyText("Nenhum modelo disponível até conectar o Codex.")
        } else {
            when (val modelsState = uiState.modelsState) {
                ScannedPdfModelsState.Disconnected -> {
                    BodyText("Nenhum modelo disponível até conectar o Codex.")
                }
                ScannedPdfModelsState.Loading -> {
                    Row(
                        Modifier.padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(20.dp),
                            color = BookconverterTheme.colors.accent,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Carregando modelos…",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                        )
                    }
                }
                is ScannedPdfModelsState.Failed -> {
                    Text(
                        modelsState.message,
                        color = BookconverterTheme.colors.danger,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    TextButton(
                        onClick = { onEvent(ScannedPdfEvent.RetryModels) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(
                            "Tentar de novo",
                            color = BookconverterTheme.colors.accentText,
                            fontSize = 13.sp,
                        )
                    }
                }
                is ScannedPdfModelsState.Ready -> {
                    if (modelsState.models.isEmpty()) {
                        BodyText("Nenhum modelo de texto disponível para esta conta.")
                    } else {
                        SelectableChipRows(
                            items = modelsState.models,
                            perRow = 2,
                            label = { it },
                            selected = { it == uiState.selectedModel },
                            onClick = { onEvent(ScannedPdfEvent.SelectModel(it)) },
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(16.dp))

    ScannedCard {
        SectionTitle("Páginas a transcrever")
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScannedButton(
                label = "Prévia (até 2)",
                modifier = Modifier.weight(1f),
                enabled = !uiState.isBusy && uiState.pageCount > 0,
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.SelectPreviewPages) },
            )
            ScannedButton(
                label = "Todas",
                modifier = Modifier.weight(1f),
                enabled = !uiState.isBusy && uiState.pageCount > 0,
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.SelectAllPages) },
            )
        }
        Spacer(Modifier.height(8.dp))
        BodyText("Selecionadas: $selectedCount de ${uiState.pageCount}")
        ToggleChipFlow(
            items = (1..uiState.pageCount).toList(),
            label = { "$it" },
            checked = { n -> uiState.pages.firstOrNull { it.pageNumber == n }?.selected == true },
            onCheckedChange = { pageNumber, _ -> onEvent(ScannedPdfEvent.TogglePage(pageNumber)) },
        )
    }
    Spacer(Modifier.height(16.dp))

    ScannedCard {
        SectionTitle("Consentimento")
        Spacer(Modifier.height(8.dp))
        ConsentRow(
            checked = uiState.externalConsentChecked,
            text = "Entendo que as imagens das páginas selecionadas serão enviadas para a OpenAI (ChatGPT/Codex) para transcrição.",
            onChange = { onEvent(ScannedPdfEvent.SetExternalConsent(it)) },
        )
        ConsentRow(
            checked = uiState.quotaConsentChecked,
            text = "Confirmo que a transcrição usa a cota do meu plano ChatGPT/Codex.",
            onChange = { onEvent(ScannedPdfEvent.SetQuotaConsent(it)) },
        )
    }
    Spacer(Modifier.height(16.dp))

    ScannedButton(
        label = "Enviar prévia (até 2 pág.)",
        modifier = Modifier.fillMaxWidth(),
        enabled = canSend && uiState.pageCount > 0,
        onClick = { onEvent(ScannedPdfEvent.RunPreview) },
    )
    Spacer(Modifier.height(8.dp))
    ScannedButton(
        label = "Enviar páginas selecionadas",
        modifier = Modifier.fillMaxWidth(),
        enabled = canSend && selectedCount > 0,
        secondary = true,
        onClick = { onEvent(ScannedPdfEvent.RunRemaining) },
    )
}

@Composable
private fun TranscribingStep(uiState: ScannedPdfUiState, onEvent: (ScannedPdfEvent) -> Unit) {
    val total = uiState.progressTotal
    val fraction = if (total > 0) {
        (uiState.progressCurrent.toFloat() / total).coerceIn(0f, 1f)
    } else {
        0f
    }

    ScannedCard {
        SectionTitle("Transcrevendo")
        BodyText(
            if (total > 0) {
                "Página ${uiState.progressCurrent} de $total"
            } else {
                "Preparando as páginas…"
            },
        )
        Spacer(Modifier.height(12.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
            color = BookconverterTheme.colors.accent,
            trackColor = BookconverterTheme.colors.field,
        )
        Spacer(Modifier.height(8.dp))
        BodyText("Não feche o app. Cancelar interrompe o envio e preserva as páginas já concluídas para retomada.")
    }
    Spacer(Modifier.height(16.dp))
    ScannedButton(
        label = "Cancelar envio",
        modifier = Modifier.fillMaxWidth(),
        secondary = true,
        onClick = { onEvent(ScannedPdfEvent.CancelProcessing) },
    )
}

@Composable
private fun ReviewStep(
    uiState: ScannedPdfUiState,
    previewBitmap: Bitmap?,
    onExportToSaf: () -> Unit,
    onSharePdf: () -> Unit,
    onEvent: (ScannedPdfEvent) -> Unit,
) {
    val active = uiState.activeReviewPage
    val page = uiState.pages.firstOrNull { it.pageNumber == active }
    val approved = uiState.pages.count { it.status == ScannedPageStatus.APPROVED }
    val savedPagesCount = uiState.pages.count {
        it.status == ScannedPageStatus.TRANSCRIBED || it.status == ScannedPageStatus.APPROVED
    }
    val hasPending = uiState.pages.any {
        it.status == ScannedPageStatus.PENDING || it.status == ScannedPageStatus.FAILED
    }
    val hasAnyContent = uiState.pages.any {
        it.text.isNotBlank() || it.unreadableMarker.isNotBlank()
    }
    val exportEnabled = hasAnyContent &&
        !uiState.isBusy &&
        (!hasPending || uiState.partialExportConfirmed)

    val colors = BookconverterTheme.colors
    var showDiscardConfirmDialog by rememberSaveable { mutableStateOf(false) }

    ScannedCard {
        SectionTitle("Revisão · $approved de ${uiState.pageCount} aprovadas")
        BodyText("Confira cada página contra a imagem original antes de aprovar.")
        Spacer(Modifier.height(8.dp))
        WarningText(
            "Reconstrução textual: pode haver diferenças de layout e de caracteres em relação ao original.",
        )
        SelectableChipFlow(
            items = (1..uiState.pageCount).toList(),
            label = { "$it" },
            selected = { it == active },
            dot = { n -> statusColor(uiState.pages.firstOrNull { it.pageNumber == n }?.status, colors) },
            statusDescription = { n -> statusLabel(uiState.pages.firstOrNull { it.pageNumber == n }?.status) },
            onClick = { onEvent(ScannedPdfEvent.SelectReviewPage(it)) },
        )
        Text(
            "Página $active · ${statusLabel(page?.status)}",
            color = statusColor(page?.status, colors),
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    Spacer(Modifier.height(16.dp))

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 600.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ReviewImage(
                    bitmap = previewBitmap,
                    pageNumber = active,
                    modifier = Modifier.weight(1f),
                )
                ReviewTextFields(
                    page = page,
                    pageNumber = active,
                    onEvent = onEvent,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                ReviewImage(
                    bitmap = previewBitmap,
                    pageNumber = active,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                ReviewTextFields(
                    page = page,
                    pageNumber = active,
                    onEvent = onEvent,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    Spacer(Modifier.height(16.dp))

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ScannedButton(
            label = "Aprovar página",
            modifier = Modifier.weight(1f),
            enabled = page != null && page.status != ScannedPageStatus.PENDING && !uiState.isBusy,
            onClick = { onEvent(ScannedPdfEvent.ApprovePage(active)) },
        )
        ScannedButton(
            label = "Refazer esta página",
            modifier = Modifier.weight(1f),
            enabled = page != null && !uiState.isBusy,
            secondary = true,
            onClick = { onEvent(ScannedPdfEvent.RedoPage(active)) },
        )
    }
    Spacer(Modifier.height(16.dp))

    if (hasPending) {
        ScannedCard {
            ConsentRow(
                checked = uiState.partialExportConfirmed,
                text = "Entendo que há páginas sem transcrição aprovada e que elas terão apenas marcador explícito no PDF final.",
                onChange = { onEvent(ScannedPdfEvent.SetPartialExportConfirmed(it)) },
            )
            Spacer(Modifier.height(8.dp))
            if (uiState.codexConnected && uiState.externalConsentChecked && uiState.quotaConsentChecked) {
                ScannedButton(
                    label = "Enviar páginas restantes",
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !uiState.isBusy,
                    secondary = true,
                    onClick = { onEvent(ScannedPdfEvent.RunRemaining) },
                )
                Spacer(Modifier.height(8.dp))
            }
            ScannedButton(
                label = "Ajustar seleção / envio",
                modifier = Modifier.fillMaxWidth(),
                enabled = !uiState.isBusy,
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.BackToConfigure) },
            )
        }
        Spacer(Modifier.height(16.dp))
    }

    ScannedButton(
        label = "Salvar PDF editável",
        modifier = Modifier.fillMaxWidth(),
        enabled = exportEnabled,
        onClick = onExportToSaf,
    )
    Spacer(Modifier.height(8.dp))
    ScannedButton(
        label = "Compartilhar PDF",
        modifier = Modifier.fillMaxWidth(),
        enabled = exportEnabled,
        secondary = true,
        onClick = onSharePdf,
    )
    Spacer(Modifier.height(8.dp))
    ScannedTextButton(
        label = "Descartar sessão",
        danger = true,
        onClick = { showDiscardConfirmDialog = true },
    )

    if (showDiscardConfirmDialog) {
        val message = when {
            savedPagesCount == 1 ->
                "O PDF preparado e as edições salvas de 1 página transcrita ou aprovada serão excluídos deste aparelho."
            savedPagesCount > 1 ->
                "O PDF preparado e as edições salvas de $savedPagesCount páginas transcritas ou aprovadas serão excluídos deste aparelho."
            else ->
                "O PDF preparado e as edições salvas das páginas serão excluídos deste aparelho."
        }
        DestructiveConfirmDialog(
            title = "Descartar sessão?",
            message = message,
            secondaryMessage = "Esta ação não pode ser desfeita. O arquivo PDF original não será alterado.",
            confirmLabel = "Descartar",
            onConfirm = {
                showDiscardConfirmDialog = false
                onEvent(ScannedPdfEvent.DiscardSession)
            },
            onDismiss = { showDiscardConfirmDialog = false },
        )
    }
}

@Composable
private fun ExportedStep(
    uiState: ScannedPdfUiState,
    onBack: () -> Unit,
    onExportToSaf: () -> Unit,
    onSharePdf: () -> Unit,
    onEvent: (ScannedPdfEvent) -> Unit,
) {
    ScannedCard {
        SectionTitle("PDF editável gerado")
        BodyText(
            uiState.exportedReportSummary
                ?: "Exportação concluída. O arquivo original não foi alterado.",
        )
    }
    Spacer(Modifier.height(16.dp))
    ScannedButton(
        label = "Salvar cópia",
        modifier = Modifier.fillMaxWidth(),
        enabled = uiState.canShareOrSave && !uiState.isBusy,
        onClick = onExportToSaf,
    )
    Spacer(Modifier.height(8.dp))
    ScannedButton(
        label = "Compartilhar PDF",
        modifier = Modifier.fillMaxWidth(),
        enabled = uiState.canShareOrSave && !uiState.isBusy,
        secondary = true,
        onClick = onSharePdf,
    )
    Spacer(Modifier.height(8.dp))
    ScannedButton(
        label = "Voltar",
        modifier = Modifier.fillMaxWidth(),
        secondary = true,
        onClick = onBack,
    )
    Spacer(Modifier.height(8.dp))
    ScannedTextButton(
        label = "Converter outro PDF",
        onClick = { onEvent(ScannedPdfEvent.DiscardSession) },
    )
}

// ---------------------------------------------------------------------------
// Revisão: imagem original e campos editáveis
// ---------------------------------------------------------------------------

@Composable
private fun ReviewImage(bitmap: Bitmap?, pageNumber: Int, modifier: Modifier = Modifier) {
    Column(modifier) {
        BodyText("Imagem original · página $pageNumber")
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp, max = 420.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(BookconverterTheme.colors.field),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "Imagem original da página $pageNumber",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BodyText("Prévia indisponível")
            }
        }
    }
}

@Composable
private fun ReviewTextFields(
    page: ScannedPageUi?,
    pageNumber: Int,
    onEvent: (ScannedPdfEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = page?.text.orEmpty(),
            onValueChange = { onEvent(ScannedPdfEvent.UpdatePageText(pageNumber, it)) },
            label = { Text("Texto reconstruído") },
            enabled = page != null,
            minLines = 10,
            colors = bookconverterTextFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = page?.unreadableMarker.orEmpty(),
            onValueChange = { onEvent(ScannedPdfEvent.UpdateUnreadableMarker(pageNumber, it)) },
            label = { Text("Marcador de trecho ilegível") },
            placeholder = { Text("ex.: [ilegível]") },
            singleLine = true,
            enabled = page != null,
            colors = bookconverterTextFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        page?.error?.let { error ->
            Text(error, color = BookconverterTheme.colors.danger, fontSize = 13.sp)
        }
    }
}

// ---------------------------------------------------------------------------
// Peças visuais (mesmo estilo de ProvidersScreen: AMOLED Indigo, Surface + Stroke, botões de 56dp)
// ---------------------------------------------------------------------------

@Composable
private fun TopBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(48.dp)
                .clickable(role = Role.Button, onClickLabel = "Voltar", onClick = onBack)
                .semantics { contentDescription = "Voltar" },
            contentAlignment = Alignment.Center,
        ) {
            Text("‹", fontSize = 28.sp, color = BookconverterTheme.colors.textPrimary)
        }
        Text(
            title,
            fontSize = 17.sp,
            color = BookconverterTheme.colors.textPrimary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ScannedCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(Modifier.defaultMinSize(minHeight = 64.dp).padding(16.dp)) { content() }
    }
}

@Composable
private fun ScannedBanner(text: String, color: Color, onDismiss: (() -> Unit)? = null) {
    M3Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        color = BookconverterTheme.colors.field,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, color = color, fontSize = 14.sp, modifier = Modifier.weight(1f))
            if (onDismiss != null) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Fechar", color = BookconverterTheme.colors.textSecondary, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = BookconverterTheme.colors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun BodyText(text: String, color: Color = BookconverterTheme.colors.textSecondary) {
    Text(text, color = color, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun WarningText(text: String) {
    Text(
        "Atenção · $text",
        color = BookconverterTheme.colors.textPrimary,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun ScannedButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: Boolean = false,
    onClick: () -> Unit,
) {
    PrimaryButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        minHeight = 56.dp,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (secondary) BookconverterTheme.colors.field else BookconverterTheme.colors.accent,
            contentColor = if (secondary) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.onAccent,
            disabledContainerColor = BookconverterTheme.colors.field,
            disabledContentColor = BookconverterTheme.colors.textTertiary,
        ),
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ScannedTextButton(label: String, danger: Boolean = false, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (danger) BookconverterTheme.colors.danger else BookconverterTheme.colors.textSecondary),
    ) {
        Text(label, fontSize = 15.sp)
    }
}

/** Linhas de chips selecionáveis em grade simples, agrupadas com [Modifier.selectableGroup]. */
@Composable
private fun <T> SelectableChipRows(
    items: List<T>,
    perRow: Int,
    label: (T) -> String,
    selected: (T) -> Boolean,
    onClick: (T) -> Unit,
    dot: ((T) -> Color?)? = null,
    statusDescription: ((T) -> String?)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
        items.chunked(perRow).forEach { rowItems ->
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { item ->
                    AdaptiveSelectableChip(
                        label = label(item),
                        selected = selected(item),
                        onClick = { onClick(item) },
                        modifier = Modifier.weight(1f),
                        statusDotColor = dot?.invoke(item),
                        statusDescription = statusDescription?.invoke(item),
                    )
                }
                repeat(perRow - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** Chips selecionáveis com quebra automática de linha, agrupados com [Modifier.selectableGroup]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> SelectableChipFlow(
    items: List<T>,
    label: (T) -> String,
    selected: (T) -> Boolean,
    onClick: (T) -> Unit,
    dot: ((T) -> Color?)? = null,
    statusDescription: ((T) -> String?)? = null,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            AdaptiveSelectableChip(
                label = label(item),
                selected = selected(item),
                onClick = { onClick(item) },
                statusDotColor = dot?.invoke(item),
                statusDescription = statusDescription?.invoke(item),
            )
        }
    }
}

/** Chips alternáveis (multi-seleção) com quebra automática de linha. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ToggleChipFlow(
    items: List<T>,
    label: (T) -> String,
    checked: (T) -> Boolean,
    onCheckedChange: (T, Boolean) -> Unit,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            AdaptiveToggleChip(
                label = label(item),
                checked = checked(item),
                onCheckedChange = { next -> onCheckedChange(item, next) },
            )
        }
    }
}

@Composable
private fun ConsentRow(checked: Boolean, text: String, onChange: (Boolean) -> Unit) {
    AdaptiveCheckboxRow(
        checked = checked,
        onCheckedChange = onChange,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text, color = BookconverterTheme.colors.textPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
    }
}

private fun statusLabel(status: ScannedPageStatus?): String = when (status) {
    null, ScannedPageStatus.PENDING -> "Pendente"
    ScannedPageStatus.TRANSCRIBED -> "Transcrita"
    ScannedPageStatus.APPROVED -> "Aprovada"
    ScannedPageStatus.FAILED -> "Falhou"
}

private fun statusColor(status: ScannedPageStatus?, colors: BookconverterColors): Color = when (status) {
    null, ScannedPageStatus.PENDING -> colors.textTertiary
    ScannedPageStatus.TRANSCRIBED -> colors.accentText
    ScannedPageStatus.APPROVED -> colors.positive
    ScannedPageStatus.FAILED -> colors.danger
}
