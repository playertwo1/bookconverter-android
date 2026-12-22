package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.epub.ExportValidationReport
import io.github.playertwo1.bookconverter.ui.components.shouldStackExportControls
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

        assertEquals("Salvar EPUB pt-BR", ReviewEpubExportNaming.saveButtonLabel(EpubExportMode.MONOLINGUAL))
        assertEquals("Salvar EPUB bilíngue", ReviewEpubExportNaming.saveButtonLabel(EpubExportMode.BILINGUAL))
        assertEquals("Salvar EPUB apenas em pt-BR", ReviewEpubExportNaming.saveContentDescription(EpubExportMode.MONOLINGUAL))
        assertEquals("Salvar EPUB bilíngue", ReviewEpubExportNaming.saveContentDescription(EpubExportMode.BILINGUAL))

        assertEquals("Compartilhar EPUB pt-BR", ReviewEpubExportNaming.shareButtonLabel(EpubExportMode.MONOLINGUAL))
        assertEquals("Compartilhar EPUB bilíngue", ReviewEpubExportNaming.shareButtonLabel(EpubExportMode.BILINGUAL))
        assertEquals("Compartilhar EPUB apenas em pt-BR", ReviewEpubExportNaming.shareContentDescription(EpubExportMode.MONOLINGUAL))
        assertEquals("Compartilhar EPUB bilíngue", ReviewEpubExportNaming.shareContentDescription(EpubExportMode.BILINGUAL))

        assertEquals("Enviar EPUB pt-BR p/ Drive", ReviewEpubExportNaming.driveButtonLabel(EpubExportMode.MONOLINGUAL))
        assertEquals("Enviar EPUB bilíngue p/ Drive", ReviewEpubExportNaming.driveButtonLabel(EpubExportMode.BILINGUAL))
        assertEquals("Enviar EPUB apenas em pt-BR para o Google Drive", ReviewEpubExportNaming.driveContentDescription(EpubExportMode.MONOLINGUAL))
        assertEquals("Enviar EPUB bilíngue para o Google Drive", ReviewEpubExportNaming.driveContentDescription(EpubExportMode.BILINGUAL))
    }

    @Test
    fun validationBannerTextPrependsExportedModeAndIncludesWarnings() {
        val cleanReport = ExportValidationReport(
            valid = true,
            spineCountOriginal = 12,
            spineCountExported = 12,
            totalBlocks = 100,
            translatedBlocks = 100,
            untranslatedBlocks = 0,
            issues = emptyList(),
            warnings = emptyList(),
        )
        assertEquals(
            "EPUB pt-BR válido · 12/12 capítulos · 100 blocos traduzidos · original intacto",
            ReviewEpubExportNaming.validationBannerText(EpubExportMode.MONOLINGUAL, cleanReport),
        )
        assertEquals(
            "EPUB bilíngue válido · 12/12 capítulos · 100 blocos traduzidos · original intacto",
            ReviewEpubExportNaming.validationBannerText(EpubExportMode.BILINGUAL, cleanReport),
        )

        val reportWithWarnings = cleanReport.copy(warnings = listOf("2 blocos sem tradução"))
        assertEquals(
            "EPUB bilíngue válido · 12/12 capítulos · 100 blocos traduzidos · original intacto\nAvisos: 2 blocos sem tradução",
            ReviewEpubExportNaming.validationBannerText(EpubExportMode.BILINGUAL, reportWithWarnings),
        )
    }

    @Test
    fun exportReportModePersistsAcrossSubsequentModeToggle() {
        val runner = ReviewExportActionRunner()
        assertNull(ReviewExportUiState().exportReportMode)
        assertNull(runner.state.value.exportReportMode)

        runner.setExportMode(EpubExportMode.BILINGUAL)
        val bilingualReport = ExportValidationReport(
            valid = true,
            spineCountOriginal = 5,
            spineCountExported = 5,
            totalBlocks = 20,
            translatedBlocks = 20,
            untranslatedBlocks = 0,
            issues = emptyList(),
        )
        runner.recordExportReport(
            report = bilingualReport,
            mode = EpubExportMode.BILINGUAL,
            statusMessage = "EPUB bilíngue exportado com sucesso!",
        )
        assertEquals(bilingualReport, runner.state.value.exportReport)
        assertEquals(EpubExportMode.BILINGUAL, runner.state.value.exportReportMode)

        // Switching the selector after export must not change the validated report's mode.
        runner.setExportMode(EpubExportMode.MONOLINGUAL)
        assertEquals(EpubExportMode.MONOLINGUAL, runner.state.value.exportMode)
        assertEquals(EpubExportMode.BILINGUAL, runner.state.value.exportReportMode)

        // Recording a subsequent monolingual export updates exportReportMode.
        val monolingualReport = bilingualReport.copy(translatedBlocks = 18, untranslatedBlocks = 2)
        runner.recordExportReport(
            report = monolingualReport,
            mode = EpubExportMode.MONOLINGUAL,
            statusMessage = "EPUB pt-BR exportado com sucesso!",
        )
        assertEquals(monolingualReport, runner.state.value.exportReport)
        assertEquals(EpubExportMode.MONOLINGUAL, runner.state.value.exportReportMode)
    }

    @Test
    fun shouldStackExportControlsWhenWidthIsNarrowOrFontScaleIsElevated() {
        assertFalse(shouldStackExportControls(maxWidthDp = 336f, fontScale = 1.0f))
        assertFalse(shouldStackExportControls(maxWidthDp = 300f, fontScale = 1.15f))
        assertTrue(shouldStackExportControls(maxWidthDp = 299f, fontScale = 1.0f))
        assertTrue(shouldStackExportControls(maxWidthDp = 360f, fontScale = 1.2f))
        assertTrue(shouldStackExportControls(maxWidthDp = 260f, fontScale = 1.5f))
    }
}
