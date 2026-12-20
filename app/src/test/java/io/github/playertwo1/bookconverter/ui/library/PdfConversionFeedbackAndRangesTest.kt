package io.github.playertwo1.bookconverter.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfConversionFeedbackAndRangesTest {

    @Test
    fun formatPageRangesCollapsesContiguousRunsAndHandlesEdgeCases() {
        assertEquals(emptyList<String>(), formatPageRanges(emptyList()))
        assertEquals(listOf("7"), formatPageRanges(listOf(7)))
        assertEquals(listOf("1-4", "9", "12-15"), formatPageRanges(listOf(1, 2, 3, 4, 9, 12, 13, 14, 15)))
        assertEquals(
            listOf("1-4", "9", "12-15"),
            formatPageRanges(listOf(15, 12, 9, 13, 14, 2, 1, 4, 3, 2, 9, 0, -3)),
        )
        assertEquals(listOf("1-500"), formatPageRanges((1..500).toList()))
    }

    @Test
    fun summarizeIncompletePagesTruncatesOnlyWhenRangeCountExceedsLimit() {
        val compact = summarizeIncompletePages(listOf(1, 2, 3, 4, 9, 12, 13, 14, 15), maxCollapsedRanges = 8)
        assertFalse(compact.isTruncated)
        assertEquals(0, compact.hiddenRangeCount)
        assertEquals("1-4, 9, 12-15", compact.collapsedText)
        assertEquals("1-4, 9, 12-15", compact.fullText)

        val scattered = (1..25 step 2).toList() // 13 single-page ranges
        val summary = summarizeIncompletePages(scattered, maxCollapsedRanges = 8)
        assertTrue(summary.isTruncated)
        assertEquals(5, summary.hiddenRangeCount)
        assertEquals("1, 3, 5, 7, 9, 11, 13, 15 … (+5)", summary.collapsedText)
        assertEquals("1, 3, 5, 7, 9, 11, 13, 15, 17, 19, 21, 23, 25", summary.fullText)
    }

    @Test
    fun validatePreviewPageInputFlagsOutOfRangeAndNonNumericValues() {
        val blank = validatePreviewPageInput("", pageCount = 12)
        assertNull(blank.validPageNumber)
        assertFalse(blank.isError)
        assertEquals("Entre 1 e 12", blank.supportingText)

        val zero = validatePreviewPageInput("0", pageCount = 12)
        assertNull(zero.validPageNumber)
        assertTrue(zero.isError)
        assertEquals("Informe uma página entre 1 e 12.", zero.supportingText)

        val tooHigh = validatePreviewPageInput("13", pageCount = 12)
        assertNull(tooHigh.validPageNumber)
        assertTrue(tooHigh.isError)
        assertEquals("Informe uma página entre 1 e 12.", tooHigh.supportingText)

        val letters = validatePreviewPageInput("abc", pageCount = 12)
        assertNull(letters.validPageNumber)
        assertTrue(letters.isError)
        assertEquals("Informe uma página entre 1 e 12.", letters.supportingText)

        val valid = validatePreviewPageInput(" 5 ", pageCount = 12)
        assertEquals(5, valid.validPageNumber)
        assertFalse(valid.isError)
        assertNull(valid.supportingText)
    }

    @Test
    fun errorHandlersAndValidationGuardsEmitErrorFeedback() {
        val selectErr = PdfConversionStateTransitions.selectPdfError("Arquivo corrompido")
        assertTrue(selectErr.feedback is PdfConversionFeedback.Error)
        assertEquals("Arquivo corrompido", selectErr.feedback?.message)

        val selectDefaultErr = PdfConversionStateTransitions.selectPdfError(null)
        assertTrue(selectDefaultErr.feedback is PdfConversionFeedback.Error)
        assertEquals("Não foi possível ler este PDF", selectDefaultErr.feedback?.message)

        val baseState = PdfConversionUiState(pageCount = 10, title = "Livro")
        val inspectInvalid = PdfConversionStateTransitions.inspectPageInvalid(baseState)
        assertTrue(inspectInvalid.feedback is PdfConversionFeedback.Error)
        assertEquals("Informe uma página entre 1 e 10.", inspectInvalid.feedback?.message)

        val inspectErr = PdfConversionStateTransitions.inspectPageError(baseState, null)
        assertTrue(inspectErr.feedback is PdfConversionFeedback.Error)
        assertEquals("Não foi possível ler esta página", inspectErr.feedback?.message)

        val missingTitle = PdfConversionStateTransitions.analyzeMissingTitle(baseState.copy(title = ""))
        assertTrue(missingTitle.feedback is PdfConversionFeedback.Error)
        assertEquals("Informe o título do EPUB.", missingTitle.feedback?.message)

        val analyzeErr = PdfConversionStateTransitions.analyzeError(
            state = baseState,
            scannedPdfDetected = true,
            errorMessage = SCANNED_PDF_UNAVAILABLE_MESSAGE,
        )
        assertTrue(analyzeErr.feedback is PdfConversionFeedback.Error)
        assertTrue(analyzeErr.scannedPdfDetected)
        assertEquals(SCANNED_PDF_UNAVAILABLE_MESSAGE, analyzeErr.feedback?.message)

        val unconfirmed = PdfConversionStateTransitions.convertIncompleteUnconfirmed(baseState)
        assertTrue(unconfirmed.feedback is PdfConversionFeedback.Error)

        val convertErr = PdfConversionStateTransitions.convertError(baseState, "Falha de disco")
        assertTrue(convertErr.feedback is PdfConversionFeedback.Error)
        assertEquals("Falha de disco", convertErr.feedback?.message)

        val addErr = PdfConversionStateTransitions.addToLibraryError(baseState, null)
        assertTrue(addErr.feedback is PdfConversionFeedback.Error)
        assertEquals("Não foi possível adicionar o EPUB", addErr.feedback?.message)

        val saveErr = PdfConversionStateTransitions.saveError(baseState, "Permissão negada")
        assertTrue(saveErr.feedback is PdfConversionFeedback.Error)
        assertEquals("Permissão negada", saveErr.feedback?.message)
    }

    @Test
    fun completedActionsEmitSuccessAndNeutralOrCancellationNoticesEmitInfoAndDismissClears() {
        val baseState = PdfConversionUiState(
            pageCount = 10,
            title = "Livro",
            previews = listOf(PdfPagePreview(1, "Texto da página 1")),
        )

        val alreadyLoaded = PdfConversionStateTransitions.inspectPageAlreadyLoaded(baseState, 1)
        assertTrue(alreadyLoaded.feedback is PdfConversionFeedback.Info)
        assertEquals("A página 1 já está carregada na prévia.", alreadyLoaded.feedback?.message)

        val loadedBlank = PdfConversionStateTransitions.inspectPageLoaded(baseState, PdfPagePreview(2, ""))
        assertTrue(loadedBlank.feedback is PdfConversionFeedback.Info)
        assertEquals("A página 2 não contém texto extraível.", loadedBlank.feedback?.message)

        val loadedText = PdfConversionStateTransitions.inspectPageLoaded(baseState, PdfPagePreview(3, "Capítulo 1"))
        assertTrue(loadedText.feedback is PdfConversionFeedback.Success)
        assertEquals("Prévia da página 3 carregada.", loadedText.feedback?.message)

        val analyzedClean = PdfConversionStateTransitions.analyzeCompleted(baseState, emptyList())
        assertTrue(analyzedClean.feedback is PdfConversionFeedback.Success)
        assertTrue(analyzedClean.analysisComplete)
        assertFalse(analyzedClean.scannedPdfDetected)

        val analyzedIncomplete = PdfConversionStateTransitions.analyzeCompleted(baseState, listOf(2, 3))
        assertTrue(analyzedIncomplete.feedback is PdfConversionFeedback.Info)
        assertTrue(analyzedIncomplete.analysisComplete)
        assertTrue(analyzedIncomplete.scannedPdfDetected)

        val converted = PdfConversionStateTransitions.convertSucceeded(baseState, File("out.epub"))
        assertTrue(converted.feedback is PdfConversionFeedback.Success)
        assertEquals("out.epub", converted.outputFile?.name)

        val added = PdfConversionStateTransitions.addToLibrarySucceeded(converted)
        assertTrue(added.feedback is PdfConversionFeedback.Success)

        val saved = PdfConversionStateTransitions.saveSucceeded(converted)
        assertTrue(saved.feedback is PdfConversionFeedback.Success)

        val cancelled = PdfConversionStateTransitions.cancelled(baseState.copy(busy = true, phase = "Analisando"))
        assertTrue(cancelled.feedback is PdfConversionFeedback.Info)
        assertFalse(cancelled.busy)
        assertNull(cancelled.phase)

        val dismissed = PdfConversionStateTransitions.dismissFeedback(cancelled)
        assertNull(dismissed.feedback)
    }
}
