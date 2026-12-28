package io.github.playertwo1.bookconverter.ui.translate

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationSetupHierarchyTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun collapsibleOptionsSectionStartsCollapsedAndExpandsOnClick() {
        composeRule.setContent {
            BookconverterTheme {
                var expanded by remember { mutableStateOf(false) }
                CollapsibleTranslationOptionsSection(
                    title = "Opções avançadas",
                    summary = buildTranslationAdvancedOptionsSummary(),
                    expanded = expanded,
                    onToggleExpanded = { expanded = !expanded },
                ) {
                    Text("Conteúdo avançado")
                }
            }
        }

        composeRule.onNodeWithText("Opções avançadas")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Recolhido"))
        composeRule.onNodeWithText("Padrões ativos").assertIsDisplayed()
        composeRule.onNodeWithText("Conteúdo avançado").assertDoesNotExist()

        composeRule.onNodeWithText("Opções avançadas").performClick()

        composeRule.onNodeWithText("Opções avançadas")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expandido"))
        composeRule.onNodeWithText("Conteúdo avançado").assertIsDisplayed()
    }

    @Test
    fun advancedOptionsSummaryReflectsActiveOverrides() {
        val summary = buildTranslationAdvancedOptionsSummary(
            seriesName = "Crônicas",
            hasActiveContentFilters = true,
            effort = "medium",
            batchMode = true,
            useTranslationCache = false,
            budgetText = "$5.00",
        )
        assertEquals(
            "Série: Crônicas · Filtros · Esforço: Médio · Batch API · Cache desligado · Teto: $5.00",
            summary,
        )
    }

    @Test
    fun pinnedStartFooterStaysVisibleWithScrollableSetupAndShowsBlockingContent() {
        var startClicks = 0
        composeRule.setContent {
            BookconverterTheme {
                Column(Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        repeat(30) { index ->
                            Text("Item de configuração $index")
                        }
                    }
                    TranslationStartFooter(
                        caption = "OpenAI · gpt-5-mini · Estimativa: $0.12",
                        ctaLabel = "Iniciar tradução",
                        ctaEnabled = true,
                        onCtaClick = { startClicks++ },
                        blockingContent = {
                            Text("Aviso de orçamento")
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Aviso de orçamento").assertIsDisplayed()
        composeRule.onNodeWithText("OpenAI · gpt-5-mini · Estimativa: $0.12").assertIsDisplayed()
        composeRule.onNodeWithText("Iniciar tradução")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(1, startClicks)
    }
}
