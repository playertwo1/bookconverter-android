package io.github.playertwo1.bookconverter.ui.library

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.data.PdfTextSourceFactory
import io.github.playertwo1.bookconverter.ui.components.AdaptiveCheckboxRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.EditorialErrorBanner
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.EditorialStatusPill
import io.github.playertwo1.bookconverter.ui.theme.EditorialTone
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.material3.Surface as M3Surface

private const val PREVIEW_COLLAPSED_MAX_LINES = 6

@Composable
fun PdfConversionScreen(
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit,
    onOpenScannedPdf: (Uri?) -> Unit,
    vm: PdfConversionViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val apiSupported = PdfTextSourceFactory.isSupportedApi()
    val leave = {
        vm.reset()
        onBack()
    }
    val openScannedPdf: (Uri?) -> Unit = { uri ->
        vm.reset()
        onOpenScannedPdf(uri)
    }
    BackHandler { leave() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.selectPdf(uri) }
    val epubPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip")) { uri ->
        if (uri != null) scope.launch { vm.saveTo(uri) }
    }

    PdfConversionScreenContent(
        state = state,
        apiSupported = apiSupported,
        onBack = leave,
        onSelectPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
        onTitleChange = vm::setTitle,
        onPreviewPageInputChange = vm::setPreviewPageInput,
        onInspectPage = vm::inspectPage,
        onAnalyzeDocument = vm::analyzeDocument,
        onIncompleteAllowedChange = vm::setIncompleteAllowed,
        onOpenScannedPdf = openScannedPdf,
        onCancelCurrent = vm::cancelCurrent,
        onDismissFeedback = vm::dismissFeedback,
        onConvert = vm::convert,
        onAddToLibrary = {
            vm.addToLibrary { id ->
                vm.reset()
                onOpenBook(id)
            }
        },
        onSaveEpub = { suggestedName -> epubPicker.launch(suggestedName) },
        onShareEpub = { file ->
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).setType("application/epub+zip")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(intent, "Compartilhar EPUB"))
        },
    )
}

@Composable
internal fun PdfConversionScreenContent(
    state: PdfConversionUiState,
    apiSupported: Boolean,
    onBack: () -> Unit,
    onSelectPdf: () -> Unit,
    onTitleChange: (String) -> Unit,
    onPreviewPageInputChange: (String) -> Unit,
    onInspectPage: () -> Unit,
    onAnalyzeDocument: () -> Unit,
    onIncompleteAllowedChange: (Boolean) -> Unit,
    onOpenScannedPdf: (Uri?) -> Unit,
    onCancelCurrent: () -> Unit,
    onDismissFeedback: () -> Unit,
    onConvert: () -> Unit,
    onAddToLibrary: () -> Unit,
    onSaveEpub: (String) -> Unit,
    onShareEpub: (File) -> Unit,
) {
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val stateDurationMs = motion.durationOrZero(motion.stateChangeMs, reducedMotion)

    AdaptiveInsetContainer {
        Column(modifier = Modifier.fillMaxSize()) {
            // Compact top bar matching sibling screens
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = BookconverterTheme.spacing.xl, vertical = BookconverterTheme.spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(BookconverterTheme.spacing.touchTarget)
                        .clickable(role = Role.Button, onClickLabel = "Voltar", onClick = onBack)
                        .semantics { contentDescription = "Voltar" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = EditorialIcons.ArrowBack,
                        contentDescription = null,
                        tint = BookconverterTheme.colors.textPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(BookconverterTheme.spacing.xs))
                Text(
                    "PDF em EPUB",
                    style = BookconverterTheme.typography.editorialTitle,
                    color = BookconverterTheme.colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
            }

            // Pinned status region: stays visible above the scrollable list
            AnimatedVisibility(
                visible = state.busy || state.feedback != null,
                enter = expandVertically(tween(stateDurationMs)) + fadeIn(tween(stateDurationMs)),
                exit = shrinkVertically(tween(stateDurationMs)) + fadeOut(tween(stateDurationMs)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = BookconverterTheme.spacing.xl, vertical = BookconverterTheme.spacing.xs)
                        .testTag("pdf_conversion_pinned_status"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.busy) {
                        M3Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = BookconverterTheme.colors.surface,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.5.dp,
                                        color = BookconverterTheme.colors.accent,
                                    )
                                    Text(
                                        text = state.phase.orEmpty() +
                                            if (state.pageCount > 0 && state.progress > 0) " · ${state.progress}/${state.pageCount}" else "",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = BookconverterTheme.colors.textPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                AdaptiveOutlinedButton(
                                    onClick = onCancelCurrent,
                                    modifier = Modifier.fillMaxWidth(),
                                    minHeight = 48.dp,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Cancelar operação", textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                    state.feedback?.let { feedback ->
                        PdfConversionFeedbackBanner(
                            feedback = feedback,
                            onDismiss = onDismissFeedback,
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("pdf_conversion_list"),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(
                        "Extração local do texto em Android 15 ou mais recente. Nada é enviado a provedores.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BookconverterTheme.colors.textSecondary,
                    )
                }
                if (!apiSupported) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            EditorialErrorBanner(message = formatUnsupportedApiMessage())
                            AdaptiveOutlinedButton(
                                onClick = { onOpenScannedPdf(null) },
                                enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 48.dp,
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Usar fluxo de PDF escaneado", textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
                item {
                    PrimaryButton(
                        onClick = onSelectPdf,
                        enabled = apiSupported && !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 52.dp,
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(
                            if (state.fileName == null) "Selecionar PDF" else "Escolher outro PDF",
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (state.fileName != null) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(state.fileName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${state.pageCount} páginas · limite 100 MiB e 500 páginas",
                                style = MaterialTheme.typography.bodySmall,
                                color = BookconverterTheme.colors.textSecondary,
                            )
                            OutlinedTextField(
                                value = state.title,
                                onValueChange = onTitleChange,
                                enabled = !state.busy,
                                label = { Text("Título do EPUB") },
                                singleLine = true,
                                colors = bookconverterTextFieldColors(),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "A reconstrução é centrada no texto; colunas, tabelas, ilustrações e fórmulas podem mudar de aparência.",
                                style = MaterialTheme.typography.bodySmall,
                                color = BookconverterTheme.colors.textSecondary,
                            )
                        }
                    }
                }
                if (state.previews.isNotEmpty()) {
                    item {
                        Text(
                            "Prévia do texto",
                            style = BookconverterTheme.typography.sectionHeading,
                            color = BookconverterTheme.colors.textPrimary,
                        )
                    }
                    items(state.previews, key = { it.pageNumber }) { page ->
                        PdfPagePreviewCard(
                            page = page,
                            resetKey = state.sourceUri?.toString() ?: state.fileName,
                        )
                    }
                    item {
                        val pageValidation = validatePreviewPageInput(state.previewPageInput, state.pageCount)
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedTextField(
                                        value = state.previewPageInput,
                                        onValueChange = onPreviewPageInputChange,
                                        enabled = !state.busy,
                                        label = { Text("Conferir página") },
                                        singleLine = true,
                                        isError = pageValidation.isError,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        colors = bookconverterTextFieldColors(),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f),
                                    )
                                    AdaptiveOutlinedButton(
                                        onClick = onInspectPage,
                                        enabled = !state.busy && pageValidation.validPageNumber != null,
                                        minHeight = 56.dp,
                                    ) { Text("Ler") }
                                }
                                pageValidation.supportingText?.let { hint ->
                                    Text(
                                        text = hint,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (pageValidation.isError) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            BookconverterTheme.colors.textSecondary
                                        },
                                        modifier = Modifier.padding(start = 16.dp),
                                    )
                                }
                            }
                            PrimaryButton(
                                onClick = onAnalyzeDocument,
                                enabled = !state.busy && state.pageCount > 0,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 52.dp,
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Analisar páginas", textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
                if (state.incompletePages.isNotEmpty()) {
                    item {
                        val incompleteSummary = remember(state.incompletePages) {
                            summarizeIncompletePages(state.incompletePages)
                        }
                        var expandIncompletePages by rememberSaveable(state.incompletePages) {
                            mutableStateOf(false)
                        }
                        val displayedRanges = if (expandIncompletePages) {
                            incompleteSummary.fullText
                        } else {
                            incompleteSummary.collapsedText
                        }
                        Text(
                            text = "Páginas sem texto (${state.incompletePages.size}): $displayedRanges",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (incompleteSummary.isTruncated) {
                            TextButton(
                                onClick = { expandIncompletePages = !expandIncompletePages },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                                    .semantics {
                                        contentDescription = if (expandIncompletePages) {
                                            "Recolher lista de páginas sem texto"
                                        } else {
                                            "Mostrar todas as páginas sem texto"
                                        }
                                        stateDescription = if (expandIncompletePages) "Expandido" else "Recolhido"
                                    },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = BookconverterTheme.colors.accentText,
                                ),
                            ) {
                                Text(
                                    if (expandIncompletePages) {
                                        "Mostrar menos"
                                    } else {
                                        "Mostrar todas (+${incompleteSummary.hiddenRangeCount})"
                                    },
                                )
                            }
                        }
                        AdaptiveCheckboxRow(
                            checked = state.allowIncomplete,
                            onCheckedChange = onIncompleteAllowedChange,
                            enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Continuar com marcadores para as páginas sem texto")
                        }
                        Text(
                            "O EPUB marcará essas páginas como sem texto. Nenhuma imagem será tratada como texto.",
                            style = MaterialTheme.typography.bodySmall,
                            color = BookconverterTheme.colors.textSecondary,
                        )
                    }
                }
                if (state.scannedPdfDetected) {
                    item {
                        val guidanceText = if (state.incompletePages.isNotEmpty()) {
                            "Este arquivo contém páginas sem texto selecionável. Continue no fluxo de PDF escaneado para transcrever as páginas com revisão e gerar um PDF editável. O arquivo já selecionado será carregado automaticamente."
                        } else {
                            "Este arquivo não possui texto selecionável. Continue no fluxo de PDF escaneado para transcrever as páginas com revisão e gerar um PDF editável. O arquivo já selecionado será carregado automaticamente."
                        }
                        M3Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = BookconverterTheme.colors.surface,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    "PDF escaneado detectado",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = BookconverterTheme.colors.textPrimary,
                                )
                                Text(
                                    guidanceText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = BookconverterTheme.colors.textSecondary,
                                )
                                PrimaryButton(
                                    onClick = { onOpenScannedPdf(state.sourceUri) },
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                    minHeight = 52.dp,
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text("Continuar no fluxo de PDF escaneado", textAlign = TextAlign.Center)
                                }
                                Text(
                                    "Nenhuma página é enviada sem sua confirmação na próxima tela.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = BookconverterTheme.colors.textSecondary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
                if (state.analysisComplete && state.outputFile == null && (state.incompletePages.isEmpty() || state.allowIncomplete)) {
                    item {
                        PrimaryButton(
                            onClick = onConvert,
                            enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth(),
                            minHeight = 52.dp,
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("Gerar EPUB", textAlign = TextAlign.Center)
                        }
                    }
                }
                state.outputFile?.let { file ->
                    item {
                        val exportFileName = remember(state.title) {
                            PdfConversionViewModel.suggestedEpubFileName(state.title)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            EditorialStatusPill(
                                label = "EPUB validado: $exportFileName",
                                tone = EditorialTone.Positive,
                                icon = EditorialIcons.CheckCircle,
                            )
                            PrimaryButton(
                                onClick = onAddToLibrary,
                                enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 52.dp,
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Adicionar à biblioteca", textAlign = TextAlign.Center)
                            }
                            AdaptiveOutlinedButton(
                                onClick = { onSaveEpub(exportFileName) },
                                enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 52.dp,
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Salvar EPUB…", textAlign = TextAlign.Center)
                            }
                            AdaptiveOutlinedButton(
                                onClick = { onShareEpub(file) },
                                enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 52.dp,
                                shape = RoundedCornerShape(14.dp),
                            ) { Text("Compartilhar EPUB", textAlign = TextAlign.Center) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfPagePreviewCard(
    page: PdfPagePreview,
    resetKey: String?,
) {
    var expanded by rememberSaveable(resetKey, page.pageNumber) { mutableStateOf(false) }
    var canExpand by remember(resetKey, page.pageNumber, page.text) { mutableStateOf(false) }
    val previewText = page.text.ifBlank { "Sem texto extraível nesta página." }

    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pdf_preview_card_${page.pageNumber}"),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Página ${page.pageNumber}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = BookconverterTheme.colors.textPrimary,
            )
            Text(
                text = previewText,
                style = MaterialTheme.typography.bodyMedium,
                color = BookconverterTheme.colors.textSecondary,
                maxLines = if (expanded) Int.MAX_VALUE else PREVIEW_COLLAPSED_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { layoutResult ->
                    if (!expanded) {
                        canExpand = layoutResult.hasVisualOverflow
                    }
                },
            )
            if (canExpand || expanded) {
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier
                        .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                        .semantics {
                            contentDescription = if (expanded) {
                                "Recolher prévia da página ${page.pageNumber}"
                            } else {
                                "Expandir prévia da página ${page.pageNumber}"
                            }
                            stateDescription = if (expanded) "Expandido" else "Recolhido"
                        },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = BookconverterTheme.colors.accentText,
                    ),
                ) {
                    Text(if (expanded) "Mostrar menos" else "Mostrar mais")
                }
            }
        }
    }
}

@Composable
private fun PdfConversionFeedbackBanner(
    feedback: PdfConversionFeedback,
    onDismiss: () -> Unit,
) {
    val containerColor = when (feedback) {
        is PdfConversionFeedback.Error -> MaterialTheme.colorScheme.errorContainer
        is PdfConversionFeedback.Success -> BookconverterTheme.colors.positiveSoft
        is PdfConversionFeedback.Info -> BookconverterTheme.colors.accentSoft
    }
    val contentColor = when (feedback) {
        is PdfConversionFeedback.Error -> MaterialTheme.colorScheme.onErrorContainer
        is PdfConversionFeedback.Success -> BookconverterTheme.colors.positive
        is PdfConversionFeedback.Info -> BookconverterTheme.colors.accentText
    }
    val borderColor = when (feedback) {
        is PdfConversionFeedback.Error -> MaterialTheme.colorScheme.error
        is PdfConversionFeedback.Success -> BookconverterTheme.colors.positive
        is PdfConversionFeedback.Info -> BookconverterTheme.colors.accent
    }
    val dismissDescription = when (feedback) {
        is PdfConversionFeedback.Error -> "Fechar mensagem de erro"
        is PdfConversionFeedback.Success -> "Fechar mensagem de sucesso"
        is PdfConversionFeedback.Info -> "Fechar aviso informativo"
    }
    val prefixLabel = when (feedback) {
        is PdfConversionFeedback.Error -> "Erro"
        is PdfConversionFeedback.Success -> "Concluído"
        is PdfConversionFeedback.Info -> "Aviso"
    }

    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = prefixLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = contentColor,
                )
                Text(
                    text = feedback.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor,
                )
            }
            Box(
                modifier = Modifier
                    .size(AdaptiveControlsDefaults.MinTouchTargetHeight)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Fechar",
                        onClick = onDismiss,
                    )
                    .semantics { contentDescription = dismissDescription },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "✕",
                    color = contentColor,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

internal fun formatUnsupportedApiMessage(
    release: String = Build.VERSION.RELEASE,
    sdkInt: Int = Build.VERSION.SDK_INT,
): String {
    val androidVersion = release.trim().takeIf { it.isNotEmpty() }?.let { "Android $it / " }.orEmpty()
    return "Indisponível neste aparelho (${androidVersion}API $sdkInt). A extração local de texto de PDF requer Android 15 (API 35) ou superior; o restante do app continua funcionando normalmente."
}
