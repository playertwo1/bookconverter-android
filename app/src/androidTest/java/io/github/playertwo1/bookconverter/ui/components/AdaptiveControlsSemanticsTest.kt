package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelectable
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdaptiveControlsSemanticsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun hasRole(role: Role): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun hasStateDescription(expected: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)

    private fun isSelectableGroup(): SemanticsMatcher =
        SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)

    @Test
    fun adaptiveFilterPill_exposesTabRoleSelectedStateAndSelectableGroup() {
        var selected by mutableStateOf("ALL")
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                Row(modifier = Modifier.selectableGroup().testTag("filter_group")) {
                    AdaptiveFilterPill(
                        label = "Todos",
                        selected = selected == "ALL",
                        onClick = { selected = "ALL" },
                    )
                    AdaptiveFilterPill(
                        label = "Pendentes",
                        selected = selected == "PENDING",
                        onClick = { selected = "PENDING" },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("filter_group").assert(isSelectableGroup())
        composeRule.onNodeWithText("Todos")
            .assert(hasRole(Role.Tab))
            .assertIsSelectable()
            .assertIsSelected()
        composeRule.onNodeWithText("Pendentes")
            .assert(hasRole(Role.Tab))
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()

        composeRule.onNodeWithText("Todos").assertIsNotSelected()
        composeRule.onNodeWithText("Pendentes").assertIsSelected()
        assertEquals("PENDING", selected)
    }

    @Test
    fun adaptiveSelectableOptionRow_exposesRadioRoleSelectedStateAndSelectableGroup() {
        var selected by mutableStateOf(AppThemeMode.AMOLED)
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                Column(modifier = Modifier.selectableGroup().testTag("theme_group")) {
                    AdaptiveSelectableOptionRow(
                        label = AppThemeMode.AMOLED.label,
                        selected = selected == AppThemeMode.AMOLED,
                        onClick = { selected = AppThemeMode.AMOLED },
                    )
                    AdaptiveSelectableOptionRow(
                        label = AppThemeMode.LIGHT.label,
                        selected = selected == AppThemeMode.LIGHT,
                        onClick = { selected = AppThemeMode.LIGHT },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("theme_group").assert(isSelectableGroup())
        composeRule.onNodeWithText(AppThemeMode.AMOLED.label)
            .assert(hasRole(Role.RadioButton))
            .assertIsSelectable()
            .assertIsSelected()
        composeRule.onNodeWithText(AppThemeMode.LIGHT.label)
            .assert(hasRole(Role.RadioButton))
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()

        composeRule.onNodeWithText(AppThemeMode.AMOLED.label).assertIsNotSelected()
        composeRule.onNodeWithText(AppThemeMode.LIGHT.label).assertIsSelected()
        assertEquals(AppThemeMode.LIGHT, selected)
    }

    @Test
    fun adaptiveSelectablePillGroup_exposesSelectableGroupAndRadioSemantics() {
        var selected by mutableStateOf("SERIES")
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                AdaptiveSelectablePillGroup(modifier = Modifier.testTag("pill_group")) {
                    AdaptiveSelectablePill(
                        label = "Só na série",
                        selected = selected == "SERIES",
                        onClick = { selected = "SERIES" },
                        contentDescription = "Opção Só na série",
                    )
                    AdaptiveSelectablePill(
                        label = "Livro 1",
                        selected = selected == "BOOK_1",
                        onClick = { selected = "BOOK_1" },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("pill_group").assert(isSelectableGroup())
        composeRule.onNodeWithContentDescription("Opção Só na série")
            .assert(hasRole(Role.RadioButton))
            .assertIsSelectable()
            .assertIsSelected()
        composeRule.onNodeWithText("Livro 1")
            .assert(hasRole(Role.RadioButton))
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()

        composeRule.onNodeWithContentDescription("Opção Só na série").assertIsNotSelected()
        composeRule.onNodeWithText("Livro 1").assertIsSelected()
        assertEquals("BOOK_1", selected)
    }

    @Test
    fun adaptiveSelectableChip_exposesRadioRoleSelectedStateAndStateDescription() {
        var activePage by mutableStateOf(1)
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                Column(modifier = Modifier.selectableGroup().testTag("review_pages")) {
                    AdaptiveSelectableChip(
                        label = "1",
                        selected = activePage == 1,
                        onClick = { activePage = 1 },
                        statusDotColor = Color.Green,
                        statusDescription = "Aprovada",
                    )
                    AdaptiveSelectableChip(
                        label = "2",
                        selected = activePage == 2,
                        onClick = { activePage = 2 },
                        statusDotColor = Color.Red,
                        statusDescription = "Falhou",
                    )
                }
            }
        }

        composeRule.onNodeWithTag("review_pages").assert(isSelectableGroup())
        composeRule.onNodeWithText("1")
            .assert(hasRole(Role.RadioButton))
            .assertIsSelectable()
            .assertIsSelected()
            .assert(hasStateDescription("Aprovada"))
        composeRule.onNodeWithText("2")
            .assert(hasRole(Role.RadioButton))
            .assertIsSelectable()
            .assertIsNotSelected()
            .assert(hasStateDescription("Falhou"))
            .performClick()

        composeRule.onNodeWithText("1").assertIsNotSelected()
        composeRule.onNodeWithText("2").assertIsSelected()
        assertEquals(2, activePage)
    }

    @Test
    fun adaptiveToggleChip_exposesCheckboxRoleToggleStateAndStateDescription() {
        var checked by mutableStateOf(false)
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                AdaptiveToggleChip(
                    label = "3",
                    checked = checked,
                    onCheckedChange = { checked = it },
                    statusDescription = if (checked) "Selecionada" else "Não selecionada",
                )
            }
        }

        composeRule.onNodeWithText("3")
            .assert(hasRole(Role.Checkbox))
            .assertIsToggleable()
            .assertIsOff()
            .assert(hasStateDescription("Não selecionada"))
            .performClick()

        composeRule.onNodeWithText("3")
            .assertIsOn()
            .assert(hasStateDescription("Selecionada"))
        assertEquals(true, checked)
    }

    @Test
    fun adaptiveCheckboxRow_exposesSingleMergedToggleableFocusNode() {
        var checked by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                AdaptiveCheckboxRow(
                    checked = checked,
                    onCheckedChange = { checked = it },
                    enabled = enabled,
                ) {
                    Text("Confirmo o envio das páginas")
                }
            }
        }

        composeRule.onAllNodes(isToggleable(), useUnmergedTree = true).assertCountEquals(1)
        composeRule.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(1)

        composeRule.onNodeWithText("Confirmo o envio das páginas")
            .assert(hasRole(Role.Checkbox))
            .assertIsToggleable()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()

        composeRule.onNodeWithText("Confirmo o envio das páginas").assertIsOn()
        assertEquals(true, checked)

        enabled = false
        composeRule.onNodeWithText("Confirmo o envio das páginas")
            .assertIsNotEnabled()
            .performClick()
        assertEquals(true, checked)
    }

    @Test
    fun adaptiveSwitchRow_exposesSingleMergedToggleableFocusNode() {
        var checked by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                AdaptiveSwitchRow(
                    checked = checked,
                    onCheckedChange = { checked = it },
                    enabled = enabled,
                ) {
                    Column {
                        Text("Modo econômico (Batch API)")
                        Text("Custo menor em lote assíncrono")
                    }
                }
            }
        }

        composeRule.onAllNodes(isToggleable(), useUnmergedTree = true).assertCountEquals(1)
        composeRule.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(1)

        composeRule.onNodeWithText("Modo econômico (Batch API)", substring = true)
            .assert(hasRole(Role.Switch))
            .assertIsToggleable()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()

        composeRule.onNodeWithText("Modo econômico (Batch API)", substring = true).assertIsOn()
        assertEquals(true, checked)

        enabled = false
        composeRule.onNodeWithText("Modo econômico (Batch API)", substring = true)
            .assertIsNotEnabled()
            .performClick()
        assertEquals(true, checked)
    }
}
