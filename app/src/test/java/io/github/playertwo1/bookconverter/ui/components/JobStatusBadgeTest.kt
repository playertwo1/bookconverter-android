package io.github.playertwo1.bookconverter.ui.components

import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.ui.theme.BookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.DarkBookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.LightBookconverterColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JobStatusBadgeTest {

    private fun assertAllStatusesForTheme(themeName: String, colors: BookconverterColors) {
        val expectedStyles = mapOf(
            JobStatus.RUNNING to JobStatusBadgeStyle("Traduzindo…", colors.accentSoft, colors.accentText),
            JobStatus.WAITING_BATCH to JobStatusBadgeStyle("Aguardando Batch", colors.accentSoft, colors.accentText),
            JobStatus.WAITING_NETWORK to JobStatusBadgeStyle("Sem conexão", colors.warningSoft, colors.warning),
            JobStatus.WAITING_RATE_LIMIT to JobStatusBadgeStyle("Aguardando API", colors.warningSoft, colors.warning),
            JobStatus.PAUSED to JobStatusBadgeStyle("Pausado", colors.field, colors.textSecondary),
            JobStatus.PAUSED_BUDGET to JobStatusBadgeStyle("Teto atingido", colors.dangerSoft, colors.danger),
            JobStatus.QUEUED to JobStatusBadgeStyle("Na fila", colors.field, colors.textSecondary),
            JobStatus.COMPLETED to JobStatusBadgeStyle("Concluído", colors.positiveSoft, colors.positive),
            JobStatus.FAILED to JobStatusBadgeStyle("Falhou", colors.dangerSoft, colors.danger),
            JobStatus.CANCELLED to JobStatusBadgeStyle("Cancelado", colors.field, colors.textSecondary),
        )

        assertEquals(JobStatus.ALL, expectedStyles.keys)

        JobStatus.ALL.forEach { status ->
            val resolved = resolveJobStatusBadgeStyle(status, colors)
            assertTrue("Expected non-blank label for $status ($themeName)", resolved.label.isNotBlank())
            assertEquals("Unexpected style for $status ($themeName)", expectedStyles.getValue(status), resolved)
        }

        val unknownStatus = "UNKNOWN_STATUS"
        val unknownResolved = resolveJobStatusBadgeStyle(unknownStatus, colors)
        assertTrue("Expected non-blank label for unknown status ($themeName)", unknownResolved.label.isNotBlank())
        assertEquals(
            "Unexpected fallback style for unknown status ($themeName)",
            JobStatusBadgeStyle(unknownStatus, colors.field, colors.textSecondary),
            unknownResolved,
        )
    }

    @Test
    fun resolveJobStatusBadgeStyleMapsAllStatusesAndUnknownInDarkTheme() {
        assertAllStatusesForTheme("dark", DarkBookconverterColors)
    }

    @Test
    fun resolveJobStatusBadgeStyleMapsAllStatusesAndUnknownInLightTheme() {
        assertAllStatusesForTheme("light", LightBookconverterColors)
    }
}
