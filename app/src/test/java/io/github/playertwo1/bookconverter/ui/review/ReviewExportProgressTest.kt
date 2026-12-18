package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ReviewExportProgressTest {

    @Test
    fun exportProgressLabelsAreDistinctAndNonBlankForAllOperations() {
        val labels = listOf(
            ReviewExportProgressLabels.EXPORT_EPUB,
            ReviewExportProgressLabels.PREPARE_SHARE,
            ReviewExportProgressLabels.EXPORT_DOCX,
            ReviewExportProgressLabels.EXPORT_PDF,
            ReviewExportProgressLabels.uploadToDrive("EPUB"),
            ReviewExportProgressLabels.uploadToDrive("PDF"),
        )
        assertTrue(labels.all { it.isNotBlank() })
        assertEquals(labels.size, labels.toSet().size)
        assertEquals("Enviando EPUB ao Drive…", ReviewExportProgressLabels.uploadToDrive("epub"))
        assertEquals("Enviando PDF ao Drive…", ReviewExportProgressLabels.uploadToDrive("pdf"))
    }

    @Test
    fun runExportSetsProgressLabelGuardsConcurrentCallsAndClearsOnCompletion() = runBlocking {
        val runner = ReviewExportActionRunner()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val firstJob = async(Dispatchers.Default) {
            runner.runExport(
                progressLabel = ReviewExportProgressLabels.EXPORT_EPUB,
                onError = { "Erro: ${it.message}" },
            ) {
                started.complete(Unit)
                release.await()
                "done"
            }
        }

        started.await()
        assertTrue(runner.state.value.isExporting)
        assertEquals(ReviewExportProgressLabels.EXPORT_EPUB, runner.state.value.exportProgressLabel)

        val concurrentResult = runner.runExport(
            progressLabel = ReviewExportProgressLabels.EXPORT_PDF,
            onError = { "Erro: ${it.message}" },
        ) {
            "should-not-run"
        }
        assertNull("Concurrent export must be ignored while exporting", concurrentResult)
        assertEquals(ReviewExportProgressLabels.EXPORT_EPUB, runner.state.value.exportProgressLabel)

        release.complete(Unit)
        assertEquals("done", firstJob.await())
        assertFalse(runner.state.value.isExporting)
        assertNull(runner.state.value.exportProgressLabel)
        assertNull(runner.state.value.errorMessage)
    }

    @Test
    fun runExportClearsProgressLabelAndSetsErrorMessageOnFailure() = runBlocking {
        val runner = ReviewExportActionRunner()

        val result = runner.runExport<String>(
            progressLabel = ReviewExportProgressLabels.uploadToDrive("PDF"),
            onError = { e -> "Falha ao enviar para o Google Drive: ${e.message}" },
        ) {
            throw IOException("Sem conexão")
        }

        assertNull(result)
        assertFalse(runner.state.value.isExporting)
        assertNull(runner.state.value.exportProgressLabel)
        assertEquals("Falha ao enviar para o Google Drive: Sem conexão", runner.state.value.errorMessage)
    }

    @Test
    fun epubExportNamingReflectsMonolingualAndBilingualModes() {
        assertEquals(EpubExportMode.MONOLINGUAL, ReviewExportUiState().exportMode)
        assertEquals(EpubExportMode.MONOLINGUAL, ReviewActionState().exportMode)

        assertEquals("Dom_Casmurro-pt-BR.epub", ReviewEpubExportNaming.fileName("Dom_Casmurro", EpubExportMode.MONOLINGUAL))
        assertEquals("Dom_Casmurro-bilingual.epub", ReviewEpubExportNaming.fileName("Dom_Casmurro", EpubExportMode.BILINGUAL))

        assertEquals("pt-BR", ReviewEpubExportNaming.badgeLabel(EpubExportMode.MONOLINGUAL))
        assertEquals("Bilíngue", ReviewEpubExportNaming.badgeLabel(EpubExportMode.BILINGUAL))

        assertEquals("Compartilhar EPUB pt-BR", ReviewEpubExportNaming.shareChooserTitle(EpubExportMode.MONOLINGUAL))
        assertEquals("Compartilhar EPUB bilíngue", ReviewEpubExportNaming.shareChooserTitle(EpubExportMode.BILINGUAL))

        assertEquals("EPUB pt-BR", ReviewEpubExportNaming.exportedLabel(EpubExportMode.MONOLINGUAL))
        assertEquals("EPUB bilíngue", ReviewEpubExportNaming.exportedLabel(EpubExportMode.BILINGUAL))
    }
}
