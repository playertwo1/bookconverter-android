package io.github.playertwo1.bookconverter.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ResponsiveLayoutContractTest {

    private fun resolveSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/java/$relativePath"),
            File("app/src/main/java/$relativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("$relativePath not found from working directory ${File(".").absolutePath}")
        return file.readText().replace("\r\n", "\n")
    }

    @Test
    fun seriesScreenUsesFlexibleWidthsWrappingFlowRowsAndAnnotatedTermMappings() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesScreen.kt")

        // Req 1: Linked books header Column uses Modifier.weight(1f) beside "+ Vincular"
        val linkedBooksHeader = src
            .substringAfter("// Section: Livros da Série")
            .substringBefore("\"+ Vincular\"")
        assertTrue(
            "Linked books header title Column must use Modifier.weight(1f)",
            linkedBooksHeader.contains("Column(Modifier.weight(1f))"),
        )

        // Req 2: Glossary actions use FlowRow instead of weighted Row
        val glossaryActions = src
            .substringAfter("// Section: Glossário")
            .substringBefore("if (glossary.isEmpty())")
        assertTrue(
            "Glossary actions must use FlowRow",
            glossaryActions.contains("FlowRow("),
        )
        assertFalse(
            "Glossary actions must not hardcode equal/fixed weights on buttons",
            glossaryActions.contains(".weight(1.1f)"),
        )

        // Req 3: Glossary and AI Memory term mappings use AnnotatedString instead of unweighted Text siblings
        val glossaryItem = src
            .substringAfter("glossary.forEach { entry ->")
            .substringBefore("// Section: Memória por IA")
        assertTrue(
            "Glossary term mapping must use buildAnnotatedString",
            glossaryItem.contains("buildAnnotatedString"),
        )

        val memorySection = src
            .substringAfter("// Section: Memória por IA")
            .substringBefore("// Section: Zona de Perigo")
        assertTrue(
            "AI Memory term mapping must use buildAnnotatedString",
            memorySection.contains("buildAnnotatedString"),
        )

        // Req 4: AI Memory filters use AdaptiveSelectablePillGroup
        assertTrue(
            "AI Memory filters must use AdaptiveSelectablePillGroup",
            memorySection.contains("AdaptiveSelectablePillGroup("),
        )

        // Req 5: AI Memory action buttons use FlowRow without Spacer(Modifier.weight(1f))
        val memoryActions = memorySection
            .substringAfter("// Action buttons")
            .substringBefore("Excluir proposta de memória")
        assertTrue(
            "AI Memory action buttons must use FlowRow",
            memoryActions.contains("FlowRow("),
        )
        assertFalse(
            "AI Memory action FlowRow must not contain Spacer(Modifier.weight(1f))",
            memoryActions.contains("Spacer(Modifier.weight(1f))"),
        )
    }

    @Test
    fun newTranslationScreenUsesWrappingFlowRowsForChipsAndBookMetadataErrors() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/translate/NewTranslationScreen.kt")
        val batchSrc = resolveSource("io/github/playertwo1/bookconverter/ui/translate/BatchTranslationScreen.kt")
        val setupSrc = resolveSource("io/github/playertwo1/bookconverter/ui/translate/TranslationSetupComponents.kt")

        // Req 6: Provider and effort selectors live in TranslationSetupComponents.kt with FlowRow, selectableGroup(), and natural chip widths
        assertTrue(
            "NewTranslationScreen must delegate provider selection to TranslationProviderSection",
            src.contains("TranslationProviderSection("),
        )
        assertTrue(
            "BatchTranslationScreen must delegate provider selection to TranslationProviderSection",
            batchSrc.contains("TranslationProviderSection("),
        )
        assertTrue(
            "NewTranslationScreen must delegate effort selection to TranslationEffortSection",
            src.contains("TranslationEffortSection("),
        )
        assertTrue(
            "BatchTranslationScreen must delegate effort selection to TranslationEffortSection",
            batchSrc.contains("TranslationEffortSection("),
        )

        val providerSection = setupSrc
            .substringAfter("TranslationSectionTitle(\"Provedor de IA\")")
            .substringBefore("Configurar provedores")
        assertTrue(
            "Provider selector must use FlowRow",
            providerSection.contains("FlowRow("),
        )
        assertTrue(
            "Provider selector must preserve selectableGroup()",
            providerSection.contains(".selectableGroup()"),
        )
        assertFalse(
            "Provider chips must not force Modifier.weight(1f)",
            providerSection.substringAfter("availableProviders.forEach").contains("Modifier.weight(1f)"),
        )

        val effortSection = setupSrc
            .substringAfter("Text(\n        \"Esforço de tradução\"")
            .substringBefore("helperText?.let")
        assertTrue(
            "Effort selector must use FlowRow",
            effortSection.contains("FlowRow("),
        )
        assertTrue(
            "Effort selector must preserve selectableGroup()",
            effortSection.contains(".selectableGroup()"),
        )
        assertFalse(
            "Effort chips must not force Modifier.weight(1f)",
            effortSection.contains("Modifier.weight(1f)"),
        )

        // Req 7: BookMetadataCard error actions use FlowRow without single-line ellipsis truncation
        val errorSection = src
            .substringAfter("fetchState is BookMetadataFetchState.NotFound || fetchState is BookMetadataFetchState.Failed ->")
            .substringBefore("Sinopse, personagens e locais ajudam")
        assertTrue(
            "BookMetadataCard error actions must use FlowRow",
            errorSection.contains("FlowRow("),
        )
        assertFalse(
            "BookMetadataCard error buttons must not force maxLines = 1",
            errorSection.contains("maxLines = 1"),
        )
        assertFalse(
            "BookMetadataCard error buttons must not truncate with TextOverflow.Ellipsis",
            errorSection.contains("TextOverflow.Ellipsis"),
        )
    }

    @Test
    fun settingsDriveFolderPickerStacksInputAboveCreateButton() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/settings/SettingsScreen.kt")
        val createFolderSection = src
            .substringAfter("Text(\"Criar nova subpasta:\"")
            .substringBefore("confirmButton =")

        // Req 8: Stacked Column with full-width OutlinedTextField above PrimaryButton("+ Criar")
        assertTrue(
            "DriveFolderPickerDialog must stack folder input and create button in a Column",
            createFolderSection.contains("Column("),
        )
        assertFalse(
            "DriveFolderPickerDialog must not crowd input and button in a horizontal Row",
            createFolderSection.contains("Row("),
        )
        assertTrue(
            "DriveFolderPickerDialog folder input must span full dialog width",
            createFolderSection.contains(".fillMaxWidth()"),
        )
    }

    @Test
    fun activityQueuedJobCardMetadataUsesFlexibleWeightAndEllipsisBesideBatchPill() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/activity/ActivityScreen.kt")
        val queuedCardSection = src
            .substringAfter("private fun QueuedJobCard(")
            .substringBefore("private fun HistoryJobCard(")
        val metadataRow = queuedCardSection
            .substringAfter("job.bookTitle")
            .substringBefore("BatchPill()")

        // Req 9: QueuedJobCard metadata Text uses weight(1f, fill = false), maxLines = 1, TextOverflow.Ellipsis
        assertTrue(
            "QueuedJobCard metadata Text must use Modifier.weight(1f, fill = false)",
            metadataRow.contains("Modifier.weight(1f, fill = false)"),
        )
        assertTrue(
            "QueuedJobCard metadata Text must cap at maxLines = 1",
            metadataRow.contains("maxLines = 1"),
        )
        assertTrue(
            "QueuedJobCard metadata Text must truncate with TextOverflow.Ellipsis",
            metadataRow.contains("TextOverflow.Ellipsis"),
        )
    }

    @Test
    fun chapterChecklistSheetUsesFlowRowToggleSemanticsAndResponsiveRangePicker() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/translate/NewTranslationScreen.kt")
        val sheetContent = src
            .substringAfter("internal fun ChapterChecklistSheetContent(")
            .substringBefore("@Composable\nprivate fun PreviewDone(")

        val actionBar = sheetContent
            .substringAfter("Selecione ao menos 1 capítulo")
            .substringBefore("if (showRangePicker && chapters.size >= 2)")
        assertTrue(
            "ChapterChecklistSheet action bar must use FlowRow",
            actionBar.contains("FlowRow("),
        )
        assertFalse(
            "ChapterChecklistSheet action buttons must not force Modifier.weight(1f)",
            actionBar.contains("Modifier.weight(1f)"),
        )
        assertFalse(
            "ChapterChecklistSheet action buttons must not truncate with maxLines = 1",
            actionBar.contains("maxLines = 1"),
        )
        assertTrue(
            "Intervalo button must expose ToggleableState semantics",
            actionBar.contains("toggleableState =") && actionBar.contains("ToggleableState"),
        )
        assertTrue(
            "Intervalo button must expose Expandido/Recolhido stateDescription",
            actionBar.contains("stateDescription =") &&
                actionBar.contains("\"Expandido\"") &&
                actionBar.contains("\"Recolhido\""),
        )

        val rangePicker = sheetContent
            .substringAfter("if (showRangePicker && chapters.size >= 2)")
            .substringBefore("LazyColumn(")
        assertTrue(
            "Range picker must adaptively stack Aplicar on compact widths",
            rangePicker.contains("BoxWithConstraints(") || rangePicker.contains("FlowRow("),
        )
        assertTrue(
            "Range picker Aplicar button must enforce MinTouchTargetHeight",
            rangePicker.contains("minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight"),
        )
    }

    @Test
    fun batchCeilingConflictCardUsesFlowRowAndAdaptiveOutlinedButton() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/translate/NewTranslationScreen.kt")
        val conflictSection = src
            .substringAfter("if (state.batchCeilingConflict)")
            .substringBefore("Iniciar tradução")

        assertTrue(
            "batchCeilingConflict card must use FlowRow",
            conflictSection.contains("FlowRow("),
        )
        assertTrue(
            "batchCeilingConflict card must use AdaptiveOutlinedButton",
            conflictSection.contains("AdaptiveOutlinedButton("),
        )
        assertFalse(
            "batchCeilingConflict action buttons must not force Modifier.weight(1f)",
            conflictSection.substringAfter("FlowRow(").contains("Modifier.weight(1f)"),
        )
    }

    @Test
    fun activityPausedBudgetCardUsesWrappingFlowRow() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/activity/ActivityScreen.kt")
        val pausedBudgetSection = src
            .substringAfter("// Action Buttons")
            .substringAfter("JobStatus.PAUSED_BUDGET -> {")
            .substringBefore("if (job.blockDone > 0)")

        assertTrue(
            "PAUSED_BUDGET actions must use FlowRow",
            pausedBudgetSection.contains("FlowRow("),
        )
        assertFalse(
            "PAUSED_BUDGET actions must not hardcode fixed weights",
            pausedBudgetSection.contains(".weight("),
        )
        assertTrue(
            "PAUSED_BUDGET Cancelar button must use AdaptiveOutlinedButton",
            pausedBudgetSection.contains("AdaptiveOutlinedButton("),
        )
    }

    @Test
    fun quickTranslateActiveProviderRowUsesFlexibleWeightAndEllipsis() {
        val controlsSrc = resolveSource("io/github/playertwo1/bookconverter/ui/components/AdaptiveControls.kt")
        val selectorRowSrc = controlsSrc
            .substringAfter("fun AdaptiveDropdownSelectorRow(")
            .substringBefore("fun AdaptiveSelectableDropdownMenuItem(")

        assertTrue(
            "AdaptiveDropdownSelectorRow label/value column must use Modifier.weight(1f)",
            selectorRowSrc.contains("Modifier.weight(1f)"),
        )
        assertTrue(
            "AdaptiveDropdownSelectorRow must expose Expandido/Recolhido stateDescription",
            selectorRowSrc.contains("stateDescription = if (expanded) \"Expandido\" else \"Recolhido\""),
        )
        assertTrue(
            "AdaptiveDropdownSelectorRow must hide decorative action cue with clearAndSetSemantics",
            selectorRowSrc.contains("Modifier.clearAndSetSemantics {}"),
        )

        val src = resolveSource("io/github/playertwo1/bookconverter/ui/quicktranslate/QuickTranslateScreen.kt")
        val providerRow = src
            .substringAfter("var providerMenuExpanded")
            .substringBefore("DropdownMenu(")

        assertTrue(
            "Active provider selector must use shared AdaptiveDropdownSelectorRow",
            providerRow.contains("AdaptiveDropdownSelectorRow("),
        )
        assertTrue(
            "Active provider value must cap at maxLines = 1",
            providerRow.contains("maxLines = 1"),
        )
        assertTrue(
            "Active provider value must truncate with TextOverflow.Ellipsis",
            providerRow.contains("TextOverflow.Ellipsis"),
        )
        assertTrue(
            "QuickTranslateScreen export pairs must use shared AdaptiveTwoColumnRow",
            src.contains("AdaptiveTwoColumnRow("),
        )
        assertTrue(
            "QuickTranslateScreen ExportButton must use AdaptiveOutlinedButton",
            src.substringAfter("private fun ExportButton(").contains("AdaptiveOutlinedButton("),
        )
    }
}
