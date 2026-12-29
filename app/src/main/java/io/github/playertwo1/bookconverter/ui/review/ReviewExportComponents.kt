package io.github.playertwo1.bookconverter.ui.review

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.ChunkStatus
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFilterPill
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.AdaptiveToggleChip
import io.github.playertwo1.bookconverter.ui.components.AdaptiveTwoColumnRow
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.translate.Models
import io.github.playertwo1.bookconverter.ui.translate.TranslationEffortSection
import io.github.playertwo1.bookconverter.ui.translate.TranslationModelPickerSheet
import io.github.playertwo1.bookconverter.ui.translate.TranslationModelSection
import io.github.playertwo1.bookconverter.ui.translate.TranslationProviderSection
import androidx.compose.material3.Surface as M3Surface

@Composable
internal fun ReviewBlockCard(
    item: ReviewBlockItem,
    chapterLabel: String,
    isRetranslating: Boolean,
    editEnabled: Boolean,
    retranslateEnabled: Boolean,
    onEdit: () -> Unit,
    onRetranslate: () -> Unit,
) {
    val isTranslated = !item.translatedText.isNullOrBlank()

    M3Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = BookconverterTheme.colors.surface,
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header: Block Index, Chapter Label, and Status Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Bloco #${item.globalIndex}",
                        fontSize = 14.sp,
                        color = BookconverterTheme.colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = "· $chapterLabel",
                        fontSize = 12.sp,
                        color = BookconverterTheme.colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (isTranslated) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(BookconverterTheme.colors.positiveSoft)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "Traduzido",
                            fontSize = 11.sp,
                            color = BookconverterTheme.colors.positive,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                } else if (item.status == ChunkStatus.FAILED.name) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(BookconverterTheme.colors.dangerSoft)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "Falhou",
                            fontSize = 11.sp,
                            color = BookconverterTheme.colors.danger,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(BookconverterTheme.colors.warningSoft)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "Pendente",
                            fontSize = 11.sp,
                            color = BookconverterTheme.colors.warning,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Original Block Section
            Text(
                text = "ORIGINAL",
                fontSize = 11.sp,
                color = BookconverterTheme.colors.textTertiary,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            )
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(BookconverterTheme.colors.field)
                    .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(8.dp))
                    .padding(12.dp),
            ) {
                Text(
                    text = item.originalText,
                    fontSize = 13.sp,
                    color = BookconverterTheme.colors.textPrimary,
                    lineHeight = 18.sp,
                )
            }

            Spacer(Modifier.height(10.dp))

            // pt-BR Translation Section
            Text(
                text = "TRADUÇÃO (PT-BR)",
                fontSize = 11.sp,
                color = BookconverterTheme.colors.textTertiary,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            )
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(BookconverterTheme.colors.field)
                    .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(8.dp))
                    .padding(12.dp),
            ) {
                if (isTranslated) {
                    Text(
                        text = item.translatedText.orEmpty(),
                        fontSize = 13.sp,
                        color = BookconverterTheme.colors.textPrimary,
                        lineHeight = 18.sp,
                    )
                } else if (!item.errorMessage.isNullOrBlank()) {
                    Text(
                        text = "Falha na tradução: ${item.errorMessage}",
                        fontSize = 13.sp,
                        color = BookconverterTheme.colors.danger,
                        lineHeight = 18.sp,
                    )
                } else {
                    Text(
                        text = "(Bloco ainda não traduzido)",
                        fontSize = 13.sp,
                        color = BookconverterTheme.colors.textTertiary,
                        fontStyle = FontStyle.Italic,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Action Buttons Row (stacks vertically on narrow widths or large font scale)
            AdaptiveTwoColumnRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 10.dp,
                first = { itemModifier ->
                    AdaptiveOutlinedButton(
                        onClick = onEdit,
                        enabled = editEnabled,
                        modifier = itemModifier
                            .semantics { contentDescription = "Editar bloco #${item.globalIndex}" },
                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text("Editar", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                },
                second = { itemModifier ->
                    PrimaryButton(
                        onClick = onRetranslate,
                        modifier = itemModifier
                            .semantics { contentDescription = "Retraduzir bloco #${item.globalIndex}" },
                        shape = RoundedCornerShape(8.dp),
                        enabled = retranslateEnabled,
                    ) {
                        if (isRetranslating) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = BookconverterTheme.colors.textTertiary,
                                )
                                Text("Retraduzindo…", fontSize = 12.sp)
                            }
                        } else {
                            Text("Retraduzir", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FindAndReplaceDialog(
    state: FindReplaceState,
    selectedChapterTitle: String?,
    canApply: Boolean,
    chapterTitlesBySpine: Map<Int, String>,
    onFindQueryChange: (String) -> Unit,
    onReplaceTextChange: (String) -> Unit,
    onUseRegexChange: (Boolean) -> Unit,
    onMatchCaseChange: (Boolean) -> Unit,
    onWholeWordChange: (Boolean) -> Unit,
    onScopeChange: (FindReplaceScope) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    AdaptiveFormDialog(
        title = "Localizar e substituir",
        onDismissRequest = {
            if (!state.isApplying) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = !state.isApplying,
            dismissOnClickOutside = !state.isApplying,
        ),
        confirmButton = {
            PrimaryButton(
                onClick = onApply,
                enabled = canApply,
                modifier = Modifier.testTag("find_replace_apply_button"),
            ) {
                if (state.isApplying) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = BookconverterTheme.colors.textTertiary,
                        )
                        Text("Aplicando…", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Text(
                        text = if (state.totalMatches > 0) {
                            "Aplicar (${state.totalMatches})"
                        } else {
                            "Aplicar"
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.isApplying,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                Text("Cancelar", color = BookconverterTheme.colors.textSecondary)
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Altera apenas o texto traduzido, preservando tags HTML e formatação inline.",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 12.sp,
            )

            OutlinedTextField(
                value = state.findQuery,
                onValueChange = onFindQueryChange,
                label = { Text("Localizar") },
                placeholder = { Text("Termo ou padrão…") },
                singleLine = true,
                isError = state.patternError != null,
                colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            )

            OutlinedTextField(
                value = state.replaceText,
                onValueChange = onReplaceTextChange,
                label = { Text("Substituir por") },
                placeholder = { Text("Novo texto (pode ficar vazio)") },
                singleLine = true,
                colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            )

            // Match options (independent checkboxes)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AdaptiveToggleChip(
                    label = "Diferenciar maiúsculas",
                    checked = state.matchCase,
                    onCheckedChange = onMatchCaseChange,
                    enabled = !state.isApplying,
                    singleLine = false,
                )
                AdaptiveToggleChip(
                    label = "Palavra inteira",
                    checked = state.wholeWord,
                    onCheckedChange = onWholeWordChange,
                    enabled = !state.isApplying,
                    singleLine = false,
                )
                AdaptiveToggleChip(
                    label = "Regex",
                    checked = state.useRegex,
                    onCheckedChange = onUseRegexChange,
                    enabled = !state.isApplying,
                    singleLine = false,
                )
            }

            // Scope selector
            if (selectedChapterTitle != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Escopo",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AdaptiveFilterPill(
                            label = "Capítulo atual",
                            selected = state.scope == FindReplaceScope.CURRENT_CHAPTER,
                            onClick = { onScopeChange(FindReplaceScope.CURRENT_CHAPTER) },
                            shape = RoundedCornerShape(10.dp),
                            unselectedContainerColor = BookconverterTheme.colors.field,
                            selectedContentColor = BookconverterTheme.colors.textPrimary,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        )
                        AdaptiveFilterPill(
                            label = "Livro inteiro",
                            selected = state.scope == FindReplaceScope.ALL_BOOK,
                            onClick = { onScopeChange(FindReplaceScope.ALL_BOOK) },
                            shape = RoundedCornerShape(10.dp),
                            unselectedContainerColor = BookconverterTheme.colors.field,
                            selectedContentColor = BookconverterTheme.colors.textPrimary,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            // Validation error or match count summary
            val patternError = state.patternError
            if (patternError != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(BookconverterTheme.colors.dangerSoft)
                        .border(1.dp, BookconverterTheme.colors.danger, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                ) {
                    Text(
                        text = patternError,
                        color = BookconverterTheme.colors.danger,
                        fontSize = 12.sp,
                    )
                }
            } else if (state.findQuery.isNotEmpty()) {
                Text(
                    text = if (state.totalMatches == 0) {
                        "Nenhuma ocorrência encontrada nos blocos traduzidos."
                    } else {
                        "${state.totalMatches} ocorrência(s) em ${state.affectedBlockCount} bloco(s)"
                    },
                    color = if (state.totalMatches > 0) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            // Live preview list (rendered directly inside AdaptiveFormDialog's single scroll container)
            if (state.previewItems.isNotEmpty()) {
                val visiblePreview = state.previewItems.take(FIND_REPLACE_MAX_PREVIEW_ITEMS)
                val overflowCount = (state.affectedBlockCount - visiblePreview.size).coerceAtLeast(0)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    visiblePreview.forEach { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(BookconverterTheme.colors.field)
                                .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "#${item.globalIndex} · ${chapterLabelFor(item.spineIndex, chapterTitlesBySpine)} (${item.matchCount}×)",
                                color = BookconverterTheme.colors.textTertiary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Antes: ${item.beforeSnippet}",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Depois: ${item.afterSnippet}",
                                color = BookconverterTheme.colors.positive,
                                fontSize = 12.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (overflowCount > 0) {
                        Text(
                            text = "+ $overflowCount bloco(s) adicional(is) serão atualizados ao aplicar.",
                            color = BookconverterTheme.colors.textTertiary,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RetranslationEnginePickerSheet(
    engine: ReviewRetranslationEngineState,
    enabled: Boolean,
    onSelectProvider: (Provider) -> Unit,
    onRetryModels: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectEffort: (String?) -> Unit,
    onResetToJobDefault: () -> Unit,
    onOpenProviders: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showModelPicker by rememberSaveable { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 28.dp),
        ) {
            item(key = "engine_picker_content") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Motor de retradução",
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 22.sp,
                        fontFamily = Serif,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Aplica-se apenas às retraduções desta sessão de revisão, sem alterar o histórico da tradução original.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )

                    TranslationProviderSection(
                        availableProviders = engine.availableProviders,
                        selectedProvider = engine.activeProvider,
                        onSelectProvider = onSelectProvider,
                        onOpenProviders = onOpenProviders,
                        enabled = enabled,
                    )

                    if (engine.activeProvider != null) {
                        TranslationModelSection(
                            models = engine.models,
                            selectedModel = engine.activeModel,
                            onRetryModels = onRetryModels,
                            onOpenModelPicker = { showModelPicker = true },
                            enabled = enabled,
                        )

                        TranslationEffortSection(
                            selectedEffort = engine.activeEffort,
                            rejectedEfforts = engine.rejectedEfforts,
                            onSelectEffort = onSelectEffort,
                            enabled = enabled,
                            helperText = "Se o modelo rejeitar o esforço escolhido, a retradução tenta novamente automaticamente sem esse parâmetro.",
                        )
                    }

                    if (engine.isOverridden) {
                        Spacer(Modifier.height(16.dp))
                        AdaptiveOutlinedButton(
                            onClick = onResetToJobDefault,
                            enabled = enabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("review_engine_reset_default_button"),
                            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = BookconverterTheme.colors.accentSoft,
                                contentColor = BookconverterTheme.colors.accentText,
                            ),
                        ) {
                            Text(
                                text = "Restaurar padrão da tradução",
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    PrimaryButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Concluir", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    if (showModelPicker && engine.models is Models.Ready) {
        TranslationModelPickerSheet(
            modelIds = engine.models.ids,
            selectedModel = engine.activeModel,
            onSelectModel = onSelectModel,
            onDismiss = { showModelPicker = false },
        )
    }
}
