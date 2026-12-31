package io.github.playertwo1.bookconverter.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
import io.github.playertwo1.bookconverter.ui.theme.EditorialErrorBanner
import io.github.playertwo1.bookconverter.ui.theme.EditorialTopBar
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import androidx.compose.material3.Surface as M3Surface

/**
 * Tela stateless do fluxo "PDF escaneado → PDF editável".
 * Não toca em ViewModel, Context ou persistência: todo estado entra por [uiState]/[previewState]
 * e toda intenção sai por [onEvent] ou pelos callbacks de SAF/compartilhamento.
 */
@Composable
fun ScannedPdfScreen(
    uiState: ScannedPdfUiState,
    previewState: ScannedPreviewState = ScannedPreviewState.Idle,
    onBack: () -> Unit,
    onPickPdf: () -> Unit,
    onExportToSaf: () -> Unit,
    onSharePdf: () -> Unit,
    onAddToLibrary: () -> Unit = {},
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

    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val stateDurationMs = motion.durationOrZero(motion.stateChangeMs, reducedMotion)

    AdaptiveInsetContainer {
        Column(Modifier.fillMaxSize()) {
            // Cabeçalho fixo: barra superior, progresso de 5 passos e banners de erro/status
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = BookconverterTheme.spacing.xl)
                    .testTag("scanned_pdf_pinned_header"),
            ) {
                EditorialTopBar(title = "PDF escaneado → PDF editável", onBack = handleBack)
                ScannedStepIndicator(step = uiState.step)
                Spacer(Modifier.height(BookconverterTheme.spacing.xs))

                AnimatedVisibility(
                    visible = uiState.errorMessage != null,
                    enter = expandVertically(tween(stateDurationMs)) + fadeIn(tween(stateDurationMs)),
                    exit = shrinkVertically(tween(stateDurationMs)) + fadeOut(tween(stateDurationMs)),
                ) {
                    uiState.errorMessage?.let { message ->
                        Column {
                            EditorialErrorBanner(
                                message = message,
                                actionLabel = "Fechar",
                                onAction = { onEvent(ScannedPdfEvent.ClearError) },
                            )
                            Spacer(Modifier.height(BookconverterTheme.spacing.xs))
                        }
                    }
                }
                AnimatedVisibility(
                    visible = uiState.statusText != null && uiState.step != ScannedPdfStep.TRANSCRIBING,
                    enter = expandVertically(tween(stateDurationMs)) + fadeIn(tween(stateDurationMs)),
                    exit = shrinkVertically(tween(stateDurationMs)) + fadeOut(tween(stateDurationMs)),
                ) {
                    uiState.statusText?.let { status ->
                        ScannedBanner(text = status, color = BookconverterTheme.colors.textSecondary)
                    }
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = BookconverterTheme.spacing.xl)
                    .testTag("scanned_pdf_scroll_content"),
            ) {
                AnimatedContent(
                    targetState = uiState.step,
                    transitionSpec = {
                        fadeIn(tween(stateDurationMs)) togetherWith fadeOut(tween(stateDurationMs))
                    },
                    label = "scanned-pdf-step-transition",
                ) { currentStep ->
                    Column(Modifier.fillMaxWidth()) {
                        when (currentStep) {
                            ScannedPdfStep.SELECT_PDF -> SelectPdfStep(uiState = uiState, onPickPdf = onPickPdf)
                            ScannedPdfStep.CONFIGURE -> ConfigureStep(uiState = uiState, onEvent = onEvent)
                            ScannedPdfStep.TRANSCRIBING -> TranscribingStep(uiState = uiState, onEvent = onEvent)
                            ScannedPdfStep.REVIEW -> ReviewStep(
                                uiState = uiState,
                                previewState = previewState,
                                onExportToSaf = onExportToSaf,
                                onSharePdf = onSharePdf,
                                onAddToLibrary = onAddToLibrary,
                                onEvent = onEvent,
                            )
                            ScannedPdfStep.EXPORTED -> ExportedStep(
                                uiState = uiState,
                                onBack = onBack,
                                onExportToSaf = onExportToSaf,
                                onSharePdf = onSharePdf,
                                onAddToLibrary = onAddToLibrary,
                                onEvent = onEvent,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(BookconverterTheme.spacing.xl))
            }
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
    if (!uiState.textLayerVerificationSupported) {
        Spacer(Modifier.height(12.dp))
        ScannedCard(modifier = Modifier.testTag("android14_verification_notice")) {
            SectionTitle("Verificação automática no Android 14")
            BodyText(
                "O PDF editável será gerado normalmente neste aparelho, mas a verificação automática " +
                    "da camada de texto requer Android 15 ou superior. Após exportar, confira o texto " +
                    "em um editor de PDF.",
            )
        }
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
    val pagesByNumber = remember(uiState.pages) { uiState.pages.associateBy { it.pageNumber } }
    val selectedCount = uiState.pages.count { it.selected }
    val readyModels = (uiState.modelsState as? ScannedPdfModelsState.Ready)?.models.orEmpty()
    val hasSelectedReadyModel = uiState.selectedModel != null && uiState.selectedModel in readyModels
    val canSend = uiState.codexConnected &&
        hasSelectedReadyModel &&
        uiState.externalConsentChecked &&
        uiState.quotaConsentChecked &&
        !uiState.isBusy
    var rangeInput by rememberSaveable { mutableStateOf("") }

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
        ScannedButton(
            label = "Desmarcar todas",
            modifier = Modifier.fillMaxWidth(),
            enabled = !uiState.isBusy && selectedCount > 0,
            secondary = true,
            onClick = { onEvent(ScannedPdfEvent.DeselectAllPages) },
        )
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            OutlinedTextField(
                value = rangeInput,
                onValueChange = { rangeInput = it },
                label = { Text("Intervalo de páginas") },
                placeholder = { Text("ex.: 1-5, 10") },
                singleLine = true,
                enabled = !uiState.isBusy && uiState.pageCount > 0,
                isError = uiState.pageRangeError != null,
                supportingText = uiState.pageRangeError?.let { errorText ->
                    { Text(errorText, color = BookconverterTheme.colors.danger) }
                },
                colors = bookconverterTextFieldColors(),
                modifier = Modifier
                    .weight(1f)
                    .testTag("page_range_input"),
            )
            ScannedButton(
                label = "Aplicar",
                modifier = Modifier
                    .padding(top = 4.dp)
                    .testTag("apply_page_range_button"),
                enabled = !uiState.isBusy && uiState.pageCount > 0,
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.ApplyPageRange(rangeInput)) },
            )
        }
        Spacer(Modifier.height(8.dp))
        BodyText("Selecionadas: $selectedCount de ${uiState.pageCount}")
        BodyText("Documentos grandes são enviados automaticamente em lotes de até 16 MiB.")
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .testTag("configure_page_chips"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(count = uiState.pageCount, key = { it + 1 }) { index ->
                val pageNumber = index + 1
                AdaptiveToggleChip(
                    label = "$pageNumber",
                    checked = pagesByNumber[pageNumber]?.selected == true,
                    onCheckedChange = { onEvent(ScannedPdfEvent.TogglePage(pageNumber)) },
                )
            }
        }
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

    val previewHint = configureSendPrerequisiteHint(
        codexConnected = uiState.codexConnected,
        hasSelectedReadyModel = hasSelectedReadyModel,
        externalConsentChecked = uiState.externalConsentChecked,
        quotaConsentChecked = uiState.quotaConsentChecked,
        pageCount = uiState.pageCount,
        selectedCount = selectedCount,
        requireSelectedPages = false,
        isBusy = uiState.isBusy,
    )
    val selectedSendHint = configureSendPrerequisiteHint(
        codexConnected = uiState.codexConnected,
        hasSelectedReadyModel = hasSelectedReadyModel,
        externalConsentChecked = uiState.externalConsentChecked,
        quotaConsentChecked = uiState.quotaConsentChecked,
        pageCount = uiState.pageCount,
        selectedCount = selectedCount,
        requireSelectedPages = true,
        isBusy = uiState.isBusy,
    )

    if (previewHint != null) {
        PrerequisiteHint(previewHint, modifier = Modifier.testTag("configure_send_hint"))
        Spacer(Modifier.height(8.dp))
    }
    ScannedButton(
        label = "Enviar prévia (até 2 pág.)",
        modifier = Modifier.fillMaxWidth(),
        enabled = canSend && uiState.pageCount > 0,
        onClick = { onEvent(ScannedPdfEvent.RunPreview) },
    )
    Spacer(Modifier.height(8.dp))
    if (selectedSendHint != null && selectedSendHint != previewHint) {
        PrerequisiteHint(selectedSendHint, modifier = Modifier.testTag("configure_selected_send_hint"))
        Spacer(Modifier.height(8.dp))
    }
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

    val phaseTitle = when {
        uiState.transcriptionPhase == ScannedTranscriptionPhase.RENDERING && uiState.progressCurrent == 0 ->
            "Renderizando páginas"
        else -> "Transcrevendo"
    }

    ScannedCard {
        SectionTitle(phaseTitle)
        if (uiState.totalBatches > 1 && uiState.currentBatch > 0) {
            BodyText("Lote ${uiState.currentBatch} de ${uiState.totalBatches}")
        }
        BodyText(
            if (total > 0) {
                "Página ${uiState.progressCurrent} de $total"
            } else {
                "Preparando as páginas…"
            },
        )
        uiState.statusText?.takeIf { it.isNotBlank() }?.let { status ->
            Spacer(Modifier.height(4.dp))
            BodyText(status)
        }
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
    previewState: ScannedPreviewState,
    onExportToSaf: () -> Unit,
    onSharePdf: () -> Unit,
    onAddToLibrary: () -> Unit,
    onEvent: (ScannedPdfEvent) -> Unit,
) {
    val pagesByNumber = remember(uiState.pages) { uiState.pages.associateBy { it.pageNumber } }
    val active = uiState.activeReviewPage
    val page = pagesByNumber[active]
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
    val nextPendingPage = remember(uiState.pages, active) {
        findNextPendingOrFailedPage(uiState.pages, active)
    }
    val approveEnabled = page != null &&
        page.status != ScannedPageStatus.PENDING &&
        (page.text.isNotBlank() || page.unreadableMarker.isNotBlank()) &&
        !uiState.isBusy
    val exportEnabled = hasAnyContent &&
        !uiState.isBusy &&
        (!hasPending || uiState.partialExportConfirmed)

    val colors = BookconverterTheme.colors
    var showDiscardConfirmDialog by rememberSaveable { mutableStateOf(false) }
    var jumpInput by rememberSaveable { mutableStateOf("") }
    var jumpError by rememberSaveable { mutableStateOf<String?>(null) }
    val reviewListState = rememberLazyListState()

    LaunchedEffect(active, uiState.pageCount) {
        if (uiState.pageCount > 0) {
            val targetIndex = (active - 1).coerceIn(0, uiState.pageCount - 1)
            reviewListState.animateScrollToItem(targetIndex)
        }
    }

    ScannedCard {
        SectionTitle("Revisão · $approved de ${uiState.pageCount} aprovadas")
        BodyText("Confira cada página contra a imagem original antes de aprovar.")
        Spacer(Modifier.height(8.dp))
        WarningText(
            "Reconstrução textual: pode haver diferenças de layout e de caracteres em relação ao original.",
        )
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScannedButton(
                label = "Anterior",
                modifier = Modifier.weight(1f),
                enabled = active > 1 && !uiState.isBusy,
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.SelectReviewPage(active - 1)) },
            )
            ScannedButton(
                label = "Próxima",
                modifier = Modifier.weight(1f),
                enabled = active < uiState.pageCount && !uiState.isBusy,
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.SelectReviewPage(active + 1)) },
            )
        }
        if (nextPendingPage != null) {
            Spacer(Modifier.height(8.dp))
            ScannedButton(
                label = "Próxima pendente (pág. $nextPendingPage)",
                modifier = Modifier.fillMaxWidth(),
                enabled = !uiState.isBusy,
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.SelectReviewPage(nextPendingPage)) },
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            OutlinedTextField(
                value = jumpInput,
                onValueChange = {
                    jumpInput = it
                    jumpError = null
                },
                label = { Text("Ir para página") },
                placeholder = { Text("1–${maxOf(1, uiState.pageCount)}") },
                singleLine = true,
                enabled = !uiState.isBusy && uiState.pageCount > 0,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = jumpError != null,
                supportingText = jumpError?.let { err ->
                    { Text(err, color = BookconverterTheme.colors.danger) }
                },
                colors = bookconverterTextFieldColors(),
                modifier = Modifier
                    .weight(1f)
                    .testTag("jump_to_page_input"),
            )
            ScannedButton(
                label = "Ir",
                modifier = Modifier
                    .padding(top = 4.dp)
                    .testTag("jump_to_page_button"),
                enabled = !uiState.isBusy && uiState.pageCount > 0,
                secondary = true,
                onClick = {
                    val target = jumpInput.trim().toIntOrNull()
                    if (target == null || target !in 1..uiState.pageCount) {
                        jumpError = "Informe um número entre 1 e ${uiState.pageCount}."
                    } else {
                        jumpError = null
                        onEvent(ScannedPdfEvent.SelectReviewPage(target))
                    }
                },
            )
        }
        LazyRow(
            state = reviewListState,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .selectableGroup()
                .testTag("review_page_chips"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(count = uiState.pageCount, key = { it + 1 }) { index ->
                val pageNumber = index + 1
                val status = pagesByNumber[pageNumber]?.status
                AdaptiveSelectableChip(
                    label = "$pageNumber",
                    selected = pageNumber == active,
                    onClick = { onEvent(ScannedPdfEvent.SelectReviewPage(pageNumber)) },
                    statusDotColor = statusColor(status, colors),
                    statusDescription = statusLabel(status),
                )
            }
        }
        Text(
            "Página $active · ${statusLabel(page?.status)}",
            color = statusColor(page?.status, colors),
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (page?.status == ScannedPageStatus.FAILED) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = page.error?.takeIf { it.isNotBlank() }
                    ?: "Esta página falhou durante a transcrição.",
                color = colors.danger,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(8.dp))
            ScannedButton(
                label = "Tentar novamente esta página",
                modifier = Modifier.fillMaxWidth(),
                enabled = !uiState.isBusy,
                secondary = true,
                onClick = { onEvent(ScannedPdfEvent.RedoPage(active)) },
            )
        }
    }
    Spacer(Modifier.height(16.dp))

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 600.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ReviewImage(
                    previewState = previewState,
                    pageNumber = active,
                    onRetry = { onEvent(ScannedPdfEvent.RetryPreview) },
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
                    previewState = previewState,
                    pageNumber = active,
                    onRetry = { onEvent(ScannedPdfEvent.RetryPreview) },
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
            enabled = approveEnabled,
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
    val approveHint = reviewApprovePrerequisiteHint(page = page, isBusy = uiState.isBusy)
    if (approveHint != null) {
        Spacer(Modifier.height(8.dp))
        PrerequisiteHint(approveHint, modifier = Modifier.testTag("review_approve_hint"))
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

    val exportHint = reviewExportPrerequisiteHint(
        hasAnyContent = hasAnyContent,
        hasPending = hasPending,
        partialExportConfirmed = uiState.partialExportConfirmed,
        isBusy = uiState.isBusy,
    )
    if (exportHint != null) {
        PrerequisiteHint(exportHint, modifier = Modifier.testTag("review_export_hint"))
        Spacer(Modifier.height(8.dp))
    }
    ScannedButton(
        label = "Adicionar à biblioteca (EPUB)",
        modifier = Modifier.fillMaxWidth(),
        enabled = exportEnabled,
        onClick = onAddToLibrary,
    )
    Spacer(Modifier.height(8.dp))
    ScannedButton(
        label = "Salvar PDF editável",
        modifier = Modifier.fillMaxWidth(),
        enabled = exportEnabled,
        secondary = true,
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
        enabled = !uiState.isBusy,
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
    onAddToLibrary: () -> Unit,
    onEvent: (ScannedPdfEvent) -> Unit,
) {
    var showDiscardConfirmDialog by rememberSaveable { mutableStateOf(false) }
    val savedPagesCount = uiState.pages.count {
        it.status == ScannedPageStatus.TRANSCRIBED || it.status == ScannedPageStatus.APPROVED
    }
    val hasPending = uiState.pages.any {
        it.status == ScannedPageStatus.PENDING || it.status == ScannedPageStatus.FAILED
    }
    val hasAnyContent = uiState.pages.any {
        it.text.isNotBlank() || it.unreadableMarker.isNotBlank()
    }
    val epubImportEnabled = hasAnyContent &&
        !uiState.isBusy &&
        (!hasPending || uiState.partialExportConfirmed)
    val epubImportHint = reviewExportPrerequisiteHint(
        hasAnyContent = hasAnyContent,
        hasPending = hasPending,
        partialExportConfirmed = uiState.partialExportConfirmed,
        isBusy = uiState.isBusy,
    )

    ScannedCard {
        SectionTitle("PDF editável gerado")
        BodyText(
            uiState.exportedReportSummary
                ?: "Exportação concluída. O arquivo original não foi alterado.",
        )
    }
    Spacer(Modifier.height(16.dp))
    ScannedCard(
        borderColor = BookconverterTheme.colors.accent.copy(alpha = 0.5f),
        modifier = Modifier.testTag("exported_direct_epub_card"),
    ) {
        SectionTitle("Pronto para traduzir na biblioteca")
        BodyText(
            "Gere o EPUB direto do texto revisado e abra o livro na sua biblioteca. " +
                "Funciona no Android 14 e Android 15+.",
        )
        if (epubImportHint != null) {
            Spacer(Modifier.height(8.dp))
            PrerequisiteHint(epubImportHint, modifier = Modifier.testTag("exported_epub_hint"))
        }
        Spacer(Modifier.height(16.dp))
        ScannedButton(
            label = "Adicionar à biblioteca (EPUB)",
            modifier = Modifier.fillMaxWidth(),
            enabled = epubImportEnabled,
            onClick = onAddToLibrary,
        )
    }
    if (!uiState.textLayerVerificationSupported) {
        Spacer(Modifier.height(12.dp))
        ScannedCard(modifier = Modifier.testTag("android14_exported_verification_notice")) {
            SectionTitle("Verificação manual recomendada")
            BodyText(
                "Neste aparelho (Android 14), a verificação automática da camada de texto do PDF não está " +
                    "disponível, mas a importação direta para a biblioteca em EPUB funciona normalmente. " +
                    "Se quiser conferir o PDF, abra-o em um editor de PDF.",
            )
        }
    }
    Spacer(Modifier.height(16.dp))
    Text(
        text = "Arquivo PDF",
        color = BookconverterTheme.colors.textSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
    )
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ScannedButton(
            label = "Salvar cópia",
            modifier = Modifier.weight(1f),
            enabled = uiState.canShareOrSave && !uiState.isBusy,
            secondary = true,
            onClick = onExportToSaf,
        )
        ScannedButton(
            label = "Compartilhar PDF",
            modifier = Modifier.weight(1f),
            enabled = uiState.canShareOrSave && !uiState.isBusy,
            secondary = true,
            onClick = onSharePdf,
        )
    }
    Spacer(Modifier.height(16.dp))
    ScannedButton(
        label = "Voltar",
        modifier = Modifier.fillMaxWidth(),
        secondary = true,
        onClick = onBack,
    )
    Spacer(Modifier.height(8.dp))
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        ScannedTextButton(
            label = "Converter outro PDF",
            enabled = !uiState.isBusy,
            onClick = { showDiscardConfirmDialog = true },
        )
    }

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

// ---------------------------------------------------------------------------
// Revisão: imagem original e campos editáveis
// ---------------------------------------------------------------------------

@Composable
private fun ReviewImage(
    previewState: ScannedPreviewState,
    pageNumber: Int,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        BodyText("Imagem original · página $pageNumber")
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp, max = 420.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(BookconverterTheme.colors.field)
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (previewState) {
                is ScannedPreviewState.Loading -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("preview_loading"),
                    ) {
                        CircularProgressIndicator(
                            color = BookconverterTheme.colors.accent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(28.dp),
                        )
                        BodyText("Carregando prévia…")
                    }
                }
                is ScannedPreviewState.Ready -> {
                    val imageBitmap = remember(previewState.bitmap) { previewState.bitmap.asImageBitmap() }
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = "Imagem original da página $pageNumber",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                is ScannedPreviewState.Failed -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("preview_error"),
                    ) {
                        Text(
                            previewState.message,
                            color = BookconverterTheme.colors.danger,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                        )
                        TextButton(
                            onClick = onRetry,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text(
                                "Tentar novamente",
                                color = BookconverterTheme.colors.accentText,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                ScannedPreviewState.Idle -> {
                    BodyText("Prévia indisponível")
                }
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
private fun ScannedCard(
    modifier: Modifier = Modifier,
    borderColor: Color = BookconverterTheme.colors.stroke,
    content: @Composable () -> Unit,
) {
    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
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
private fun ScannedTextButton(
    label: String,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = if (danger) BookconverterTheme.colors.danger else BookconverterTheme.colors.textSecondary,
            disabledContentColor = BookconverterTheme.colors.textTertiary,
        ),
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

@Composable
private fun ScannedStepIndicator(step: ScannedPdfStep) {
    val stepIndex = step.ordinal + 1
    val totalSteps = ScannedPdfStep.entries.size
    val label = when (step) {
        ScannedPdfStep.SELECT_PDF -> "Selecionar PDF"
        ScannedPdfStep.CONFIGURE -> "Configurar"
        ScannedPdfStep.TRANSCRIBING -> "Transcrever"
        ScannedPdfStep.REVIEW -> "Revisar"
        ScannedPdfStep.EXPORTED -> "Exportado"
    }
    val colors = BookconverterTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .testTag("scanned_pdf_step_indicator"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Passo $stepIndex de $totalSteps · $label",
            color = colors.textSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (idx in 1..totalSteps) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (idx <= stepIndex) colors.accent else colors.field),
                )
            }
        }
    }
}

@Composable
private fun PrerequisiteHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = BookconverterTheme.colors.textSecondary,
        fontSize = 13.sp,
        modifier = modifier.fillMaxWidth(),
    )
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

internal fun findNextPendingOrFailedPage(pages: List<ScannedPageUi>, currentPage: Int): Int? {
    val pending = pages.filter {
        it.status == ScannedPageStatus.PENDING || it.status == ScannedPageStatus.FAILED
    }
    if (pending.isEmpty()) return null
    return pending.firstOrNull { it.pageNumber > currentPage }?.pageNumber
        ?: pending.firstOrNull { it.pageNumber != currentPage }?.pageNumber
        ?: pending.first().pageNumber
}

internal fun configureSendPrerequisiteHint(
    codexConnected: Boolean,
    hasSelectedReadyModel: Boolean,
    externalConsentChecked: Boolean,
    quotaConsentChecked: Boolean,
    pageCount: Int,
    selectedCount: Int,
    requireSelectedPages: Boolean,
    isBusy: Boolean,
): String? {
    if (isBusy) return null
    val missing = buildList {
        if (!codexConnected) add("conecte o ChatGPT/Codex em Ajustes")
        if (codexConnected && !hasSelectedReadyModel) add("selecione um modelo disponível")
        if (!externalConsentChecked || !quotaConsentChecked) add("confirme os dois termos de consentimento")
        if (pageCount <= 0) {
            add("selecione um PDF válido")
        } else if (requireSelectedPages && selectedCount <= 0) {
            add("selecione ao menos uma página")
        }
    }
    if (missing.isEmpty()) return null
    return "Para enviar: ${missing.joinToString("; ")}."
}

internal fun reviewApprovePrerequisiteHint(page: ScannedPageUi?, isBusy: Boolean): String? {
    if (isBusy) return null
    return when {
        page == null -> "Selecione uma página para aprovar."
        page.status == ScannedPageStatus.PENDING -> "Transcreva ou edite esta página antes de aprovar."
        page.text.isBlank() && page.unreadableMarker.isBlank() ->
            "Preencha o texto ou um marcador de trecho ilegível antes de aprovar."
        else -> null
    }
}

internal fun reviewExportPrerequisiteHint(
    hasAnyContent: Boolean,
    hasPending: Boolean,
    partialExportConfirmed: Boolean,
    isBusy: Boolean,
): String? {
    if (isBusy) return null
    return when {
        !hasAnyContent -> "Para exportar: transcreva ou preencha o texto de ao menos uma página."
        hasPending && !partialExportConfirmed ->
            "Para exportar com páginas pendentes: marque a confirmação de exportação parcial acima."
        else -> null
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
