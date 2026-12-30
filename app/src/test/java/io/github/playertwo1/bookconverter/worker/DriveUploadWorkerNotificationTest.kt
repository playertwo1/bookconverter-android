package io.github.playertwo1.bookconverter.worker

import io.github.playertwo1.bookconverter.MainActivity
import io.github.playertwo1.bookconverter.data.DriveProcessOutcome
import io.github.playertwo1.bookconverter.data.DriveProcessReport
import io.github.playertwo1.bookconverter.data.DriveTaskRunOutcome
import io.github.playertwo1.bookconverter.data.DriveUploadStatus
import io.github.playertwo1.bookconverter.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveUploadWorkerNotificationTest {

    private fun outcome(
        id: Long,
        title: String,
        status: String,
        error: String? = null,
    ) = DriveTaskRunOutcome(
        taskId = id,
        bookTitle = title,
        fileName = "$title.epub",
        status = status,
        lastError = error,
    )

    @Test
    fun returnsNullWhenNoAttentionItemsExist() {
        val report = DriveProcessReport(
            outcome = DriveProcessOutcome.DONE,
            completed = listOf(outcome(1L, "Fundação", DriveUploadStatus.COMPLETED)),
        )
        assertNull(DriveUploadWorker.buildFailureNotificationContent(report))
    }

    @Test
    fun buildsSingleReconnectNotificationNamingTheBook() {
        val report = DriveProcessReport(
            outcome = DriveProcessOutcome.DONE,
            needsReconnect = listOf(
                outcome(1L, "Duna", DriveUploadStatus.NEEDS_RECONNECT, "Reconectar para enviar"),
            ),
        )
        val content = DriveUploadWorker.buildFailureNotificationContent(report)
        assertNotNull(content)
        assertEquals("Envio ao Google Drive pausado", content?.title)
        assertTrue(content?.text?.contains("Duna") == true)
    }

    @Test
    fun buildsSingleFolderInaccessibleNotificationNamingTheBook() {
        val report = DriveProcessReport(
            outcome = DriveProcessOutcome.DONE,
            folderInaccessible = listOf(
                outcome(2L, "Neuromancer", DriveUploadStatus.FOLDER_INACCESSIBLE),
            ),
        )
        val content = DriveUploadWorker.buildFailureNotificationContent(report)
        assertNotNull(content)
        assertEquals("Pasta do Google Drive inacessível", content?.title)
        assertTrue(content?.text?.contains("Neuromancer") == true)
    }

    @Test
    fun buildsSinglePermanentFailureNotificationWithErrorReason() {
        val report = DriveProcessReport(
            outcome = DriveProcessOutcome.DONE,
            failedPermanent = listOf(
                outcome(
                    3L,
                    "O Problema dos Três Corpos",
                    DriveUploadStatus.FAILED_PERMANENT,
                    "Arquivo original do livro não encontrado no aparelho.",
                ),
            ),
        )
        val content = DriveUploadWorker.buildFailureNotificationContent(report)
        assertNotNull(content)
        assertEquals("Falha ao enviar para o Google Drive", content?.title)
        assertTrue(content?.text?.contains("O Problema dos Três Corpos") == true)
        assertTrue(content?.text?.contains("Arquivo original do livro não encontrado no aparelho.") == true)
    }

    @Test
    fun buildsNotificationWhenAutomaticRetriesAreExhausted() {
        val report = DriveProcessReport(
            outcome = DriveProcessOutcome.DONE,
            retriesExhausted = listOf(outcome(4L, "Fundação", DriveUploadStatus.FAILED_RETRYABLE, "Sem internet")),
        )
        val content = DriveUploadWorker.buildFailureNotificationContent(report)
        assertEquals("Envio ao Google Drive interrompido", content?.title)
        assertTrue(content?.text?.contains("Fundação") == true)
    }

    @Test
    fun collapsesMultipleFailuresIntoSingleSummaryNotification() {
        val report = DriveProcessReport(
            outcome = DriveProcessOutcome.DONE,
            needsReconnect = listOf(
                outcome(1L, "Duna", DriveUploadStatus.NEEDS_RECONNECT),
            ),
            failedPermanent = listOf(
                outcome(2L, "O Problema dos Três Corpos", DriveUploadStatus.FAILED_PERMANENT, "Erro 400"),
            ),
        )
        val content = DriveUploadWorker.buildFailureNotificationContent(report)
        assertNotNull(content)
        assertEquals("2 envios ao Google Drive precisam de atenção", content?.title)
        assertTrue(content?.text?.contains("Duna") == true)
        assertTrue(content?.text?.contains("mais 1") == true)
    }

    @Test
    fun resolvesActivityDeepLinkTabExtra() {
        assertEquals(Tab.Atividade, MainActivity.resolveTabExtra(MainActivity.TAB_ACTIVITY))
        assertNull(MainActivity.resolveTabExtra(null))
        assertNull(MainActivity.resolveTabExtra("unknown"))
    }
}
