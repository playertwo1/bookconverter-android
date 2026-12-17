package io.github.playertwo1.bookconverter.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DestructiveConfirmDialogContractTest {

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
    fun componentsDefinesSharedDestructiveConfirmDialog() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/theme/Components.kt")
        assertTrue("Components.kt must define DestructiveConfirmDialog", src.contains("fun DestructiveConfirmDialog("))
        assertTrue("DestructiveConfirmDialog must use DangerButton", src.contains("DangerButton(onClick = onConfirm)"))
        assertTrue(
            "DestructiveConfirmDialog dismiss button must enforce 48dp touch target",
            src.contains("defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)"),
        )
        assertTrue("DestructiveConfirmDialog must default dismissLabel to Cancelar", src.contains("dismissLabel: String = \"Cancelar\""))
    }

    @Test
    fun providersScreenGuardsSignOutAndRemoveKey() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/settings/ProvidersScreen.kt")
        val dialogCount = Regex("""DestructiveConfirmDialog\s*\(""").findAll(src).count()
        assertEquals("ProvidersScreen must use DestructiveConfirmDialog for both destructive actions", 2, dialogCount)
        assertFalse("ChatGPT sign-out button must not call vm::signOutChatGpt directly", src.contains("onClick = vm::signOutChatGpt"))
        assertFalse("Remove key button must not call vm.removeKey(p) directly", src.contains("onClick = { vm.removeKey(p) }"))
        assertTrue("ChatGPT sign-out must still invoke vm.signOutChatGpt() on confirm", src.contains("vm.signOutChatGpt()"))
        assertTrue("Remove key must still invoke vm.removeKey(...) on confirm", src.contains("vm.removeKey(targetProvider)"))
    }

    @Test
    fun settingsScreenGuardsHardcoverAndDriveRemovals() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/settings/SettingsScreen.kt")
        val dialogCount = Regex("""DestructiveConfirmDialog\s*\(""").findAll(src).count()
        assertEquals("SettingsScreen.kt must use DestructiveConfirmDialog for Hardcover and Drive", 2, dialogCount)
        assertFalse("Hardcover removal button must not call vm::removeHardcoverToken directly", src.contains("onClick = vm::removeHardcoverToken"))
        assertFalse("Drive disconnect button must not call vm::disconnectDrive directly", src.contains("onClick = vm::disconnectDrive"))
        assertTrue("Hardcover removal must invoke vm.removeHardcoverToken() on confirm", src.contains("vm.removeHardcoverToken()"))
        assertTrue("Drive disconnect must invoke vm.disconnectDrive() on confirm", src.contains("vm.disconnectDrive()"))
        assertFalse("driveClientSecret must never use rememberSaveable", Regex("""driveClientSecret\s+by\s+rememberSaveable""").containsMatchIn(src))
        assertFalse("hardcoverTokenInput must never use rememberSaveable", Regex("""hardcoverTokenInput\s+by\s+rememberSaveable""").containsMatchIn(src))
    }

    @Test
    fun seriesScreenGuardsGlossaryAndMemoryDeletions() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesScreen.kt")
        val dialogCount = Regex("""DestructiveConfirmDialog\s*\(""").findAll(src).count()
        assertEquals("SeriesScreen.kt must use DestructiveConfirmDialog for glossary and memory deletions", 2, dialogCount)
        assertFalse("Glossary delete button must not call onDeleteTerm directly", src.contains("onClick = { onDeleteTerm(entry.id) }"))
        assertFalse("Memory delete button must not call onDeleteMemoryEntry directly", src.contains("onClick = { onDeleteMemoryEntry(entry.id) }"))
        assertTrue("Glossary delete dialog must preserve entry ID via rememberSaveable", src.contains("var termIdToDelete by rememberSaveable"))
        assertTrue("Memory delete dialog must preserve entry ID via rememberSaveable", src.contains("var memoryEntryIdToDelete by rememberSaveable"))
    }

    @Test
    fun scannedPdfScreenGuardsDiscardAndBackDuringTranscriptionAndWrapsPageChips() {
        val screenSrc = resolveSource("io/github/playertwo1/bookconverter/ui/library/ScannedPdfScreen.kt")
        val dialogCount = Regex("""DestructiveConfirmDialog\s*\(""").findAll(screenSrc).count()
        assertEquals(
            "ScannedPdfScreen.kt must use DestructiveConfirmDialog for discard and active-transcription exit",
            2,
            dialogCount,
        )
        assertFalse(
            "ScannedPdfScreen must not use fixed perRow = 5 page grids",
            screenSrc.contains("perRow = 5"),
        )
        assertTrue(
            "ScannedPdfScreen must wrap page chips with FlowRow",
            screenSrc.contains("FlowRow("),
        )
        assertTrue(
            "ScannedPdfScreen must guard discard in ReviewStep via rememberSaveable",
            screenSrc.contains("var showDiscardConfirmDialog by rememberSaveable"),
        )
        assertTrue(
            "ScannedPdfScreen must intercept system back during TRANSCRIBING",
            screenSrc.contains("BackHandler(onBack = handleBack)") &&
                screenSrc.contains("uiState.step == ScannedPdfStep.TRANSCRIBING"),
        )
        assertTrue(
            "Confirming exit during transcription must dispatch CancelProcessing",
            screenSrc.contains("onEvent(ScannedPdfEvent.CancelProcessing)"),
        )

        val scaffoldSrc = resolveSource("io/github/playertwo1/bookconverter/ui/AppScaffold.kt")
        assertFalse(
            "AppScaffold must not register an unconditional BackHandler for closeScannedPdf",
            scaffoldSrc.contains("BackHandler { closeScannedPdf() }"),
        )
    }
}
