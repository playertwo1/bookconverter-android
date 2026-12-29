package io.github.playertwo1.bookconverter.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PdfConversionUiAndFilenameTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun suggestedEpubFileNameSanitizesTitleAndFallsBackWhenBlank() {
        assertEquals("Dom Casmurro.epub", PdfConversionViewModel.suggestedEpubFileName("Dom Casmurro"))
        assertEquals("Dom Casmurro.epub", PdfConversionViewModel.suggestedEpubFileName("  Dom Casmurro  "))
        assertEquals(
            "Livro_ Parte 1_2_______.epub",
            PdfConversionViewModel.suggestedEpubFileName("Livro: Parte 1/2?*<>|\"\\"),
        )
        assertEquals("livro-convertido.epub", PdfConversionViewModel.suggestedEpubFileName(""))
        assertEquals("livro-convertido.epub", PdfConversionViewModel.suggestedEpubFileName("   "))
        assertEquals("livro-convertido.epub", PdfConversionViewModel.suggestedEpubFileName("..."))
        assertEquals("Dom Casmurro.epub", PdfConversionViewModel.suggestedEpubFileName("Dom Casmurro.epub"))
        assertEquals("Dom Casmurro.EPUB", PdfConversionViewModel.suggestedEpubFileName("Dom Casmurro.EPUB"))
    }

    @Test
    fun titleChangedInvalidatesGeneratedOutputOnlyWhenTrimmedTitleChanges() {
        val outputFile = tempFolder.newFile("converted-1234.epub").apply { writeText("epub") }

        val withoutOutput = PdfConversionUiState(
            title = "Dom Casmurro",
            feedback = PdfConversionFeedback.Success("ok"),
        )
        val updatedWithoutOutput = PdfConversionStateTransitions.titleChanged(withoutOutput, "Quincas Borba")
        assertEquals("Quincas Borba", updatedWithoutOutput.state.title)
        assertNull(updatedWithoutOutput.state.outputFile)
        assertNull(updatedWithoutOutput.state.feedback)
        assertNull(updatedWithoutOutput.staleOutputFile)

        val withOutput = PdfConversionUiState(
            title = "Dom Casmurro",
            analysisComplete = true,
            outputFile = outputFile,
            feedback = PdfConversionFeedback.Success("EPUB validado e pronto para salvar ou adicionar à biblioteca."),
        )
        val sameTrimmed = PdfConversionStateTransitions.titleChanged(withOutput, "  Dom Casmurro  ")
        assertEquals("  Dom Casmurro  ", sameTrimmed.state.title)
        assertSame(outputFile, sameTrimmed.state.outputFile)
        assertEquals(withOutput.feedback, sameTrimmed.state.feedback)
        assertNull(sameTrimmed.staleOutputFile)

        val changedTrimmed = PdfConversionStateTransitions.titleChanged(withOutput, "Memórias Póstumas")
        assertEquals("Memórias Póstumas", changedTrimmed.state.title)
        assertNull(changedTrimmed.state.outputFile)
        assertTrue(changedTrimmed.state.analysisComplete)
        assertSame(outputFile, changedTrimmed.staleOutputFile)
        assertTrue(changedTrimmed.state.feedback is PdfConversionFeedback.Info)
        assertTrue(
            "Expected regeneration prompt in info feedback, got: ${changedTrimmed.state.feedback?.message}",
            changedTrimmed.state.feedback?.message.orEmpty().contains("EPUB novamente", ignoreCase = true),
        )

        deleteFilesRecursively(listOfNotNull(changedTrimmed.staleOutputFile))
        assertFalse("Stale output file must be deleted on invalidation", outputFile.exists())
    }

    @Test
    fun pdfConversionScreenUsesCompactTopBarPinnedStatusBoundedPreviewsAndStyledInputs() {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/ui/library/PdfConversionScreen.kt"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/ui/library/PdfConversionScreen.kt"),
        )
        val src = candidates.firstOrNull { it.isFile }?.readText()
            ?: error("PdfConversionScreen.kt not found from ${File(".").absolutePath}")

        assertFalse(
            "Full-width 'Voltar à biblioteca' button must be replaced by compact top bar",
            src.contains("Voltar à biblioteca"),
        )
        assertTrue(
            "Compact top bar must render compact back icon or glyph",
            src.contains("EditorialTopBar(") || src.contains("EditorialIcons.ArrowBack") || src.contains("Text(\"‹\""),
        )

        val beforeLazyColumn = src.substringBefore("LazyColumn(")
        val afterLazyColumn = src.substringAfter("LazyColumn(")
        assertTrue(
            "Pinned status region must render Cancelar operação above LazyColumn",
            beforeLazyColumn.contains("Cancelar operação"),
        )
        assertTrue(
            "Pinned status region must render PdfConversionFeedbackBanner above LazyColumn",
            beforeLazyColumn.contains("PdfConversionFeedbackBanner("),
        )
        assertFalse(
            "Cancelar operação must not remain inside LazyColumn",
            afterLazyColumn.substringBefore("private fun PdfPagePreviewCard").contains("Cancelar operação"),
        )
        assertFalse(
            "Page-check 'Ler' button must not use fixed Modifier.padding(top = 8.dp)",
            src.contains("Modifier.padding(top = 8.dp)"),
        )
        assertTrue(
            "PdfConversionScreen must use bookconverterTextFieldColors()",
            src.contains("colors = bookconverterTextFieldColors()"),
        )
        assertTrue(
            "PdfConversionScreen must use PdfConversionViewModel.suggestedEpubFileName",
            src.contains("PdfConversionViewModel.suggestedEpubFileName(state.title)"),
        )
        assertTrue(
            "PdfConversionScreen must expose Expandido/Recolhido stateDescription",
            src.contains("stateDescription =") && src.contains("\"Expandido\"") && src.contains("\"Recolhido\""),
        )
    }
}
