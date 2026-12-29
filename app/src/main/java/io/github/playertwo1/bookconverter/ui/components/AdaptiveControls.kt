package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.bookconverterCheckboxColors
import androidx.compose.material3.Surface as M3Surface

object AdaptiveControlsDefaults {
    val MinTouchTargetHeight: Dp = 48.dp
    val DefaultButtonMinHeight: Dp = 52.dp
    val ProminentButtonMinHeight: Dp = 56.dp
    val ButtonContentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    val FilterPillContentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
}

/**
 * Outlined action button that enforces at least a 48dp touch target and expands
 * vertically with generous padding so labels never clip at large font scales.
 */
@Composable
fun AdaptiveOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = AdaptiveControlsDefaults.DefaultButtonMinHeight,
    shape: Shape = RoundedCornerShape(16.dp),
    border: BorderStroke? = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(
        containerColor = BookconverterTheme.colors.surface,
        contentColor = BookconverterTheme.colors.textPrimary,
    ),
    contentPadding: PaddingValues = AdaptiveControlsDefaults.ButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(
            minHeight = minHeight.coerceAtLeast(AdaptiveControlsDefaults.MinTouchTargetHeight),
        ),
        enabled = enabled,
        shape = shape,
        border = border,
        colors = colors,
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * Pill-shaped filter tab with selectable semantics and a guaranteed 48dp minimum
 * touch target height that scales cleanly with system font sizes.
 */
@Composable
fun AdaptiveFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(50),
    unselectedContainerColor: Color = BookconverterTheme.colors.surface,
    selectedContentColor: Color = BookconverterTheme.colors.accentText,
    unselectedContentColor: Color = BookconverterTheme.colors.textSecondary,
    contentPadding: PaddingValues = AdaptiveControlsDefaults.FilterPillContentPadding,
) {
    val themeColors = BookconverterTheme.colors
    val bgColor = if (selected) themeColors.accentSoft else unselectedContainerColor
    val borderColor = if (selected) themeColors.accent else themeColors.stroke
    val textColor = if (selected) selectedContentColor else unselectedContentColor
    M3Surface(
        modifier = modifier
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .clip(shape)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            ),
        color = bgColor,
        shape = shape,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                .padding(contentPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = textColor,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

/**
 * Mutually exclusive option row with radio-button selectable semantics and a
 * guaranteed 48dp minimum touch target height. Place inside a container with
 * [Modifier.selectableGroup].
 */
@Composable
fun AdaptiveSelectableOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    trailingContent: (@Composable RowScope.() -> Unit)? = {
        if (selected) {
            Icon(
                imageVector = EditorialIcons.Check,
                contentDescription = null,
                tint = BookconverterTheme.colors.accentText,
                modifier = Modifier
                    .size(18.dp)
                    .clearAndSetSemantics {},
            )
        }
    },
) {
    val themeColors = BookconverterTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .clip(shape)
            .background(if (selected) themeColors.accentSoft else themeColors.field)
            .border(
                width = 1.dp,
                color = if (selected) themeColors.accent else themeColors.stroke,
                shape = shape,
            )
            .selectable(
                selected = selected,
                enabled = enabled,
                role = role,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = if (selected) themeColors.textPrimary else themeColors.textSecondary,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        )
        trailingContent?.invoke(this)
    }
}

/**
 * Wrapping flow container that groups mutually exclusive [AdaptiveSelectablePill]
 * controls with [Modifier.selectableGroup].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdaptiveSelectablePillGroup(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(8.dp),
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/**
 * Mutually exclusive selectable pill with radio-button semantics and a guaranteed
 * 48dp minimum touch target height.
 */
@Composable
fun AdaptiveSelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    contentDescription: String? = null,
    shape: Shape = RoundedCornerShape(12.dp),
    unselectedContainerColor: Color = BookconverterTheme.colors.field,
    fontSize: TextUnit = 12.sp,
    maxLines: Int = 2,
    selectedTextColor: Color = BookconverterTheme.colors.textPrimary,
    unselectedTextColor: Color = BookconverterTheme.colors.textSecondary,
    selectedFontWeight: FontWeight = FontWeight.SemiBold,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
) {
    val themeColors = BookconverterTheme.colors
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .clip(shape)
            .background(if (selected) themeColors.accentSoft else unselectedContainerColor)
            .border(
                width = 1.dp,
                color = if (selected) themeColors.accent else themeColors.stroke,
                shape = shape,
            )
            .selectable(
                selected = selected,
                enabled = enabled,
                role = role,
                onClick = onClick,
            )
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            )
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) selectedTextColor else unselectedTextColor,
            fontSize = fontSize,
            fontWeight = if (selected) selectedFontWeight else FontWeight.Normal,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Status-aware chip for mutually exclusive selection (e.g. model or active review page)
 * exposing [Modifier.selectable] and optional [stateDescription].
 */
@Composable
fun AdaptiveSelectableChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    statusDotColor: Color? = null,
    statusDescription: String? = null,
) {
    val themeColors = BookconverterTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .defaultMinSize(
                minWidth = AdaptiveControlsDefaults.MinTouchTargetHeight,
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
            )
            .clip(shape)
            .background(if (selected) themeColors.accentSoft else themeColors.field)
            .border(
                width = 1.dp,
                color = if (selected) themeColors.accent else themeColors.stroke,
                shape = shape,
            )
            .selectable(
                selected = selected,
                enabled = enabled,
                role = role,
                onClick = onClick,
            )
            .then(
                if (statusDescription != null) {
                    Modifier.semantics { stateDescription = statusDescription }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        AdaptiveChipContent(
            label = label,
            active = selected,
            statusDotColor = statusDotColor,
        )
    }
}

/**
 * Status-aware chip for multi-select toggles (e.g. selecting pages to transcribe)
 * exposing [Modifier.toggleable] and optional [stateDescription].
 */
@Composable
fun AdaptiveToggleChip(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Checkbox,
    statusDotColor: Color? = null,
    statusDescription: String? = null,
    singleLine: Boolean = true,
) {
    val themeColors = BookconverterTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .defaultMinSize(
                minWidth = AdaptiveControlsDefaults.MinTouchTargetHeight,
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
            )
            .clip(shape)
            .background(if (checked) themeColors.accentSoft else themeColors.field)
            .border(
                width = 1.dp,
                color = if (checked) themeColors.accent else themeColors.stroke,
                shape = shape,
            )
            .toggleable(
                value = checked,
                enabled = enabled,
                role = role,
                onValueChange = onCheckedChange,
            )
            .then(
                if (statusDescription != null) {
                    Modifier.semantics { stateDescription = statusDescription }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        AdaptiveChipContent(
            label = label,
            active = checked,
            statusDotColor = statusDotColor,
            singleLine = singleLine,
        )
    }
}

@Composable
private fun AdaptiveChipContent(
    label: String,
    active: Boolean,
    statusDotColor: Color?,
    singleLine: Boolean = true,
) {
    val themeColors = BookconverterTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (statusDotColor != null) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(statusDotColor))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = label,
            color = if (active) themeColors.textPrimary else themeColors.textSecondary,
            fontSize = 15.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            softWrap = !singleLine,
            maxLines = if (singleLine) 1 else Int.MAX_VALUE,
            overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip,
        )
    }
}

/**
 * Single-focus-target checkbox row with [Modifier.toggleable] and a non-interactive
 * child [Checkbox] (`onCheckedChange = null`) so TalkBack announces one merged node.
 */
@Composable
fun AdaptiveCheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    spacing: Dp = 8.dp,
    checkboxColors: CheckboxColors = bookconverterCheckboxColors(),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = checkboxColors,
        )
        if (spacing > 0.dp) {
            Spacer(Modifier.width(spacing))
        }
        content()
    }
}

/**
 * Single-focus-target switch row with [Modifier.toggleable] and a non-interactive
 * child [Switch] (`onCheckedChange = null`) so TalkBack announces one merged node.
 */
@Composable
fun AdaptiveSwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    spacing: Dp = 12.dp,
    switchColors: SwitchColors = SwitchDefaults.colors(
        checkedThumbColor = BookconverterTheme.colors.textPrimary,
        checkedTrackColor = BookconverterTheme.colors.accent,
        uncheckedThumbColor = BookconverterTheme.colors.textSecondary,
        uncheckedTrackColor = BookconverterTheme.colors.field,
        disabledCheckedTrackColor = BookconverterTheme.colors.accent.copy(alpha = 0.5f),
        disabledUncheckedTrackColor = BookconverterTheme.colors.field.copy(alpha = 0.5f),
        disabledUncheckedThumbColor = BookconverterTheme.colors.textTertiary,
    ),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        if (spacing > 0.dp) {
            Spacer(Modifier.width(spacing))
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = switchColors,
        )
    }
}

internal fun shouldStackExportControls(
    maxWidthDp: Float,
    fontScale: Float,
    minTwoColumnWidthDp: Float = 300f,
    maxTwoColumnFontScale: Float = 1.15f,
): Boolean = maxWidthDp < minTwoColumnWidthDp || fontScale > maxTwoColumnFontScale

/**
 * Displays two controls side-by-side when space allows and stacks them
 * vertically on narrow widths or elevated font scales to prevent cramped labels.
 */
@Composable
fun AdaptiveTwoColumnRow(
    modifier: Modifier = Modifier,
    minTwoColumnWidth: Dp = 300.dp,
    maxTwoColumnFontScale: Float = 1.15f,
    spacing: Dp = 10.dp,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val stackVertically = shouldStackExportControls(
            maxWidthDp = maxWidth.value,
            fontScale = fontScale,
            minTwoColumnWidthDp = minTwoColumnWidth.value,
            maxTwoColumnFontScale = maxTwoColumnFontScale,
        )
        if (stackVertically) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
            ) {
                first(Modifier.weight(1f))
                second(Modifier.weight(1f))
            }
        }
    }
}

/**
 * Dropdown trigger row enforcing a 48dp minimum touch target height, TalkBack
 * expanded/collapsed [stateDescription], flexible label/value column, and a
 * decorative action cue hidden from accessibility services.
 */
@Composable
fun AdaptiveDropdownSelectorRow(
    label: String,
    expanded: Boolean,
    onClick: () -> Unit,
    onClickLabel: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showActionCue: Boolean = true,
    actionCueText: String = "Trocar ▾",
    valueContent: @Composable () -> Unit,
) {
    val themeColors = BookconverterTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .clip(RoundedCornerShape(8.dp))
            .semantics {
                stateDescription = if (expanded) "Expandido" else "Recolhido"
            }
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = onClickLabel,
                onClick = onClick,
            )
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = label,
                color = themeColors.textSecondary,
                fontSize = 13.sp,
            )
            valueContent()
        }
        if (showActionCue) {
            Text(
                text = actionCueText,
                color = if (enabled) themeColors.accentText else themeColors.textTertiary,
                fontSize = 13.sp,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

/**
 * Dropdown menu item with [selected] accessibility semantics, accent foreground
 * styling, and a decorative checkmark indicator for the active choice.
 */
@Composable
fun AdaptiveSelectableDropdownMenuItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    val themeColors = BookconverterTheme.colors
    DropdownMenuItem(
        text = {
            Column {
                Text(
                    text = label,
                    color = if (selected) themeColors.accentText else themeColors.textPrimary,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = themeColors.textSecondary,
                        fontSize = 11.sp,
                    )
                }
            }
        },
        trailingIcon = if (selected) {
            {
                Icon(
                    imageVector = EditorialIcons.Check,
                    contentDescription = null,
                    tint = themeColors.accentText,
                    modifier = Modifier
                        .size(18.dp)
                        .clearAndSetSemantics {},
                )
            }
        } else {
            null
        },
        onClick = onClick,
        modifier = modifier
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .semantics { this.selected = selected },
        enabled = enabled,
    )
}
