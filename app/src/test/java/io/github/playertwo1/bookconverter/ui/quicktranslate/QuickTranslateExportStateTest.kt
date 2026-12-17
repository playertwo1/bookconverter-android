package io.github.playertwo1.bookconverter.ui.quicktranslate

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class QuickTranslateExportStateTest {

    @Test
    fun runExportSetsFlagAndProgressTextGuardsConcurrentDriveUploadAndResetsInFinally() = runBlocking {
        val state = MutableStateFlow(QuickTranslateUiState(translatedText = "Olá mundo"))
        val coordinator = QuickTranslateExportCoordinator(state)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val exportJob = async(Dispatchers.Default) {
            coordinator.runExport(
                progressText = "Exportando…",
                onError = { "Erro ao exportar: ${it.message}" },
            ) {
                started.complete(Unit)
                release.await()
                "Exportado em TXT com sucesso!"
            }
        }

        started.await()
        assertTrue(state.value.isExporting)
        assertFalse(state.value.isUploadingToDrive)
        assertEquals("Exportando…", state.value.exportProgressText)

        val blockedUpload = coordinator.runDriveUpload(
            progressText = "Enviando ao Drive…",
            onError = { "Erro: ${it.message}" },
        ) {
            "should-not-run"
        }
        assertFalse("Drive upload must be blocked while export is running", blockedUpload)
        assertTrue(state.value.isExporting)
        assertFalse(state.value.isUploadingToDrive)

        release.complete(Unit)
        assertTrue(exportJob.await())
        assertFalse(state.value.isExporting)
        assertFalse(state.value.isUploadingToDrive)
        assertNull(state.value.exportProgressText)
        assertEquals("Exportado em TXT com sucesso!", state.value.statusMessage)
        assertNull(state.value.errorMessage)
    }

    @Test
    fun runDriveUploadSetsUploadingFlagGuardsConcurrentExportAndResetsOnError() = runBlocking {
        val state = MutableStateFlow(QuickTranslateUiState(translatedText = "Olá mundo"))
        val coordinator = QuickTranslateExportCoordinator(state)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val uploadJob = async(Dispatchers.Default) {
            coordinator.runDriveUpload(
                progressText = "Enviando ao Drive…",
                onError = { "Erro ao enviar para o Google Drive: ${it.message}" },
            ) {
                started.complete(Unit)
                release.await()
                throw IOException("Tempo esgotado")
            }
        }

        started.await()
        assertFalse(state.value.isExporting)
        assertTrue(state.value.isUploadingToDrive)
        assertEquals("Enviando ao Drive…", state.value.exportProgressText)
        assertNull("Drive upload must not overwrite translation progressText", state.value.progressText)

        val blockedExport = coordinator.runExport(
            progressText = "Exportando…",
            onError = { "Erro: ${it.message}" },
        ) {
            "should-not-run"
        }
        assertFalse("Local export must be blocked while Drive upload is running", blockedExport)

        release.complete(Unit)
        assertFalse(uploadJob.await())
        assertFalse(state.value.isExporting)
        assertFalse(state.value.isUploadingToDrive)
        assertNull(state.value.exportProgressText)
        assertNull(state.value.statusMessage)
        assertEquals("Erro ao enviar para o Google Drive: Tempo esgotado", state.value.errorMessage)
    }
}
