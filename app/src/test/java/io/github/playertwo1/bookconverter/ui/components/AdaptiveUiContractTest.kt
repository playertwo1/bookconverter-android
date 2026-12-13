package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AdaptiveUiContractTest {

    @Test
    fun adaptiveControlsEnforce48dpMinimumTouchTargets() {
        assertTrue(
            "MinTouchTargetHeight must be at least 48dp",
            AdaptiveControlsDefaults.MinTouchTargetHeight >= 48.dp,
        )
        assertTrue(
            "DefaultButtonMinHeight must be at least 48dp",
            AdaptiveControlsDefaults.DefaultButtonMinHeight >= 48.dp,
        )
        assertTrue(
            "ProminentButtonMinHeight must be at least 48dp",
            AdaptiveControlsDefaults.ProminentButtonMinHeight >= 48.dp,
        )
        assertTrue(
            "ButtonContentPadding should include generous vertical padding",
            AdaptiveControlsDefaults.ButtonContentPadding.calculateTopPadding() >= 10.dp &&
                AdaptiveControlsDefaults.ButtonContentPadding.calculateBottomPadding() >= 10.dp,
        )
        assertTrue(
            "FilterPillContentPadding should include vertical padding",
            AdaptiveControlsDefaults.FilterPillContentPadding.calculateTopPadding() >= 8.dp &&
                AdaptiveControlsDefaults.FilterPillContentPadding.calculateBottomPadding() >= 8.dp,
        )
    }

    @Test
    fun mainActivityDeclaresAdjustResizeInManifest() {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        )
        val manifest = candidates.firstOrNull { it.isFile }
            ?: error("AndroidManifest.xml not found from working directory ${File(".").absolutePath}")
        val xml = manifest.readText()
        assertTrue(
            "MainActivity must declare android:windowSoftInputMode=\"adjustResize\"",
            xml.contains("android:windowSoftInputMode=\"adjustResize\""),
        )
    }
}
