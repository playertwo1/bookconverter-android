package io.github.playertwo1.bookconverter.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object EditorialIcons {

    val BookOpen: ImageVector by lazy {
        strokeIcon("EditorialBookOpen") {
            // Left page
            moveTo(2f, 4.5f)
            lineTo(9f, 4.5f)
            curveTo(10.66f, 4.5f, 12f, 5.84f, 12f, 7.5f)
            lineTo(12f, 19.5f)
            curveTo(11f, 18.5f, 9.8f, 18f, 8.5f, 18f)
            lineTo(2f, 18f)
            close()
            // Right page
            moveTo(22f, 4.5f)
            lineTo(15f, 4.5f)
            curveTo(13.34f, 4.5f, 12f, 5.84f, 12f, 7.5f)
            lineTo(12f, 19.5f)
            curveTo(13f, 18.5f, 14.2f, 18f, 15.5f, 18f)
            lineTo(22f, 18f)
            close()
        }
    }

    val SeriesLayers: ImageVector by lazy {
        strokeIcon("EditorialSeriesLayers") {
            // Top diamond layer
            moveTo(12f, 3f)
            lineTo(21f, 8f)
            lineTo(12f, 13f)
            lineTo(3f, 8f)
            close()
            // Middle layer
            moveTo(3f, 12.5f)
            lineTo(12f, 17.5f)
            lineTo(21f, 12.5f)
            // Bottom layer
            moveTo(3f, 17f)
            lineTo(12f, 22f)
            lineTo(21f, 17f)
        }
    }

    val ActivityBolt: ImageVector by lazy {
        strokeIcon("EditorialActivityBolt") {
            moveTo(13f, 2.5f)
            lineTo(4.5f, 13.5f)
            lineTo(11.5f, 13.5f)
            lineTo(10.5f, 21.5f)
            lineTo(19.5f, 10.5f)
            lineTo(12.5f, 10.5f)
            close()
        }
    }

    val SettingsGear: ImageVector by lazy {
        strokeIcon("EditorialSettingsGear") {
            // Outer gear teeth (simplified 8-tooth octagonal silhouette + center circle)
            moveTo(12f, 2.5f)
            lineTo(13.8f, 4.5f)
            lineTo(16.6f, 4.1f)
            lineTo(17.5f, 6.7f)
            lineTo(20.1f, 7.6f)
            lineTo(19.7f, 10.4f)
            lineTo(21.5f, 12f)
            lineTo(19.7f, 13.6f)
            lineTo(20.1f, 16.4f)
            lineTo(17.5f, 17.3f)
            lineTo(16.6f, 19.9f)
            lineTo(13.8f, 19.5f)
            lineTo(12f, 21.5f)
            lineTo(10.2f, 19.5f)
            lineTo(7.4f, 19.9f)
            lineTo(6.5f, 17.3f)
            lineTo(3.9f, 16.4f)
            lineTo(4.3f, 13.6f)
            lineTo(2.5f, 12f)
            lineTo(4.3f, 10.4f)
            lineTo(3.9f, 7.6f)
            lineTo(6.5f, 6.7f)
            lineTo(7.4f, 4.1f)
            lineTo(10.2f, 4.5f)
            close()
            // Inner circle
            moveTo(15f, 12f)
            arcTo(3f, 3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 9f, 12f)
            arcTo(3f, 3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 15f, 12f)
        }
    }

    val Search: ImageVector by lazy {
        strokeIcon("EditorialSearch") {
            moveTo(17.5f, 10.5f)
            arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = true, 3.5f, 10.5f)
            arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.5f, 10.5f)
            moveTo(15.6f, 15.6f)
            lineTo(20.5f, 20.5f)
        }
    }

    val MoreVert: ImageVector by lazy {
        fillIcon("EditorialMoreVert") {
            // Top dot
            moveTo(13.5f, 5.5f)
            arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 10.5f, 5.5f)
            arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 13.5f, 5.5f)
            // Middle dot
            moveTo(13.5f, 12f)
            arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 10.5f, 12f)
            arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 13.5f, 12f)
            // Bottom dot
            moveTo(13.5f, 18.5f)
            arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 10.5f, 18.5f)
            arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 13.5f, 18.5f)
        }
    }

    val Add: ImageVector by lazy {
        strokeIcon("EditorialAdd") {
            moveTo(12f, 5f)
            lineTo(12f, 19f)
            moveTo(5f, 12f)
            lineTo(19f, 12f)
        }
    }

    val Translate: ImageVector by lazy {
        strokeIcon("EditorialTranslate") {
            // Left glyph (文-like)
            moveTo(4f, 6f)
            lineTo(12f, 6f)
            moveTo(8f, 4f)
            lineTo(8f, 6f)
            moveTo(10.5f, 6f)
            curveTo(10f, 10.5f, 7.5f, 13.5f, 4f, 15.5f)
            moveTo(5.5f, 9.5f)
            curveTo(7f, 12f, 9f, 13.8f, 11.5f, 15f)
            // Right glyph (A)
            moveTo(13f, 20f)
            lineTo(16.5f, 10.5f)
            lineTo(20f, 20f)
            moveTo(14.2f, 17f)
            lineTo(18.8f, 17f)
        }
    }

    val CloudDone: ImageVector by lazy {
        strokeIcon("EditorialCloudDone") {
            moveTo(6.5f, 18f)
            lineTo(18f, 18f)
            curveTo(20.2f, 18f, 21.5f, 16.4f, 21.5f, 14.5f)
            curveTo(21.5f, 12.7f, 20.2f, 11.3f, 18.4f, 11.1f)
            curveTo(17.9f, 7.7f, 15.1f, 5.5f, 11.8f, 5.5f)
            curveTo(8.5f, 5.5f, 6f, 7.8f, 5.6f, 10.8f)
            curveTo(3.7f, 11.2f, 2.5f, 12.7f, 2.5f, 14.5f)
            curveTo(2.5f, 16.5f, 4.2f, 18f, 6.5f, 18f)
            close()
            // Check inside cloud
            moveTo(9.2f, 12.8f)
            lineTo(11.2f, 14.8f)
            lineTo(15.2f, 10.8f)
        }
    }

    val CloudUpload: ImageVector by lazy {
        strokeIcon("EditorialCloudUpload") {
            moveTo(7.5f, 18f)
            lineTo(6.5f, 18f)
            curveTo(4.2f, 18f, 2.5f, 16.5f, 2.5f, 14.5f)
            curveTo(2.5f, 12.7f, 3.7f, 11.2f, 5.6f, 10.8f)
            curveTo(6f, 7.8f, 8.5f, 5.5f, 11.8f, 5.5f)
            curveTo(15.1f, 5.5f, 17.9f, 7.7f, 18.4f, 11.1f)
            curveTo(20.2f, 11.3f, 21.5f, 12.7f, 21.5f, 14.5f)
            curveTo(21.5f, 16.4f, 20.2f, 18f, 18f, 18f)
            lineTo(16.5f, 18f)
            // Upload arrow
            moveTo(12f, 19.5f)
            lineTo(12f, 11.5f)
            moveTo(9f, 14.5f)
            lineTo(12f, 11.5f)
            lineTo(15f, 14.5f)
        }
    }

    val CheckCircle: ImageVector by lazy {
        strokeIcon("EditorialCheckCircle") {
            moveTo(21f, 12f)
            arcTo(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = true, 3f, 12f)
            arcTo(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = true, 21f, 12f)
            moveTo(8.5f, 12.3f)
            lineTo(10.8f, 14.6f)
            lineTo(15.8f, 9.6f)
        }
    }

    val WarningCircle: ImageVector by lazy {
        strokeIcon("EditorialWarningCircle") {
            moveTo(21f, 12f)
            arcTo(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = true, 3f, 12f)
            arcTo(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = true, 21f, 12f)
            moveTo(12f, 8f)
            lineTo(12f, 13f)
            moveTo(12f, 16.2f)
            lineTo(12f, 16.5f)
        }
    }

    val Clock: ImageVector by lazy {
        strokeIcon("EditorialClock") {
            moveTo(21f, 12f)
            arcTo(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = true, 3f, 12f)
            arcTo(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = true, 21f, 12f)
            moveTo(12f, 7.5f)
            lineTo(12f, 12f)
            lineTo(15.5f, 14f)
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeIcon("EditorialChevronDown") {
            moveTo(6f, 9f)
            lineTo(12f, 15f)
            lineTo(18f, 9f)
        }
    }

    val ChevronLeft: ImageVector by lazy {
        strokeIcon("EditorialChevronLeft") {
            moveTo(15f, 6f)
            lineTo(9f, 12f)
            lineTo(15f, 18f)
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("EditorialChevronRight") {
            moveTo(9f, 6f)
            lineTo(15f, 12f)
            lineTo(9f, 18f)
        }
    }

    val ArrowBack: ImageVector by lazy {
        strokeIcon("EditorialArrowBack") {
            moveTo(19f, 12f)
            lineTo(5f, 12f)
            moveTo(11f, 6f)
            lineTo(5f, 12f)
            lineTo(11f, 18f)
        }
    }

    val Share: ImageVector by lazy {
        strokeIcon("EditorialShare") {
            // Top node
            moveTo(19.5f, 5.5f)
            arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 14.5f, 5.5f)
            arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 19.5f, 5.5f)
            // Left node
            moveTo(9.5f, 12f)
            arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4.5f, 12f)
            arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 9.5f, 12f)
            // Bottom node
            moveTo(19.5f, 18.5f)
            arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 14.5f, 18.5f)
            arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 19.5f, 18.5f)
            // Connectors
            moveTo(9.2f, 10.6f)
            lineTo(14.8f, 6.9f)
            moveTo(9.2f, 13.4f)
            lineTo(14.8f, 17.1f)
        }
    }

    val Pause: ImageVector by lazy {
        strokeIcon("EditorialPause") {
            moveTo(9f, 5.5f)
            lineTo(9f, 18.5f)
            moveTo(15f, 5.5f)
            lineTo(15f, 18.5f)
        }
    }

    val Play: ImageVector by lazy {
        strokeIcon("EditorialPlay") {
            moveTo(7.5f, 5.5f)
            lineTo(18.5f, 12f)
            lineTo(7.5f, 18.5f)
            close()
        }
    }

    val Folder: ImageVector by lazy {
        strokeIcon("EditorialFolder") {
            moveTo(3f, 6.5f)
            curveTo(3f, 5.4f, 3.9f, 4.5f, 5f, 4.5f)
            lineTo(9.5f, 4.5f)
            lineTo(11.5f, 7f)
            lineTo(19f, 7f)
            curveTo(20.1f, 7f, 21f, 7.9f, 21f, 9f)
            lineTo(21f, 17.5f)
            curveTo(21f, 18.6f, 20.1f, 19.5f, 19f, 19.5f)
            lineTo(5f, 19.5f)
            curveTo(3.9f, 19.5f, 3f, 18.6f, 3f, 17.5f)
            close()
        }
    }

    val Sparkle: ImageVector by lazy {
        strokeIcon("EditorialSparkle") {
            // Main 4-point star
            moveTo(11f, 3f)
            lineTo(12.8f, 8.2f)
            lineTo(18f, 10f)
            lineTo(12.8f, 11.8f)
            lineTo(11f, 17f)
            lineTo(9.2f, 11.8f)
            lineTo(4f, 10f)
            lineTo(9.2f, 8.2f)
            close()
            // Secondary small sparkle
            moveTo(18f, 15.5f)
            lineTo(18.7f, 17.3f)
            lineTo(20.5f, 18f)
            lineTo(18.7f, 18.7f)
            lineTo(18f, 20.5f)
            lineTo(17.3f, 18.7f)
            lineTo(15.5f, 18f)
            lineTo(17.3f, 17.3f)
            close()
        }
    }

    val AutoAwesome: ImageVector by lazy { Sparkle }

    val Close: ImageVector by lazy {
        strokeIcon("EditorialClose") {
            moveTo(6f, 6f)
            lineTo(18f, 18f)
            moveTo(18f, 6f)
            lineTo(6f, 18f)
        }
    }

    val Check: ImageVector by lazy {
        strokeIcon("EditorialCheck", strokeWidth = 2f) {
            moveTo(5f, 12.5f)
            lineTo(9.5f, 17f)
            lineTo(19f, 7.5f)
        }
    }

    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.8f,
        block: PathBuilder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }.build()

    private fun fillIcon(
        name: String,
        block: PathBuilder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            fill = SolidColor(Color.Black),
            pathBuilder = block,
        )
    }.build()
}
