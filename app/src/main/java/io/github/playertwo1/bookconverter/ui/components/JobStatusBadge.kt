package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.ui.theme.BookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme

@Immutable
data class JobStatusBadgeStyle(
    val label: String,
    val backgroundColor: Color,
    val contentColor: Color,
)

fun resolveJobStatusBadgeStyle(
    status: String,
    colors: BookconverterColors,
): JobStatusBadgeStyle = when (status) {
    JobStatus.RUNNING -> JobStatusBadgeStyle("Traduzindo…", colors.accentSoft, colors.accentText)
    JobStatus.WAITING_BATCH -> JobStatusBadgeStyle("Aguardando Batch", colors.accentSoft, colors.accentText)
    JobStatus.WAITING_NETWORK -> JobStatusBadgeStyle("Sem conexão", colors.warningSoft, colors.warning)
    JobStatus.WAITING_RATE_LIMIT -> JobStatusBadgeStyle("Aguardando API", colors.warningSoft, colors.warning)
    JobStatus.PAUSED -> JobStatusBadgeStyle("Pausado", colors.field, colors.textSecondary)
    JobStatus.PAUSED_BUDGET -> JobStatusBadgeStyle("Teto atingido", colors.dangerSoft, colors.danger)
    JobStatus.QUEUED -> JobStatusBadgeStyle("Na fila", colors.field, colors.textSecondary)
    JobStatus.COMPLETED -> JobStatusBadgeStyle("Concluído", colors.positiveSoft, colors.positive)
    JobStatus.FAILED -> JobStatusBadgeStyle("Falhou", colors.dangerSoft, colors.danger)
    JobStatus.CANCELLED -> JobStatusBadgeStyle("Cancelado", colors.field, colors.textSecondary)
    else -> JobStatusBadgeStyle(status, colors.field, colors.textSecondary)
}

@Composable
fun JobStatusBadge(
    status: String,
    modifier: Modifier = Modifier,
) {
    val style = resolveJobStatusBadgeStyle(status, BookconverterTheme.colors)

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(style.backgroundColor)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = style.label,
            color = style.contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
