package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.Serif

/**
 * Shared edge-to-edge inset modifier applying status bar, display cutout,
 * navigation bar, and IME padding while consuming applied system bar insets
 * so bottom navigation bar insets and top cutout insets are never double-applied.
 */
@Composable
fun Modifier.adaptiveScreenInsets(
    includeStatusBars: Boolean = true,
    includeDisplayCutout: Boolean = true,
    includeNavigationBars: Boolean = true,
    includeIme: Boolean = true,
): Modifier {
    var result = this
    if (includeStatusBars) {
        result = result
            .statusBarsPadding()
            .consumeWindowInsets(WindowInsets.statusBars)
    }
    if (includeDisplayCutout) {
        result = result
            .displayCutoutPadding()
            .consumeWindowInsets(WindowInsets.displayCutout)
    }
    if (includeNavigationBars) {
        result = result
            .navigationBarsPadding()
            .consumeWindowInsets(WindowInsets.navigationBars)
    }
    if (includeIme) {
        result = result
            .imePadding()
            .consumeWindowInsets(WindowInsets.ime)
    }
    return result
}

/**
 * Shared full-screen container that paints [backgroundColor] edge-to-edge behind
 * system bars and applies [adaptiveScreenInsets] to its [content].
 */
@Composable
fun AdaptiveInsetContainer(
    modifier: Modifier = Modifier,
    backgroundColor: Color = BookconverterTheme.colors.background,
    includeStatusBars: Boolean = true,
    includeDisplayCutout: Boolean = true,
    includeNavigationBars: Boolean = true,
    includeIme: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundColor)
            .adaptiveScreenInsets(
                includeStatusBars = includeStatusBars,
                includeDisplayCutout = includeDisplayCutout,
                includeNavigationBars = includeNavigationBars,
                includeIme = includeIme,
            ),
        content = content,
    )
}

private val MinPinnedHeaderViewportHeight = 300.dp

/**
 * Shared themed form dialog wrapping Material 3 [AlertDialog] with a vertically
 * scrollable content [Column] so multi-field forms and validation messages stay
 * reachable when the soft keyboard is open, in landscape mode, or at large font
 * scales, while keeping the title and action buttons pinned.
 *
 * When [pinnedHeader] is provided, it stays pinned above the scrollable [content]
 * on standard portrait heights and falls back to scrolling with [content] on very
 * short viewports (such as landscape or when the IME is open).
 *
 * Do not nest a scrollable [androidx.compose.foundation.lazy.LazyColumn] inside
 * [content]; list-picker dialogs should keep their own bounded list layout.
 */
@Composable
fun AdaptiveFormDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String = "Cancelar",
    dismissButton: (@Composable () -> Unit)? = {
        TextButton(
            onClick = onDismissRequest,
            colors = ButtonDefaults.textButtonColors(
                contentColor = BookconverterTheme.colors.textSecondary,
            ),
            modifier = Modifier.defaultMinSize(
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
            ),
        ) {
            Text(dismissLabel)
        }
    },
    scrollState: ScrollState = rememberScrollState(),
    contentModifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(),
    pinnedHeader: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = BookconverterTheme.colors
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        shape = RoundedCornerShape(16.dp),
        properties = properties,
        title = {
            Text(
                text = title,
                fontFamily = Serif,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
            )
        },
        text = {
            if (pinnedHeader == null) {
                Column(
                    modifier = contentModifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState),
                    content = content,
                )
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    if (maxHeight >= MinPinnedHeaderViewportHeight) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            pinnedHeader()
                            Column(
                                modifier = contentModifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .verticalScroll(scrollState),
                                content = content,
                            )
                        }
                    } else {
                        Column(
                            modifier = contentModifier
                                .fillMaxWidth()
                                .verticalScroll(scrollState),
                        ) {
                            pinnedHeader()
                            content()
                        }
                    }
                }
            }
        },
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}
