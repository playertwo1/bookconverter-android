package io.github.playertwo1.bookconverter.ui.review

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleCss
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSelectablePill
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DarkBookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.LightBookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

internal data class ColorSwatchOption(
    val hex: String?,
    val label: String,
)

internal val TRANSLATED_COLOR_SWATCHES = listOf(
    ColorSwatchOption(null, "Padrão"),
    ColorSwatchOption("#4B5563", "Grafite"),
    ColorSwatchOption("#1D4ED8", "Azul"),
    ColorSwatchOption("#065F46", "Verde"),
    ColorSwatchOption("#92400E", "Sépia"),
    ColorSwatchOption("#9F1239", "Vinho"),
)

internal val ORIGINAL_COLOR_SWATCHES = listOf(
    ColorSwatchOption(null, "Padrão"),
    ColorSwatchOption("#1F2937", "Escuro"),
    ColorSwatchOption("#4B5563", "Cinza"),
    ColorSwatchOption("#1E3A8A", "Azul escuro"),
    ColorSwatchOption("#78350F", "Sépia"),
)

internal val COLUMN_GAP_OPTIONS = listOf(0, 2, 4, 6, 8, 10)

private const val WCAG_AA_NORMAL_TEXT_CONTRAST = 4.5

internal data class BilingualPreviewPalette(
    val surface: Color,
    val stroke: Color,
    val origColor: Color,
    val transColor: Color,
    val transAlpha: Float,
)

private fun srgbChannelToLinear(channel: Float): Double {
    val c = channel.toDouble().coerceIn(0.0, 1.0)
    return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}

private fun relativeLuminance(color: Color): Double = 0.2126 * srgbChannelToLinear(color.red) +
    0.7152 * srgbChannelToLinear(color.green) +
    0.0722 * srgbChannelToLinear(color.blue)

internal fun compositeOver(
    foreground: Color,
    background: Color,
    alpha: Float = foreground.alpha,
): Color {
    val a = alpha.coerceIn(0f, 1f)
    val inv = 1f - a
    return Color(
        red = foreground.red * a + background.red * inv,
        green = foreground.green * a + background.green * inv,
        blue = foreground.blue * a + background.blue * inv,
        alpha = 1f,
    )
}

internal fun wcagContrastRatio(
    foreground: Color,
    background: Color,
    foregroundAlpha: Float = 1f,
): Double {
    val composited = compositeOver(foreground, background, foregroundAlpha)
    val l1 = relativeLuminance(composited)
    val l2 = relativeLuminance(background)
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

internal fun resolveBilingualPreviewPalette(
    style: BilingualStyleConfig,
    cues: CustomCssPreviewCues = parseCustomCssPreviewCues(style.customCss),
): BilingualPreviewPalette {
    val transAlpha = cues.opacity ?: when (style.preset) {
        BilingualStylePreset.CLASSIC_BORDER -> 0.82f
        BilingualStylePreset.ITALIC_SUBTLE -> 0.88f
        BilingualStylePreset.INDENTED_CARD -> 0.92f
        BilingualStylePreset.MINIMAL -> 0.90f
    }
    val customCssColor = parseHexColorOrNull(cues.colorHex)
    val useDarkFallback = if (customCssColor != null) {
        val lightContrast = wcagContrastRatio(customCssColor, LightBookconverterColors.surface, transAlpha)
        val darkContrast = wcagContrastRatio(customCssColor, DarkBookconverterColors.surface, transAlpha)
        lightContrast < WCAG_AA_NORMAL_TEXT_CONTRAST && darkContrast > lightContrast
    } else {
        false
    }
    val pageTokens = if (useDarkFallback) DarkBookconverterColors else LightBookconverterColors
    val origColor = parseHexColorOrNull(style.originalColorHex) ?: pageTokens.textPrimary
    val transColor = customCssColor
        ?: parseHexColorOrNull(style.translatedColorHex)
        ?: pageTokens.textPrimary
    return BilingualPreviewPalette(
        surface = pageTokens.surface,
        stroke = pageTokens.stroke,
        origColor = origColor,
        transColor = transColor,
        transAlpha = transAlpha,
    )
}

internal data class CustomCssPreviewCues(
    val colorHex: String? = null,
    val italic: Boolean? = null,
    val bold: Boolean? = null,
    val opacity: Float? = null,
)

internal fun parseCustomCssPreviewCues(rawCss: String): CustomCssPreviewCues {
    val sanitized = BilingualStyleCss.sanitizeCustomCss(rawCss)
    if (sanitized.isEmpty()) return CustomCssPreviewCues()
    var colorHex: String? = null
    var italic: Boolean? = null
    var bold: Boolean? = null
    var opacity: Float? = null
    for (decl in sanitized.split(';')) {
        val trimmed = decl.trim()
        val colon = trimmed.indexOf(':')
        if (colon <= 0) continue
        val prop = trimmed.substring(0, colon).trim().lowercase()
        val value = trimmed.substring(colon + 1).trim().lowercase()
        when (prop) {
            "color" -> BilingualStyleCss.sanitizeHexColor(value)?.let { colorHex = it }
            "font-style" -> when (value) {
                "italic", "oblique" -> italic = true
                "normal" -> italic = false
            }
            "font-weight" -> when {
                value == "bold" || value == "bolder" || (value.toIntOrNull() ?: 0) >= 600 -> bold = true
                value == "normal" || (value.toIntOrNull() ?: 700) in 100..500 -> bold = false
            }
            "opacity" -> value.toFloatOrNull()?.let { opacity = it.coerceIn(0.25f, 1f) }
        }
    }
    return CustomCssPreviewCues(
        colorHex = colorHex,
        italic = italic,
        bold = bold,
        opacity = opacity,
    )
}

internal fun parseHexColorOrNull(hex: String?): Color? {
    val sanitized = BilingualStyleCss.sanitizeHexColor(hex) ?: return null
    val digits = sanitized.removePrefix("#")
    val expanded = if (digits.length == 3) {
        buildString(6) {
            for (ch in digits) {
                append(ch)
                append(ch)
            }
        }
    } else {
        digits
    }
    val rgb = expanded.toLongOrNull(16) ?: return null
    return Color(0xFF000000L or rgb)
}

internal fun BilingualStylePreset.displayLabel(): String = when (this) {
    BilingualStylePreset.CLASSIC_BORDER -> "Clássico"
    BilingualStylePreset.ITALIC_SUBTLE -> "Itálico"
    BilingualStylePreset.INDENTED_CARD -> "Destaque"
    BilingualStylePreset.MINIMAL -> "Minimal"
}

internal fun BilingualPlacement.displayLabel(): String = when (this) {
    BilingualPlacement.BELOW -> "Abaixo do original"
    BilingualPlacement.ABOVE -> "Acima do original"
    BilingualPlacement.RIGHT -> "À direita do original"
    BilingualPlacement.LEFT -> "À esquerda do original"
}

internal fun BilingualStyleConfig.summaryLabel(): String {
    val parts = mutableListOf(
        preset.displayLabel(),
        placement.displayLabel(),
    )
    if (placement.isSideBySide) {
        parts += "Espaço ${BilingualStyleConfig.clampColumnGapPercent(columnGapPercent)}%"
    }
    val translatedHex = BilingualStyleCss.sanitizeHexColor(translatedColorHex)
    val originalHex = BilingualStyleCss.sanitizeHexColor(originalColorHex)
    if (translatedHex != null || originalHex != null) {
        parts += "Cores personalizadas"
    }
    if (customCss.isNotBlank()) {
        parts += "CSS ativo"
    }
    return parts.joinToString(" · ")
}

@Composable
internal fun BilingualStyleSummaryRow(
    style: BilingualStyleConfig,
    enabled: Boolean,
    onOpenEditor: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bilingual_style_summary_row")
            .clip(RoundedCornerShape(10.dp))
            .background(BookconverterTheme.colors.field.copy(alpha = 0.65f))
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Estilo do EPUB bilíngue",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = BookconverterTheme.colors.textPrimary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = style.summaryLabel(),
                fontSize = 12.sp,
                color = BookconverterTheme.colors.textSecondary,
            )
        }
        AdaptiveOutlinedButton(
            onClick = onOpenEditor,
            enabled = enabled,
            minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .testTag("bilingual_style_open_button")
                .semantics { contentDescription = "Personalizar estilo do EPUB bilíngue" },
        ) {
            Text(
                text = "Personalizar",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = BookconverterTheme.colors.textPrimary,
            )
        }
    }
}

internal val BilingualStyleConfigSaver = listSaver<BilingualStyleConfig, Any?>(
    save = { config ->
        listOf(
            config.placement.name,
            config.preset.name,
            config.originalColorHex,
            config.translatedColorHex,
            config.customCss,
            config.columnGapPercent,
        )
    },
    restore = { saved ->
        BilingualStyleConfig(
            placement = (saved.getOrNull(0) as? String)?.let { name ->
                BilingualPlacement.entries.firstOrNull { it.name == name }
            } ?: BilingualPlacement.BELOW,
            preset = (saved.getOrNull(1) as? String)?.let { name ->
                BilingualStylePreset.entries.firstOrNull { it.name == name }
            } ?: BilingualStylePreset.CLASSIC_BORDER,
            originalColorHex = saved.getOrNull(2) as? String,
            translatedColorHex = saved.getOrNull(3) as? String,
            customCss = saved.getOrNull(4) as? String ?: "",
            columnGapPercent = BilingualStyleConfig.clampColumnGapPercent(
                (saved.getOrNull(5) as? Int) ?: BilingualStyleConfig.DEFAULT_COLUMN_GAP_PERCENT,
            ),
        )
    },
)

@Composable
internal fun BilingualStyleDialog(
    style: BilingualStyleConfig,
    enabled: Boolean,
    onApply: (BilingualStyleConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var draftStyle by rememberSaveable(style, stateSaver = BilingualStyleConfigSaver) {
        mutableStateOf(style)
    }

    AdaptiveFormDialog(
        title = "Estilo do EPUB bilíngue",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    onApply(draftStyle)
                    onDismiss()
                },
                enabled = enabled,
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.semantics { contentDescription = "Aplicar estilo do EPUB bilíngue" },
            ) {
                Text("Aplicar", fontWeight = FontWeight.SemiBold)
            }
        },
        contentModifier = Modifier.testTag("bilingual_style_panel"),
        pinnedHeader = {
            BilingualStylePreviewHeader(
                style = draftStyle,
                enabled = enabled,
                onReset = { draftStyle = BilingualStyleConfig() },
            )
        },
    ) {
        BilingualStyleControls(
            style = draftStyle,
            enabled = enabled,
            onSelectPlacement = { draftStyle = draftStyle.copy(placement = it) },
            onSelectPreset = { draftStyle = draftStyle.copy(preset = it) },
            onSelectOriginalColor = { draftStyle = draftStyle.copy(originalColorHex = it) },
            onSelectTranslatedColor = { draftStyle = draftStyle.copy(translatedColorHex = it) },
            onCustomCssChange = { draftStyle = draftStyle.copy(customCss = it) },
            onSelectColumnGapPercent = {
                draftStyle = draftStyle.copy(
                    columnGapPercent = BilingualStyleConfig.clampColumnGapPercent(it),
                )
            },
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun BilingualStylePreviewHeader(
    style: BilingualStyleConfig,
    enabled: Boolean,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDefault = style == BilingualStyleConfig()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Prévia no leitor",
                fontSize = 12.sp,
                color = BookconverterTheme.colors.textSecondary,
                modifier = Modifier.weight(1f, fill = false),
            )
            TextButton(
                onClick = onReset,
                enabled = enabled && !isDefault,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "Restaurar padrão",
                    fontSize = 12.sp,
                    color = if (enabled && !isDefault) {
                        BookconverterTheme.colors.accentText
                    } else {
                        BookconverterTheme.colors.textTertiary
                    },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        BilingualLivePreview(style = style)
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = BookconverterTheme.colors.stroke)
    }
}

@Composable
internal fun BilingualStylePanel(
    style: BilingualStyleConfig,
    enabled: Boolean,
    onSelectPlacement: (BilingualPlacement) -> Unit,
    onSelectPreset: (BilingualStylePreset) -> Unit,
    onSelectOriginalColor: (String?) -> Unit,
    onSelectTranslatedColor: (String?) -> Unit,
    onCustomCssChange: (String) -> Unit,
    onSelectColumnGapPercent: (Int) -> Unit = {},
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bilingual_style_panel"),
    ) {
        BilingualStylePreviewHeader(
            style = style,
            enabled = enabled,
            onReset = onReset,
        )
        BilingualStyleControls(
            style = style,
            enabled = enabled,
            onSelectPlacement = onSelectPlacement,
            onSelectPreset = onSelectPreset,
            onSelectOriginalColor = onSelectOriginalColor,
            onSelectTranslatedColor = onSelectTranslatedColor,
            onCustomCssChange = onCustomCssChange,
            onSelectColumnGapPercent = onSelectColumnGapPercent,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BilingualStyleControls(
    style: BilingualStyleConfig,
    enabled: Boolean,
    onSelectPlacement: (BilingualPlacement) -> Unit,
    onSelectPreset: (BilingualStylePreset) -> Unit,
    onSelectOriginalColor: (String?) -> Unit,
    onSelectTranslatedColor: (String?) -> Unit,
    onCustomCssChange: (String) -> Unit,
    onSelectColumnGapPercent: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var cssExpanded by rememberSaveable { mutableStateOf(style.customCss.isNotBlank()) }
    val cssWarning = remember(style.customCss) {
        BilingualStyleCss.validateCustomCss(style.customCss)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Placement
        Text(
            text = "Posição da tradução",
            fontSize = 12.sp,
            color = BookconverterTheme.colors.textSecondary,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BilingualPlacement.entries.forEach { placement ->
                AdaptiveSelectablePill(
                    label = placement.displayLabel(),
                    selected = style.placement == placement,
                    onClick = { onSelectPlacement(placement) },
                    enabled = enabled,
                    shape = RoundedCornerShape(8.dp),
                    unselectedContainerColor = BookconverterTheme.colors.surface,
                    fontSize = 13.sp,
                    selectedTextColor = BookconverterTheme.colors.textPrimary,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }

        if (style.placement.isSideBySide) {
            Spacer(Modifier.height(10.dp))
            BilingualColumnGapSection(
                selectedGapPercent = style.columnGapPercent,
                enabled = enabled,
                onSelectGapPercent = onSelectColumnGapPercent,
            )
        }

        Spacer(Modifier.height(10.dp))

        // Curated style presets
        Text(
            text = "Estilo visual",
            fontSize = 12.sp,
            color = BookconverterTheme.colors.textSecondary,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BilingualStylePreset.entries.forEach { preset ->
                AdaptiveSelectablePill(
                    label = preset.displayLabel(),
                    selected = style.preset == preset,
                    onClick = { onSelectPreset(preset) },
                    enabled = enabled,
                    shape = RoundedCornerShape(8.dp),
                    unselectedContainerColor = BookconverterTheme.colors.surface,
                    fontSize = 13.sp,
                    selectedTextColor = BookconverterTheme.colors.textPrimary,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Color swatches
        BilingualColorSwatchSection(
            title = "Cor da tradução",
            options = TRANSLATED_COLOR_SWATCHES,
            selectedHex = BilingualStyleCss.sanitizeHexColor(style.translatedColorHex),
            enabled = enabled,
            onSelect = onSelectTranslatedColor,
        )

        Spacer(Modifier.height(8.dp))

        BilingualColorSwatchSection(
            title = "Cor do original",
            options = ORIGINAL_COLOR_SWATCHES,
            selectedHex = BilingualStyleCss.sanitizeHexColor(style.originalColorHex),
            enabled = enabled,
            onSelect = onSelectOriginalColor,
        )

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = BookconverterTheme.colors.stroke)
        Spacer(Modifier.height(6.dp))

        // Collapsible custom CSS
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                .clip(RoundedCornerShape(8.dp))
                .semantics {
                    stateDescription = if (cssExpanded) "Expandido" else "Recolhido"
                }
                .clickable(enabled = enabled, role = Role.Button) { cssExpanded = !cssExpanded }
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "CSS personalizado (avançado)",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = BookconverterTheme.colors.textPrimary,
            )
            Text(
                text = if (cssExpanded) "Ocultar" else "Expandir",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = BookconverterTheme.colors.accentText,
            )
        }

        if (cssExpanded) {
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = style.customCss,
                onValueChange = onCustomCssChange,
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bilingual_custom_css_field"),
                placeholder = {
                    Text(
                        text = "Ex.: font-style: italic; letter-spacing: 0.02em;",
                        fontSize = 12.sp,
                        color = BookconverterTheme.colors.textTertiary,
                    )
                },
                colors = bookconverterTextFieldColors(),
                maxLines = 4,
                shape = RoundedCornerShape(8.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Declarações aplicadas apenas aos parágrafos traduzidos, sem alterar o restante do livro.",
                fontSize = 11.sp,
                color = BookconverterTheme.colors.textTertiary,
            )
            if (cssWarning != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = cssWarning,
                    fontSize = 11.sp,
                    color = BookconverterTheme.colors.warning,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BilingualColumnGapSection(
    selectedGapPercent: Int,
    enabled: Boolean,
    onSelectGapPercent: (Int) -> Unit,
) {
    val normalized = BilingualStyleConfig.clampColumnGapPercent(selectedGapPercent)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bilingual_column_gap_section"),
    ) {
        Text(
            text = "Espaço entre colunas",
            fontSize = 12.sp,
            color = BookconverterTheme.colors.textSecondary,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            COLUMN_GAP_OPTIONS.forEach { gap ->
                AdaptiveSelectablePill(
                    label = "$gap%",
                    selected = normalized == gap,
                    onClick = { onSelectGapPercent(gap) },
                    enabled = enabled,
                    shape = RoundedCornerShape(8.dp),
                    unselectedContainerColor = BookconverterTheme.colors.surface,
                    fontSize = 13.sp,
                    selectedTextColor = BookconverterTheme.colors.textPrimary,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BilingualColorSwatchSection(
    title: String,
    options: List<ColorSwatchOption>,
    selectedHex: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            fontSize = 12.sp,
            color = BookconverterTheme.colors.textSecondary,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { option ->
                val normalized = BilingualStyleCss.sanitizeHexColor(option.hex)
                val isSelected = selectedHex == normalized
                val swatchColor = parseHexColorOrNull(normalized)
                val borderColor = if (isSelected) {
                    BookconverterTheme.colors.accent
                } else {
                    BookconverterTheme.colors.stroke
                }
                val bgColor = if (isSelected) {
                    BookconverterTheme.colors.accentSoft
                } else {
                    BookconverterTheme.colors.surface
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = bgColor,
                    border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor),
                    modifier = Modifier
                        .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                        .clip(RoundedCornerShape(999.dp))
                        .selectable(
                            selected = isSelected,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { onSelect(normalized) },
                        )
                        .semantics {
                            contentDescription = "$title: ${option.label}"
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (swatchColor != null) {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor)
                                    .border(1.dp, BookconverterTheme.colors.stroke, CircleShape),
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = option.label,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = BookconverterTheme.colors.textPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BilingualLivePreview(style: BilingualStyleConfig) {
    val cues = remember(style.customCss) { parseCustomCssPreviewCues(style.customCss) }
    val palette = remember(style, cues) { resolveBilingualPreviewPalette(style, cues) }
    val transItalic = cues.italic ?: (style.preset == BilingualStylePreset.ITALIC_SUBTLE)
    val transWeight = if (cues.bold == true) FontWeight.SemiBold else FontWeight.Normal

    val originalParagraph: @Composable () -> Unit = {
        Text(
            text = "Call me Ishmael. Some years ago—never mind how long precisely...",
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = palette.origColor,
        )
    }

    val translatedParagraph: @Composable () -> Unit = {
        val borderColor = Color(0xFF888888)
        val accentBorderColor = Color(0xFF666666)
        val blockModifier = when (style.preset) {
            BilingualStylePreset.CLASSIC_BORDER ->
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val strokePx = 2.dp.toPx()
                        drawLine(
                            color = borderColor,
                            start = Offset(strokePx / 2f, 0f),
                            end = Offset(strokePx / 2f, size.height),
                            strokeWidth = strokePx,
                        )
                    }
                    .padding(start = 10.dp)
            BilingualStylePreset.INDENTED_CARD ->
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, borderColor.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .drawBehind {
                        val strokePx = 3.dp.toPx()
                        drawLine(
                            color = accentBorderColor,
                            start = Offset(strokePx / 2f, 0f),
                            end = Offset(strokePx / 2f, size.height),
                            strokeWidth = strokePx,
                        )
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            BilingualStylePreset.ITALIC_SUBTLE,
            BilingualStylePreset.MINIMAL,
            -> Modifier.fillMaxWidth()
        }

        Box(modifier = blockModifier) {
            Text(
                text = "Chame-me de Ismael. Há alguns anos — não importa exatamente quantos...",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontStyle = if (transItalic) FontStyle.Italic else FontStyle.Normal,
                fontWeight = transWeight,
                color = palette.transColor,
                modifier = Modifier.alpha(palette.transAlpha),
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bilingual_style_preview")
            .clip(RoundedCornerShape(8.dp))
            .background(palette.surface)
            .border(1.dp, palette.stroke, RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (style.placement) {
            BilingualPlacement.BELOW -> {
                originalParagraph()
                translatedParagraph()
            }
            BilingualPlacement.ABOVE -> {
                translatedParagraph()
                originalParagraph()
            }
            BilingualPlacement.RIGHT,
            BilingualPlacement.LEFT,
            -> {
                val gap = BilingualStyleConfig.clampColumnGapPercent(style.columnGapPercent)
                val colWeight = (100 - gap) / 2f
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(modifier = Modifier.weight(colWeight)) {
                        if (style.placement == BilingualPlacement.LEFT) {
                            translatedParagraph()
                        } else {
                            originalParagraph()
                        }
                    }
                    if (gap > 0) {
                        Spacer(modifier = Modifier.weight(gap.toFloat()))
                    }
                    Box(modifier = Modifier.weight(colWeight)) {
                        if (style.placement == BilingualPlacement.LEFT) {
                            originalParagraph()
                        } else {
                            translatedParagraph()
                        }
                    }
                }
            }
        }
    }
}
