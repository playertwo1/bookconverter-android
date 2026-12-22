package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DangerButton
import io.github.playertwo1.bookconverter.ui.theme.WarningBanner

data class BookDeleteImpact(
    val bookId: Long,
    val bookTitle: String,
    val sizeBytes: Long,
    val totalTranslations: Int = 0,
    val activeOrQueuedTranslations: Int = 0,
    val belongsToSeries: Boolean = false,
)

data class BookDeleteDialogCopy(
    val title: String,
    val primaryMessage: String,
    val translationImpact: String,
    val activeTranslationWarning: String?,
    val seriesReassurance: String?,
    val confirmLabel: String,
    val dismissLabel: String,
)

fun buildBookDeleteDialogCopy(impact: BookDeleteImpact): BookDeleteDialogCopy {
    val sizeText = sizeLabel(impact.sizeBytes)
    val primaryMessage =
        "Deseja realmente excluir “${impact.bookTitle}” da biblioteca? Isso liberará $sizeText de armazenamento."

    val translationImpact = when {
        impact.totalTranslations <= 0 -> "Nenhuma tradução será removida."
        impact.totalTranslations == 1 -> "1 tradução associada a este livro também será excluída."
        else -> "${impact.totalTranslations} traduções associadas a este livro também serão excluídas."
    }

    val activeWarning = when {
        impact.activeOrQueuedTranslations <= 0 -> null
        impact.activeOrQueuedTranslations == 1 ->
            "Este livro possui 1 tradução em andamento ou na fila. Ela será cancelada e excluída."
        else ->
            "Este livro possui ${impact.activeOrQueuedTranslations} traduções em andamento ou na fila. Elas serão canceladas e excluídas."
    }

    val seriesReassurance = if (impact.belongsToSeries) {
        "A série vinculada, seu glossário e suas notas de estilo permanecerão intactos."
    } else {
        null
    }

    return BookDeleteDialogCopy(
        title = "Excluir livro?",
        primaryMessage = primaryMessage,
        translationImpact = translationImpact,
        activeTranslationWarning = activeWarning,
        seriesReassurance = seriesReassurance,
        confirmLabel = "Excluir livro",
        dismissLabel = "Cancelar",
    )
}

fun formatBookDeletedMessage(bookTitle: String, sizeBytes: Long): String {
    return if (sizeBytes > 0L) {
        "“$bookTitle” excluído da biblioteca (${sizeLabel(sizeBytes)} liberados)."
    } else {
        "“$bookTitle” excluído da biblioteca."
    }
}

@Composable
fun DeleteBookConfirmDialog(
    impact: BookDeleteImpact,
    deleting: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val copy = buildBookDeleteDialogCopy(impact)
    val colors = BookconverterTheme.colors

    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        shape = RoundedCornerShape(16.dp),
        title = {
            Text(
                text = copy.title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = copy.primaryMessage,
                    fontSize = 14.sp,
                    color = colors.textPrimary,
                )
                Text(
                    text = copy.translationImpact,
                    fontSize = 13.sp,
                    color = colors.textSecondary,
                )
                copy.activeTranslationWarning?.let { warning ->
                    WarningBanner(
                        message = warning,
                        containerColor = colors.dangerSoft,
                        contentColor = colors.danger,
                    )
                }
                copy.seriesReassurance?.let { reassurance ->
                    Text(
                        text = reassurance,
                        fontSize = 13.sp,
                        color = colors.textSecondary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        },
        confirmButton = {
            DangerButton(
                onClick = onConfirm,
                enabled = !deleting,
            ) {
                Text(
                    text = if (deleting) "Excluindo…" else copy.confirmLabel,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !deleting,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.textSecondary),
            ) {
                Text(copy.dismissLabel)
            }
        },
    )
}
