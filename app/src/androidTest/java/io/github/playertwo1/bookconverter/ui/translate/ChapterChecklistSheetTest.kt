package io.github.playertwo1.bookconverter.ui.translate

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChapterChecklistSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun hasStateDescription(expected: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)

    private fun SemanticsNodeInteraction.assertNoTextOverflow(): SemanticsNodeInteraction {
        val node = fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config[SemanticsActions.GetTextLayoutResult]
        action.action?.invoke(results)
        assertTrue("Expected TextLayoutResult for node", results.isNotEmpty())
        results.forEach { layoutResult ->
            assertFalse(
                "Label '${layoutResult.layoutInput.text}' must not overflow or ellipsize",
                layoutResult.hasVisualOverflow,
            )
        }
        return this
    }

    private fun sampleChapters(): List<TranslationChapter> = listOf(
        TranslationChapter(spineIndex = 0, title = "Capítulo 1", chunkCount = 4, charCount = 3200),
        TranslationChapter(spineIndex = 1, title = "Capítulo 2", chunkCount = 5, charCount = 4100),
        TranslationChapter(spineIndex = 2, title = "Capítulo 3", chunkCount = 3, charCount = 2800),
    )

    @Test
    fun intervaloButton_exposesToggleableSemanticsAndStateDescriptionOnSingleMergedNode() {
        val chapters = sampleChapters()
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ChapterChecklistSheetContent(
                    chapters = chapters,
                    selectedSpineIndices = setOf(0, 1),
                    selectedChapterCount = 2,
                    allChaptersSelected = false,
                    selectedChunkCount = 9,
                    selectedCharCount = 7300,
                    onToggleChapter = {},
                    onSelectAll = {},
                    onClearAll = {},
                    onSelectRange = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        val intervaloNode = composeRule.onNodeWithText("Intervalo")
        intervaloNode
            .assertIsToggleable()
            .assertIsOff()
            .assert(hasStateDescription("Recolhido"))

        composeRule.onAllNodes(
            hasText("Intervalo") and isToggleable() and hasClickAction(),
            useUnmergedTree = false,
        ).assertCountEquals(1)

        intervaloNode.performClick()

        intervaloNode
            .assertIsToggleable()
            .assertIsOn()
            .assert(hasStateDescription("Expandido"))
        composeRule.onNodeWithText("Aplicar").assertIsDisplayed()

        intervaloNode.performClick()

        intervaloNode
            .assertIsToggleable()
            .assertIsOff()
            .assert(hasStateDescription("Recolhido"))
    }

    @Test
    fun chapterChecklistSheet_rendersActionsAndRangePickerUnclippedAt360dpAnd150PercentFontScale() {
        val chapters = sampleChapters()
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.5f),
            ) {
                BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                    Box(
                        modifier = Modifier
                            .width(360.dp)
                            .fillMaxHeight(),
                    ) {
                        ChapterChecklistSheetContent(
                            chapters = chapters,
                            selectedSpineIndices = setOf(0),
                            selectedChapterCount = 1,
                            allChaptersSelected = false,
                            selectedChunkCount = 4,
                            selectedCharCount = 3200,
                            onToggleChapter = {},
                            onSelectAll = {},
                            onClearAll = {},
                            onSelectRange = { _, _ -> },
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Todos").assertIsDisplayed().assertNoTextOverflow()
        composeRule.onNodeWithText("Limpar").assertIsDisplayed().assertNoTextOverflow()
        composeRule.onNodeWithText("Intervalo")
            .assertIsDisplayed()
            .assertNoTextOverflow()
            .performClick()

        val deBounds = composeRule.onNodeWithText("De").assertIsDisplayed().getUnclippedBoundsInRoot()
        val ateBounds = composeRule.onNodeWithText("Até").assertIsDisplayed().getUnclippedBoundsInRoot()
        val aplicarNode = composeRule.onNodeWithText("Aplicar").assertIsDisplayed()
        aplicarNode.assertNoTextOverflow()
        val aplicarBounds = aplicarNode.getUnclippedBoundsInRoot()

        assertTrue("De field should have adequate width", deBounds.width >= 100.dp)
        assertTrue("Até field should have adequate width", ateBounds.width >= 100.dp)
        assertTrue(
            "Aplicar should wrap below range fields at 360dp / 1.5x font scale",
            aplicarBounds.top >= deBounds.bottom,
        )
    }
}
