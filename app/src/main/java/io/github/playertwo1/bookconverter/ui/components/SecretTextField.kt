package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors

/**
 * Shared secret input field styled with [BookconverterTheme] tokens and a 48dp
 * trailing visibility toggle. Visibility state stays in plain [remember] so
 * sensitive input never enters saved instance state.
 */
@Composable
fun SecretTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    imeAction: ImeAction = ImeAction.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    supportingText: (@Composable () -> Unit)? = null,
) {
    // Plain remember (never rememberSaveable) so visibility resets to masked on recreation.
    var visible by remember { mutableStateOf(false) }
    val toggleLabel = if (visible) "Ocultar" else "Mostrar"
    val iconColor = if (isError) {
        BookconverterTheme.colors.danger
    } else if (enabled) {
        BookconverterTheme.colors.textSecondary
    } else {
        BookconverterTheme.colors.textTertiary
    }

    val visualTransformation = when {
        visible -> VisualTransformation.None
        singleLine -> PasswordVisualTransformation()
        else -> LinePreservingPasswordVisualTransformation()
    }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        enabled = enabled,
        isError = isError,
        supportingText = supportingText,
        visualTransformation = visualTransformation,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            imeAction = imeAction,
        ),
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        colors = bookconverterTextFieldColors(),
        trailingIcon = {
            Box(
                modifier = Modifier
                    .defaultMinSize(
                        minWidth = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    )
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = toggleLabel,
                        onClick = { visible = !visible },
                    )
                    .semantics { contentDescription = toggleLabel },
                contentAlignment = Alignment.Center,
            ) {
                SecretVisibilityIcon(
                    visible = visible,
                    tint = iconColor,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
    )
}

@Composable
private fun SecretVisibilityIcon(
    visible: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val strokeWidth = 1.8.dp.toPx()
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        val cy = h / 2f

        val eyePath = Path().apply {
            moveTo(w * 0.08f, cy)
            quadraticTo(w * 0.5f, h * 0.12f, w * 0.92f, cy)
            quadraticTo(w * 0.5f, h * 0.88f, w * 0.08f, cy)
            close()
        }
        drawPath(path = eyePath, color = tint, style = stroke)
        drawCircle(
            color = tint,
            radius = minOf(w, h) * 0.16f,
            center = Offset(w / 2f, cy),
            style = stroke,
        )
        if (visible) {
            drawLine(
                color = tint,
                start = Offset(w * 0.18f, h * 0.82f),
                end = Offset(w * 0.82f, h * 0.18f),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
        }
    }
}
