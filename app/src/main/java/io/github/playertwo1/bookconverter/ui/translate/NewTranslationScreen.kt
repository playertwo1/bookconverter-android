package io.github.playertwo1.bookconverter.ui.translate

import android.app.Application
import android.text.Html
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.metadata.parseNamedItems
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.Estimate
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.core.translate.PreviewResult
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.formatMoney
import io.github.playertwo1.bookconverter.core.translate.formatRateInput
import io.github.playertwo1.bookconverter.core.translate.parseNonNegativeRate
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.formatSourceAttribution
import io.github.playertwo1.bookconverter.data.shortLabel
import io.github.playertwo1.bookconverter.ui.components.AdaptiveCheckboxRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.series.BookMetadataLookupDialog
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import androidx.compose.material3.Surface as M3Surface

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewTranslationScreen(
    bookId: Long,
    onBack: () -> Unit,
    onOpenProviders: () -> Unit,
    onStarted: () -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as Application
    val vm: NewTranslationViewModel = viewModel(key = "translate-$bookId") { NewTranslationViewModel(app, bookId) }
    val state by vm.state.collectAsStateWithLifecycle()
    // Keys may have been added or removed on the providers screen.
    LifecycleResumeEffect(Unit) {
        vm.refreshProviders()
        onPauseOrDispose { }
    }
    var showSheet by remember { mutableStateOf(false) }
    var showSeriesSheet by remember { mutableStateOf(false) }
    var showChaptersSheet by remember { mutableStateOf(false) }
    var showContentFilterSheet by remember { mutableStateOf(false) }
    var showPricingDialog by remember { mutableStateOf(false) }

    val onStartClick = rememberNotificationPermissionStartHandler(
        onProceed = { vm.startTranslation(onStarted = onStarted) },
    )

    val err = state.loadError
    val book = state.book
    val chunks = state.chunks
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.contentFilterError, state.metadataFetch) {
        if (state.contentFilterError != null || state.metadataFetch is BookMetadataFetchState.ReviewRequired) {
            advancedExpanded = true
        }
    }

    AdaptiveInsetContainer {
        Column(modifier = Modifier.fillMaxSize()) {
            TranslationSetupTopBar(
                title = "Nova tradução",
                onBack = onBack,
            )

            // Scrollable setup body
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
            ) {
                if (err != null) {
                    TranslationLoadErrorCard(
                        message = err,
                        onRetry = vm::retryLoadBook,
                        onBack = onBack,
                    )
                } else if (book == null || chunks == null) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 96.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(color = BookconverterTheme.colors.accent)
                        Spacer(Modifier.height(12.dp))
                        Text("Lendo o livro…", color = BookconverterTheme.colors.textSecondary)
                    }
                } else {
                    Spacer(Modifier.height(12.dp))
                    TranslationSetupCard {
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
                                "Inglês → Português (Brasil) · ${count(chunks.size)} trechos",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 13.sp,
                            )
                        }
                    }

                    TranslationProviderSection(
                        availableProviders = state.available,
                        selectedProvider = state.provider,
                        onSelectProvider = vm::selectProvider,
                        onOpenProviders = onOpenProviders,
                    )

                    val provider = state.provider
                    if (provider != null) {
                        TranslationModelSection(
                            models = state.models,
                            selectedModel = state.model,
                            onRetryModels = vm::retryModels,
                            onOpenModelPicker = { showSheet = true },
                        )
                    }

                    TranslationSectionTitle("Capítulos")
                    val totalChapters = state.chapters.size
                    val selectedChaptersCount = state.selectedChapterCount
                    val selectedChunksCount = state.selectedChunks.size
                    TranslationSetupCard(
                        onClick = if (totalChapters > 0) {
                            { showChaptersSheet = true }
                        } else {
                            null
                        },
                    ) {
                        Column(Modifier.weight(1f)) {
                            val chapterTitle = when {
                                totalChapters == 0 -> "Nenhum capítulo traduzível"
                                selectedChaptersCount == 0 -> "Nenhum capítulo selecionado (0/${count(totalChapters)})"
                                state.allChaptersSelected -> "Todos os capítulos (${count(selectedChaptersCount)}/${count(totalChapters)})"
                                else -> "${count(selectedChaptersCount)} de ${count(totalChapters)} capítulos"
                            }
                            Text(
                                chapterTitle,
                                color = if (selectedChaptersCount == 0 && totalChapters > 0) {
                                    BookconverterTheme.colors.danger
                                } else {
                                    BookconverterTheme.colors.textPrimary
                                },
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val chunkWord = if (selectedChunksCount == 1) "trecho" else "trechos"
                            Text(
                                "${count(selectedChunksCount)} $chunkWord · ${count(state.bookChars)} caracteres",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        if (totalChapters > 0) {
                            Text("›", color = BookconverterTheme.colors.textSecondary, fontSize = 17.sp)
                        }
                    }

                    TranslationSectionTitle("Prévia e custo estimado")
                    if (state.selectedChapterCount == 0 && state.chapters.isNotEmpty()) {
                        Text(
                            "Selecione ao menos 1 capítulo para gerar uma prévia e estimar os tokens.",
                            color = BookconverterTheme.colors.danger,
                            fontSize = 13.sp,
                        )
                    } else {
                        state.sample?.let { sample ->
                            val scopeDescription = if (state.isPartialSelection) {
                                val capWord = if (state.selectedChapterCount == 1) "capítulo selecionado" else "capítulos selecionados"
                                "dos ${count(state.selectedChapterCount)} $capWord (${count(state.bookChars)} caracteres)"
                            } else {
                                "do livro inteiro (${count(state.bookChars)} caracteres)"
                            }
                            Text(
                                "Traduz um trecho de ${count(sample.htmlChars)} caracteres para você conferir a qualidade e estimar os tokens $scopeDescription.",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 13.sp,
                            )
                        }
                    }
                    AppButton(
                        "Gerar prévia",
                        enabled = state.canPreview,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    ) { vm.requestPreview() }
                    if (state.preview == PreviewState.Running) {
                        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = BookconverterTheme.colors.accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Traduzindo a amostra…", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                        }
                    }

                    when (val pv = state.preview) {
                        PreviewState.Idle, PreviewState.Running -> Unit
                        is PreviewState.Failed -> TranslationSetupCard(Modifier.padding(top = 12.dp)) {
                            Text("!", color = BookconverterTheme.colors.danger, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.width(16.dp))
                            Text(pv.message, color = BookconverterTheme.colors.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        }
                        is PreviewState.Done -> PreviewDone(
                            result = pv.result,
                            estimate = pv.estimate,
                            budget = state.budget,
                            budgetMode = state.budgetMode,
                            costBudget = state.costBudget,
                            pricingCurrency = state.pricingCurrency,
                            modelPricing = state.modelPricing,
                            supportsPricing = state.supportsPricing,
                            overBudget = state.overBudget,
                            batchMode = state.batchMode,
                            isPartialSelection = state.isPartialSelection,
                            selectedChapterCount = state.selectedChapterCount,
                            hasSelectedChapters = state.selectedChunks.isNotEmpty(),
                            onBudget = vm::setBudget,
                            onBudgetMode = vm::setBudgetMode,
                            onCostBudget = vm::setCostBudget,
                            onOpenPricingDialog = { showPricingDialog = true },
                        )
                    }

                    val advancedSummary = buildTranslationAdvancedOptionsSummary(
                        seriesName = state.selectedSeries?.series?.name,
                        hasActiveContentFilters = state.contentFilterRules != io.github.playertwo1.bookconverter.core.epub.ContentFilterRules.DEFAULT ||
                            state.contentFilterError != null,
                        hasCustomInstructions = state.customInstructions.isNotBlank(),
                        effort = state.effort,
                        batchMode = state.batchMode,
                        useTranslationCache = state.useTranslationCache,
                        useSlidingWindowContext = state.useSlidingWindowContext,
                        needsMetadataReview = state.metadataFetch is BookMetadataFetchState.ReviewRequired,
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
                        )

                        TranslationSectionTitle("Filtros de conteúdo")
                        ContentFilterCard(
                            rules = state.contentFilterRules,
                            stats = state.contentFilterStats,
                            reloading = state.contentFilterReloading,
                            error = state.contentFilterError,
                            onClick = { showContentFilterSheet = true },
                        )

                        BookMetadataCard(
                            book = book,
                            fetchState = state.metadataFetch,
                            onRetry = vm::retryAutoMetadataFetch,
                            onOpenManualLookup = vm::openMetadataLookup,
                            modifier = Modifier.padding(top = 12.dp),
                        )

                        CustomInstructionsCard(
                            value = state.customInstructions,
                            onValueChange = vm::setCustomInstructions,
                            modifier = Modifier.padding(top = 12.dp),
                        )

                        if (state.model != null) {
                            TranslationEffortSection(
                                selectedEffort = state.effort,
                                rejectedEfforts = state.rejectedEfforts,
                                onSelectEffort = vm::selectEffort,
                                helperText = "Padrão deixa o provedor decidir. Níveis que o modelo recusar ficam indisponíveis.",
                            )

                            if (state.supportsBatch) {
                                BatchApiModeCard(
                                    useBatchMode = state.useBatchMode,
                                    supportsBatch = state.supportsBatch,
                                    onUseBatchModeChange = vm::setUseBatchMode,
                                )
                            }

                            val cachedCount = state.cachedChunkCount
                            val totalQueued = state.queuedChunks.size
                            val hasCacheHits = state.useTranslationCache && cachedCount > 0
                            TranslationCacheCard(
                                checked = state.useTranslationCache,
                                onCheckedChange = vm::setUseTranslationCache,
                                subtitle = if (hasCacheHits) {
                                    if (cachedCount >= totalQueued && totalQueued > 0) {
                                        "Todos os ${count(totalQueued)} blocos já estão em cache (0 tokens necessários)."
                                    } else {
                                        "${count(cachedCount)} de ${count(totalQueued)} blocos serão reaproveitados do cache sem gastar tokens."
                                    }
                                } else {
                                    "Pula blocos já traduzidos com o mesmo modelo, glossário e instruções."
                                },
                                highlightSubtitle = hasCacheHits,
                            )

                            TranslationSlidingWindowSection(
                                enabled = state.useSlidingWindowContext,
                                paragraphLimit = state.slidingWindowParagraphLimit,
                                onToggle = vm::setUseSlidingWindowContext,
                                onSelectParagraphLimit = vm::setSlidingWindowParagraphLimit,
                                interactive = !state.starting && !state.contentFilterReloading,
                            )
                        }
                    }

                    Spacer(Modifier.height(20.dp))

                    if (state.askConsent && provider != null) {
                        val sample = state.sample
                        if (sample != null) {
                            val scopeSentence = if (state.isPartialSelection) {
                                "A tradução enviaria os ${count(state.selectedChapterCount)} de ${count(state.chapters.size)} capítulos selecionados " +
                                    "(≈ ${count(state.bookChars)} caracteres)."
                            } else {
                                "A tradução completa enviaria o livro todo (≈ ${count(state.bookChars)} caracteres)."
                            }
                            val consentText = if (provider == Provider.LOCAL) {
                                "Para gerar a prévia, o app envia um trecho do livro (${count(sample.htmlChars)} caracteres) " +
                                    "ao servidor configurado em ${provider.label}. $scopeSentence"
                            } else {
                                "Para gerar a prévia, o app envia um trecho do livro (${count(sample.htmlChars)} caracteres) " +
                                    "ao provedor ${provider.label} usando a sua " +
                                    (if (provider == Provider.CHATGPT) "conta do ChatGPT" else "chave") +
                                    ". $scopeSentence O provedor processa e pode reter o texto conforme a política dele:"
                            }
                            ProviderConsentDialog(
                                provider = provider,
                                bodyText = consentText,
                                confirmLabel = "Enviar",
                                onConfirm = vm::acceptConsent,
                                onDismiss = vm::dismissConsent,
                            )
                        }
                    }
                }
            }

            if (err == null && book != null && chunks != null) {
                val activeProvider = state.provider
                val activeModel = state.model
                val footerCaption = when {
                    activeProvider != null && activeModel != null -> buildString {
                        append("${activeProvider.shortLabel} · $activeModel")
                        if (state.isPartialSelection && state.chapters.isNotEmpty()) {
                            append(" · ${count(state.selectedChapterCount)}/${count(state.chapters.size)} cap.")
                        }
                    }
                    activeProvider != null -> "${activeProvider.shortLabel} · selecione um modelo"
                    else -> "Selecione um provedor de IA para iniciar"
                }

                TranslationStartFooter(
                    caption = footerCaption,
                    blockingContent = if (state.startError != null || state.batchCeilingConflict) {
                        {
                            if (state.startError != null) {
                                Text(
                                    state.startError.orEmpty(),
                                    color = BookconverterTheme.colors.danger,
                                    fontSize = 13.sp,
                                )
                            }
                            if (state.batchCeilingConflict) {
                                val ceilingLabel = state.batchCeilingConflictLabel
                                    ?: "${count(state.budget.toLongOrNull() ?: 0L)} tokens"
                                BatchCeilingConflictCard(
                                    message = "O modo econômico (Batch) envia todos os blocos de uma vez e não consegue parar no teto de $ceilingLabel.",
                                    onUseNormalMode = { vm.setUseBatchMode(false) },
                                    onConfirmBatchWithoutCeiling = vm::confirmBatchWithoutCeiling,
                                )
                            }
                        }
                    } else {
                        null
                    },
                    ctaLabel = if (state.starting) "Iniciando…" else "Iniciar tradução",
                    ctaEnabled = state.canStart,
                    onCtaClick = onStartClick,
                )
            }
        }
    }

    val ready = state.models as? Models.Ready
    if (showSheet && ready != null) {
        TranslationModelPickerSheet(
            modelIds = ready.ids,
            selectedModel = state.model,
            onSelectModel = vm::selectModel,
            onDismiss = { showSheet = false },
        )
    }

    if (showSeriesSheet) {
        TranslationSeriesPickerSheet(
            seriesList = state.seriesList,
            selectedSeriesId = state.selectedSeriesId,
            onSelectSeries = vm::selectSeries,
            onDismiss = { showSeriesSheet = false },
        )
    }

    if (showChaptersSheet && state.chapters.isNotEmpty()) {
        ChapterChecklistSheet(
            chapters = state.chapters,
            selectedSpineIndices = state.effectiveSelectedSpineIndices,
            selectedChapterCount = state.selectedChapterCount,
            allChaptersSelected = state.allChaptersSelected,
            selectedChunkCount = state.selectedChunks.size,
            selectedCharCount = state.bookChars,
            onToggleChapter = vm::toggleChapter,
            onSelectAll = vm::selectAllChapters,
            onClearAll = vm::clearAllChapters,
            onSelectRange = vm::selectChapterRange,
            onDismiss = { showChaptersSheet = false },
        )
    }

    if (showContentFilterSheet) {
        ContentFilterSheet(
            rules = state.contentFilterRules,
            stats = state.contentFilterStats,
            previewState = state.contentFilterPreview,
            onPreviewDraftRules = vm::previewContentFilterRules,
            onCancelPreview = vm::cancelContentFilterPreview,
            onApply = { rules, saveAsDefault ->
                vm.applyContentFilterRules(rules, saveAsDefault = saveAsDefault)
            },
            onDismiss = {
                vm.cancelContentFilterPreview()
                showContentFilterSheet = false
            },
        )
    }

    if (state.showMetadataLookup && book != null) {
        BookMetadataLookupDialog(
            books = emptyList(),
            initialBook = book,
            existingSeries = state.selectedSeries?.series,
            lookupState = state.metadataLookup,
            onSearch = vm::searchBookMetadata,
            onCancelSearch = vm::cancelBookMetadataSearch,
            onConfirm = { _, selection -> vm.applyBookMetadata(selection) },
            onDismiss = vm::dismissMetadataLookup,
        )
    }

    val pricingProvider = state.provider
    val pricingModel = state.model
    val canShowPricingDialog = showPricingDialog && state.supportsPricing
    if (canShowPricingDialog && pricingProvider != null && pricingModel != null) {
        InlineModelPricingDialog(
            providerLabel = pricingProvider.label,
            modelId = pricingModel,
            currency = state.pricingCurrency,
            currentPricing = state.modelPricing,
            onSave = { pricing ->
                vm.saveInlineModelPricing(pricing)
                showPricingDialog = false
            },
            onClear = {
                vm.clearInlineModelPricing()
                showPricingDialog = false
            },
            onDismiss = { showPricingDialog = false },
        )
    }
}

@Composable
internal fun CustomInstructionsCard(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fieldLabel: String = "Instruções para este livro",
    helperText: String = "Aplicado na prévia e em todos os blocos.",
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val trimmed = value.trim()
    val hasInstructions = trimmed.isNotEmpty()
    val maxChars = Prompt.MAX_CUSTOM_INSTRUCTIONS_CHARS
    val shape = RoundedCornerShape(16.dp)

    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 64.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Recolher instruções personalizadas" else "Expandir instruções personalizadas",
                        onClick = { expanded = !expanded },
                    )
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Instruções personalizadas",
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val subtitle = when {
                        hasInstructions -> trimmed
                        else -> "Opcional · tom, gênero ou termos específicos"
                    }
                    Text(
                        text = subtitle,
                        color = if (hasInstructions) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (expanded) "▴" else "▾",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 17.sp,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }

            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Complementa as regras padrão e notas da série sem alterar a formatação do livro.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = value,
                        onValueChange = onValueChange,
                        enabled = enabled,
                        label = { Text(fieldLabel) },
                        placeholder = {
                            Text("Ex.: Português técnico claro; mantenha termos de programação em inglês.")
                        },
                        supportingText = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = helperText,
                                    color = BookconverterTheme.colors.textTertiary,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${count(value.length)}/${count(maxChars)}",
                                    color = if (value.length >= maxChars) {
                                        BookconverterTheme.colors.danger
                                    } else {
                                        BookconverterTheme.colors.textSecondary
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        },
                        minLines = 3,
                        maxLines = 6,
                        colors = bookconverterTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (value.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = { onValueChange("") },
                                enabled = enabled,
                                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            ) {
                                Text(
                                    text = "Limpar instruções",
                                    color = if (enabled) {
                                        BookconverterTheme.colors.textSecondary
                                    } else {
                                        BookconverterTheme.colors.textTertiary
                                    },
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookMetadataCard(
    book: Book,
    fetchState: BookMetadataFetchState,
    onRetry: () -> Unit,
    onOpenManualLookup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val charactersCount = remember(book.charactersJson) { parseNamedItems(book.charactersJson).size }
    val locationsCount = remember(book.locationsJson) { parseNamedItems(book.locationsJson).size }
    val sourceAttribution = remember(book.metadataSourcesJson, book.charactersJson, book.locationsJson) {
        formatSourceAttribution(book.metadataSourcesJson, book.charactersJson, book.locationsJson)
    }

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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Informações do livro",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )

            when {
                fetchState is BookMetadataFetchState.Loading -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = BookconverterTheme.colors.accent,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Buscando informações do livro (sinopse, personagens, locais)…",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                        )
                    }
                }

                fetchState is BookMetadataFetchState.ReviewRequired -> {
                    Text(
                        text = "Encontramos sugestões, mas não confirmamos o ISBN. Revise antes de salvar ou continue sem esses dados.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedButton(
                        onClick = onOpenManualLookup,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Revisar sugestões", fontSize = 13.sp)
                    }
                }

                fetchState is BookMetadataFetchState.Ready || book.hasEnrichedMetadata() -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(BookconverterTheme.colors.positiveSoft)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "✓ Dados do livro prontos",
                                color = BookconverterTheme.colors.positive,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        val note = (fetchState as? BookMetadataFetchState.Ready)?.note
                        if (!note.isNullOrBlank()) {
                            Text(
                                text = note,
                                color = BookconverterTheme.colors.textTertiary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (sourceAttribution != null) {
                        Text(
                            text = sourceAttribution,
                            color = BookconverterTheme.colors.textTertiary,
                            fontSize = 12.sp,
                        )
                    }

                    val summaryText = book.summary?.trim()?.takeIf { it.isNotEmpty() }
                    if (summaryText != null) {
                        Text(
                            text = summaryText,
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val statsLine = listOfNotNull(
                        charactersCount.takeIf { it > 0 }?.let { n ->
                            if (n == 1) "1 personagem" else "$n personagens"
                        },
                        locationsCount.takeIf { it > 0 }?.let { n ->
                            if (n == 1) "1 local" else "$n locais"
                        },
                        book.seriesPosition?.trim()?.takeIf { it.isNotEmpty() }?.let { "Livro $it" },
                    ).joinToString(" · ")
                    if (statsLine.isNotEmpty()) {
                        Text(
                            text = statsLine,
                            color = BookconverterTheme.colors.accentText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    OutlinedButton(
                        onClick = onOpenManualLookup,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Revisar / Alterar", fontSize = 13.sp)
                    }
                }

                fetchState is BookMetadataFetchState.NotFound || fetchState is BookMetadataFetchState.Failed -> {
                    val message = when (fetchState) {
                        is BookMetadataFetchState.NotFound -> fetchState.message
                        is BookMetadataFetchState.Failed -> fetchState.message
                        else -> ""
                    }
                    Text(
                        text = message,
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onRetry,
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text("Tentar novamente", fontSize = 13.sp)
                        }
                        OutlinedButton(
                            onClick = onOpenManualLookup,
                            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text("Buscar manualmente", fontSize = 13.sp)
                        }
                    }
                }

                else -> {
                    Text(
                        text = "Sinopse, personagens e locais ajudam a manter consistência na tradução.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedButton(
                        onClick = onOpenManualLookup,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Buscar manualmente", fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChapterChecklistSheet(
    chapters: List<TranslationChapter>,
    selectedSpineIndices: Set<Int>,
    selectedChapterCount: Int,
    allChaptersSelected: Boolean,
    selectedChunkCount: Int,
    selectedCharCount: Int,
    onToggleChapter: (Int) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onSelectRange: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
    ) {
        ChapterChecklistSheetContent(
            chapters = chapters,
            selectedSpineIndices = selectedSpineIndices,
            selectedChapterCount = selectedChapterCount,
            allChaptersSelected = allChaptersSelected,
            selectedChunkCount = selectedChunkCount,
            selectedCharCount = selectedCharCount,
            onToggleChapter = onToggleChapter,
            onSelectAll = onSelectAll,
            onClearAll = onClearAll,
            onSelectRange = onSelectRange,
            onDismiss = onDismiss,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChapterChecklistSheetContent(
    chapters: List<TranslationChapter>,
    selectedSpineIndices: Set<Int>,
    selectedChapterCount: Int,
    allChaptersSelected: Boolean,
    selectedChunkCount: Int,
    selectedCharCount: Int,
    onToggleChapter: (Int) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onSelectRange: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var showRangePicker by remember { mutableStateOf(false) }
    var rangeFrom by remember(chapters.size) { mutableStateOf("1") }
    var rangeTo by remember(chapters.size) { mutableStateOf(chapters.size.toString()) }
    var rangeError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Selecionar capítulos",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                Text("Concluir", color = BookconverterTheme.colors.accentText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        val chunkWord = if (selectedChunkCount == 1) "trecho" else "trechos"
        Text(
            text = "${count(selectedChapterCount)}/${count(chapters.size)} capítulos · ${count(selectedChunkCount)} $chunkWord · ${count(selectedCharCount)} caracteres",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
        )

        if (selectedChapterCount == 0) {
            Text(
                text = "Selecione ao menos 1 capítulo para gerar prévia ou iniciar a tradução.",
                color = BookconverterTheme.colors.danger,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AdaptiveOutlinedButton(
                onClick = {
                    rangeError = null
                    onSelectAll()
                },
                enabled = !allChaptersSelected,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text("Todos", fontSize = 13.sp)
            }
            AdaptiveOutlinedButton(
                onClick = {
                    rangeError = null
                    onClearAll()
                },
                enabled = selectedChapterCount > 0,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text("Limpar", fontSize = 13.sp)
            }
            if (chapters.size >= 2) {
                AdaptiveOutlinedButton(
                    onClick = {
                        showRangePicker = !showRangePicker
                        rangeError = null
                    },
                    modifier = Modifier.semantics {
                        toggleableState = if (showRangePicker) ToggleableState.On else ToggleableState.Off
                        stateDescription = if (showRangePicker) "Expandido" else "Recolhido"
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (showRangePicker) BookconverterTheme.colors.accent else BookconverterTheme.colors.stroke,
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (showRangePicker) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.surface,
                        contentColor = if (showRangePicker) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text("Intervalo", fontSize = 13.sp)
                }
            }
        }

        if (showRangePicker && chapters.size >= 2) {
            val rangeFields: @Composable (Modifier) -> Unit = { rowModifier ->
                Row(
                    modifier = rowModifier,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = rangeFrom,
                        onValueChange = {
                            rangeFrom = it.filter(Char::isDigit).take(4)
                            rangeError = null
                        },
                        label = { Text("De") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = bookconverterTextFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = rangeTo,
                        onValueChange = {
                            rangeTo = it.filter(Char::isDigit).take(4)
                            rangeError = null
                        },
                        label = { Text("Até") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = bookconverterTextFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            val applyButton: @Composable () -> Unit = {
                AdaptiveOutlinedButton(
                    onClick = {
                        val from = rangeFrom.toIntOrNull()
                        val to = rangeTo.toIntOrNull()
                        if (from == null || to == null || from < 1 || to < 1 || from > chapters.size || to > chapters.size) {
                            rangeError = "Informe números entre 1 e ${count(chapters.size)}."
                        } else {
                            rangeError = null
                            onSelectRange(from, to)
                        }
                    },
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = BookconverterTheme.colors.surface,
                        contentColor = BookconverterTheme.colors.accentText,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    Text("Aplicar", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            ) {
                val stackApplyButton = maxWidth < 300.dp * LocalDensity.current.fontScale
                if (stackApplyButton) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rangeFields(Modifier.fillMaxWidth())
                        applyButton()
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        rangeFields(Modifier.weight(1f))
                        applyButton()
                    }
                }
            }
            if (rangeError != null) {
                Text(
                    text = rangeError.orEmpty(),
                    color = BookconverterTheme.colors.danger,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            itemsIndexed(chapters, key = { _, chapter -> chapter.spineIndex }) { index, chapter ->
                val checked = chapter.spineIndex in selectedSpineIndices
                AdaptiveCheckboxRow(
                    checked = checked,
                    onCheckedChange = { onToggleChapter(chapter.spineIndex) },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    spacing = 12.dp,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "${index + 1}. ${chapter.title}",
                            color = if (checked) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                            fontSize = 15.sp,
                            fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val itemChunkWord = if (chapter.chunkCount == 1) "trecho" else "trechos"
                        Text(
                            text = "${count(chapter.chunkCount)} $itemChunkWord · ${count(chapter.charCount)} caracteres",
                            color = BookconverterTheme.colors.textTertiary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewDone(
    result: PreviewResult,
    estimate: Estimate?,
    budget: String,
    budgetMode: BudgetMode,
    costBudget: String,
    pricingCurrency: String,
    modelPricing: ModelPricing?,
    supportsPricing: Boolean,
    overBudget: Boolean,
    batchMode: Boolean,
    isPartialSelection: Boolean,
    selectedChapterCount: Int,
    hasSelectedChapters: Boolean,
    onBudget: (String) -> Unit,
    onBudgetMode: (BudgetMode) -> Unit,
    onCostBudget: (String) -> Unit,
    onOpenPricingDialog: () -> Unit,
) {
    if (result.effortRejected) {
        TranslationSetupCard(Modifier.padding(top = 12.dp)) {
            Text("!", color = BookconverterTheme.colors.danger, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(16.dp))
            Text(
                "O modelo recusou o esforço escolhido; a prévia rodou sem ele e o nível ficou indisponível.",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
        }
    }
    Text(
        "Modelo usado: ${result.model}" + (result.effortApplied?.let { " · esforço $it" } ?: ""),
        color = BookconverterTheme.colors.textSecondary,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 12.dp),
    )
    Text("Amostra", color = BookconverterTheme.colors.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(top = 16.dp))
    val blocks = result.sample.blocks
    for (i in blocks.indices.take(6)) {
        TranslationSetupCard(Modifier.padding(top = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(blocks[i].text, color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                Text(
                    Html.fromHtml(result.translated.getOrElse(i) { "" }, Html.FROM_HTML_MODE_COMPACT).toString().trim(),
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
    if (blocks.size > 6) {
        Text(
            "+ ${count(blocks.size - 6)} parágrafos na amostra",
            color = BookconverterTheme.colors.textTertiary,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    val inTok = result.inputTokens
    val outTok = result.outputTokens
    val sampleCost = if (supportsPricing) result.sampleCost(modelPricing) else null
    TranslationSetupCard(Modifier.padding(top = 12.dp)) {
        Text(
            if (inTok != null && outTok != null) {
                buildString {
                    append("Amostra: ${count(inTok)} de entrada · ${count(outTok)} de saída")
                    if (sampleCost != null) {
                        append(" · ${formatMoney(sampleCost, pricingCurrency)}")
                    }
                }
            } else {
                "O provedor não informou tokens"
            },
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
    }

    if (estimate != null) {
        val estimateHeading = if (isPartialSelection) {
            val capWord = if (selectedChapterCount == 1) "capítulo" else "capítulos"
            "Seleção atual (${count(selectedChapterCount)} $capWord · estimado)"
        } else {
            "Livro inteiro (estimado)"
        }
        val costEstimate = if (supportsPricing) estimate.cost(modelPricing, pricingCurrency) else null
        TranslationSetupCard(Modifier.padding(top = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(estimateHeading, color = BookconverterTheme.colors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                if (costEstimate != null) {
                    Text(
                        "≈ ${formatMoney(costEstimate.point, pricingCurrency)}",
                        color = BookconverterTheme.colors.accentText,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Text(
                        "Entre ${formatMoney(costEstimate.low, pricingCurrency)} e ${formatMoney(costEstimate.high, pricingCurrency)}",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                    Text(
                        "≈ ${count(estimate.total)} tokens (${count(estimate.low.total)}–${count(estimate.high.total)}) · ${count(estimate.calls)} chamadas",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                } else {
                    Text(
                        "≈ ${count(estimate.total)} tokens",
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Text(
                        "Entre ${count(estimate.low.total)} e ${count(estimate.high.total)} · ${count(estimate.calls)} chamadas",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                }
                Text(
                    "${count(estimate.inputTokens)} de entrada · ${count(estimate.outputTokens)} de saída (inclui raciocínio)",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
        }
    } else {
        Text(
            if (!hasSelectedChapters && inTok != null && outTok != null) {
                "Selecione ao menos 1 capítulo para estimar os tokens."
            } else {
                "Sem dados de uso para estimar os tokens."
            },
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    if (supportsPricing) {
        if (modelPricing != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Preços: ${formatMoney(modelPricing.inputPerMillion, pricingCurrency)} entrada · ${formatMoney(modelPricing.outputPerMillion, pricingCurrency)} saída / 1M",
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onOpenPricingDialog,
                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                ) {
                    Text("Editar preços", color = BookconverterTheme.colors.accentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Text(
                    text = "Opcional: informe os preços deste modelo por 1M de tokens para ver o custo estimado em $pricingCurrency.",
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 12.sp,
                )
                AdaptiveOutlinedButton(
                    onClick = onOpenPricingDialog,
                    modifier = Modifier.padding(top = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
                ) {
                    Text("Definir preços do modelo", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    val canUseMonetaryCap = supportsPricing && modelPricing != null
    if (canUseMonetaryCap) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BudgetModeButton(
                label = "Teto em tokens",
                selected = budgetMode == BudgetMode.TOKENS,
                onClick = { onBudgetMode(BudgetMode.TOKENS) },
                modifier = Modifier.weight(1f),
            )
            BudgetModeButton(
                label = "Teto em $pricingCurrency",
                selected = budgetMode == BudgetMode.MONETARY,
                onClick = { onBudgetMode(BudgetMode.MONETARY) },
                modifier = Modifier.weight(1f),
            )
        }
    }

    val effectiveMonetaryMode = canUseMonetaryCap && budgetMode == BudgetMode.MONETARY
    if (effectiveMonetaryMode) {
        OutlinedTextField(
            value = costBudget,
            onValueChange = onCostBudget,
            label = { Text("Teto de gasto ($pricingCurrency)") },
            placeholder = { Text("Ex.: 2.50") },
            supportingText = {
                Text(
                    if (batchMode) {
                        "O modo econômico (Batch) não aplica o teto."
                    } else {
                        "Confere o gasto estimado entre blocos: o último bloco iniciado pode passar um pouco do teto."
                    },
                )
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            colors = bookconverterTextFieldColors(),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )
    } else {
        OutlinedTextField(
            value = budget,
            onValueChange = onBudget,
            label = { Text("Teto de tokens") },
            supportingText = {
                Text(
                    if (batchMode) {
                        "O modo econômico (Batch) não aplica o teto."
                    } else {
                        "Confere o teto entre blocos: o último bloco iniciado pode passar um pouco dele."
                    },
                )
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            colors = bookconverterTextFieldColors(),
            modifier = Modifier.fillMaxWidth().padding(top = if (canUseMonetaryCap) 12.dp else 16.dp),
        )
    }
    if (overBudget) {
        Text(
            "A estimativa alta passa do teto: a tradução pode parar antes do fim.",
            color = BookconverterTheme.colors.danger,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun BudgetModeButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AdaptiveOutlinedButton(
        onClick = onClick,
        modifier = modifier.semantics {
            toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
        },
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (selected) BookconverterTheme.colors.accent else BookconverterTheme.colors.stroke,
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.surface,
            contentColor = if (selected) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textPrimary,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
}

@Composable
private fun InlineModelPricingDialog(
    providerLabel: String,
    modelId: String,
    currency: String,
    currentPricing: ModelPricing?,
    onSave: (ModelPricing) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var inputPrice by rememberSaveable(modelId) {
        mutableStateOf(currentPricing?.let { formatRateInput(it.inputPerMillion) }.orEmpty())
    }
    var outputPrice by rememberSaveable(modelId) {
        mutableStateOf(currentPricing?.let { formatRateInput(it.outputPerMillion) }.orEmpty())
    }
    var error by remember { mutableStateOf<String?>(null) }

    AdaptiveFormDialog(
        title = "Preços do modelo",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    val parsedInput = parseNonNegativeRate(inputPrice)
                    val parsedOutput = parseNonNegativeRate(outputPrice)
                    if (parsedInput == null || parsedOutput == null) {
                        error = "Informe valores numéricos maiores ou iguais a zero."
                    } else {
                        error = null
                        onSave(ModelPricing(parsedInput, parsedOutput))
                    }
                },
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
            ) {
                Text("Salvar", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissLabel = "Cancelar",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = "$providerLabel · $modelId",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Informe o preço por 1 milhão de tokens em $currency. O valor fica salvo para futuras traduções com este modelo.",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 13.sp,
            )
            OutlinedTextField(
                value = inputPrice,
                onValueChange = {
                    inputPrice = it
                    error = null
                },
                label = { Text("Entrada ($currency / 1M tokens)") },
                placeholder = { Text("Ex.: 0.40") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = bookconverterTextFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = outputPrice,
                onValueChange = {
                    outputPrice = it
                    error = null
                },
                label = { Text("Saída ($currency / 1M tokens)") },
                placeholder = { Text("Ex.: 1.60") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = bookconverterTextFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            if (error != null) {
                Text(
                    text = error.orEmpty(),
                    color = BookconverterTheme.colors.danger,
                    fontSize = 12.sp,
                )
            }
            if (currentPricing != null) {
                TextButton(
                    onClick = onClear,
                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                ) {
                    Text("Remover preços deste modelo", color = BookconverterTheme.colors.danger, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun AppButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    PrimaryButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 56.dp),
        shape = RoundedCornerShape(16.dp),
    ) {
        Text(label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}
