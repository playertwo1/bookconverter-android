package io.github.playertwo1.bookconverter.ui.translate

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.provider.EFFORT_LEVELS
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.data.label
import io.github.playertwo1.bookconverter.data.privacyUrl
import io.github.playertwo1.bookconverter.data.shortLabel
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSwitchRow
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.languageLabel
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif
import io.github.playertwo1.bookconverter.ui.theme.WarningBanner
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import androidx.compose.material3.Surface as M3Surface

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BatchTranslationScreen(
    bookIds: List<Long>,
    onBack: () -> Unit,
    onOpenProviders: () -> Unit,
    onStarted: () -> Unit = {},
    onOpenActivity: () -> Unit = onStarted,
) {
    val app = LocalContext.current.applicationContext as Application
    val storeKey = remember(bookIds) { "batch-translate-${bookIds.joinToString(",")}" }
    val vm: BatchTranslationViewModel = viewModel(key = storeKey) { BatchTranslationViewModel(app, bookIds) }
    val state by vm.state.collectAsStateWithLifecycle()

    LifecycleResumeEffect(Unit) {
        vm.refreshProviders()
        onPauseOrDispose { }
    }

    var showModelSheet by remember { mutableStateOf(false) }
    var showSeriesSheet by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current

    BackHandler {
        if (!state.starting) {
            onBack()
        }
    }

    LaunchedEffect(state.starting) {
        if (state.starting) {
            showModelSheet = false
            showSeriesSheet = false
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        vm.enqueueAll(onStarted = onStarted)
    }

    val checkNotificationAndStart = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.enqueueAll(onStarted = onStarted)
        }
    }

    val onStartClick = {
        if (vm.needsConsent()) {
            vm.requestConsent()
        } else {
            checkNotificationAndStart()
        }
    }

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
                        .clickable(
                            enabled = !state.starting,
                            role = Role.Button,
                            onClickLabel = "Voltar",
                            onClick = onBack,
                        )
                        .semantics { contentDescription = "Voltar" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "‹",
                        fontSize = 28.sp,
                        color = if (state.starting) {
                            BookconverterTheme.colors.textTertiary
                        } else {
                            BookconverterTheme.colors.textPrimary
                        },
                    )
                }
                Text(
                    "Tradução em lote",
                    fontSize = 17.sp,
                    color = BookconverterTheme.colors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (state.loadError != null) {
                M3Surface(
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
                            text = state.loadError.orEmpty(),
                            color = BookconverterTheme.colors.danger,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PrimaryButton(
                                onClick = vm::loadBooks,
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Tentar novamente", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                            AdaptiveOutlinedButton(
                                onClick = onBack,
                                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Voltar", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            } else if (state.loading) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 96.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = BookconverterTheme.colors.accent)
                    Spacer(Modifier.height(12.dp))
                    Text("Carregando livros…", color = BookconverterTheme.colors.textSecondary)
                }
            } else {
                BatchSectionTitle("Livros na fila (${state.items.size})")

                if (state.activeOrQueuedBooks.isNotEmpty()) {
                    val activeCount = state.activeOrQueuedBooks.size
                    val warnText = if (activeCount == 1) {
                        "1 livro selecionado já tem tradução em andamento ou na fila."
                    } else {
                        "$activeCount livros selecionados já têm tradução em andamento ou na fila."
                    }
                    WarningBanner(
                        message = warnText,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                    AdaptiveOutlinedButton(
                        onClick = vm::excludeActiveOrQueuedBooks,
                        enabled = !state.starting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BookconverterTheme.colors.warning),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = BookconverterTheme.colors.warningSoft,
                            contentColor = BookconverterTheme.colors.warning,
                        ),
                    ) {
                        Text(
                            text = if (activeCount == 1) {
                                "Remover livro já em andamento/na fila"
                            } else {
                                "Remover $activeCount livros já em andamento/na fila"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                if (state.items.isEmpty()) {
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
                                "Nenhum livro restante na fila.",
                                color = BookconverterTheme.colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "Volte à biblioteca para selecionar os livros que deseja traduzir.",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 13.sp,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (state.canUndoRemoval) {
                                    AdaptiveOutlinedButton(
                                        onClick = vm::undoLastRemoval,
                                        enabled = !state.starting,
                                        modifier = Modifier.semantics {
                                            contentDescription = "Desfazer última remoção de livros"
                                        },
                                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = BookconverterTheme.colors.accentSoft,
                                            contentColor = BookconverterTheme.colors.accentText,
                                        ),
                                    ) {
                                        Text("Desfazer", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                PrimaryButton(
                                    onClick = onBack,
                                    enabled = !state.starting,
                                    modifier = Modifier.semantics {
                                        contentDescription = "Voltar à biblioteca"
                                    },
                                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Voltar à biblioteca", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                }
                                if (state.partialEnqueueCreatedCount > 0) {
                                    AdaptiveOutlinedButton(
                                        onClick = onOpenActivity,
                                        enabled = !state.starting,
                                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                        shape = RoundedCornerShape(12.dp),
                                    ) {
                                        Text("Ver na Atividade", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.items.forEachIndexed { index, item ->
                            BatchBookOrderCard(
                                index = index,
                                total = state.items.size,
                                item = item,
                                enabled = !state.starting,
                                onMoveUp = { vm.moveBookUp(item.book.id) },
                                onMoveDown = { vm.moveBookDown(item.book.id) },
                                onRemove = { vm.removeBook(item.book.id) },
                            )
                        }
                    }

                    BatchQueueScopeCard(
                        summary = state.scopeSummary,
                        modifier = Modifier.padding(top = 16.dp),
                    )

                    BatchSectionTitle("Série e Glossário")
                    val selectedSeriesSummary = state.selectedSeries
                    val cardPrimaryTextColor = if (state.starting) {
                        BookconverterTheme.colors.textTertiary
                    } else {
                        BookconverterTheme.colors.textPrimary
                    }
                    val cardSecondaryTextColor = if (state.starting) {
                        BookconverterTheme.colors.textTertiary
                    } else {
                        BookconverterTheme.colors.textSecondary
                    }
                    BatchCard(
                        onClick = if (!state.starting) {
                            { showSeriesSheet = true }
                        } else {
                            null
                        },
                    ) {
                        Column(Modifier.weight(1f)) {
                            if (selectedSeriesSummary != null) {
                                Text(
                                    selectedSeriesSummary.series.name,
                                    color = cardPrimaryTextColor,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                val termText = "${count(selectedSeriesSummary.termCount)} ${if (selectedSeriesSummary.termCount == 1) "termo" else "termos"}"
                                val versionText = "v${selectedSeriesSummary.series.glossaryVersion}"
                                val styleText = if (selectedSeriesSummary.series.styleNotes.isNotBlank()) " · com estilo" else ""
                                Text(
                                    "$termText · Glossário $versionText$styleText",
                                    color = cardSecondaryTextColor,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            } else {
                                Text(
                                    "Sem série",
                                    color = cardPrimaryTextColor,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "Nenhum termo de glossário ou estilo aplicado",
                                    color = cardSecondaryTextColor,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                        Text("›", color = cardSecondaryTextColor, fontSize = 17.sp)
                    }

                    CustomInstructionsCard(
                        value = state.customInstructions,
                        onValueChange = vm::setCustomInstructions,
                        modifier = Modifier.padding(top = 12.dp),
                        enabled = !state.starting,
                        fieldLabel = "Instruções para todos os livros do lote",
                        helperText = "Aplicado em todos os livros e blocos desta fila.",
                    )

                    BatchSectionTitle("Provedor de IA")
                    if (state.available.isEmpty()) {
                        BatchCard(onClick = if (!state.starting) onOpenProviders else null) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Nenhuma chave salva",
                                    color = cardPrimaryTextColor,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "Adicione uma chave em Provedores de IA",
                                    color = cardSecondaryTextColor,
                                    fontSize = 13.sp,
                                )
                            }
                            Text("›", color = cardSecondaryTextColor, fontSize = 17.sp)
                        }
                    } else {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            state.available.forEach { p ->
                                BatchChip(
                                    label = p.shortLabel,
                                    selected = state.provider == p,
                                    enabled = !state.starting,
                                    unavailable = false,
                                    onClick = { vm.selectProvider(p) },
                                )
                            }
                        }
                        TextButton(
                            onClick = onOpenProviders,
                            enabled = !state.starting,
                            modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                        ) {
                            Text("Configurar provedores", color = cardSecondaryTextColor, fontSize = 13.sp)
                        }
                    }

                    val provider = state.provider
                    if (provider != null) {
                        Text(
                            "Modelo",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 15.sp,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                        when (val m = state.models) {
                            Models.Idle, Models.Loading -> Row(
                                Modifier.padding(top = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(Modifier.size(20.dp), color = BookconverterTheme.colors.accent, strokeWidth = 2.dp)
                                Spacer(Modifier.width(12.dp))
                                Text("Carregando modelos…", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                            }
                            is Models.Failed -> {
                                Text(m.message, color = BookconverterTheme.colors.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                                TextButton(
                                    onClick = vm::retryModels,
                                    enabled = !state.starting,
                                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                                ) {
                                    Text("Tentar de novo", color = BookconverterTheme.colors.accentText, fontSize = 13.sp)
                                }
                            }
                            is Models.Ready -> if (m.ids.isEmpty()) {
                                Text(
                                    "Nenhum modelo de texto disponível para esta chave.",
                                    color = BookconverterTheme.colors.textSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            } else {
                                BatchCard(
                                    modifier = Modifier.padding(top = 8.dp),
                                    onClick = if (!state.starting) {
                                        { showModelSheet = true }
                                    } else {
                                        null
                                    },
                                ) {
                                    Text(
                                        state.model ?: "Selecionar modelo compatível",
                                        color = cardPrimaryTextColor,
                                        fontSize = 17.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text("›", color = cardSecondaryTextColor, fontSize = 17.sp)
                                }
                            }
                        }
                    }

                    if (state.model != null) {
                        Text(
                            "Esforço de tradução",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 15.sp,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                        val efforts: List<String?> = listOf(null) + EFFORT_LEVELS
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            efforts.forEach { e ->
                                val isUnavailable = e != null && e in state.rejectedEfforts
                                BatchChip(
                                    label = batchEffortLabel(e),
                                    selected = state.effort == e,
                                    enabled = !state.starting && !isUnavailable,
                                    unavailable = isUnavailable,
                                    onClick = { vm.selectEffort(e) },
                                )
                            }
                        }

                        M3Surface(
                            modifier = Modifier
                                .padding(top = 16.dp)
                                .fillMaxWidth(),
                            color = BookconverterTheme.colors.surface,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        ) {
                            AdaptiveSwitchRow(
                                checked = state.useBatchMode && state.supportsBatch,
                                onCheckedChange = vm::setUseBatchMode,
                                enabled = !state.starting && state.supportsBatch,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 64.dp)
                                    .clip(RoundedCornerShape(16.dp)),
                                contentPadding = PaddingValues(16.dp),
                                spacing = 12.dp,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Modo econômico (Batch API)",
                                        color = if (state.supportsBatch && !state.starting) {
                                            BookconverterTheme.colors.textPrimary
                                        } else {
                                            BookconverterTheme.colors.textSecondary
                                        },
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "Custo menor em lote assíncrono (até 24h). Disponível apenas com chave API (OpenAI, Anthropic, Gemini).",
                                        color = BookconverterTheme.colors.textSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        }

                        M3Surface(
                            modifier = Modifier
                                .padding(top = 12.dp)
                                .fillMaxWidth(),
                            color = BookconverterTheme.colors.surface,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        ) {
                            AdaptiveSwitchRow(
                                checked = state.useTranslationCache,
                                onCheckedChange = vm::setUseTranslationCache,
                                enabled = !state.starting,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 64.dp)
                                    .clip(RoundedCornerShape(16.dp)),
                                contentPadding = PaddingValues(16.dp),
                                spacing = 12.dp,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Reaproveitar cache local",
                                        color = cardPrimaryTextColor,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "Pula blocos já traduzidos com o mesmo modelo, glossário e instruções em cada livro.",
                                        color = BookconverterTheme.colors.textSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = state.budget,
                            onValueChange = vm::setBudget,
                            enabled = !state.starting && !state.batchMode,
                            label = { Text("Teto de tokens por livro (opcional)") },
                            supportingText = {
                                Text(
                                    if (state.batchMode) {
                                        "O modo econômico (Batch API) ignora o teto por livro. Seu valor permanece salvo se você voltar ao modo normal."
                                    } else {
                                        "Aplicado individualmente a cada livro da fila."
                                    },
                                )
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            colors = bookconverterTextFieldColors(),
                            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                        )
                    }

                    if (state.batchCeilingConflict) {
                        BatchCard(Modifier.padding(top = 12.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "O modo econômico (Batch) envia todos os blocos de uma vez e não consegue parar no teto de ${count(state.budget.toLong())} tokens por livro.",
                                    color = BookconverterTheme.colors.textPrimary,
                                    fontSize = 13.sp,
                                )
                                FlowRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    AdaptiveOutlinedButton(
                                        onClick = { vm.setUseBatchMode(false) },
                                        enabled = !state.starting,
                                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                    ) { Text("Modo normal com teto", fontSize = 13.sp) }
                                    AdaptiveOutlinedButton(
                                        onClick = vm::confirmBatchWithoutCeiling,
                                        enabled = !state.starting,
                                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                    ) { Text("Batch sem teto", fontSize = 13.sp) }
                                }
                            }
                        }
                    }

                    state.enqueueProgress?.let { progress ->
                        Row(
                            modifier = Modifier.padding(top = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = BookconverterTheme.colors.accent,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = "Preparando ${progress.currentIndex} de ${progress.total}: ${progress.currentTitle}",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 13.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (state.startError != null) {
                        BatchEnqueueErrorCard(
                            errorMessage = state.startError.orEmpty(),
                            createdCount = state.partialEnqueueCreatedCount,
                            canRetry = state.canStart,
                            onOpenActivity = onOpenActivity,
                            onRetry = onStartClick,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }

                    Spacer(Modifier.height(16.dp))
                    val bookCount = state.items.size
                    val ctaLabel = when {
                        state.starting -> "Enfileirando…"
                        bookCount == 1 -> "Enfileirar 1 livro"
                        else -> "Enfileirar $bookCount livros"
                    }
                    PrimaryButton(
                        onClick = onStartClick,
                        enabled = state.canStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(ctaLabel, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(24.dp))

                    if (state.askConsent && provider != null) {
                        AdaptiveFormDialog(
                            title = "Enviar texto para ${provider.label}?",
                            onDismissRequest = vm::dismissConsent,
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        vm.acceptConsent()
                                        checkNotificationAndStart()
                                    },
                                    modifier = Modifier.defaultMinSize(
                                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                    ),
                                ) {
                                    Text("Concordar e enfileirar", color = BookconverterTheme.colors.accentText)
                                }
                            },
                        ) {
                            val booksPhrase = if (state.items.size == 1) {
                                "o livro selecionado"
                            } else {
                                "os ${state.items.size} livros selecionados"
                            }
                            Text(
                                "O app enviará o texto de $booksPhrase ao provedor ${provider.label} usando a sua " +
                                    (if (provider == Provider.CHATGPT) "conta do ChatGPT" else "chave") +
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
                                    ) { uriHandler.openUri(provider.privacyUrl) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    provider.privacyUrl,
                                    color = BookconverterTheme.colors.accentText,
                                    fontSize = 13.sp,
                                    textDecoration = TextDecoration.Underline,
                                )
                            }
                            if (provider == Provider.GEMINI) {
                                Text(
                                    "No nível gratuito da API Gemini, o Google pode usar o conteúdo para melhorar os produtos.",
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val ready = state.models as? Models.Ready
    if (showModelSheet && ready != null && !state.starting) {
        ModalBottomSheet(onDismissRequest = { showModelSheet = false }, containerColor = BookconverterTheme.colors.surface) {
            LazyColumn(modifier = Modifier.selectableGroup()) {
                items(ready.ids) { id ->
                    val selected = id == state.model
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = {
                                    vm.selectModel(id)
                                    showModelSheet = false
                                },
                            )
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            id,
                            color = if (selected) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Text(
                                "✓",
                                color = BookconverterTheme.colors.accentText,
                                fontSize = 17.sp,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSeriesSheet && !state.starting) {
        ModalBottomSheet(onDismissRequest = { showSeriesSheet = false }, containerColor = BookconverterTheme.colors.surface) {
            LazyColumn(Modifier.selectableGroup().padding(bottom = 24.dp)) {
                item {
                    val isNoneSelected = state.selectedSeriesId == null
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .selectable(
                                selected = isNoneSelected,
                                role = Role.RadioButton,
                                onClick = {
                                    vm.selectSeries(null)
                                    showSeriesSheet = false
                                },
                            )
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Sem série",
                                color = if (isNoneSelected) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                                fontSize = 15.sp,
                                fontWeight = if (isNoneSelected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Text(
                                "Tradução sem glossário ou estilo de série",
                                color = BookconverterTheme.colors.textTertiary,
                                fontSize = 12.sp,
                            )
                        }
                        if (isNoneSelected) {
                            Text(
                                "✓",
                                color = BookconverterTheme.colors.accentText,
                                fontSize = 17.sp,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }

                items(state.seriesList) { summary ->
                    val selected = summary.series.id == state.selectedSeriesId
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = {
                                    vm.selectSeries(summary.series.id)
                                    showSeriesSheet = false
                                },
                            )
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                summary.series.name,
                                color = if (selected) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            val termText = "${count(summary.termCount)} ${if (summary.termCount == 1) "termo" else "termos"}"
                            val versionText = "v${summary.series.glossaryVersion}"
                            val subtitle = listOfNotNull(
                                summary.series.author?.takeIf { it.isNotBlank() },
                                termText,
                                "Glossário $versionText",
                            ).joinToString(" · ")
                            Text(
                                subtitle,
                                color = BookconverterTheme.colors.textTertiary,
                                fontSize = 12.sp,
                            )
                        }
                        if (selected) {
                            Text(
                                "✓",
                                color = BookconverterTheme.colors.accentText,
                                fontSize = 17.sp,
                                modifier = Modifier.clearAndSetSemantics {},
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
private fun BatchBookOrderCard(
    index: Int,
    total: Int,
    item: BatchBookItem,
    enabled: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val book = item.book
    val details = listOfNotNull(book.author, book.format, sizeLabel(book.sizeBytes), languageLabel(book.language))
        .joinToString(" · ")
    val borderColor = if (item.hasActiveOrQueuedJob) {
        BookconverterTheme.colors.warning.copy(alpha = 0.6f)
    } else {
        BookconverterTheme.colors.stroke
    }
    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(BookconverterTheme.colors.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${index + 1}",
                        color = BookconverterTheme.colors.accentText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = book.title,
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (details.isNotBlank()) {
                        Text(
                            text = details,
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    BatchBookScopeLine(scope = item.scope)
                    item.activeJobStatusLabel?.let { statusLabel ->
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(BookconverterTheme.colors.warningSoft)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Já possui tradução: $statusLabel",
                                color = BookconverterTheme.colors.warning,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AdaptiveOutlinedButton(
                    onClick = onMoveUp,
                    enabled = enabled && index > 0,
                    modifier = Modifier.semantics { contentDescription = "Mover ${book.title} para cima" },
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("↑ Subir", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                AdaptiveOutlinedButton(
                    onClick = onMoveDown,
                    enabled = enabled && index < total - 1,
                    modifier = Modifier.semantics { contentDescription = "Mover ${book.title} para baixo" },
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("↓ Descer", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                AdaptiveOutlinedButton(
                    onClick = onRemove,
                    enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = "Remover ${book.title} do lote" },
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.danger.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = BookconverterTheme.colors.dangerSoft,
                        contentColor = BookconverterTheme.colors.danger,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("Remover", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun BatchBookScopeLine(scope: BatchBookScope) {
    val (text, color) = when (scope) {
        BatchBookScope.Pending, BatchBookScope.Scanning ->
            "Analisando blocos e caracteres…" to BookconverterTheme.colors.textTertiary
        is BatchBookScope.Ready -> {
            val blockWord = if (scope.chunkCount == 1) "bloco" else "blocos"
            "${count(scope.chunkCount)} $blockWord · ${count(scope.charCount)} caracteres" to
                BookconverterTheme.colors.textSecondary
        }
        is BatchBookScope.Unavailable ->
            "Escopo indisponível (enfileiramento liberado)" to BookconverterTheme.colors.textTertiary
    }
    Text(
        text = text,
        color = color,
        fontSize = 12.sp,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun BatchQueueScopeCard(
    summary: BatchQueueScopeSummary,
    modifier: Modifier = Modifier,
) {
    val bookWord = if (summary.totalBooks == 1) "livro" else "livros"
    val chunkWord = if (summary.totalChunks == 1) "bloco" else "blocos"
    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Escopo estimado da fila",
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (summary.isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = BookconverterTheme.colors.accent,
                        strokeWidth = 2.dp,
                    )
                }
            }
            if (summary.isScanning) {
                Text(
                    text = "Analisando livros (${summary.completedBooks} de ${summary.totalBooks})…",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
            if (summary.hasEstimate) {
                Text(
                    text = "${count(summary.totalBooks)} $bookWord · ${count(summary.totalChunks)} $chunkWord · ${count(summary.totalChars)} caracteres",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                )
                Text(
                    text = "Estimativa: entre ${count(summary.estimatedTokensLow)} e ${count(summary.estimatedTokensHigh)} tokens",
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Faixa aproximada calculada localmente sem chamadas à API.",
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 12.sp,
                )
            } else if (!summary.isScanning) {
                Text(
                    text = "Não foi possível estimar o escopo dos livros selecionados.",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
            if (summary.unavailableBooks > 0) {
                val unavailWord = if (summary.unavailableBooks == 1) "livro" else "livros"
                Text(
                    text = "Escopo indisponível para ${summary.unavailableBooks} $unavailWord; o enfileiramento continua liberado.",
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchEnqueueErrorCard(
    errorMessage: String,
    createdCount: Int,
    canRetry: Boolean,
    onOpenActivity: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val heading = if (createdCount > 0) {
        val jobWord = if (createdCount == 1) "livro já enfileirado" else "livros já enfileirados"
        "Falha parcial ($createdCount $jobWord)"
    } else {
        "Falha ao enfileirar"
    }
    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.dangerSoft,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = heading,
                color = BookconverterTheme.colors.danger,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = errorMessage,
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 13.sp,
            )
            if (createdCount > 0 || canRetry) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (createdCount > 0) {
                        AdaptiveOutlinedButton(
                            onClick = onOpenActivity,
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = BookconverterTheme.colors.surface,
                                contentColor = BookconverterTheme.colors.accentText,
                            ),
                        ) {
                            Text("Ver na Atividade", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (canRetry) {
                        AdaptiveOutlinedButton(
                            onClick = onRetry,
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.danger),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = BookconverterTheme.colors.surface,
                                contentColor = BookconverterTheme.colors.danger,
                            ),
                        ) {
                            Text(
                                text = if (createdCount > 0) "Tentar restantes" else "Tentar novamente",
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
private fun BatchSectionTitle(text: String) {
    Text(
        text,
        color = BookconverterTheme.colors.textPrimary,
        fontFamily = Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        modifier = Modifier.padding(top = 24.dp, bottom = 12.dp),
    )
}

private fun batchEffortLabel(effort: String?): String = when (effort) {
    null -> "Padrão"
    "low" -> "Rápido"
    "medium" -> "Médio"
    else -> "Alto"
}

@Composable
private fun BatchChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unavailable: Boolean = false,
) {
    val isInteractive = enabled && !unavailable
    Box(
        modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field)
            .selectable(selected = selected, enabled = isInteractive, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                label,
                fontSize = 15.sp,
                color = when {
                    !isInteractive -> BookconverterTheme.colors.textTertiary
                    selected -> BookconverterTheme.colors.textPrimary
                    else -> BookconverterTheme.colors.textSecondary
                },
            )
            if (unavailable) Text("indisponível", fontSize = 11.sp, color = BookconverterTheme.colors.textTertiary)
        }
    }
}

@Composable
private fun BatchCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val base = if (onClick != null) modifier.clip(shape).clickable(role = Role.Button, onClick = onClick) else modifier
    M3Surface(
        modifier = base.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Row(
            Modifier.defaultMinSize(minHeight = 64.dp).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}
