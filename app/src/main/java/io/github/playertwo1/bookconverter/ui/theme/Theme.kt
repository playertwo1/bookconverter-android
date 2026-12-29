package io.github.playertwo1.bookconverter.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemeMode(val label: String) {
    AMOLED("AMOLED Escuro"),
    LIGHT("Claro"),
    SYSTEM("Sistema"),
}

fun resolveIsDark(themeMode: AppThemeMode, systemInDarkTheme: Boolean): Boolean = when (themeMode) {
    AppThemeMode.AMOLED -> true
    AppThemeMode.LIGHT -> false
    AppThemeMode.SYSTEM -> systemInDarkTheme
}

object ThemePreferences {
    private const val PREFS_NAME = "ui_prefs"
    private const val KEY_THEME_MODE = "theme_mode"

    private val _themeMode = MutableStateFlow(AppThemeMode.AMOLED)
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_THEME_MODE, AppThemeMode.AMOLED.name)
        val mode = try {
            AppThemeMode.valueOf(saved ?: AppThemeMode.AMOLED.name)
        } catch (_: Exception) {
            AppThemeMode.AMOLED
        }
        _themeMode.value = mode
    }

    fun setMode(context: Context, mode: AppThemeMode) {
        _themeMode.value = mode
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.name)
            .apply()
    }
}

@Immutable
data class BookconverterColors(
    val background: Color,
    val surface: Color,
    val field: Color,
    val stroke: Color,
    val accent: Color,
    val accentText: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val positive: Color,
    val positiveSoft: Color,
    val onPositive: Color,
    val danger: Color,
    val dangerSoft: Color,
    val onDanger: Color,
    val warning: Color,
    val warningSoft: Color,
    val isDark: Boolean,
)

// AMOLED Dark Tokens
val DarkBookconverterColors = BookconverterColors(
    background = Color(0xFF000000),
    surface = Color(0xFF161618),
    field = Color(0xFF202024),
    stroke = Color(0x1AFFFFFF),
    accent = Color(0xFF5B5EE8),
    accentText = Color(0xFF8F96FF),
    accentSoft = Color(0x2E6366F1),
    onAccent = Color(0xFFFFFFFF),
    textPrimary = Color(0xFFF5F5F7),
    textSecondary = Color(0xFF98989D),
    textTertiary = Color(0xFF8E8E93),
    positive = Color(0xFF35B77B),
    positiveSoft = Color(0x2435B77B),
    onPositive = Color(0xFF0A1F14),
    danger = Color(0xFFF36D7A),
    dangerSoft = Color(0x24F36D7A),
    onDanger = Color(0xFF1A0508),
    warning = Color(0xFFFBBF24),
    warningSoft = Color(0x2EF59E0B),
    isDark = true,
)

// Light Tokens
val LightBookconverterColors = BookconverterColors(
    background = Color(0xFFF8FAFC),
    surface = Color(0xFFFFFFFF),
    field = Color(0xFFF1F5F9),
    stroke = Color(0x1E0F172A),
    accent = Color(0xFF4F46E5),
    accentText = Color(0xFF4F46E5),
    accentSoft = Color(0x1F4F46E5),
    onAccent = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    textTertiary = Color(0xFF606F82),
    positive = Color(0xFF15803D),
    positiveSoft = Color(0xFFDCFCE7),
    onPositive = Color(0xFFFFFFFF),
    danger = Color(0xFFB91C1C),
    dangerSoft = Color(0xFFFEE2E2),
    onDanger = Color(0xFFFFFFFF),
    warning = Color(0xFF92400E),
    warningSoft = Color(0xFFFEF3C7),
    isDark = false,
)

val LocalBookconverterColors = staticCompositionLocalOf { DarkBookconverterColors }

object BookconverterTheme {
    val colors: BookconverterColors
        @Composable
        @ReadOnlyComposable
        get() = LocalBookconverterColors.current

    val spacing: BookconverterSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalBookconverterSpacing.current

    val radii: BookconverterRadii
        @Composable
        @ReadOnlyComposable
        get() = LocalBookconverterRadii.current

    val elevation: BookconverterElevation
        @Composable
        @ReadOnlyComposable
        get() = LocalBookconverterElevation.current

    val typography: BookconverterTypography
        @Composable
        @ReadOnlyComposable
        get() = LocalBookconverterTypography.current

    val motion: BookconverterMotion
        @Composable
        @ReadOnlyComposable
        get() = LocalBookconverterMotion.current
}

val DarkColorScheme = darkColorScheme(
    primary = DarkBookconverterColors.accent,
    onPrimary = DarkBookconverterColors.onAccent,
    background = DarkBookconverterColors.background,
    onBackground = DarkBookconverterColors.textPrimary,
    surface = DarkBookconverterColors.surface,
    onSurface = DarkBookconverterColors.textPrimary,
    surfaceVariant = DarkBookconverterColors.field,
    onSurfaceVariant = DarkBookconverterColors.textSecondary,
    outline = DarkBookconverterColors.stroke,
    error = DarkBookconverterColors.danger,
    onError = DarkBookconverterColors.onDanger,
    errorContainer = Color(0xFF3B1219),
    onErrorContainer = Color(0xFFFFD9DD),
)

val LightColorScheme = lightColorScheme(
    primary = LightBookconverterColors.accent,
    onPrimary = LightBookconverterColors.onAccent,
    background = LightBookconverterColors.background,
    onBackground = LightBookconverterColors.textPrimary,
    surface = LightBookconverterColors.surface,
    onSurface = LightBookconverterColors.textPrimary,
    surfaceVariant = LightBookconverterColors.field,
    onSurfaceVariant = LightBookconverterColors.textSecondary,
    outline = LightBookconverterColors.stroke,
    error = LightBookconverterColors.danger,
    onError = LightBookconverterColors.onDanger,
    errorContainer = LightBookconverterColors.dangerSoft,
    onErrorContainer = Color(0xFF7F1D1D),
)

private val AppTypography = Typography(
    displaySmall = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 32.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 13.sp),
)

@Composable
fun BookconverterTheme(
    themeMode: AppThemeMode = ThemePreferences.themeMode.collectAsState().value,
    content: @Composable () -> Unit,
) {
    val isDark = resolveIsDark(themeMode, isSystemInDarkTheme())
    val appColors = if (isDark) DarkBookconverterColors else LightBookconverterColors
    val materialColors = if (isDark) DarkColorScheme else LightColorScheme

    CompositionLocalProvider(
        LocalBookconverterColors provides appColors,
        LocalBookconverterSpacing provides DefaultBookconverterSpacing,
        LocalBookconverterRadii provides DefaultBookconverterRadii,
        LocalBookconverterElevation provides DefaultBookconverterElevation,
        LocalBookconverterTypography provides DefaultBookconverterTypography,
        LocalBookconverterMotion provides DefaultBookconverterMotion,
    ) {
        MaterialTheme(colorScheme = materialColors, typography = AppTypography, content = content)
    }
}
