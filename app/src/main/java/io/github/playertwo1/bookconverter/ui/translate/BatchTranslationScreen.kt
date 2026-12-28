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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.data.label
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
import io.github.playertwo1.bookconverter.ui.theme.WarningBanner
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import androidx.compose.material3.Surface as M3Surface

@OptIn(ExperimentalLayoutApi::class)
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
        if (!state.starting) {
            vm.enqueueAll(onStarted = onStarted)
        }
    }

    val checkNotificationAndStart = {
        if (!state.starting) {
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
    }

    val onStartClick = {
        if (!state.starting) {
            if (vm.needsConsent()) {
                vm.requestConsent()
            } else {
                checkNotificationAndStart()
            }
        }
    }

    var advancedExpanded by rememberSaveable { mutableStateOf(false) }

    AdaptiveInsetContainer {
        Column(Modifier.fillMaxSize()) {
            // Pinned top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                Text(
                    "Tradução em lote",
                    fontSize = 17.sp,
                    color = BookconverterTheme.colors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            // Scrollable setup body
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
            ) {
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
                    TranslationSectionTitle("Livros na fila (${state.items.size})")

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

                        val controlsEnabled = !state.starting
                        val cardPrimaryTextColor = if (state.starting) {
                            BookconverterTheme.colors.textTertiary
                        } else {
                            BookconverterTheme.colors.textPrimary
                        }

                        TranslationProviderSection(
                            availableProviders = state.available,
                            selectedProvider = state.provider,
                            onSelectProvider = vm::selectProvider,
                            onOpenProviders = onOpenProviders,
                            enabled = controlsEnabled,
                        )

                        val provider = state.provider
                        if (provider != null) {
                            TranslationModelSection(
                                models = state.models,
                                selectedModel = state.model,
                                onRetryModels = vm::retryModels,
                                onOpenModelPicker = { showModelSheet = true },
                                enabled = controlsEnabled,
                                pickerCardModifier = Modifier.padding(top = 8.dp),
                            )
                        }

                        val advancedSummary = buildTranslationAdvancedOptionsSummary(
                            seriesName = state.selectedSeries?.series?.name,
                            hasCustomInstructions = state.customInstructions.isNotBlank(),
                            effort = state.effort,
                            batchMode = state.batchMode,
                            useTranslationCache = state.useTranslationCache,
                            useSlidingWindowContext = state.useSlidingWindowContext,
                            budgetText = state.budget,
                        )

                        CollapsibleTranslationOptionsSection(
                            title = "Opções avançadas",
                            summary = advancedSummary,
                            expanded = advancedExpanded,
                            onToggleExpanded = { advancedExpanded = !advancedExpanded },
                            modifier = Modifier.padding(top = 20.dp),
                        ) {
                            TranslationSeriesSection(
                                selectedSeries = state.selectedSeries,
                                onClick = { showSeriesSheet = true },
                                enabled = controlsEnabled,
                            )

                            CustomInstructionsCard(
                                value = state.customInstructions,
                                onValueChange = vm::setCustomInstructions,
                                modifier = Modifier.padding(top = 12.dp),
                                enabled = controlsEnabled,
                                fieldLabel = "Instruções para todos os livros do lote",
                                helperText = "Aplicado em todos os livros e blocos desta fila.",
                            )

                            if (state.model != null) {
                                TranslationEffortSection(
                                    selectedEffort = state.effort,
                                    rejectedEfforts = state.rejectedEfforts,
                                    onSelectEffort = vm::selectEffort,
                                    enabled = controlsEnabled,
                                )

                                if (state.supportsBatch) {
                                    BatchApiModeCard(
                                        useBatchMode = state.useBatchMode,
                                        supportsBatch = state.supportsBatch,
                                        onUseBatchModeChange = vm::setUseBatchMode,
                                        enabled = controlsEnabled,
                                    )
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

                                TranslationSlidingWindowSection(
                                    enabled = state.useSlidingWindowContext,
                                    paragraphLimit = state.slidingWindowParagraphLimit,
                                    onToggle = vm::setUseSlidingWindowContext,
                                    onSelectParagraphLimit = vm::setSlidingWindowParagraphLimit,
                                    interactive = !state.starting,
                                )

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
                        }

                        Spacer(Modifier.height(20.dp))

                        if (state.askConsent && provider != null) {
                            AdaptiveFormDialog(
                                title = "Enviar texto para ${provider.label}?",
                                onDismissRequest = vm::dismissConsent,
                                confirmButton = {
                                    TextButton(
                                        enabled = !state.starting,
                                        onClick = {
                                            if (!state.starting) {
                                                vm.acceptConsent()
                                                checkNotificationAndStart()
                                            }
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
                                val consentText = if (provider == Provider.LOCAL) {
                                    "O app enviará o texto de $booksPhrase ao servidor configurado em ${provider.label}."
                                } else {
                                    "O app enviará o texto de $booksPhrase ao provedor ${provider.label} usando a sua " +
                                        (if (provider == Provider.CHATGPT) "conta do ChatGPT" else "chave") +
                                        ". O provedor processa e pode reter o texto conforme a política dele:"
                                }
                                Text(
                                    consentText,
                                    fontSize = 13.sp,
                                )
                                ProviderPrivacyNotice(provider = provider)
                            }
                        }
                    }
                }
            }

            if (state.loadError == null && !state.loading && state.items.isNotEmpty()) {
                val bookCount = state.items.size
                val ctaLabel = when {
                    state.starting -> "Enfileirando…"
                    bookCount == 1 -> "Enfileirar 1 livro"
                    else -> "Enfileirar $bookCount livros"
                }
                val activeProvider = state.provider
                val activeModel = state.model
                val footerCaption = when {
                    activeProvider != null && activeModel != null ->
                        "${activeProvider.shortLabel} · $activeModel · $bookCount ${if (bookCount == 1) "livro" else "livros"}"
                    activeProvider != null -> "${activeProvider.shortLabel} · selecione um modelo"
                    else -> "Selecione um provedor de IA para enfileirar"
                }
                val hasBlocking = state.batchCeilingConflict || state.enqueueProgress != null || state.startError != null

                TranslationStartFooter(
                    caption = footerCaption,
                    ctaLabel = ctaLabel,
                    ctaEnabled = state.canStart,
                    onCtaClick = onStartClick,
                    blockingContent = if (hasBlocking) {
                        {
                            if (state.batchCeilingConflict) {
                                TranslationSetupCard {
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
                                Row(verticalAlignment = Alignment.CenterVertically) {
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
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }

    val ready = state.models as? Models.Ready
    if (showModelSheet && ready != null && !state.starting) {
        TranslationModelPickerSheet(
            modelIds = ready.ids,
            selectedModel = state.model,
            onSelectModel = vm::selectModel,
            onDismiss = { showModelSheet = false },
        )
    }

    if (showSeriesSheet && !state.starting) {
        TranslationSeriesPickerSheet(
            seriesList = state.seriesList,
            selectedSeriesId = state.selectedSeriesId,
            onSelectSeries = vm::selectSeries,
            onDismiss = { showSeriesSheet = false },
        )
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
