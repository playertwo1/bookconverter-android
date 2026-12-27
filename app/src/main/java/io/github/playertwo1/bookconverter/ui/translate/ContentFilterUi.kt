package io.github.playertwo1.bookconverter.ui.translate

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.core.epub.ContentFilterEvaluator
import io.github.playertwo1.bookconverter.core.epub.ContentFilterRuleError
import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.epub.ContentFilterStats
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSwitchRow
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors

internal fun formatActiveFilterSummary(rules: ContentFilterRules): String {
    val parts = buildList {
        if (rules.excludeCodeBlocks) add("Código")
        if (rules.excludeFootnotes) add("Notas de rodapé")
        if (rules.excludeTables) add("Tabelas")
        val customCount = rules.customExcludedTags.size +
            rules.customIgnoreSelectors.size +
            rules.customRegexPatterns.size
        if (customCount > 0) {
            add("+$customCount ${if (customCount == 1) "regra" else "regras"}")
        }
    }
    return if (parts.isEmpty()) "Nenhum filtro ativo" else parts.joinToString(" · ")
}

internal fun formatFilterImpactSummary(
    rules: ContentFilterRules,
    stats: ContentFilterStats,
): String = when {
    stats.excludedBlocks > 0 -> {
        val blockWord = if (stats.excludedBlocks == 1) "bloco ignorado" else "blocos ignorados"
        "${count(stats.excludedBlocks)} $blockWord · −${count(stats.excludedChars)} caracteres"
    }
    rules.isActive -> "0 blocos ignorados neste livro"
    else -> "Todos os ${count(stats.totalBlocks)} blocos serão traduzidos"
}

@Composable
internal fun ContentFilterCard(
    rules: ContentFilterRules,
    stats: ContentFilterStats,
    reloading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .clip(shape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = "Configurar filtros de conteúdo",
                    onClick = onClick,
                )
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = formatActiveFilterSummary(rules),
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (reloading) {
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = BookconverterTheme.colors.accent,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Recalculando blocos…",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                        )
                    }
                } else {
                    Text(
                        text = formatFilterImpactSummary(rules, stats),
                        color = if (stats.excludedBlocks > 0) {
                            BookconverterTheme.colors.accent
                        } else {
                            BookconverterTheme.colors.textSecondary
                        },
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    if (!error.isNullOrBlank()) {
                        Text(
                            text = error,
                            color = BookconverterTheme.colors.danger,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            Text("›", color = BookconverterTheme.colors.textSecondary, fontSize = 17.sp)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContentFilterSheet(
    rules: ContentFilterRules,
    stats: ContentFilterStats,
    previewState: ContentFilterPreviewState = ContentFilterPreviewState.Idle,
    onPreviewDraftRules: (ContentFilterRules) -> Unit = {},
    onCancelPreview: () -> Unit = {},
    onApply: (ContentFilterRules, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
    ) {
        ContentFilterSheetContent(
            initialRules = rules,
            stats = stats,
            previewState = previewState,
            onPreviewDraftRules = onPreviewDraftRules,
            onCancelPreview = onCancelPreview,
            onApply = onApply,
            onDismiss = onDismiss,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContentFilterSheetContent(
    initialRules: ContentFilterRules,
    stats: ContentFilterStats,
    previewState: ContentFilterPreviewState = ContentFilterPreviewState.Idle,
    onPreviewDraftRules: (ContentFilterRules) -> Unit = {},
    onCancelPreview: () -> Unit = {},
    onApply: (ContentFilterRules, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var excludeCodeBlocks by remember(initialRules) { mutableStateOf(initialRules.excludeCodeBlocks) }
    var excludeFootnotes by remember(initialRules) { mutableStateOf(initialRules.excludeFootnotes) }
    var excludeTables by remember(initialRules) { mutableStateOf(initialRules.excludeTables) }
    var tagsText by remember(initialRules) {
        mutableStateOf(initialRules.customExcludedTags.joinToString(", "))
    }
    var selectorsText by remember(initialRules) {
        mutableStateOf(initialRules.customIgnoreSelectors.joinToString("\n"))
    }
    var regexesText by remember(initialRules) {
        mutableStateOf(initialRules.customRegexPatterns.joinToString("\n"))
    }
    var advancedExpanded by remember(initialRules) { mutableStateOf(false) }

    val draftRules = remember(
        excludeCodeBlocks,
        excludeFootnotes,
        excludeTables,
        tagsText,
        selectorsText,
        regexesText,
    ) {
        ContentFilterRules(
            excludeCodeBlocks = excludeCodeBlocks,
            excludeFootnotes = excludeFootnotes,
            excludeTables = excludeTables,
            customExcludedTags = ContentFilterRules.parseTagList(tagsText),
            customIgnoreSelectors = ContentFilterRules.parseLineList(selectorsText),
            customRegexPatterns = ContentFilterRules.parseLineList(regexesText),
        )
    }
    val validation = remember(draftRules) { ContentFilterEvaluator.validate(draftRules) }
    val hasCustomValidationError = validation.invalidTags.isNotEmpty() ||
        validation.invalidSelectors.isNotEmpty() ||
        validation.invalidRegexes.isNotEmpty()

    LaunchedEffect(hasCustomValidationError) {
        if (hasCustomValidationError) {
            advancedExpanded = true
        }
    }

    LaunchedEffect(draftRules, validation.isValid) {
        if (validation.isValid) {
            onPreviewDraftRules(draftRules)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onCancelPreview()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Filtros de conteúdo",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                Text(
                    text = "Fechar",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 14.sp,
                )
            }
        }

        FilterImpactPreviewBanner(
            initialRules = initialRules,
            committedStats = stats,
            draftRules = draftRules,
            previewState = previewState,
        )
        Text(
            text = "Blocos ignorados não são enviados à IA e permanecem intactos no EPUB exportado.",
            color = BookconverterTheme.colors.textTertiary,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp),
        )

        Spacer(Modifier.height(16.dp))

        FilterPresetSwitchCard(
            title = "Ignorar blocos de código",
            subtitle = "Mantém trechos de programação e comandos no idioma original.",
            checked = excludeCodeBlocks,
            onCheckedChange = { excludeCodeBlocks = it },
        )
        Spacer(Modifier.height(10.dp))
        FilterPresetSwitchCard(
            title = "Ignorar notas de rodapé",
            subtitle = "Mantém notas de rodapé e referências no idioma original.",
            checked = excludeFootnotes,
            onCheckedChange = { excludeFootnotes = it },
        )
        Spacer(Modifier.height(10.dp))
        FilterPresetSwitchCard(
            title = "Ignorar tabelas",
            subtitle = "Mantém tabelas e seus dados no idioma original.",
            checked = excludeTables,
            onCheckedChange = { excludeTables = it },
        )

        Spacer(Modifier.height(16.dp))

        AdvancedFilterRulesCard(
            expanded = advancedExpanded,
            onToggleExpanded = { advancedExpanded = !advancedExpanded },
            activeCustomRuleCount = draftRules.customExcludedTags.size +
                draftRules.customIgnoreSelectors.size +
                draftRules.customRegexPatterns.size,
            tagsText = tagsText,
            onTagsTextChange = { tagsText = it },
            selectorsText = selectorsText,
            onSelectorsTextChange = { selectorsText = it },
            regexesText = regexesText,
            onRegexesTextChange = { regexesText = it },
            invalidTags = validation.invalidTags,
            invalidSelectors = validation.invalidSelectors,
            invalidRegexes = validation.invalidRegexes,
        )

        Spacer(Modifier.height(16.dp))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrimaryButton(
                onClick = {
                    onApply(draftRules, false)
                    onDismiss()
                },
                enabled = validation.isValid,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                Text("Aplicar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            AdaptiveOutlinedButton(
                onClick = {
                    onApply(draftRules, true)
                    onDismiss()
                },
                enabled = validation.isValid,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text("Salvar como padrão", fontSize = 13.sp)
            }
            AdaptiveOutlinedButton(
                onClick = {
                    excludeCodeBlocks = ContentFilterRules.DEFAULT.excludeCodeBlocks
                    excludeFootnotes = ContentFilterRules.DEFAULT.excludeFootnotes
                    excludeTables = ContentFilterRules.DEFAULT.excludeTables
                    tagsText = ""
                    selectorsText = ""
                    regexesText = ""
                },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text("Restaurar padrão", fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun FilterImpactPreviewBanner(
    initialRules: ContentFilterRules,
    committedStats: ContentFilterStats,
    draftRules: ContentFilterRules,
    previewState: ContentFilterPreviewState,
) {
    when (previewState) {
        ContentFilterPreviewState.Computing -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = BookconverterTheme.colors.accent,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Calculando impacto dos filtros…",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
        }
        is ContentFilterPreviewState.Error -> {
            Text(
                text = previewState.message,
                color = BookconverterTheme.colors.danger,
                fontSize = 13.sp,
            )
        }
        is ContentFilterPreviewState.Ready -> {
            val usePreview = previewState.rules == draftRules.normalized()
            val displayRules = if (usePreview) previewState.rules else initialRules
            val displayStats = if (usePreview) previewState.stats else committedStats
            Text(
                text = formatFilterImpactSummary(displayRules, displayStats),
                color = if (displayStats.excludedBlocks > 0) {
                    BookconverterTheme.colors.accent
                } else {
                    BookconverterTheme.colors.textSecondary
                },
                fontSize = 13.sp,
            )
        }
        ContentFilterPreviewState.Idle -> {
            Text(
                text = formatFilterImpactSummary(initialRules, committedStats),
                color = if (committedStats.excludedBlocks > 0) {
                    BookconverterTheme.colors.accent
                } else {
                    BookconverterTheme.colors.textSecondary
                },
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun AdvancedFilterRulesCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    activeCustomRuleCount: Int,
    tagsText: String,
    onTagsTextChange: (String) -> Unit,
    selectorsText: String,
    onSelectorsTextChange: (String) -> Unit,
    regexesText: String,
    onRegexesTextChange: (String) -> Unit,
    invalidTags: List<ContentFilterRuleError>,
    invalidSelectors: List<ContentFilterRuleError>,
    invalidRegexes: List<ContentFilterRuleError>,
) {
    val shape = RoundedCornerShape(16.dp)
    val hasCustomRules = activeCustomRuleCount > 0
    val collapsedSubtitle = if (hasCustomRules) {
        val ruleWord = if (activeCustomRuleCount == 1) "regra personalizada ativa" else "regras personalizadas ativas"
        "$activeCustomRuleCount $ruleWord"
    } else {
        "Opcional · filtros por tag, seletor CSS ou expressão regular"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 64.dp)
                    .clip(shape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Recolher regras avançadas" else "Expandir regras avançadas",
                        onClick = onToggleExpanded,
                    )
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Regras avançadas",
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = collapsedSubtitle,
                        color = if (hasCustomRules) {
                            BookconverterTheme.colors.accent
                        } else {
                            BookconverterTheme.colors.textSecondary
                        },
                        fontSize = 12.sp,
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
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = tagsText,
                        onValueChange = onTagsTextChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Tags HTML ignoradas") },
                        placeholder = { Text("Ex.: aside, figure, figcaption") },
                        isError = invalidTags.isNotEmpty(),
                        supportingText = {
                            RuleFieldSupportingText(
                                errors = invalidTags,
                                helper = "Separe por vírgula ou quebra de linha.",
                            )
                        },
                        minLines = 1,
                        maxLines = 3,
                        colors = bookconverterTextFieldColors(),
                    )

                    OutlinedTextField(
                        value = selectorsText,
                        onValueChange = onSelectorsTextChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Seletores CSS ignorados") },
                        placeholder = { Text("Ex.: .copyright\n#toc\ndiv.nota") },
                        isError = invalidSelectors.isNotEmpty(),
                        supportingText = {
                            RuleFieldSupportingText(
                                errors = invalidSelectors,
                                helper = "Um seletor CSS por linha.",
                            )
                        },
                        minLines = 2,
                        maxLines = 4,
                        colors = bookconverterTextFieldColors(),
                    )

                    OutlinedTextField(
                        value = regexesText,
                        onValueChange = onRegexesTextChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Padrões Regex ignorados") },
                        placeholder = { Text("Ex.: ^https?://\\S+$\n^Copyright \\d{4}") },
                        isError = invalidRegexes.isNotEmpty(),
                        supportingText = {
                            RuleFieldSupportingText(
                                errors = invalidRegexes,
                                helper = "Uma expressão regular por linha (ignora maiúsculas/minúsculas).",
                            )
                        },
                        minLines = 2,
                        maxLines = 4,
                        colors = bookconverterTextFieldColors(),
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterPresetSwitchCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        AdaptiveSwitchRow(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 60.dp)
                .clip(RoundedCornerShape(14.dp)),
            contentPadding = PaddingValues(14.dp),
            spacing = 12.dp,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun RuleFieldSupportingText(
    errors: List<ContentFilterRuleError>,
    helper: String,
) {
    if (errors.isEmpty()) {
        Text(
            text = helper,
            color = BookconverterTheme.colors.textTertiary,
            fontSize = 12.sp,
        )
    } else {
        val message = errors.joinToString("\n") { "${it.rule}: ${it.message}" }
        Text(
            text = message,
            color = BookconverterTheme.colors.danger,
            fontSize = 12.sp,
        )
    }
}
