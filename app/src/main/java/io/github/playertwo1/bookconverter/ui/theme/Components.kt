package io.github.playertwo1.bookconverter.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults

@Composable
fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = AdaptiveControlsDefaults.DefaultButtonMinHeight,
    shape: Shape = RoundedCornerShape(12.dp),
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = AdaptiveControlsDefaults.ButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val themeColors = BookconverterTheme.colors
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(
            minHeight = minHeight.coerceAtLeast(AdaptiveControlsDefaults.MinTouchTargetHeight),
        ),
        enabled = enabled,
        shape = shape,
        colors = colors ?: ButtonDefaults.buttonColors(
            containerColor = themeColors.accent,
            contentColor = themeColors.onAccent,
            disabledContainerColor = themeColors.field,
            disabledContentColor = themeColors.textTertiary,
        ),
        contentPadding = contentPadding,
        content = content,
    )
}

@Composable
fun DangerButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = AdaptiveControlsDefaults.DefaultButtonMinHeight,
    shape: Shape = RoundedCornerShape(12.dp),
    contentPadding: PaddingValues = AdaptiveControlsDefaults.ButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = BookconverterTheme.colors
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(
            minHeight = minHeight.coerceAtLeast(AdaptiveControlsDefaults.MinTouchTargetHeight),
        ),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.danger,
            contentColor = colors.onDanger,
            disabledContainerColor = colors.field,
            disabledContentColor = colors.textTertiary,
        ),
        contentPadding = contentPadding,
        content = content,
    )
}

@Composable
fun DestructiveConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Cancelar",
    secondaryMessage: String? = null,
) {
    val colors = BookconverterTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        shape = RoundedCornerShape(16.dp),
        title = {
            Text(
                text = title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
            )
        },
        text = {
            Column {
                Text(
                    text = message,
                    color = colors.textSecondary,
                    fontSize = 14.sp,
                )
                if (!secondaryMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = secondaryMessage,
                        color = colors.textTertiary,
                        fontSize = 13.sp,
                    )
                }
            }
        },
        confirmButton = {
            DangerButton(onClick = onConfirm) {
                Text(confirmLabel, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.textSecondary),
            ) {
                Text(dismissLabel)
            }
        },
    )
}

@Composable
fun WarningBanner(
    message: String,
    modifier: Modifier = Modifier,
    containerColor: Color = BookconverterTheme.colors.warningSoft,
    contentColor: Color = BookconverterTheme.colors.warning,
    accentBorderColor: Color = contentColor,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(12.dp))
            .background(containerColor),
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(accentBorderColor),
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, contentColor, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "!",
                    color = contentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 12.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = message,
                color = contentColor,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun bookconverterCheckboxColors(
    checkedColor: Color = BookconverterTheme.colors.accent,
    checkmarkColor: Color = if (checkedColor == BookconverterTheme.colors.positive) {
        BookconverterTheme.colors.onPositive
    } else {
        BookconverterTheme.colors.onAccent
    },
): CheckboxColors {
    val colors = BookconverterTheme.colors
    return CheckboxDefaults.colors(
        checkedColor = checkedColor,
        uncheckedColor = colors.textSecondary,
        checkmarkColor = checkmarkColor,
        disabledCheckedColor = checkedColor.copy(alpha = 0.5f),
        disabledUncheckedColor = colors.textTertiary,
    )
}

@Composable
fun bookconverterSwitchColors(): SwitchColors {
    val colors = BookconverterTheme.colors
    return SwitchDefaults.colors(
        checkedThumbColor = colors.onAccent,
        checkedTrackColor = colors.accent,
        checkedBorderColor = colors.accent,
        uncheckedThumbColor = colors.textSecondary,
        uncheckedTrackColor = colors.field,
        uncheckedBorderColor = colors.textSecondary,
        disabledCheckedThumbColor = colors.onAccent.copy(alpha = 0.7f),
        disabledCheckedTrackColor = colors.accent.copy(alpha = 0.5f),
        disabledCheckedBorderColor = colors.accent.copy(alpha = 0.5f),
        disabledUncheckedThumbColor = colors.textTertiary,
        disabledUncheckedTrackColor = colors.field.copy(alpha = 0.5f),
        disabledUncheckedBorderColor = colors.textTertiary.copy(alpha = 0.5f),
    )
}

@Composable
fun bookconverterTextFieldColors(
    containerColor: Color = Color.Transparent,
    placeholderColor: Color = BookconverterTheme.colors.textSecondary,
    labelColor: Color = BookconverterTheme.colors.textSecondary,
    cursorColor: Color = BookconverterTheme.colors.accent,
): TextFieldColors {
    val colors = BookconverterTheme.colors
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = colors.stroke,
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        focusedLabelColor = labelColor,
        unfocusedLabelColor = labelColor,
        focusedPlaceholderColor = placeholderColor,
        unfocusedPlaceholderColor = placeholderColor,
        focusedContainerColor = containerColor,
        unfocusedContainerColor = containerColor,
        cursorColor = cursorColor,
    )
}
