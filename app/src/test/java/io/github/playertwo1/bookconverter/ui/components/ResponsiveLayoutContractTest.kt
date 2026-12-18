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
        return file.readText()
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

        // Req 6: Provider and effort selectors use FlowRow with selectableGroup() and natural chip widths
        val providerSection = src
            .substringAfter("SectionTitle(\"Provedor de IA\")")
            .substringBefore("TextButton(onClick = onOpenProviders)")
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
            providerSection.substringAfter("state.available.forEach").contains("Modifier.weight(1f)"),
        )

        val effortSection = src
            .substringAfter("Text(\"Esforço de tradução\"")
            .substringBefore("Padrão deixa o provedor decidir.")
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
}
