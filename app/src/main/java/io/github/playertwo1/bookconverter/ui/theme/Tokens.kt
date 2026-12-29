package io.github.playertwo1.bookconverter.ui.theme

import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.R

// Bundled (OFL, licence in the TTF metadata): Samsung's font setting replaces the system FontFamily.Serif with a sans.
val Serif = FontFamily(Font(R.font.noto_serif_bold, FontWeight.Bold))

@Immutable
data class BookconverterSpacing(
    val xxs: Dp = 4.dp,
    val xs: Dp = 8.dp,
    val sm: Dp = 12.dp,
    val md: Dp = 16.dp,
    val lg: Dp = 20.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 32.dp,
    val touchTarget: Dp = 48.dp,
    val navBarClearance: Dp = 96.dp,
)

@Immutable
data class BookconverterRadii(
    val xs: Dp = 6.dp,
    val cover: Dp = 8.dp,
    val control: Dp = 12.dp,
    val card: Dp = 16.dp,
    val pill: RoundedCornerShape = RoundedCornerShape(50),
)

@Immutable
data class BookconverterElevation(
    val none: Dp = 0.dp,
    val subtle: Dp = 1.dp,
    val overlay: Dp = 4.dp,
    val modal: Dp = 8.dp,
)

@Immutable
data class BookconverterTypography(
    val editorialDisplay: TextStyle = TextStyle(
        fontFamily = Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
    ),
    val editorialTitle: TextStyle = TextStyle(
        fontFamily = Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    val bookTitle: TextStyle = TextStyle(
        fontFamily = Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
    ),
    val sectionHeading: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    val authorText: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    val metadataText: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    val captionText: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    ),
    val tabularNumber: TextStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = "tnum",
    ),
)

@Immutable
data class BookconverterMotion(
    val fastFeedbackMs: Int = 120,
    val stateChangeMs: Int = 150,
    val expansionMs: Int = 200,
    val navigationMs: Int = 240,
) {
    fun durationOrZero(durationMs: Int, reducedMotion: Boolean): Int = if (reducedMotion) 0 else durationMs
}

@Composable
fun rememberReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        } catch (_: Exception) {
            false
        }
    }
}

val DefaultBookconverterSpacing = BookconverterSpacing()
val DefaultBookconverterRadii = BookconverterRadii()
val DefaultBookconverterElevation = BookconverterElevation()
val DefaultBookconverterTypography = BookconverterTypography()
val DefaultBookconverterMotion = BookconverterMotion()

val LocalBookconverterSpacing = staticCompositionLocalOf { DefaultBookconverterSpacing }
val LocalBookconverterRadii = staticCompositionLocalOf { DefaultBookconverterRadii }
val LocalBookconverterElevation = staticCompositionLocalOf { DefaultBookconverterElevation }
val LocalBookconverterTypography = staticCompositionLocalOf { DefaultBookconverterTypography }
val LocalBookconverterMotion = staticCompositionLocalOf { DefaultBookconverterMotion }

enum class EditorialTone {
    Neutral,
    Accent,
    Positive,
    Warning,
    Danger,
}
