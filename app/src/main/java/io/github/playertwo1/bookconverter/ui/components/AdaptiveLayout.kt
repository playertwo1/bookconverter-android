package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme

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
