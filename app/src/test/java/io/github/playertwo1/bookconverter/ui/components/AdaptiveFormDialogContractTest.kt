package io.github.playertwo1.bookconverter.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AdaptiveFormDialogContractTest {

    private fun resolveSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/java/$relativePath"),
            File("app/src/main/java/$relativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("$relativePath not found from working directory ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun adaptiveLayoutDefinesScrollableAdaptiveFormDialogWith48dpButtons() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/components/AdaptiveLayout.kt")
        assertTrue("AdaptiveLayout.kt must define AdaptiveFormDialog", src.contains("fun AdaptiveFormDialog("))
        assertTrue("AdaptiveFormDialog must wrap AlertDialog", src.contains("AlertDialog("))
        assertTrue("AdaptiveFormDialog must scroll content vertically", src.contains(".verticalScroll(scrollState)"))
        assertTrue(
            "AdaptiveFormDialog dismiss button must enforce MinTouchTargetHeight",
            src.contains("minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight"),
        )
    }

    @Test
    fun seriesScreenMigratesAllFourFormDialogsWithoutWrappingListPickers() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesScreen.kt")
        val adaptiveDialogCount = Regex("""AdaptiveFormDialog\s*\(""").findAll(src).count()
        assertEquals(
            "SeriesScreen must use AdaptiveFormDialog for CreateSeriesDialog, EditSeriesDialog, AddEditTermDialog, and EditMemoryProposalDialog",
            4,
            adaptiveDialogCount,
        )
        // List-picker dialogs must remain on AlertDialog with bounded LazyColumn (never nested inside verticalScroll).
        val linkDialogSection = src.substringAfter("private fun LinkBooksDialog(").substringBefore("private fun AddEditTermDialog(")
        assertTrue("LinkBooksDialog must not nest LazyColumn inside AdaptiveFormDialog", !linkDialogSection.contains("AdaptiveFormDialog("))
        val extractDialogSection = src.substringAfter("private fun PickBookForExtractionDialog(").substringBefore("private fun EditMemoryProposalDialog(")
        assertTrue("PickBookForExtractionDialog must not nest LazyColumn inside AdaptiveFormDialog", !extractDialogSection.contains("AdaptiveFormDialog("))
    }

    @Test
    fun verificationReviewAndTranslationScreensUseAdaptiveFormDialog() {
        val verifySrc = resolveSource("io/github/playertwo1/bookconverter/ui/verify/VerificationScreen.kt")
        assertEquals(
            "VerificationScreen must use AdaptiveFormDialog for CreateBookSeriesDialog",
            1,
            Regex("""AdaptiveFormDialog\s*\(""").findAll(verifySrc).count(),
        )

        val reviewSrc = resolveSource("io/github/playertwo1/bookconverter/ui/review/ReviewExportScreen.kt")
        assertEquals(
            "ReviewExportScreen must use AdaptiveFormDialog for chapter selector, block editor, and find-and-replace dialogs",
            3,
            Regex("""AdaptiveFormDialog\s*\(""").findAll(reviewSrc).count(),
        )
        assertTrue(
            "ReviewExportScreen must not nest verticalScroll inside AdaptiveFormDialog",
            !reviewSrc.contains(".verticalScroll("),
        )
        val reviewBlockCardSection = reviewSrc.substringAfter("private fun ReviewBlockCard(").substringBefore("private fun FindAndReplaceDialog(")
        assertTrue(
            "ReviewBlockCard must use AdaptiveTwoColumnRow for Editar and Retraduzir actions",
            reviewBlockCardSection.contains("AdaptiveTwoColumnRow("),
        )
        val findReplaceSection = reviewSrc.substringAfter("private fun FindAndReplaceDialog(")
        assertTrue(
            "FindAndReplaceDialog must use AdaptiveToggleChip for independent match options",
            findReplaceSection.contains("AdaptiveToggleChip("),
        )

        val translateSrc = resolveSource("io/github/playertwo1/bookconverter/ui/translate/NewTranslationScreen.kt")
        assertEquals(
            "NewTranslationScreen must use AdaptiveFormDialog for provider consent dialog",
            1,
            Regex("""AdaptiveFormDialog\s*\(""").findAll(translateSrc).count(),
        )
    }

    @Test
    fun bookMetadataLookupDialogDisablesOutsideClickDismissAndRoutesBackByStep() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/BookMetadataLookupDialog.kt")
        assertTrue(
            "BookMetadataLookupDialog must disable dismissOnClickOutside",
            src.contains("dismissOnClickOutside = false"),
        )
        assertTrue(
            "BookMetadataLookupDialog must route onDismissRequest through step-aware handler",
            src.contains("handleBookMetadataLookupDismiss("),
        )
    }
}
