package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme

object AdaptiveControlsDefaults {
    val MinTouchTargetHeight: Dp = 48.dp
    val DefaultButtonMinHeight: Dp = 52.dp
    val ProminentButtonMinHeight: Dp = 56.dp
    val ButtonContentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    val FilterPillContentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
}

/**
 * Primary action button that enforces at least a 48dp touch target and expands
 * vertically with generous padding so labels never clip at large font scales.
 */
@Composable
fun AdaptivePrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = AdaptiveControlsDefaults.DefaultButtonMinHeight,
    shape: Shape = RoundedCornerShape(16.dp),
    colors: ButtonColors = ButtonDefaults.buttonColors(
        containerColor = BookconverterTheme.colors.accent,
        contentColor = BookconverterTheme.colors.onAccent,
        disabledContainerColor = BookconverterTheme.colors.field,
        disabledContentColor = BookconverterTheme.colors.textTertiary,
    ),
    contentPadding: PaddingValues = AdaptiveControlsDefaults.ButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(
            minHeight = minHeight.coerceAtLeast(AdaptiveControlsDefaults.MinTouchTargetHeight),
        ),
        enabled = enabled,
        shape = shape,
        colors = colors,
        contentPadding = contentPadding,
        content = content,
    )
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
 * Pill-shaped filter chip with a guaranteed 48dp minimum touch target height
 * that scales cleanly with system font sizes.
 */
@Composable
fun AdaptiveFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BookconverterTheme.colors
    val bgColor = if (selected) colors.accentSoft else colors.surface
    val borderColor = if (selected) colors.accent else colors.stroke
    val textColor = if (selected) colors.accent else colors.textSecondary
    M3Surface(
        modifier = modifier
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .clip(RoundedCornerShape(50))
            .clickable(role = Role.Tab, onClick = onClick),
        color = bgColor,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                .padding(AdaptiveControlsDefaults.FilterPillContentPadding),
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
