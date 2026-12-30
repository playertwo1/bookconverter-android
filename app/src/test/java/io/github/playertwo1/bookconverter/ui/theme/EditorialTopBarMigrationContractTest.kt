package io.github.playertwo1.bookconverter.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EditorialTopBarMigrationContractTest {

    private fun resolveSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/java/$relativePath"),
            File("app/src/main/java/$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("$relativePath not found from ${File(".").absolutePath}")
    }

    @Test
    fun editorialTopBarSupportsOptionalSubtitleAndBackContentDescriptionWithHeadingSemantics() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/theme/EditorialComponents.kt")
        val topBar = src
            .substringAfter("fun EditorialTopBar(")
            .substringBefore("fun EditorialExpandableChevron(")

        assertTrue(
            "EditorialTopBar must expose optional subtitle parameter with null default",
            topBar.contains("subtitle: String? = null"),
        )
        assertTrue(
            "EditorialTopBar must expose optional backContentDescription parameter with Voltar default",
            topBar.contains("backContentDescription: String = \"Voltar\""),
        )
        assertTrue(
            "EditorialTopBar must wire backContentDescription to onClickLabel and semantics contentDescription",
            topBar.contains("onClickLabel = backContentDescription") &&
                topBar.contains("contentDescription = backContentDescription"),
        )
        assertTrue(
            "EditorialTopBar must render title with editorialTitle and heading() semantics",
            topBar.contains("BookconverterTheme.typography.editorialTitle") &&
                topBar.contains("heading()"),
        )
        assertTrue(
            "EditorialTopBar must render subtitle with metadataText and textSecondary",
            topBar.contains("BookconverterTheme.typography.metadataText") &&
                topBar.contains("colors.textSecondary"),
        )
        assertTrue(
            "EditorialTopBar must keep 48dp touchTarget back button",
            topBar.contains(".size(spacing.touchTarget)"),
        )
    }

    @Test
    fun seriesListScreenUsesEditorialDisplayHeadingSemanticsAndEditorialEmptyState() {
        val src = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesScreen.kt")
        val listScreen = src
            .substringAfter("private fun SeriesListScreen(")
            .substringBefore("private fun SeriesCard(")

        assertTrue(
            "SeriesListScreen main title must use editorialDisplay and heading() semantics",
            listScreen.contains("BookconverterTheme.typography.editorialDisplay") &&
                listScreen.contains("Modifier.semantics { heading() }"),
        )
        assertTrue(
            "SeriesListScreen subtitle must use authorText",
            listScreen.contains("BookconverterTheme.typography.authorText"),
        )
        assertTrue(
            "SeriesListScreen section headers must use editorialTitle",
            listScreen.contains("text = \"Suas Séries\"") &&
                listScreen.contains("text = \"Livros sem série\"") &&
                listScreen.contains("BookconverterTheme.typography.editorialTitle"),
        )
        assertTrue(
            "SeriesListScreen empty state must use EditorialEmptyState",
            listScreen.contains("EditorialEmptyState(") &&
                listScreen.contains("Nenhuma série cadastrada"),
        )
        assertFalse(
            "SeriesListScreen must not use MaterialTheme.typography.displaySmall",
            listScreen.contains("MaterialTheme.typography.displaySmall"),
        )
    }

    @Test
    fun migratedSubScreensAndDialogsUseEditorialTopBarAndPreserveControls() {
        val seriesSrc = resolveSource("io/github/playertwo1/bookconverter/ui/series/SeriesScreen.kt")
        val seriesDetailHeader = seriesSrc
            .substringAfter("// Pinned Header, Section Tabs, and Persistent Error Banner")
            .substringBefore("AdaptiveSelectablePillGroup(")
        assertTrue(
            "SeriesDetailScreen must use EditorialTopBar with trailing Editar action",
            seriesDetailHeader.contains("EditorialTopBar(") &&
                seriesDetailHeader.contains("trailingContent =") &&
                seriesDetailHeader.contains("Text(\"Editar\""),
        )

        val reviewSrc = resolveSource("io/github/playertwo1/bookconverter/ui/review/ReviewExportScreen.kt")
        val reviewTopBar = reviewSrc
            .substringAfter("private fun ReviewTopBar(")
            .substringBefore("@Composable")
        assertTrue(
            "ReviewTopBar must use EditorialTopBar and preserve review_top_bar and review_top_bar_progress tags",
            reviewTopBar.contains("EditorialTopBar(") &&
                reviewTopBar.contains("testTag(\"review_top_bar\")") &&
                reviewTopBar.contains("testTag(\"review_top_bar_progress\")"),
        )

        val lookupSrc = resolveSource("io/github/playertwo1/bookconverter/ui/series/BookMetadataLookupDialog.kt")
        assertTrue(
            "BookMetadataLookupDialog must use EditorialTopBar with Fechar busca accessibility label",
            lookupSrc.contains("EditorialTopBar(") &&
                lookupSrc.contains("backContentDescription = \"Fechar busca\""),
        )
        assertFalse(
            "BookMetadataLookupDialog must not hand-roll EditorialIcons.ArrowBack",
            lookupSrc.contains("EditorialIcons.ArrowBack"),
        )

        val providersSrc = resolveSource("io/github/playertwo1/bookconverter/ui/settings/ProvidersScreen.kt")
        val providersBody = providersSrc
            .substringAfter("fun ProvidersScreen(")
            .substringBefore("private fun ProviderCard(")
        assertTrue(
            "ProvidersScreen must use EditorialTopBar",
            providersBody.contains("EditorialTopBar(") &&
                providersBody.contains("title = \"Provedores de IA\""),
        )
        assertFalse(
            "ProvidersScreen must not hand-roll EditorialIcons.ArrowBack",
            providersBody.contains("EditorialIcons.ArrowBack"),
        )
    }
}
