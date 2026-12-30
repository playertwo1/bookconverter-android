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
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesDialogs.kt")
        val adaptiveDialogCount = Regex("""AdaptiveFormDialog\s*\(""").findAll(src).count()
        assertEquals(
            "SeriesDialogs must use AdaptiveFormDialog for CreateSeriesDialog, EditSeriesDialog, AddEditTermDialog, and EditMemoryProposalDialog",
            4,
            adaptiveDialogCount,
        )
        // List-picker dialogs must remain on AlertDialog with bounded LazyColumn (never nested inside verticalScroll).
        val linkDialogSection = src.substringAfter("internal fun LinkBooksDialog(").substringBefore("internal fun AddEditTermDialog(")
        assertTrue("LinkBooksDialog must not nest LazyColumn inside AdaptiveFormDialog", !linkDialogSection.contains("AdaptiveFormDialog("))
        val extractDialogSection = src.substringAfter("internal fun PickBookForExtractionDialog(").substringBefore("internal fun EditMemoryProposalDialog(")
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

        val reviewSrc = resolveSource("io/github/playertwo1/bookconverter/ui/review/ReviewExportScreen.kt") + "\n" +
            resolveSource("io/github/playertwo1/bookconverter/ui/review/ReviewExportComponents.kt")
        assertEquals(
            "ReviewExportScreen must use AdaptiveFormDialog for chapter selector, block editor, and find-and-replace dialogs",
            3,
            Regex("""AdaptiveFormDialog\s*\(""").findAll(reviewSrc).count(),
        )
        assertTrue(
            "ReviewExportScreen must not nest verticalScroll inside AdaptiveFormDialog",
            !reviewSrc.contains(".verticalScroll("),
        )
        val reviewBlockCardSection = reviewSrc.substringAfter("internal fun ReviewBlockCard(").substringBefore("internal fun FindAndReplaceDialog(")
        assertTrue(
            "ReviewBlockCard must use AdaptiveTwoColumnRow for Editar and Retraduzir actions",
            reviewBlockCardSection.contains("AdaptiveTwoColumnRow("),
        )
        val findReplaceSection = reviewSrc.substringAfter("internal fun FindAndReplaceDialog(")
        assertTrue(
            "FindAndReplaceDialog must use AdaptiveToggleChip for independent match options",
            findReplaceSection.contains("AdaptiveToggleChip("),
        )

        val setupComponentsSrc = resolveSource("io/github/playertwo1/bookconverter/ui/translate/TranslationSetupComponents.kt")
        assertEquals(
            "TranslationSetupComponents must use AdaptiveFormDialog for shared ProviderConsentDialog",
            1,
            Regex("""AdaptiveFormDialog\s*\(""").findAll(setupComponentsSrc).count(),
        )
        val translateSrc = resolveSource("io/github/playertwo1/bookconverter/ui/translate/NewTranslationScreen.kt")
        assertTrue(
            "NewTranslationScreen must delegate consent dialog to shared ProviderConsentDialog",
            translateSrc.contains("ProviderConsentDialog("),
        )
        val batchSrc = resolveSource("io/github/playertwo1/bookconverter/ui/translate/BatchTranslationScreen.kt")
        assertTrue(
            "BatchTranslationScreen must delegate consent dialog to shared ProviderConsentDialog",
            batchSrc.contains("ProviderConsentDialog("),
        )
    }

    @Test
    fun activityScreenPinsSnackbarUsesAdaptiveFormDialogAndBookScopedSemantics() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/activity/ActivityScreen.kt")
        assertTrue("ActivityScreen must render a pinned SnackbarHost", src.contains("SnackbarHost("))
        assertTrue(
            "ActivityScreen must not render feedback inline as ActivityFeedbackBannerCard",
            !src.contains("ActivityFeedbackBannerCard("),
        )
        assertEquals(
            "ActivityScreen must use AdaptiveFormDialog for IncreaseBudgetDialog and IncreaseMoneyBudgetDialog",
            2,
            Regex("""AdaptiveFormDialog\s*\(""").findAll(src).count(),
        )
        val activeCardSection = src.substringAfter("private fun ActiveJobCard(").substringBefore("private fun QueuedJobCard(")
        assertTrue(
            "ActiveJobCard must expose book-scoped contentDescription semantics",
            activeCardSection.contains("contentDescription = ") && activeCardSection.contains("\${job.bookTitle}"),
        )
        val historyCardSection = src.substringAfter("private fun HistoryJobCard(").substringBefore("private fun BatchPill(")
        assertTrue(
            "HistoryJobCard must expose book-scoped contentDescription semantics",
            historyCardSection.contains("contentDescription = ") && historyCardSection.contains("\${job.bookTitle}"),
        )
    }

    @Test
    fun settingsScreenUsesScrollableDriveFolderDialogAndRadioSelectableSemantics() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/settings/SettingsScreen.kt")
        val driveDialogSection = src.substringAfter("private fun DriveFolderPickerDialog(")
            .substringBefore("private fun StatusBanner(")
        assertEquals(
            "DriveFolderPickerDialog must use AdaptiveFormDialog",
            1,
            Regex("""AdaptiveFormDialog\s*\(""").findAll(driveDialogSection).count(),
        )
        assertTrue(
            "DriveFolderPickerDialog must not nest LazyColumn inside AdaptiveFormDialog",
            !driveDialogSection.contains("LazyColumn("),
        )
        val slidingWindowSection = src.substringAfter("private fun SlidingWindowSettingsCard(")
            .substringBefore("private fun BackupSettingsCard(")
        assertTrue(
            "SlidingWindowSettingsCard must use Modifier.selectable with Role.RadioButton",
            slidingWindowSection.contains(".selectable(") && slidingWindowSection.contains("role = Role.RadioButton"),
        )
        assertTrue(
            "SlidingWindowSettingsCard must not use clickable(role = Role.RadioButton)",
            !slidingWindowSection.contains(".clickable(role = Role.RadioButton)"),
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
