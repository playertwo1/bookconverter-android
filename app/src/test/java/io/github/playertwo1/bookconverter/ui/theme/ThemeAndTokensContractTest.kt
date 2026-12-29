package io.github.playertwo1.bookconverter.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class ThemeAndTokensContractTest {

    private fun srgbChannelToLinear(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun relativeLuminance(color: Color): Double {
        val r = srgbChannelToLinear(color.red)
        val g = srgbChannelToLinear(color.green)
        val b = srgbChannelToLinear(color.blue)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    @Test
    fun darkAndLightThemesMeetWcagTextContrast() {
        val themes = listOf("AMOLED" to DarkBookconverterColors, "LIGHT" to LightBookconverterColors)
        themes.forEach { (name, palette) ->
            val bgPrimary = contrastRatio(palette.textPrimary, palette.background)
            val surfacePrimary = contrastRatio(palette.textPrimary, palette.surface)
            val bgSecondary = contrastRatio(palette.textSecondary, palette.background)
            val surfaceSecondary = contrastRatio(palette.textSecondary, palette.surface)

            assertTrue("$name textPrimary on background ($bgPrimary) must be >= 4.5", bgPrimary >= 4.5)
            assertTrue("$name textPrimary on surface ($surfacePrimary) must be >= 4.5", surfacePrimary >= 4.5)
            assertTrue("$name textSecondary on background ($bgSecondary) must be >= 4.5", bgSecondary >= 4.5)
            assertTrue("$name textSecondary on surface ($surfaceSecondary) must be >= 4.5", surfaceSecondary >= 4.5)

            val accentOnSurface = contrastRatio(palette.accentText, palette.surface)
            val onAccentContrast = contrastRatio(palette.onAccent, palette.accent)
            assertTrue("$name accentText on surface ($accentOnSurface) must be >= 3.0", accentOnSurface >= 3.0)
            assertTrue("$name onAccent on accent ($onAccentContrast) must be >= 3.0", onAccentContrast >= 3.0)
        }
    }

    @Test
    fun motionDurationsStayWithinEditorialBoundsAndRespectReducedMotion() {
        val motion = BookconverterMotion()
        assertTrue(motion.fastFeedbackMs in 100..150)
        assertTrue(motion.stateChangeMs in 120..180)
        assertTrue(motion.expansionMs in 180..240)
        assertTrue(motion.navigationMs in 200..300)

        assertEquals(0, motion.durationOrZero(motion.fastFeedbackMs, reducedMotion = true))
        assertEquals(0, motion.durationOrZero(motion.stateChangeMs, reducedMotion = true))
        assertEquals(0, motion.durationOrZero(motion.expansionMs, reducedMotion = true))
        assertEquals(0, motion.durationOrZero(motion.navigationMs, reducedMotion = true))

        assertEquals(motion.stateChangeMs, motion.durationOrZero(motion.stateChangeMs, reducedMotion = false))
        assertEquals(motion.navigationMs, motion.durationOrZero(motion.navigationMs, reducedMotion = false))
    }

    @Test
    fun extractCoverMonogramHandlesSimpleAccentedSpacedAndEmptyTitles() {
        assertEquals("DU", extractCoverMonogram("Dune"))
        assertEquals("TH", extractCoverMonogram("The Hobbit"))
        assertEquals("ÁV", extractCoverMonogram("Água Viva"))
        assertEquals("ÓP", extractCoverMonogram("Ópera"))
        assertEquals("MD", extractCoverMonogram("  Maré   de  Vidro  "))
        assertEquals("OA", extractCoverMonogram("«O Alienista»"))
        assertEquals("?", extractCoverMonogram(""))
        assertEquals("?", extractCoverMonogram("   "))
        assertEquals("?", extractCoverMonogram("---"))
    }

    @Test
    fun resolveIsDarkRespectsAllAppThemeModes() {
        assertTrue(resolveIsDark(AppThemeMode.AMOLED, systemInDarkTheme = false))
        assertTrue(resolveIsDark(AppThemeMode.AMOLED, systemInDarkTheme = true))

        assertFalse(resolveIsDark(AppThemeMode.LIGHT, systemInDarkTheme = false))
        assertFalse(resolveIsDark(AppThemeMode.LIGHT, systemInDarkTheme = true))

        assertFalse(resolveIsDark(AppThemeMode.SYSTEM, systemInDarkTheme = false))
        assertTrue(resolveIsDark(AppThemeMode.SYSTEM, systemInDarkTheme = true))
    }

    @Test
    fun centralizedSpacingElevationAndTypographyTokensMatchContract() {
        val spacing = BookconverterSpacing()
        assertEquals(4.dp, spacing.xxs)
        assertEquals(8.dp, spacing.xs)
        assertEquals(12.dp, spacing.sm)
        assertEquals(16.dp, spacing.md)
        assertEquals(20.dp, spacing.lg)
        assertEquals(24.dp, spacing.xl)
        assertEquals(32.dp, spacing.xxl)
        assertEquals(48.dp, spacing.touchTarget)
        assertEquals(96.dp, spacing.navBarClearance)

        val radii = BookconverterRadii()
        assertEquals(6.dp, radii.xs)
        assertEquals(8.dp, radii.cover)
        assertEquals(12.dp, radii.control)
        assertEquals(16.dp, radii.card)

        val elevation = BookconverterElevation()
        assertEquals(0.dp, elevation.none)
        assertEquals(1.dp, elevation.subtle)
        assertEquals(4.dp, elevation.overlay)
        assertEquals(8.dp, elevation.modal)

        val typography = BookconverterTypography()
        assertEquals(30.sp, typography.editorialDisplay.fontSize)
        assertEquals(22.sp, typography.editorialTitle.fontSize)
        assertEquals(17.sp, typography.bookTitle.fontSize)
        assertEquals("tnum", typography.tabularNumber.fontFeatureSettings)
    }
}
