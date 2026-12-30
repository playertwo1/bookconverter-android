package io.github.playertwo1.bookconverter.ui.series

import io.github.playertwo1.bookconverter.data.GlossaryEntry
import kotlinx.coroutines.flow.take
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
            "AppScaffold must hoist detailBackStack with rememberSaveable",
            src.contains("var detailBackStack by rememberSaveable(stateSaver = DetailBackStackSaver)"),
        )
        assertFalse(
            "AppScaffold must not register an unconditional BackHandler for SeriesDetailRoute",
            src.substringAfter("is DetailDestination.Series -> {")
                .substringBefore("is DetailDestination.Book -> {")
                .contains("BackHandler"),
        )

        assertTrue(
            "AppScaffold must render SeriesDetailRoute inside DetailDestination.Series branch",
            src.contains("is DetailDestination.Series -> {") && src.contains("SeriesDetailRoute("),
        )

        val tabBranch = src.substringAfter("null -> {")
        assertTrue(
            "Tab.Series must pass onOpenSeries and onOpenBook to SeriesScreen",
            tabBranch.contains("Tab.Series -> SeriesScreen(") &&
                tabBranch.contains("onOpenSeries = { pushDetail(DetailDestination.Series(it)) }") &&
                tabBranch.contains("onOpenBook = { pushDetail(DetailDestination.Book(it)) }"),
        )
        assertTrue(
            "Tab.Biblioteca must pass onOpenSeries to LibraryScreen",
            tabBranch.contains("Tab.Biblioteca -> LibraryScreen(") &&
                tabBranch.contains("onOpenSeries = { pushDetail(DetailDestination.Series(it)) }"),
        )

        val restoreBlock = tabBranch.substringAfter("onRestoreCompleted = { message ->").substringBefore("onRestoreCompleted(message)")
        assertTrue(
            "onRestoreCompleted must clear detailBackStack",
            restoreBlock.contains("detailBackStack = emptyList()"),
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
                (
                    src.contains("EditorialTopBar(") &&
                        src.substringAfter("private fun SeriesDetailScreen(").contains("onBack = handleBack")
                    ),
        )

        val dialogsSrc = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesDialogs.kt")
        val addEditDialog = dialogsSrc
            .substringAfter("internal fun AddEditTermDialog(")
            .substringBefore("internal fun DeleteSeriesDialog(")
        assertTrue(
            "AddEditTermDialog must persist source, target, and notes with rememberSaveable(initialEntry?.id)",
            addEditDialog.contains("var source by rememberSaveable(initialEntry?.id)") &&
                addEditDialog.contains("var target by rememberSaveable(initialEntry?.id)") &&
                addEditDialog.contains("var notes by rememberSaveable(initialEntry?.id)"),
        )
    }

    @Test
    fun handleSeriesDetailBackShowsDiscardDialogWhenExtractingMemory() {
        var discardShown = 0
        var backCalls = 0

        handleSeriesDetailBack(
            isNotesModified = false,
            isExtractingMemory = true,
            onShowDiscardDialog = { discardShown++ },
            onBack = { backCalls++ },
        )

        assertEquals(1, discardShown)
        assertEquals(0, backCalls)
    }

    @Test
    fun observeSeriesDetailLoadStateTransitionsFromLoadingToFoundAndMissing() = kotlinx.coroutines.runBlocking {
        val sampleSeries = io.github.playertwo1.bookconverter.data.Series(
            id = 42L,
            name = "O Senhor dos Anéis",
            author = "J.R.R. Tolkien",
            styleNotes = "",
            glossaryVersion = 1,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val selectedId = kotlinx.coroutines.flow.MutableStateFlow<Long?>(42L)
        val missingEmissions = mutableListOf<SeriesDetailLoadState>()
        observeSeriesDetailLoadState(
            selectedSeriesId = selectedId,
            observeById = { kotlinx.coroutines.flow.flowOf(null) },
        ).take(2).collect { missingEmissions += it }
        assertEquals(
            listOf(SeriesDetailLoadState.Loading, SeriesDetailLoadState.Missing),
            missingEmissions,
        )

        val foundEmissions = mutableListOf<SeriesDetailLoadState>()
        observeSeriesDetailLoadState(
            selectedSeriesId = selectedId,
            observeById = { kotlinx.coroutines.flow.flowOf(sampleSeries) },
        ).take(2).collect { foundEmissions += it }
        assertEquals(
            listOf(SeriesDetailLoadState.Loading, SeriesDetailLoadState.Found(sampleSeries)),
            foundEmissions,
        )
    }

    @Test
    fun isSeriesErrorMessageClassifiesErrorsAndSuccessMessages() {
        assertTrue(isSeriesErrorMessage("Erro ao importar .txt: formato inválido na linha 4."))
        assertTrue(isSeriesErrorMessage("Falha ao exportar glossário."))
        assertTrue(isSeriesErrorMessage("Não foi possível ler o arquivo."))
        assertFalse(isSeriesErrorMessage("Termo salvo no glossário."))
        assertFalse(isSeriesErrorMessage("Notas de estilo salvas."))
    }

    @Test
    fun seriesScreenHidesDecorativeChevronsFromTalkBackAndUsesKeyedLazyItems() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesScreen.kt")
        val seriesCard = src.substringAfter("private fun SeriesCard(").substringBefore("private fun SeriesDetailScreen(")
        assertTrue(
            "SeriesCard decorative chevron must use clearAndSetSemantics {}",
            (seriesCard.contains("EditorialIcons.ChevronRight") || seriesCard.contains("\"›\"")) &&
                seriesCard.contains(".clearAndSetSemantics {}"),
        )

        val detailHeader = src
            .substringAfter("// Pinned Header, Section Tabs, and Persistent Error Banner")
            .substringBefore("LazyColumn(")
        val editorialSrc = resolveSource("io/github/playertwo1/bookconverter/ui/theme/EditorialComponents.kt")
        val editorialTopBar = editorialSrc
            .substringAfter("fun EditorialTopBar(")
            .substringBefore("fun EditorialExpandableChevron(")
        assertTrue(
            "SeriesDetailScreen pinned header must use EditorialTopBar with clearAndSetSemantics {} on back icon",
            detailHeader.contains("EditorialTopBar(") &&
                editorialTopBar.contains("EditorialIcons.ArrowBack") &&
                editorialTopBar.contains(".clearAndSetSemantics {}"),
        )
        assertTrue("SeriesDetailScreen must include pinned 3-tab switcher", detailHeader.contains("SeriesDetailTab.entries.forEach"))
        assertTrue("SeriesDetailScreen must render pinned persistent error banner", detailHeader.contains("SeriesPinnedErrorBanner("))

        val dialogsSrc = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesDialogs.kt")
        val pickBookDialog = dialogsSrc
            .substringAfter("internal fun PickBookForExtractionDialog(")
            .substringBefore("internal fun EditMemoryProposalDialog(")
        assertTrue(
            "PickBookForExtractionDialog decorative chevron must use clearAndSetSemantics {}",
            (pickBookDialog.contains("EditorialIcons.ChevronRight") || pickBookDialog.contains("\"›\"")) &&
                pickBookDialog.contains(".clearAndSetSemantics {}"),
        )

        val detailBody = src
            .substringAfter("LazyColumn(")
            .substringBefore("SnackbarHost(")
        assertTrue(
            "linkedBooks must render as keyed LazyColumn items",
            detailBody.contains("items(linkedBooks, key = { \"linked-book-\${it.id}\" })"),
        )
        assertFalse(
            "linkedBooks must not render eagerly with forEach",
            detailBody.contains("linkedBooks.forEach"),
        )
        assertTrue(
            "filteredGlossary must render as keyed LazyColumn items",
            detailBody.contains("items(filteredGlossary, key = { \"glossary-\${it.id}\" })"),
        )
        assertFalse(
            "glossary must not render eagerly with forEach",
            detailBody.contains("glossary.forEach"),
        )
        assertTrue(
            "filteredEntries must render as keyed LazyColumn items",
            detailBody.contains("items(filteredEntries, key = { \"memory-\${it.id}\" })"),
        )
        assertFalse(
            "filteredEntries must not render eagerly with forEach",
            detailBody.contains("filteredEntries.forEach"),
        )

        assertTrue(
            "SeriesDetailScreen must provide polite live regions on SnackbarHost and pinned error banner",
            src.contains("LiveRegionMode.Polite") && src.contains("SnackbarHost("),
        )
        assertTrue(
            "SeriesDetailRoute must render MissingSeriesCard when series is missing",
            src.contains("MissingSeriesCard(") && src.contains("Voltar às séries"),
        )

        val editDialog = dialogsSrc
            .substringAfter("internal fun EditSeriesDialog(")
            .substringBefore("internal fun LinkBooksDialog(")
        assertTrue(
            "EditSeriesDialog must stay mounted and forward current drafts to BookMetadataLookupDialog",
            editDialog.contains("BookMetadataLookupDialog(") &&
                editDialog.contains("currentSeriesName = name") &&
                editDialog.contains("currentSeriesAuthor = author") &&
                editDialog.contains("currentSeriesSummary = summary"),
        )
    }
}
