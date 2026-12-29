package io.github.playertwo1.bookconverter.ui.translate

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.playertwo1.bookconverter.core.provider.EFFORT_LEVELS
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.data.SeriesSummary
import io.github.playertwo1.bookconverter.data.label
import io.github.playertwo1.bookconverter.data.privacyUrl
import io.github.playertwo1.bookconverter.data.shortLabel
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSwitchRow
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import androidx.compose.material3.Surface as M3Surface

@Composable
internal fun TranslationSectionTitle(text: String) {
    Text(
        text,
        color = BookconverterTheme.colors.textPrimary,
        style = BookconverterTheme.typography.editorialTitle,
        modifier = Modifier.padding(
            top = BookconverterTheme.spacing.xl,
            bottom = BookconverterTheme.spacing.sm,
        ),
    )
}

internal fun translationEffortLabel(effort: String?): String = when (effort) {
    null -> "Padrão"
    "low" -> "Rápido"
    "medium" -> "Médio"
    else -> "Alto"
}

@Composable
internal fun TranslationChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unavailable: Boolean = false,
) {
    val isInteractive = enabled && !unavailable
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val containerColor = androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field,
        animationSpec = tween(durationMillis = motion.durationOrZero(motion.fastFeedbackMs, reducedMotion)),
        label = "translation-choice-chip-bg",
    ).value
    Box(
        modifier
            .defaultMinSize(minHeight = BookconverterTheme.spacing.touchTarget)
            .clip(BookconverterTheme.radii.pill)
            .background(containerColor)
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
internal fun TranslationSetupCard(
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

@Composable
internal fun TranslationSeriesSection(
    selectedSeries: SeriesSummary?,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val primaryTextColor = if (enabled) {
        BookconverterTheme.colors.textPrimary
    } else {
        BookconverterTheme.colors.textTertiary
    }
    val secondaryTextColor = if (enabled) {
        BookconverterTheme.colors.textSecondary
    } else {
        BookconverterTheme.colors.textTertiary
    }

    TranslationSectionTitle("Série e Glossário")
    TranslationSetupCard(onClick = if (enabled) onClick else null) {
        Column(Modifier.weight(1f)) {
            if (selectedSeries != null) {
                Text(
                    selectedSeries.series.name,
                    color = primaryTextColor,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                val termText = "${count(selectedSeries.termCount)} ${if (selectedSeries.termCount == 1) "termo" else "termos"}"
                val versionText = "v${selectedSeries.series.glossaryVersion}"
                val styleText = if (selectedSeries.series.styleNotes.isNotBlank()) " · com estilo" else ""
                Text(
                    "$termText · Glossário $versionText$styleText",
                    color = secondaryTextColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            } else {
                Text(
                    "Sem série",
                    color = primaryTextColor,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Nenhum termo de glossário ou estilo aplicado",
                    color = secondaryTextColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Text("›", color = secondaryTextColor, fontSize = 17.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationProviderSection(
    availableProviders: List<Provider>,
    selectedProvider: Provider?,
    onSelectProvider: (Provider) -> Unit,
    onOpenProviders: () -> Unit,
    enabled: Boolean = true,
) {
    val primaryTextColor = if (enabled) {
        BookconverterTheme.colors.textPrimary
    } else {
        BookconverterTheme.colors.textTertiary
    }
    val secondaryTextColor = if (enabled) {
        BookconverterTheme.colors.textSecondary
    } else {
        BookconverterTheme.colors.textTertiary
    }

    TranslationSectionTitle("Provedor de IA")
    if (availableProviders.isEmpty()) {
        TranslationSetupCard(onClick = if (enabled) onOpenProviders else null) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Nenhuma chave salva",
                    color = primaryTextColor,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Adicione uma chave em Provedores de IA",
                    color = secondaryTextColor,
                    fontSize = 13.sp,
                )
            }
            Text("›", color = secondaryTextColor, fontSize = 17.sp)
        }
    } else {
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            availableProviders.forEach { p ->
                TranslationChoiceChip(
                    label = p.shortLabel,
                    selected = selectedProvider == p,
                    enabled = enabled,
                    unavailable = false,
                    onClick = { onSelectProvider(p) },
                )
            }
        }
        TextButton(
            onClick = onOpenProviders,
            enabled = enabled,
            modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
        ) {
            Text("Configurar provedores", color = secondaryTextColor, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun TranslationModelSection(
    models: Models,
    selectedModel: String?,
    onRetryModels: () -> Unit,
    onOpenModelPicker: () -> Unit,
    enabled: Boolean = true,
    pickerCardModifier: Modifier = Modifier,
) {
    val primaryTextColor = if (enabled) {
        BookconverterTheme.colors.textPrimary
    } else {
        BookconverterTheme.colors.textTertiary
    }
    val secondaryTextColor = if (enabled) {
        BookconverterTheme.colors.textSecondary
    } else {
        BookconverterTheme.colors.textTertiary
    }

    Text(
        "Modelo",
        color = BookconverterTheme.colors.textSecondary,
        fontSize = 15.sp,
        modifier = Modifier.padding(top = 16.dp),
    )
    when (models) {
        Models.Idle, Models.Loading -> Row(
            Modifier.padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(20.dp), color = BookconverterTheme.colors.accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text("Carregando modelos…", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
        }
        is Models.Failed -> {
            Text(models.message, color = BookconverterTheme.colors.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            TextButton(
                onClick = onRetryModels,
                enabled = enabled,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                Text("Tentar de novo", color = BookconverterTheme.colors.accentText, fontSize = 13.sp)
            }
        }
        is Models.Ready -> if (models.ids.isEmpty()) {
            Text(
                "Nenhum modelo de texto disponível para esta chave.",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            TranslationSetupCard(
                modifier = pickerCardModifier,
                onClick = if (enabled) onOpenModelPicker else null,
            ) {
                Text(
                    selectedModel ?: "Selecionar modelo compatível",
                    color = primaryTextColor,
                    fontSize = 17.sp,
                    modifier = Modifier.weight(1f),
                )
                Text("›", color = secondaryTextColor, fontSize = 17.sp)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationEffortSection(
    selectedEffort: String?,
    rejectedEfforts: Set<String>,
    onSelectEffort: (String?) -> Unit,
    enabled: Boolean = true,
    helperText: String? = null,
) {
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
            val isUnavailable = e != null && e in rejectedEfforts
            TranslationChoiceChip(
                label = translationEffortLabel(e),
                selected = selectedEffort == e,
                enabled = enabled && !isUnavailable,
                unavailable = isUnavailable,
                onClick = { onSelectEffort(e) },
            )
        }
    }
    helperText?.let { text ->
        Text(
            text,
            color = BookconverterTheme.colors.textTertiary,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
internal fun BatchApiModeCard(
    useBatchMode: Boolean,
    supportsBatch: Boolean,
    onUseBatchModeChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    M3Surface(
        modifier = modifier
            .padding(top = 16.dp)
            .fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        AdaptiveSwitchRow(
            checked = useBatchMode && supportsBatch,
            onCheckedChange = onUseBatchModeChange,
            enabled = enabled && supportsBatch,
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
                    color = if (supportsBatch && enabled) {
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
}

@Composable
internal fun ProviderPrivacyNotice(provider: Provider) {
    val privacyUrl = provider.privacyUrl
    if (privacyUrl == null) {
        Text(
            "O texto é enviado apenas ao servidor local ou na sua rede local (LAN) configurado em Ajustes. Nenhum provedor de nuvem de terceiros recebe o conteúdo.",
            fontSize = 13.sp,
            color = BookconverterTheme.colors.textSecondary,
            modifier = Modifier.padding(top = 8.dp),
        )
        return
    }
    val uriHandler = LocalUriHandler.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                role = Role.Button,
                onClickLabel = "Abrir política de privacidade",
            ) { uriHandler.openUri(privacyUrl) }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            privacyUrl,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranslationModelPickerSheet(
    modelIds: List<String>,
    selectedModel: String?,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = BookconverterTheme.colors.surface) {
        LazyColumn(modifier = Modifier.selectableGroup()) {
            items(modelIds) { id ->
                val selected = id == selectedModel
                Row(
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = {
                                onSelectModel(id)
                                onDismiss()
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranslationSeriesPickerSheet(
    seriesList: List<SeriesSummary>,
    selectedSeriesId: Long?,
    onSelectSeries: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = BookconverterTheme.colors.surface) {
        LazyColumn(Modifier.selectableGroup().padding(bottom = 24.dp)) {
            item {
                val isNoneSelected = selectedSeriesId == null
                Row(
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                        .selectable(
                            selected = isNoneSelected,
                            role = Role.RadioButton,
                            onClick = {
                                onSelectSeries(null)
                                onDismiss()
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

            items(seriesList) { summary ->
                val selected = summary.series.id == selectedSeriesId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = {
                                onSelectSeries(summary.series.id)
                                onDismiss()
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationSlidingWindowSection(
    enabled: Boolean,
    paragraphLimit: Int,
    onToggle: (Boolean) -> Unit,
    onSelectParagraphLimit: (Int) -> Unit,
    interactive: Boolean = true,
) {
    val primaryColor = if (interactive) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textTertiary
    M3Surface(
        modifier = Modifier
            .padding(top = 12.dp)
            .fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(Modifier.fillMaxWidth()) {
            AdaptiveSwitchRow(
                checked = enabled,
                onCheckedChange = onToggle,
                enabled = interactive,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 64.dp)
                    .clip(RoundedCornerShape(16.dp)),
                contentPadding = PaddingValues(16.dp),
                spacing = 12.dp,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Contexto do trecho anterior",
                        color = primaryColor,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Envia os últimos parágrafos do bloco anterior como referência de continuidade (sem cruzar capítulos).",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            if (enabled) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                ) {
                    Text(
                        "Parágrafos de contexto anterior",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    FlowRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (countOption in 1..6) {
                            TranslationChoiceChip(
                                label = "$countOption",
                                selected = paragraphLimit == countOption,
                                enabled = interactive,
                                onClick = { onSelectParagraphLimit(countOption) },
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun buildTranslationAdvancedOptionsSummary(
    seriesName: String? = null,
    hasActiveContentFilters: Boolean = false,
    hasCustomInstructions: Boolean = false,
    effort: String? = null,
    batchMode: Boolean = false,
    useTranslationCache: Boolean = true,
    useSlidingWindowContext: Boolean = false,
    budgetText: String = "",
    needsMetadataReview: Boolean = false,
): String {
    val active = mutableListOf<String>()
    if (!seriesName.isNullOrBlank()) active += "Série: $seriesName"
    if (hasActiveContentFilters) active += "Filtros"
    if (hasCustomInstructions) active += "Instruções"
    if (effort != null) active += "Esforço: ${translationEffortLabel(effort)}"
    if (batchMode) active += "Batch API"
    if (!useTranslationCache) active += "Cache desligado"
    if (useSlidingWindowContext) active += "Contexto anterior"
    if (budgetText.isNotBlank()) active += "Teto: $budgetText"
    if (needsMetadataReview) active += "Revisar metadados"
    return if (active.isEmpty()) "Padrões ativos" else active.joinToString(" · ")
}

@Composable
internal fun CollapsibleTranslationOptionsSection(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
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
                    .defaultMinSize(minHeight = 56.dp)
                    .clip(shape)
                    .semantics {
                        stateDescription = if (expanded) "Expandido" else "Recolhido"
                    }
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Recolher" else "Expandir",
                        onClick = onToggleExpanded,
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = summary,
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (expanded) "▴" else "▾",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 16.sp,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }

            val motion = BookconverterTheme.motion
            val reducedMotion = rememberReducedMotionEnabled()
            val expansionDuration = motion.durationOrZero(motion.expansionMs, reducedMotion)
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(expansionDuration)) + fadeIn(tween(expansionDuration)),
                exit = shrinkVertically(tween(expansionDuration)) + fadeOut(tween(expansionDuration)),
            ) {
                Column {
                    HorizontalDivider(color = BookconverterTheme.colors.stroke)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        content = content,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TranslationStartFooter(
    caption: String?,
    ctaLabel: String,
    ctaEnabled: Boolean,
    onCtaClick: () -> Unit,
    modifier: Modifier = Modifier,
    blockingContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(BookconverterTheme.colors.background),
    ) {
        HorizontalDivider(color = BookconverterTheme.colors.stroke)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            blockingContent?.invoke(this)
            if (!caption.isNullOrBlank()) {
                Text(
                    text = caption,
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PrimaryButton(
                onClick = onCtaClick,
                enabled = ctaEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(
                    text = ctaLabel,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun rememberNotificationPermissionStartHandler(
    canStart: () -> Boolean = { true },
    onProceed: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        if (canStart()) {
            onProceed()
        }
    }
    return {
        if (canStart()) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                onProceed()
            }
        }
    }
}

@Composable
internal fun TranslationSetupTopBar(
    title: String,
    onBack: () -> Unit,
    backEnabled: Boolean = true,
) {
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
                    enabled = backEnabled,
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
                color = if (backEnabled) {
                    BookconverterTheme.colors.textPrimary
                } else {
                    BookconverterTheme.colors.textTertiary
                },
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        Text(
            title,
            fontSize = 17.sp,
            color = BookconverterTheme.colors.textPrimary,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationLoadErrorCard(
    message: String,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    M3Surface(
        modifier = modifier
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
                text = message,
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
                    onClick = onRetry,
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
}

@Composable
internal fun TranslationCacheCard(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    highlightSubtitle: Boolean = false,
) {
    val primaryColor = if (enabled) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textTertiary
    M3Surface(
        modifier = modifier
            .padding(top = 12.dp)
            .fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        AdaptiveSwitchRow(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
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
                    color = primaryColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    subtitle,
                    color = if (highlightSubtitle) {
                        BookconverterTheme.colors.accent
                    } else {
                        BookconverterTheme.colors.textSecondary
                    },
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun ProviderConsentDialog(
    provider: Provider,
    bodyText: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmEnabled: Boolean = true,
) {
    AdaptiveFormDialog(
        title = "Enviar texto para ${provider.label}?",
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = confirmEnabled,
                onClick = onConfirm,
                modifier = Modifier.defaultMinSize(
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                ),
            ) {
                Text(confirmLabel, color = BookconverterTheme.colors.accentText)
            }
        },
    ) {
        Text(
            bodyText,
            fontSize = 13.sp,
        )
        ProviderPrivacyNotice(provider = provider)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BatchCeilingConflictCard(
    message: String,
    onUseNormalMode: () -> Unit,
    onConfirmBatchWithoutCeiling: () -> Unit,
    enabled: Boolean = true,
) {
    TranslationSetupCard {
        Column(Modifier.weight(1f)) {
            Text(
                message,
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
                    onClick = onUseNormalMode,
                    enabled = enabled,
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                ) { Text("Modo normal com teto", fontSize = 13.sp) }
                AdaptiveOutlinedButton(
                    onClick = onConfirmBatchWithoutCeiling,
                    enabled = enabled,
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                ) { Text("Batch sem teto", fontSize = 13.sp) }
            }
        }
    }
}
