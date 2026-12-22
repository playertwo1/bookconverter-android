package io.github.playertwo1.bookconverter.ui.series

import io.github.playertwo1.bookconverter.data.GlossaryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SeriesDetailStateAndRoutingTest {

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
    fun handleSeriesDetailBackShowsDiscardDialogWhenNotesModified() {
        var discardShown = 0
        var backCalls = 0

        handleSeriesDetailBack(
            isNotesModified = true,
            onShowDiscardDialog = { discardShown++ },
            onBack = { backCalls++ },
        )

        assertEquals(1, discardShown)
        assertEquals(0, backCalls)
    }

    @Test
    fun handleSeriesDetailBackExitsImmediatelyWhenNotesUnmodified() {
        var discardShown = 0
        var backCalls = 0

        handleSeriesDetailBack(
            isNotesModified = false,
            onShowDiscardDialog = { discardShown++ },
            onBack = { backCalls++ },
        )

        assertEquals(0, discardShown)
        assertEquals(1, backCalls)
    }

    @Test
    fun filterGlossaryEntriesMatchesSourceAndTargetCaseInsensitively() {
        val entries = listOf(
            GlossaryEntry(id = 1L, seriesId = 10L, sourceTerm = "Golden Snitch", targetTerm = "Pomo de Ouro", notes = "Quadribol", updatedAt = 1L),
            GlossaryEntry(id = 2L, seriesId = 10L, sourceTerm = "Winterfell", targetTerm = "Winterfell", notes = "Castelo", updatedAt = 2L),
            GlossaryEntry(id = 3L, seriesId = 10L, sourceTerm = "Stormlight", targetTerm = "Luz da Tempestade", notes = null, updatedAt = 3L),
        )

        assertEquals(entries, filterGlossaryEntries(entries, ""))
        assertEquals(entries, filterGlossaryEntries(entries, "   "))
        assertEquals(listOf(entries[0]), filterGlossaryEntries(entries, "snitch"))
        assertEquals(listOf(entries[0]), filterGlossaryEntries(entries, "  POMO DE OURO  "))
        assertEquals(listOf(entries[2]), filterGlossaryEntries(entries, "tempestade"))
        assertEquals(emptyList<GlossaryEntry>(), filterGlossaryEntries(entries, "Quadribol"))
    }

    @Test
    fun appScaffoldHoistsOpenSeriesIdOutsideBottomTabsAndClearsOnRestore() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/AppScaffold.kt")

        assertTrue(
            "AppScaffold must hoist openSeriesId with rememberSaveable",
            src.contains("var openSeriesId by rememberSaveable { mutableStateOf<Long?>(null) }"),
        )
        assertFalse(
            "AppScaffold must not register an unconditional BackHandler for openSeriesId",
            src.contains("BackHandler { openSeriesId = null }"),
        )

        val beforeElse = src.substringBefore("else -> {")
        assertTrue(
            "AppScaffold must render SeriesDetailRoute outside the bottom-tab branch",
            beforeElse.contains("openingSeries != null -> {") && beforeElse.contains("SeriesDetailRoute("),
        )

        val tabBranch = src.substringAfter("else -> {")
        assertTrue(
            "Tab.Series must pass onOpenSeries to SeriesScreen",
            tabBranch.contains("Tab.Series -> SeriesScreen(") && tabBranch.contains("onOpenSeries = { openSeriesId = it }"),
        )

        val restoreBlock = tabBranch.substringAfter("onRestoreCompleted = { message ->").substringBefore("onRestoreCompleted(message)")
        assertTrue(
            "onRestoreCompleted must clear openSeriesId",
            restoreBlock.contains("openSeriesId = null"),
        )
    }

    @Test
    fun seriesScreenPersistsDraftsAndEditDialogsWithSaveableStateAndExitGuard() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesScreen.kt")

        assertTrue(
            "notesText must use rememberSaveable(series.id, series.styleNotes)",
            src.contains("var notesText by rememberSaveable(series.id, series.styleNotes) { mutableStateOf(series.styleNotes) }"),
        )
        assertTrue(
            "termIdToEdit must use rememberSaveable",
            src.contains("var termIdToEdit by rememberSaveable { mutableStateOf<Long?>(null) }"),
        )
        assertTrue(
            "entryIdToEdit must use rememberSaveable",
            src.contains("var entryIdToEdit by rememberSaveable { mutableStateOf<Long?>(null) }"),
        )
        assertTrue(
            "showDiscardNotesDialog must use rememberSaveable",
            src.contains("var showDiscardNotesDialog by rememberSaveable { mutableStateOf(false) }"),
        )
        assertTrue(
            "glossaryQuery must use rememberSaveable(series.id)",
            src.contains("var glossaryQuery by rememberSaveable(series.id) { mutableStateOf(\"\") }"),
        )
        assertTrue(
            "SeriesDetailScreen must guard both BackHandler and top Back button via handleBack",
            src.contains("BackHandler(onBack = handleBack)") &&
                src.contains(".clickable(role = Role.Button, onClickLabel = \"Voltar\", onClick = handleBack)"),
        )

        val addEditDialog = src
            .substringAfter("private fun AddEditTermDialog(")
            .substringBefore("private fun DeleteSeriesDialog(")
        assertTrue(
            "AddEditTermDialog must persist source, target, and notes with rememberSaveable(initialEntry?.id)",
            addEditDialog.contains("var source by rememberSaveable(initialEntry?.id)") &&
                addEditDialog.contains("var target by rememberSaveable(initialEntry?.id)") &&
                addEditDialog.contains("var notes by rememberSaveable(initialEntry?.id)"),
        )
    }

    @Test
    fun seriesScreenHidesDecorativeChevronsFromTalkBackAndUsesKeyedLazyItems() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesScreen.kt")

        val seriesCard = src
            .substringAfter("private fun SeriesCard(")
            .substringBefore("private fun SeriesDetailScreen(")
        assertTrue(
            "SeriesCard decorative chevron must use clearAndSetSemantics {}",
            seriesCard.contains("\"›\"") && seriesCard.contains(".clearAndSetSemantics {}"),
        )

        val detailHeader = src
            .substringAfter("item(key = \"series-detail-header\")")
            .substringBefore("message?.let")
        assertTrue(
            "SeriesDetailScreen top Back chevron must use clearAndSetSemantics {}",
            detailHeader.contains("\"‹\"") && detailHeader.contains("Modifier.clearAndSetSemantics {}"),
        )

        val pickBookDialog = src
            .substringAfter("private fun PickBookForExtractionDialog(")
            .substringBefore("private fun EditMemoryProposalDialog(")
        assertTrue(
            "PickBookForExtractionDialog decorative chevron must use clearAndSetSemantics {}",
            pickBookDialog.contains("\"›\"") && pickBookDialog.contains("Modifier.clearAndSetSemantics {}"),
        )

        val detailSection = src
            .substringAfter("// Section: Livros da Série")
            .substringBefore("// Section: Zona de Perigo")
        assertTrue(
            "linkedBooks must render as keyed LazyColumn items",
            detailSection.contains("items(linkedBooks, key = { \"linked-book-\${it.id}\" })"),
        )
        assertFalse(
            "linkedBooks must not render eagerly with forEach",
            detailSection.contains("linkedBooks.forEach"),
        )
        assertTrue(
            "filteredGlossary must render as keyed LazyColumn items",
            detailSection.contains("items(filteredGlossary, key = { \"glossary-\${it.id}\" })"),
        )
        assertFalse(
            "glossary must not render eagerly with forEach",
            detailSection.contains("glossary.forEach"),
        )
        assertTrue(
            "filteredEntries must render as keyed LazyColumn items",
            detailSection.contains("items(filteredEntries, key = { \"memory-\${it.id}\" })"),
        )
        assertFalse(
            "filteredEntries must not render eagerly with forEach",
            detailSection.contains("filteredEntries.forEach"),
        )
    }
}
