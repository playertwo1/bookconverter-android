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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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

        Text(
            text = formatFilterImpactSummary(initialRules, stats),
            color = if (stats.excludedBlocks > 0) {
                BookconverterTheme.colors.accent
            } else {
                BookconverterTheme.colors.textSecondary
            },
            fontSize = 13.sp,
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
            subtitle = "Ignora <pre>, <code> e blocos compostos apenas por <code>, <kbd> ou <samp>.",
            checked = excludeCodeBlocks,
            onCheckedChange = { excludeCodeBlocks = it },
        )
        Spacer(Modifier.height(10.dp))
        FilterPresetSwitchCard(
            title = "Ignorar notas de rodapé",
            subtitle = "Ignora elementos com epub:type, role ou classes de notas (footnote/endnote).",
            checked = excludeFootnotes,
            onCheckedChange = { excludeFootnotes = it },
        )
        Spacer(Modifier.height(10.dp))
        FilterPresetSwitchCard(
            title = "Ignorar tabelas",
            subtitle = "Ignora células e conteúdo dentro de elementos <table>.",
            checked = excludeTables,
            onCheckedChange = { excludeTables = it },
        )

        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = tagsText,
            onValueChange = { tagsText = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Tags HTML ignoradas") },
            placeholder = { Text("Ex.: aside, figure, figcaption") },
            isError = validation.invalidTags.isNotEmpty(),
            supportingText = {
                RuleFieldSupportingText(
                    errors = validation.invalidTags,
                    helper = "Separe por vírgula ou quebra de linha.",
                )
            },
            minLines = 1,
            maxLines = 3,
            colors = bookconverterTextFieldColors(),
        )

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = selectorsText,
            onValueChange = { selectorsText = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Seletores CSS ignorados (Jsoup)") },
            placeholder = { Text("Ex.: .copyright\n#toc\ndiv.nota") },
            isError = validation.invalidSelectors.isNotEmpty(),
            supportingText = {
                RuleFieldSupportingText(
                    errors = validation.invalidSelectors,
                    helper = "Um seletor CSS por linha.",
                )
            },
            minLines = 2,
            maxLines = 4,
            colors = bookconverterTextFieldColors(),
        )

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = regexesText,
            onValueChange = { regexesText = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Padrões Regex ignorados") },
            placeholder = { Text("Ex.: ^https?://\\S+$\n^Copyright \\d{4}") },
            isError = validation.invalidRegexes.isNotEmpty(),
            supportingText = {
                RuleFieldSupportingText(
                    errors = validation.invalidRegexes,
                    helper = "Uma expressão regular por linha (ignora maiúsculas/minúsculas).",
                )
            },
            minLines = 2,
            maxLines = 4,
            colors = bookconverterTextFieldColors(),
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
