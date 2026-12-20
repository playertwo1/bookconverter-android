package io.github.playertwo1.bookconverter.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class BookconverterThemeContrastTest {

    @Test
    fun lightPalette_meetsWcagAaContrastRatios() {
        assertPaletteMeetsWcagAa("Light", LightBookconverterColors)
    }

    @Test
    fun darkAmoledPalette_meetsWcagAaContrastRatios() {
        assertPaletteMeetsWcagAa("AMOLED", DarkBookconverterColors)
    }

    @Test
    fun resolveIsDark_tracksThemeModeAndSystemSetting() {
        assertTrue(resolveIsDark(AppThemeMode.AMOLED, systemInDarkTheme = false))
        assertTrue(resolveIsDark(AppThemeMode.AMOLED, systemInDarkTheme = true))
        assertFalse(resolveIsDark(AppThemeMode.LIGHT, systemInDarkTheme = false))
        assertFalse(resolveIsDark(AppThemeMode.LIGHT, systemInDarkTheme = true))
        assertFalse(resolveIsDark(AppThemeMode.SYSTEM, systemInDarkTheme = false))
        assertTrue(resolveIsDark(AppThemeMode.SYSTEM, systemInDarkTheme = true))
    }

    @Test
    fun themeModeEnumNamesAndLabels_remainStable() {
        assertEquals(listOf("AMOLED", "LIGHT", "SYSTEM"), AppThemeMode.entries.map { it.name })
        assertEquals("AMOLED Escuro", AppThemeMode.AMOLED.label)
        assertEquals("Claro", AppThemeMode.LIGHT.label)
        assertEquals("Sistema", AppThemeMode.SYSTEM.label)
    }

    @Test
    fun materialColorSchemes_stayAlignedWithThemeDangerTokens() {
        assertEquals(LightBookconverterColors.danger, LightColorScheme.error)
        assertEquals(LightBookconverterColors.onDanger, LightColorScheme.onError)
        assertEquals(DarkBookconverterColors.danger, DarkColorScheme.error)
        assertEquals(DarkBookconverterColors.onDanger, DarkColorScheme.onError)
    }

    @Test
    fun materialColorSchemes_errorContainerPairsMeetWcagAaContrast() {
        val minAa = 4.5
        assertMinContrast(
            "Light onErrorContainer on errorContainer (over background)",
            LightColorScheme.onErrorContainer,
            compositeOver(LightColorScheme.errorContainer, LightColorScheme.background),
            minAa,
        )
        assertMinContrast(
            "Light onErrorContainer on errorContainer (over surface)",
            LightColorScheme.onErrorContainer,
            compositeOver(LightColorScheme.errorContainer, LightColorScheme.surface),
            minAa,
        )
        assertMinContrast(
            "AMOLED onErrorContainer on errorContainer (over background)",
            DarkColorScheme.onErrorContainer,
            compositeOver(DarkColorScheme.errorContainer, DarkColorScheme.background),
            minAa,
        )
        assertMinContrast(
            "AMOLED onErrorContainer on errorContainer (over surface)",
            DarkColorScheme.onErrorContainer,
            compositeOver(DarkColorScheme.errorContainer, DarkColorScheme.surface),
            minAa,
        )
    }

    @Test
    fun accentAndAccentTextTokens_matchApprovedHexValues() {
        assertEquals(Color(0xFF5B5EE8), DarkBookconverterColors.accent)
        assertEquals(Color(0xFFFFFFFF), DarkBookconverterColors.onAccent)
        assertEquals(Color(0xFF8F96FF), DarkBookconverterColors.accentText)
        assertEquals(Color(0xFF4F46E5), LightBookconverterColors.accent)
        assertEquals(Color(0xFFFFFFFF), LightBookconverterColors.onAccent)
        assertEquals(Color(0xFF4F46E5), LightBookconverterColors.accentText)
    }

    private fun assertPaletteMeetsWcagAa(name: String, colors: BookconverterColors) {
        val minAa = 4.5
        val minUiControl = 3.0

        assertMinContrast("$name onAccent on accent", colors.onAccent, colors.accent, minAa)
        assertMinContrast("$name onDanger on danger", colors.onDanger, colors.danger, minAa)
        assertMinContrast("$name onPositive on positive", colors.onPositive, colors.positive, minAa)

        // Foreground accent text over surfaces and soft tinted containers
        assertMinContrast("$name accentText on background", colors.accentText, colors.background, minAa)
        assertMinContrast("$name accentText on surface", colors.accentText, colors.surface, minAa)
        assertMinContrast("$name accentText on field", colors.accentText, colors.field, minAa)
        assertMinContrast(
            "$name accentText on accentSoft (over background)",
            colors.accentText,
            compositeOver(colors.accentSoft, colors.background),
            minAa,
        )
        assertMinContrast(
            "$name accentText on accentSoft (over surface)",
            colors.accentText,
            compositeOver(colors.accentSoft, colors.surface),
            minAa,
        )
        assertMinContrast(
            "$name accentText on accentSoft (over field)",
            colors.accentText,
            compositeOver(colors.accentSoft, colors.field),
            minAa,
        )
        assertMinContrast(
            "$name accentText on dangerSoft (over surface)",
            colors.accentText,
            compositeOver(colors.dangerSoft, colors.surface),
            minAa,
        )
        assertMinContrast(
            "$name accentText on danger alpha 0.15 (over surface)",
            colors.accentText,
            compositeOver(colors.danger.copy(alpha = 0.15f), colors.surface),
            minAa,
        )

        // Status text over surface and field
        assertMinContrast("$name positive on surface", colors.positive, colors.surface, minAa)
        assertMinContrast("$name positive on field", colors.positive, colors.field, minAa)
        assertMinContrast("$name danger on surface", colors.danger, colors.surface, minAa)
        assertMinContrast("$name danger on field", colors.danger, colors.field, minAa)
        assertMinContrast("$name warning on surface", colors.warning, colors.surface, minAa)
        assertMinContrast("$name warning on field", colors.warning, colors.field, minAa)

        // Soft status badges composited over both surface and field
        assertMinContrast(
            "$name positive on positiveSoft (over surface)",
            colors.positive,
            compositeOver(colors.positiveSoft, colors.surface),
            minAa,
        )
        assertMinContrast(
            "$name positive on positiveSoft (over field)",
            colors.positive,
            compositeOver(colors.positiveSoft, colors.field),
            minAa,
        )
        assertMinContrast(
            "$name danger on dangerSoft (over surface)",
            colors.danger,
            compositeOver(colors.dangerSoft, colors.surface),
            minAa,
        )
        assertMinContrast(
            "$name danger on dangerSoft (over field)",
            colors.danger,
            compositeOver(colors.dangerSoft, colors.field),
            minAa,
        )
        assertMinContrast(
            "$name warning on warningSoft (over surface)",
            colors.warning,
            compositeOver(colors.warningSoft, colors.surface),
            minAa,
        )
        assertMinContrast(
            "$name warning on warningSoft (over field)",
            colors.warning,
            compositeOver(colors.warningSoft, colors.field),
            minAa,
        )

        // Semantic Checkbox and Switch control foreground and border pairs (WCAG 2.1 AA 3.0:1)
        assertMinContrast("$name checkbox/switch onAccent on accent", colors.onAccent, colors.accent, minUiControl)
        assertMinContrast("$name positive checkbox onPositive on positive", colors.onPositive, colors.positive, minUiControl)
        assertMinContrast("$name unchecked control border textSecondary on surface", colors.textSecondary, colors.surface, minUiControl)
        assertMinContrast("$name unchecked control border/thumb textSecondary on field", colors.textSecondary, colors.field, minUiControl)

        assertMinContrast("$name textTertiary on surface", colors.textTertiary, colors.surface, minAa)
        assertMinContrast("$name textTertiary on field", colors.textTertiary, colors.field, minAa)

        assertMinContrast("$name textSecondary on surface", colors.textSecondary, colors.surface, minAa)
        assertMinContrast("$name textSecondary on field", colors.textSecondary, colors.field, minAa)

        assertMinContrast("$name textPrimary on background", colors.textPrimary, colors.background, minAa)
        assertMinContrast("$name textPrimary on surface", colors.textPrimary, colors.surface, minAa)
        assertMinContrast("$name textPrimary on field", colors.textPrimary, colors.field, minAa)
    }

    private fun assertMinContrast(label: String, foreground: Color, background: Color, minRatio: Double) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "$label contrast ratio was %.2f:1 (expected >= %.1f:1)".format(ratio, minRatio),
            ratio >= minRatio,
        )
    }

    private fun compositeOver(foreground: Color, background: Color): Color {
        val a = foreground.alpha
        if (a >= 1f) return foreground
        val invA = 1f - a
        return Color(
            red = foreground.red * a + background.red * invA,
            green = foreground.green * a + background.green * invA,
            blue = foreground.blue * a + background.blue * invA,
            alpha = 1f,
        )
    }

    private fun contrastRatio(c1: Color, c2: Color): Double {
        val l1 = relativeLuminance(c1)
        val l2 = relativeLuminance(c2)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        val r = linearize(color.red.toDouble())
        val g = linearize(color.green.toDouble())
        val b = linearize(color.blue.toDouble())
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun linearize(channel: Double): Double =
        if (channel <= 0.03928) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}
