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
    fun scannedPdfScreenGuardsReviewDiscardWithConfirmDialog() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/library/ScannedPdfScreen.kt")
        val dialogCount = Regex("""DestructiveConfirmDialog\s*\(""").findAll(src).count()
        assertEquals("ScannedPdfScreen.kt must use DestructiveConfirmDialog for ReviewStep discard", 1, dialogCount)

        val reviewStart = src.indexOf("private fun ReviewStep(")
        val exportedStart = src.indexOf("private fun ExportedStep(")
        assertTrue("ReviewStep must exist in ScannedPdfScreen.kt", reviewStart >= 0)
        assertTrue("ExportedStep must exist after ReviewStep in ScannedPdfScreen.kt", exportedStart > reviewStart)

        val reviewBody = src.substring(reviewStart, exportedStart)
        val exportedBody = src.substring(exportedStart)

        assertTrue(
            "ReviewStep must persist discard dialog state with rememberSaveable",
            reviewBody.contains("var confirmDiscardSession by rememberSaveable"),
        )
        assertFalse(
            "ReviewStep discard button must not dispatch DiscardSession directly",
            Regex("""ScannedTextButton\s*\([^)]*label\s*=\s*"Descartar sessão"[^)]*ScannedPdfEvent\.DiscardSession""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(reviewBody),
        )
        assertTrue(
            "ReviewStep must open DestructiveConfirmDialog",
            reviewBody.contains("DestructiveConfirmDialog("),
        )
        assertTrue(
            "ReviewStep DestructiveConfirmDialog must dispatch DiscardSession on confirm",
            Regex("""onConfirm\s*=\s*\{[^}]*onEvent\(ScannedPdfEvent\.DiscardSession\)""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(reviewBody),
        )
        assertTrue(
            "ExportedStep must continue dispatching DiscardSession directly on Converter outro PDF",
            Regex("""label\s*=\s*"Converter outro PDF"[^)]*onClick\s*=\s*\{\s*onEvent\(ScannedPdfEvent\.DiscardSession\)\s*\}""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(exportedBody),
        )
    }
}
