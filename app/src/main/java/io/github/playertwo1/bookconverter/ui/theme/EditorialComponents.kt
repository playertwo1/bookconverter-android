package io.github.playertwo1.bookconverter.ui.theme

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.data.BookCoverManager
import java.util.Locale

@Composable
fun EditorialStatusPill(
    label: String,
    tone: EditorialTone,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val (containerColor, contentColor, borderColor) = when (tone) {
        EditorialTone.Neutral -> Triple(colors.field, colors.textSecondary, colors.stroke)
        EditorialTone.Accent -> Triple(colors.accentSoft, colors.accentText, colors.accent.copy(alpha = 0.30f))
        EditorialTone.Positive -> Triple(colors.positiveSoft, colors.positive, colors.positive.copy(alpha = 0.30f))
        EditorialTone.Warning -> Triple(colors.warningSoft, colors.warning, colors.warning.copy(alpha = 0.30f))
        EditorialTone.Danger -> Triple(colors.dangerSoft, colors.danger, colors.danger.copy(alpha = 0.30f))
    }

    Row(
        modifier = modifier
            .clip(BookconverterTheme.radii.pill)
            .background(containerColor)
            .border(1.dp, borderColor, BookconverterTheme.radii.pill)
            .padding(horizontal = spacing.sm, vertical = spacing.xxs + 2.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.xxs + 2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            color = contentColor,
            style = BookconverterTheme.typography.captionText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun EditorialDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 1.dp,
        color = BookconverterTheme.colors.stroke,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorialSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing

    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = spacing.xs),
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = BookconverterTheme.typography.sectionHeading,
                modifier = Modifier.semantics { heading() },
            )
            if (!trailingText.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = trailingText,
                    color = colors.textSecondary,
                    style = BookconverterTheme.typography.metadataText,
                )
            }
        }
        if (action != null) {
            action()
        }
    }
}

@Composable
fun EditorialActionPillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    isPrimary: Boolean = true,
    enabled: Boolean = true,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val shape = BookconverterTheme.radii.pill
    val contentPadding = PaddingValues(horizontal = spacing.md, vertical = spacing.sm)
    val buttonModifier = modifier.defaultMinSize(minHeight = spacing.touchTarget)

    val content: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(spacing.xs))
            }
            Text(
                text = label,
                style = BookconverterTheme.typography.sectionHeading,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (isPrimary) {
        Button(
            onClick = onClick,
            modifier = buttonModifier,
            enabled = enabled,
            shape = shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                disabledContainerColor = colors.field,
                disabledContentColor = colors.textTertiary,
            ),
            contentPadding = contentPadding,
        ) {
            content()
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = buttonModifier,
            enabled = enabled,
            shape = shape,
            border = BorderStroke(1.dp, colors.stroke),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = colors.surface,
                contentColor = colors.textPrimary,
                disabledContainerColor = colors.field,
                disabledContentColor = colors.textTertiary,
            ),
            contentPadding = contentPadding,
        ) {
            content()
        }
    }
}

fun extractCoverMonogram(title: String): String {
    val tokens = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val firstChars = tokens.mapNotNull { token -> token.firstOrNull { it.isLetterOrDigit() } }
    if (firstChars.isEmpty()) return "?"
    if (firstChars.size >= 2) {
        return "${firstChars[0]}${firstChars[1]}".uppercase(Locale.ROOT)
    }
    val singleWordChars = tokens.first().filter { it.isLetterOrDigit() }
    return singleWordChars.take(2).uppercase(Locale.ROOT)
}

@Composable
fun EditorialTypographicCover(
    title: String,
    modifier: Modifier = Modifier,
    author: String? = null,
    cornerRadius: Dp = BookconverterTheme.radii.cover,
) {
    val colors = BookconverterTheme.colors
    val shape = RoundedCornerShape(cornerRadius)
    val monogram = extractCoverMonogram(title)
    val topColor = if (colors.isDark) Color(0xFF23264D) else Color(0xFF31356B)
    val bottomColor = if (colors.isDark) Color(0xFF12131C) else Color(0xFF1C1E38)
    val coverTextColor = Color(0xFFF5F5F7)
    val coverMutedColor = Color(0xFFB8BCD8)

    BoxWithConstraints(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topColor, bottomColor)))
            .border(1.dp, colors.stroke, shape),
    ) {
        val isCompact = maxWidth < 84.dp
        val monogramSize = if (isCompact) 18.sp else 28.sp

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (isCompact) 6.dp else 10.dp)
                .border(
                    width = 1.dp,
                    color = coverMutedColor.copy(alpha = 0.22f),
                    shape = RoundedCornerShape((cornerRadius - 2.dp).coerceAtLeast(2.dp)),
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (isCompact) 4.dp else 8.dp, vertical = if (isCompact) 6.dp else 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = monogram,
                    color = coverTextColor,
                    fontFamily = Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = monogramSize,
                    letterSpacing = 1.sp,
                    textAlign = TextAlign.Center,
                )
                if (!isCompact && !author.isNullOrBlank()) {
                    Text(
                        text = author,
                        color = coverMutedColor,
                        style = BookconverterTheme.typography.captionText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}

@Composable
fun EditorialBookCover(
    title: String,
    modifier: Modifier = Modifier,
    author: String? = null,
    coverPath: String? = null,
    reducedMotion: Boolean = rememberReducedMotionEnabled(),
    cornerRadius: Dp = BookconverterTheme.radii.cover,
    contentDescription: String? = null,
) {
    val colors = BookconverterTheme.colors
    val motion = BookconverterTheme.motion
    val shape = RoundedCornerShape(cornerRadius)

    val bitmap by produceState<ImageBitmap?>(initialValue = null, coverPath) {
        value = BookCoverManager.loadCoverBitmap(coverPath)
    }

    Crossfade(
        targetState = bitmap,
        animationSpec = tween(durationMillis = motion.durationOrZero(motion.stateChangeMs, reducedMotion)),
        label = "editorial-book-cover-crossfade",
        modifier = modifier.aspectRatio(2f / 3f),
    ) { loadedBitmap ->
        if (loadedBitmap != null) {
            Image(
                bitmap = loadedBitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .border(1.dp, colors.stroke, shape),
            )
        } else {
            EditorialTypographicCover(
                title = title,
                author = author,
                cornerRadius = cornerRadius,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun EditorialEmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.xl, vertical = spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(colors.accentSoft)
                .border(1.dp, colors.accent.copy(alpha = 0.25f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.accentText,
                modifier = Modifier.size(26.dp),
            )
        }
        Text(
            text = title,
            color = colors.textPrimary,
            style = BookconverterTheme.typography.editorialTitle,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = description,
            color = colors.textSecondary,
            style = BookconverterTheme.typography.authorText,
            textAlign = TextAlign.Center,
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(spacing.xs))
            EditorialActionPillButton(
                label = actionLabel,
                onClick = onAction,
                isPrimary = true,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorialErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(BookconverterTheme.radii.control))
            .background(colors.dangerSoft),
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(colors.danger),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = spacing.sm, vertical = spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                Icon(
                    imageVector = EditorialIcons.WarningCircle,
                    contentDescription = null,
                    tint = colors.danger,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp),
                )
                Text(
                    text = message,
                    color = colors.danger,
                    style = BookconverterTheme.typography.metadataText,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    TextButton(
                        onClick = onAction,
                        modifier = Modifier.defaultMinSize(minHeight = spacing.touchTarget),
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.danger),
                    ) {
                        Text(
                            text = actionLabel,
                            style = BookconverterTheme.typography.sectionHeading,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Shared editorial sub-screen top bar with a 48 dp back touch target, vector arrow,
 * consistent editorial title typography, and optional subtitle and trailing action slot.
 */
@Composable
fun EditorialTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    backEnabled: Boolean = true,
    backContentDescription: String = "Voltar",
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(spacing.touchTarget)
                .clickable(
                    enabled = backEnabled,
                    role = Role.Button,
                    onClickLabel = backContentDescription,
                    onClick = onBack,
                )
                .semantics { contentDescription = backContentDescription },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = EditorialIcons.ArrowBack,
                contentDescription = null,
                tint = if (backEnabled) colors.textPrimary else colors.textTertiary,
                modifier = Modifier
                    .size(22.dp)
                    .clearAndSetSemantics {},
            )
        }
        Spacer(Modifier.width(spacing.xs))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = BookconverterTheme.typography.editorialTitle,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = BookconverterTheme.typography.metadataText,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailingContent != null) {
            Spacer(Modifier.width(spacing.xs))
            trailingContent()
        }
    }
}

/**
 * Smoothly rotating disclosure chevron that respects the system reduced-motion preference.
 */
@Composable
fun EditorialExpandableChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = BookconverterTheme.colors.textSecondary,
    size: Dp = 20.dp,
) {
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(motion.durationOrZero(motion.expansionMs, reducedMotion)),
        label = "editorial-expandable-chevron",
    )
    Icon(
        imageVector = EditorialIcons.ChevronDown,
        contentDescription = null,
        tint = tint,
        modifier = modifier
            .size(size)
            .rotate(rotation)
            .clearAndSetSemantics {},
    )
}
