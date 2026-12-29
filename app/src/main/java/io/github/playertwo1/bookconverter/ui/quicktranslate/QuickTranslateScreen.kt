package io.github.playertwo1.bookconverter.ui.quicktranslate

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.data.label
import io.github.playertwo1.bookconverter.data.privacyUrl
import io.github.playertwo1.bookconverter.data.shortLabel
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveDropdownSelectorRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSelectableDropdownMenuItem
import io.github.playertwo1.bookconverter.ui.components.AdaptiveTwoColumnRow
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DestructiveConfirmDialog
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import kotlinx.coroutines.launch
import androidx.compose.material3.Surface as M3Surface

@Composable
fun QuickTranslateScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenProviders: () -> Unit = {},
    viewModel: QuickTranslateViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val uriHandler = LocalUriHandler.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshSettings()
        onPauseOrDispose { }
    }

    val txtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ExportFormat.TXT.mimeType),
    ) { uri ->
        uri?.let { viewModel.exportToUri(it, ExportFormat.TXT) }
    }

    val docLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ExportFormat.DOC.mimeType),
    ) { uri ->
        uri?.let { viewModel.exportToUri(it, ExportFormat.DOC) }
    }

    val pdfLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ExportFormat.PDF.mimeType),
    ) { uri ->
        uri?.let { viewModel.exportToUri(it, ExportFormat.PDF) }
    }

    val mdLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ExportFormat.MD.mimeType),
    ) { uri ->
        uri?.let { viewModel.exportToUri(it, ExportFormat.MD) }
    }

    QuickTranslateContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onOpenProviders = onOpenProviders,
        onTitleChange = viewModel::setTitle,
        onSourceTextChange = viewModel::setSourceText,
        onClearSourceText = viewModel::clearSourceText,
        onTranslatedTextChange = viewModel::setTranslatedText,
        onSelectProvider = viewModel::selectProvider,
        onSelectModel = viewModel::selectModel,
        onRetryModels = viewModel::retryModels,
        onSelectSeries = viewModel::selectSeries,
        onTranslate = viewModel::translate,
        onCancelTranslation = viewModel::cancelTranslation,
        onClearError = viewModel::clearError,
        onClearStatus = viewModel::clearStatus,
        onAcceptConsent = viewModel::acceptConsent,
        onDismissConsent = viewModel::dismissConsent,
        onCancelAllActiveWork = viewModel::cancelAllActiveWork,
        onExportFormat = { format ->
            val fileName = suggestedFileName(state.title, format)
            when (format) {
                ExportFormat.TXT -> txtLauncher.launch(fileName)
                ExportFormat.DOC -> docLauncher.launch(fileName)
                ExportFormat.PDF -> pdfLauncher.launch(fileName)
                ExportFormat.MD -> mdLauncher.launch(fileName)
            }
        },
        onUploadToDrive = viewModel::uploadToDrive,
        onPasteClick = {
            coroutineScope.launch {
                val clipData = clipboard.getClipEntry()?.clipData
                val text = if (clipData != null && clipData.itemCount > 0) {
                    clipData.getItemAt(0)?.text?.toString().orEmpty()
                } else {
                    ""
                }
                if (text.isNotBlank()) {
                    viewModel.setSourceText(text)
                } else {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar("Área de transferência vazia ou sem texto.")
                }
            }
        },
        onCopyClick = {
            val textToCopy = state.translatedText
            viewModel.markTranslationSaved()
            coroutineScope.launch {
                clipboard.setClipEntry(
                    ClipEntry(ClipData.newPlainText("plain text", textToCopy)),
                )
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar("Tradução copiada")
            }
        },
        onOpenPrivacyUrl = { url -> uriHandler.openUri(url) },
        modifier = modifier,
    )
}

@Composable
internal fun QuickTranslateContent(
    state: QuickTranslateUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onOpenProviders: () -> Unit,
    onTitleChange: (String) -> Unit,
    onSourceTextChange: (String) -> Unit,
    onClearSourceText: () -> Unit,
    onTranslatedTextChange: (String) -> Unit,
    onSelectProvider: (Provider) -> Unit,
    onSelectModel: (String) -> Unit,
    onRetryModels: () -> Unit,
    onSelectSeries: (Long?) -> Unit,
    onTranslate: () -> Unit,
    onCancelTranslation: () -> Unit,
    onClearError: () -> Unit,
    onClearStatus: () -> Unit,
    onAcceptConsent: () -> Unit,
    onDismissConsent: () -> Unit,
    onCancelAllActiveWork: () -> Unit,
    onExportFormat: (ExportFormat) -> Unit,
    onUploadToDrive: (ExportFormat) -> Unit,
    onPasteClick: () -> Unit,
    onCopyClick: () -> Unit,
    onOpenPrivacyUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showExitConfirm by remember { mutableStateOf(false) }
    val requestExit = {
        if (state.shouldConfirmExit) {
            showExitConfirm = true
        } else {
            onBack()
        }
    }

    BackHandler(onBack = requestExit)

    AdaptiveInsetContainer(modifier = modifier) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                QuickTranslateFeedbackHeader(
                    errorMessage = state.errorMessage,
                    statusMessage = state.statusMessage,
                    onBack = requestExit,
                    onClearError = onClearError,
                    onClearStatus = onClearStatus,
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp),
                ) {
                    // Título (opcional)
                    OutlinedTextField(
                        value = state.title,
                        onValueChange = onTitleChange,
                        enabled = state.canEditOutput,
                        label = { Text("Título (opcional)") },
                        placeholder = { Text("Ex.: Capítulo 1 ou Artigo") },
                        singleLine = true,
                        colors = bookconverterTextFieldColors(placeholderColor = BookconverterTheme.colors.textTertiary),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // Texto original
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Texto original",
                            color = BookconverterTheme.colors.textSecondary,
                            style = BookconverterTheme.typography.sectionHeading,
                        )
                        Row {
                            TextButton(
                                onClick = onPasteClick,
                                enabled = state.canEditSourceInputs,
                                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            ) {
                                Text(
                                    "Colar",
                                    color = if (state.canEditSourceInputs) {
                                        BookconverterTheme.colors.accentText
                                    } else {
                                        BookconverterTheme.colors.textTertiary
                                    },
                                    fontSize = 13.sp,
                                )
                            }
                            if (state.sourceText.isNotEmpty()) {
                                TextButton(
                                    onClick = onClearSourceText,
                                    enabled = state.canEditSourceInputs,
                                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                                ) {
                                    Text("Limpar", color = BookconverterTheme.colors.textTertiary, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = state.sourceText,
                        onValueChange = onSourceTextChange,
                        enabled = state.canEditSourceInputs,
                        placeholder = { Text("Cole ou digite aqui o texto em inglês…") },
                        minLines = 5,
                        maxLines = 12,
                        colors = bookconverterTextFieldColors(placeholderColor = BookconverterTheme.colors.textTertiary),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (state.sourceText.isNotEmpty()) {
                        Text(
                            "${state.sourceText.length} caracteres",
                            color = BookconverterTheme.colors.textTertiary,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                        )
                    }

                    // Seletor de Provedor, Modelo e Série
                    Spacer(Modifier.height(BookconverterTheme.spacing.md))
                    M3Surface(
                        shape = RoundedCornerShape(BookconverterTheme.radii.card),
                        color = BookconverterTheme.colors.surface,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(BookconverterTheme.spacing.md)) {
                            var providerMenuExpanded by remember { mutableStateOf(false) }
                            val canSelectProvider = state.canEditSourceInputs && state.availableProviders.isNotEmpty()
                            val providerExpanded = providerMenuExpanded && canSelectProvider

                            Box {
                                AdaptiveDropdownSelectorRow(
                                    label = "Provedor ativo",
                                    expanded = providerExpanded,
                                    enabled = canSelectProvider,
                                    showActionCue = state.availableProviders.isNotEmpty(),
                                    onClickLabel = "Selecionar provedor",
                                    onClick = { providerMenuExpanded = true },
                                ) {
                                    Text(
                                        text = state.selectedProvider?.shortLabel
                                            ?: state.providerLabel.ifBlank { "Nenhum provedor" },
                                        color = if (state.hasCredentials) {
                                            if (state.isTranslating) BookconverterTheme.colors.textTertiary else BookconverterTheme.colors.textPrimary
                                        } else {
                                            BookconverterTheme.colors.danger
                                        },
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                DropdownMenu(
                                    expanded = providerExpanded,
                                    onDismissRequest = { providerMenuExpanded = false },
                                    modifier = Modifier.background(BookconverterTheme.colors.surface),
                                ) {
                                    state.availableProviders.forEach { provider ->
                                        AdaptiveSelectableDropdownMenuItem(
                                            label = provider.label,
                                            selected = provider == state.selectedProvider,
                                            onClick = {
                                                onSelectProvider(provider)
                                                providerMenuExpanded = false
                                            },
                                        )
                                    }
                                }
                            }

                            if (state.hasCredentials) {
                                Spacer(Modifier.height(8.dp))

                                var modelMenuExpanded by remember { mutableStateOf(false) }
                                val canSelectModel = state.canEditSourceInputs && !state.isLoadingModels && state.availableModels.isNotEmpty()
                                val modelExpanded = modelMenuExpanded && canSelectModel

                                Box {
                                    AdaptiveDropdownSelectorRow(
                                        label = "Modelo",
                                        expanded = modelExpanded,
                                        enabled = canSelectModel,
                                        showActionCue = state.availableModels.isNotEmpty(),
                                        onClickLabel = "Selecionar modelo",
                                        onClick = { modelMenuExpanded = true },
                                    ) {
                                        if (state.isLoadingModels) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    color = BookconverterTheme.colors.accent,
                                                    strokeWidth = 2.dp,
                                                )
                                                Text(
                                                    text = "Carregando modelos…",
                                                    color = BookconverterTheme.colors.textSecondary,
                                                    fontSize = 14.sp,
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = state.selectedModel ?: "Padrão do provedor",
                                                color = if (state.isTranslating) {
                                                    BookconverterTheme.colors.textTertiary
                                                } else {
                                                    BookconverterTheme.colors.textPrimary
                                                },
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }

                                    DropdownMenu(
                                        expanded = modelExpanded,
                                        onDismissRequest = { modelMenuExpanded = false },
                                        modifier = Modifier.background(BookconverterTheme.colors.surface),
                                    ) {
                                        state.availableModels.forEach { modelId ->
                                            AdaptiveSelectableDropdownMenuItem(
                                                label = modelId,
                                                selected = modelId == state.selectedModel,
                                                onClick = {
                                                    onSelectModel(modelId)
                                                    modelMenuExpanded = false
                                                },
                                            )
                                        }
                                    }
                                }

                                state.modelsError?.let { modelsError ->
                                    if (!state.isLoadingModels) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 4.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = modelsError,
                                                color = BookconverterTheme.colors.danger,
                                                fontSize = 12.sp,
                                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                                            )
                                            TextButton(
                                                onClick = onRetryModels,
                                                enabled = !state.isTranslating,
                                                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                                            ) {
                                                Text(
                                                    "Tentar novamente",
                                                    color = if (!state.isTranslating) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textTertiary,
                                                    fontSize = 13.sp,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(
                                    onClick = onOpenProviders,
                                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                                ) {
                                    Text(
                                        "Configurar provedores",
                                        color = BookconverterTheme.colors.accentText,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }

                            Spacer(Modifier.height(4.dp))

                            var seriesMenuExpanded by remember { mutableStateOf(false) }
                            val selectedSeries = state.seriesList.find { it.id == state.selectedSeriesId }
                            val canSelectSeries = state.canEditSourceInputs
                            val seriesExpanded = seriesMenuExpanded && canSelectSeries

                            Box {
                                AdaptiveDropdownSelectorRow(
                                    label = "Série (glossário/estilo)",
                                    expanded = seriesExpanded,
                                    enabled = canSelectSeries,
                                    onClickLabel = "Selecionar série",
                                    onClick = { seriesMenuExpanded = true },
                                ) {
                                    Text(
                                        text = selectedSeries?.name ?: "Nenhuma série selecionada",
                                        color = when {
                                            !canSelectSeries -> BookconverterTheme.colors.textTertiary
                                            selectedSeries != null -> BookconverterTheme.colors.accentText
                                            else -> BookconverterTheme.colors.textPrimary
                                        },
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                DropdownMenu(
                                    expanded = seriesExpanded,
                                    onDismissRequest = { seriesMenuExpanded = false },
                                    modifier = Modifier.background(BookconverterTheme.colors.surface),
                                ) {
                                    AdaptiveSelectableDropdownMenuItem(
                                        label = "Nenhuma (sem glossário/estilo)",
                                        selected = state.selectedSeriesId == null,
                                        onClick = {
                                            onSelectSeries(null)
                                            seriesMenuExpanded = false
                                        },
                                    )
                                    state.seriesList.forEach { s ->
                                        val stylePreview = s.styleNotes
                                            .takeIf { it.isNotBlank() }
                                            ?.let { notes -> notes.take(40) + if (notes.length > 40) "…" else "" }
                                        AdaptiveSelectableDropdownMenuItem(
                                            label = s.name,
                                            subtitle = stylePreview,
                                            selected = s.id == state.selectedSeriesId,
                                            onClick = {
                                                onSelectSeries(s.id)
                                                seriesMenuExpanded = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Botão Traduzir
                    Spacer(Modifier.height(20.dp))
                    PrimaryButton(
                        onClick = onTranslate,
                        enabled = !state.isTranslating && state.hasCredentials && state.sourceText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 48.dp,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        if (state.isTranslating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = BookconverterTheme.colors.textTertiary,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                state.progressText ?: "Traduzindo…",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                        } else {
                            Text(
                                "Traduzir",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    if (state.isTranslating) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onCancelTranslation,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = BookconverterTheme.colors.surface,
                                contentColor = BookconverterTheme.colors.textPrimary,
                            ),
                        ) {
                            Text(
                                "Cancelar",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    if (!state.hasCredentials) {
                        Spacer(Modifier.height(12.dp))
                        M3Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "Abrir Provedores de IA",
                                    onClick = onOpenProviders,
                                ),
                            color = BookconverterTheme.colors.surface,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.danger.copy(alpha = 0.4f)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 64.dp)
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Nenhuma chave salva",
                                        color = BookconverterTheme.colors.textPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "Adicione uma chave em Provedores de IA",
                                        color = BookconverterTheme.colors.textSecondary,
                                        fontSize = 13.sp,
                                    )
                                }
                                Text(
                                    "›",
                                    color = BookconverterTheme.colors.textSecondary,
                                    fontSize = 17.sp,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                    }

                    // Seção Tradução (quando houver tradução)
                    if (state.translatedText.isNotEmpty()) {
                        Spacer(Modifier.height(24.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Tradução (pt-BR)",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            TextButton(
                                onClick = onCopyClick,
                                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            ) {
                                Text("Copiar", color = BookconverterTheme.colors.accentText, fontSize = 13.sp)
                            }
                        }

                        Spacer(Modifier.height(4.dp))
                        OutlinedTextField(
                            value = state.translatedText,
                            onValueChange = onTranslatedTextChange,
                            enabled = state.canEditOutput,
                            minLines = 5,
                            maxLines = 15,
                            colors = bookconverterTextFieldColors(placeholderColor = BookconverterTheme.colors.textTertiary),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        state.tokensSummary?.let { summary ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                summary,
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }

                        Spacer(Modifier.height(20.dp))
                        Text(
                            "Exportar tradução",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))

                        val exportControlsEnabled = state.canExport

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AdaptiveTwoColumnRow(
                                spacing = 8.dp,
                                first = { itemModifier ->
                                    ExportButton(
                                        label = ExportFormat.TXT.label,
                                        modifier = itemModifier,
                                        enabled = exportControlsEnabled,
                                        onClick = { onExportFormat(ExportFormat.TXT) },
                                    )
                                },
                                second = { itemModifier ->
                                    ExportButton(
                                        label = ExportFormat.DOC.label,
                                        modifier = itemModifier,
                                        enabled = exportControlsEnabled,
                                        onClick = { onExportFormat(ExportFormat.DOC) },
                                    )
                                },
                            )
                            AdaptiveTwoColumnRow(
                                spacing = 8.dp,
                                first = { itemModifier ->
                                    ExportButton(
                                        label = ExportFormat.PDF.label,
                                        modifier = itemModifier,
                                        enabled = exportControlsEnabled,
                                        onClick = { onExportFormat(ExportFormat.PDF) },
                                    )
                                },
                                second = { itemModifier ->
                                    ExportButton(
                                        label = ExportFormat.MD.label,
                                        modifier = itemModifier,
                                        enabled = exportControlsEnabled,
                                        onClick = { onExportFormat(ExportFormat.MD) },
                                    )
                                },
                            )

                            var driveMenuExpanded by remember { mutableStateOf(false) }
                            val driveExpanded = driveMenuExpanded && exportControlsEnabled

                            Box(modifier = Modifier.fillMaxWidth()) {
                                AdaptiveOutlinedButton(
                                    onClick = { driveMenuExpanded = true },
                                    enabled = exportControlsEnabled,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics {
                                            contentDescription = "Enviar para o Google Drive"
                                            stateDescription = if (driveExpanded) "Expandido" else "Recolhido"
                                        },
                                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = BookconverterTheme.colors.surface,
                                        contentColor = BookconverterTheme.colors.textPrimary,
                                        disabledContainerColor = BookconverterTheme.colors.field,
                                        disabledContentColor = BookconverterTheme.colors.textTertiary,
                                    ),
                                ) {
                                    Text(
                                        "Enviar p/ Drive ▾",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                    )
                                }

                                DropdownMenu(
                                    expanded = driveExpanded,
                                    onDismissRequest = { driveMenuExpanded = false },
                                    modifier = Modifier.background(BookconverterTheme.colors.surface),
                                ) {
                                    ExportFormat.entries.forEach { format ->
                                        DropdownMenuItem(
                                            text = { Text("Enviar ${format.label} ao Drive", color = BookconverterTheme.colors.textPrimary) },
                                            onClick = {
                                                driveMenuExpanded = false
                                                onUploadToDrive(format)
                                            },
                                        )
                                    }
                                }
                            }

                            if (state.isExporting || state.isUploadingToDrive) {
                                Spacer(Modifier.height(6.dp))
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
                                        text = state.exportProgressText ?: if (state.isUploadingToDrive) {
                                            "Enviando ao Drive…"
                                        } else {
                                            "Exportando…"
                                        },
                                        color = BookconverterTheme.colors.textSecondary,
                                        fontSize = 13.sp,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(32.dp))
                    }
                }
            }
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = BookconverterTheme.colors.surface,
                    contentColor = BookconverterTheme.colors.textPrimary,
                )
            }

            val consentProvider = state.selectedProvider
            if (state.askConsent && consentProvider != null) {
                AdaptiveFormDialog(
                    title = "Enviar texto para ${consentProvider.label}?",
                    onDismissRequest = onDismissConsent,
                    confirmButton = {
                        TextButton(
                            onClick = onAcceptConsent,
                            modifier = Modifier.defaultMinSize(
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            ),
                        ) {
                            Text("Enviar", color = BookconverterTheme.colors.accentText)
                        }
                    },
                ) {
                    val consentPrivacyUrl = consentProvider.privacyUrl
                    if (consentPrivacyUrl == null) {
                        Text(
                            "Para traduzir, o app envia o texto colado (${count(state.sourceText.trim().length)} caracteres) " +
                                "ao servidor configurado em ${consentProvider.label}.",
                            fontSize = 13.sp,
                        )
                        Text(
                            "O texto é enviado apenas ao servidor local ou na sua rede local (LAN) configurado em Ajustes. Nenhum provedor de nuvem de terceiros recebe o conteúdo.",
                            fontSize = 13.sp,
                            color = BookconverterTheme.colors.textSecondary,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else {
                        Text(
                            "Para traduzir, o app envia o texto colado (${count(state.sourceText.trim().length)} caracteres) " +
                                "ao provedor ${consentProvider.label} usando a sua " +
                                (if (consentProvider == Provider.CHATGPT) "conta do ChatGPT" else "chave") +
                                ". O provedor processa e pode reter o texto conforme a política dele:",
                            fontSize = 13.sp,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "Abrir política de privacidade",
                                ) { onOpenPrivacyUrl(consentPrivacyUrl) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                consentPrivacyUrl,
                                color = BookconverterTheme.colors.accentText,
                                fontSize = 13.sp,
                                textDecoration = TextDecoration.Underline,
                            )
                        }
                        if (consentProvider == Provider.GEMINI) {
                            Text(
                                "No nível gratuito da API Gemini, o Google pode usar o conteúdo para melhorar os produtos.",
                                fontSize = 13.sp,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            }

            if (showExitConfirm) {
                QuickTranslateExitConfirmDialog(
                    state = state,
                    onConfirmExit = {
                        showExitConfirm = false
                        onCancelAllActiveWork()
                        onBack()
                    },
                    onDismiss = { showExitConfirm = false },
                )
            }
        }
    }
}

@Composable
private fun QuickTranslateFeedbackHeader(
    errorMessage: String?,
    statusMessage: String?,
    onBack: () -> Unit,
    onClearError: () -> Unit,
    onClearStatus: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(role = Role.Button, onClickLabel = "Voltar", onClick = onBack)
                    .semantics { contentDescription = "Voltar" },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "‹",
                    fontSize = 28.sp,
                    color = BookconverterTheme.colors.textPrimary,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "Traduzir texto",
                fontSize = 17.sp,
                color = BookconverterTheme.colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
            )
        }

        errorMessage?.let { errorMsg ->
            M3Surface(
                shape = RoundedCornerShape(12.dp),
                color = BookconverterTheme.colors.danger.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, BookconverterTheme.colors.danger.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = errorMsg,
                        color = BookconverterTheme.colors.danger,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onClearError,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = "Fechar mensagem" },
                    ) {
                        Text("✕", color = BookconverterTheme.colors.danger, fontSize = 14.sp)
                    }
                }
            }
        }

        statusMessage?.let { statusMsg ->
            M3Surface(
                shape = RoundedCornerShape(12.dp),
                color = BookconverterTheme.colors.positive.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, BookconverterTheme.colors.positive.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = statusMsg,
                        color = BookconverterTheme.colors.positive,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onClearStatus,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = "Fechar mensagem" },
                    ) {
                        Text("✕", color = BookconverterTheme.colors.positive, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickTranslateExitConfirmDialog(
    state: QuickTranslateUiState,
    onConfirmExit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isBusy = state.isTranslating || state.isExporting || state.isUploadingToDrive
    val title = if (isBusy) {
        "Interromper operação em andamento?"
    } else {
        "Descartar tradução não salva?"
    }
    val message = when {
        state.isTranslating -> "Uma tradução está em andamento. Se sair agora, ela será cancelada."
        state.isExporting || state.isUploadingToDrive ->
            "Uma exportação ou envio está em andamento. Se sair agora, a operação será interrompida."
        else -> "Você tem uma tradução ainda não copiada nem exportada. Se sair agora, o texto traduzido será perdido."
    }
    DestructiveConfirmDialog(
        title = title,
        message = message,
        confirmLabel = "Sair",
        dismissLabel = "Continuar aqui",
        onConfirm = onConfirmExit,
        onDismiss = onDismiss,
    )
}

@Composable
private fun ExportButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    AdaptiveOutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = BookconverterTheme.colors.surface,
            contentColor = BookconverterTheme.colors.textPrimary,
            disabledContainerColor = BookconverterTheme.colors.field,
            disabledContentColor = BookconverterTheme.colors.textTertiary,
        ),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

private fun suggestedFileName(title: String, format: ExportFormat): String = QuickTranslateViewModel.suggestedFileName(title, format)
