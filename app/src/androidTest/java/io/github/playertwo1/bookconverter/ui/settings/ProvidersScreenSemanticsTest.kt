package io.github.playertwo1.bookconverter.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.ui.components.SecretTextField
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProvidersScreenSemanticsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun hasRole(role: Role): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun hasStateDescription(expected: String): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)

    private fun hasPoliteLiveRegion(): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private fun isHeading(): SemanticsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    private fun hasImeAction(action: ImeAction): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.ImeAction, action)

    private fun SemanticsNodeInteraction.renderedText(): String {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
        action.action?.invoke(results)
        assertTrue("Expected TextLayoutResult for node", results.isNotEmpty())
        return results.first().layoutInput.text.text
    }

    @Test
    fun secretTextField_togglesVisibilityWithAccessibleLabelsAnd48dpTarget() {
        var value by mutableStateOf("sk-secret-123")
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                SecretTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = "Chave de API",
                    placeholder = "Cole sua chave",
                )
            }
        }

        composeRule.onNodeWithContentDescription("Mostrar")
            .assertIsDisplayed()
            .assert(hasRole(Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithContentDescription("Ocultar")
            .assertIsDisplayed()
            .assert(hasRole(Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithContentDescription("Mostrar").assertIsDisplayed()
    }

    @Test
    fun providerFields_syncsGatewayUrlOnAsyncLoadAndPreservesDirtyUserEdits() {
        var row by mutableStateOf(
            ProviderRow(
                provider = Provider.OPENAI,
                hasKey = false,
                baseUrl = null,
                check = Check.Idle,
                loaded = false,
            ),
        )
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ProviderFields(
                    row = row,
                    validationError = null,
                    saveConfirmation = null,
                    onSave = { _, _, _, _, _, _, _, _ -> null },
                    onResetTuning = {},
                    onClearFeedback = {},
                    onVerify = {},
                    onRequestRemoveKey = {},
                )
            }
        }

        // Async load completes after the card is already expanded.
        row = row.copy(
            hasKey = true,
            baseUrl = "https://gateway.ai.cloudflare.com/v1",
            loaded = true,
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("URL base (opcional)")
            .assertTextContains("https://gateway.ai.cloudflare.com/v1", substring = true)

        // Once the user edits the URL, subsequent row updates must not clobber their input.
        composeRule.onNodeWithText("URL base (opcional)").performTextInput("/custom")
        composeRule.waitForIdle()
        row = row.copy(baseUrl = "https://other.example.com/v1")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("URL base (opcional)")
            .assertTextContains("/custom", substring = true)
    }

    @Test
    fun providerFields_showsBlankKeyErrorWithLiveRegionAndClearsOnEdit() {
        var error by mutableStateOf<ProviderValidationError?>(
            ProviderValidationError(ProviderFieldErrorTarget.API_KEY, "Informe uma chave de API para salvar."),
        )
        var clearedCount = 0
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ProviderFields(
                    row = ProviderRow(Provider.OPENAI, hasKey = false, baseUrl = null, check = Check.Idle, loaded = true),
                    validationError = error,
                    saveConfirmation = null,
                    onSave = { _, _, _, _, _, _, _, _ -> null },
                    onResetTuning = {},
                    onClearFeedback = {
                        clearedCount += 1
                        error = null
                    },
                    onVerify = {},
                    onRequestRemoveKey = {},
                )
            }
        }

        composeRule.onNodeWithText("Informe uma chave de API para salvar.")
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion())

        composeRule.onNodeWithText("Chave de API").performTextInput("sk-new")
        composeRule.waitForIdle()
        assertTrue(clearedCount > 0)
        composeRule.onNodeWithText("Informe uma chave de API para salvar.").assertDoesNotExist()
    }

    @Test
    fun providerFields_showsSaveConfirmationWithPoliteLiveRegion() {
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.LIGHT) {
                ProviderFields(
                    row = ProviderRow(Provider.OPENAI, hasKey = true, baseUrl = null, check = Check.Idle, loaded = true),
                    validationError = null,
                    saveConfirmation = ProviderSaveConfirmation(Provider.OPENAI, "Configurações salvas", 1L),
                    onSave = { _, _, _, _, _, _, _, _ -> null },
                    onResetTuning = {},
                    onClearFeedback = {},
                    onVerify = {},
                    onRequestRemoveKey = {},
                )
            }
        }

        composeRule.onNodeWithText("Configurações salvas")
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion())
    }

    @Test
    fun providerFields_tuningStartsCollapsedExpandsOnTapAndAutoExpandsOnError() {
        var error by mutableStateOf<ProviderValidationError?>(null)
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ProviderFields(
                    row = ProviderRow(Provider.OPENAI, hasKey = true, baseUrl = null, check = Check.Idle, loaded = true),
                    validationError = error,
                    saveConfirmation = null,
                    onSave = { _, _, _, _, _, _, _, _ -> null },
                    onResetTuning = {},
                    onClearFeedback = { error = null },
                    onVerify = {},
                    onRequestRemoveKey = {},
                )
            }
        }

        composeRule.onNodeWithText("Desempenho e ritmo")
            .assertIsDisplayed()
            .assert(hasStateDescription("Recolhido"))
        composeRule.onNodeWithText("Requisições paralelas", substring = true).assertDoesNotExist()

        // Tap disclosure row to expand and collapse.
        composeRule.onNodeWithText("Desempenho e ritmo").performClick()
        composeRule.onNodeWithText("Desempenho e ritmo").assert(hasStateDescription("Expandido"))
        composeRule.onNodeWithText("Requisições paralelas", substring = true).assertIsDisplayed()

        composeRule.onNodeWithText("Desempenho e ritmo").performClick()
        composeRule.onNodeWithText("Desempenho e ritmo").assert(hasStateDescription("Recolhido"))

        // Tuning validation error must auto-expand the section.
        error = ProviderValidationError(ProviderFieldErrorTarget.CONCURRENCY, "A concorrência deve ficar entre 1 e 16.")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Desempenho e ritmo").assert(hasStateDescription("Expandido"))
        composeRule.onNodeWithText("Requisições paralelas", substring = true).assertIsDisplayed()
    }

    @Test
    fun providerCard_statusLineExposesPoliteLiveRegion() {
        var toggled = 0
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ProviderCard(
                    row = ProviderRow(
                        provider = Provider.ANTHROPIC,
                        hasKey = true,
                        baseUrl = null,
                        check = Check.Failed("Chave de API inválida"),
                        loaded = true,
                    ),
                    open = false,
                    validationError = null,
                    saveConfirmation = null,
                    onToggle = { toggled += 1 },
                    onSave = { _, _, _, _, _, _, _, _ -> null },
                    onSaveTuning = { _, _, _ -> null },
                    onResetTuning = {},
                    onClearFeedback = {},
                    onVerify = {},
                    onSignInChatGpt = {},
                    onCancelSignIn = {},
                    onRequestSignOutChatGpt = {},
                    onRequestRemoveKey = {},
                )
            }
        }

        composeRule.onNodeWithText("Chave de API inválida")
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion())
        composeRule.onNodeWithText("Anthropic").performClick()
        assertEquals(1, toggled)
    }

    @Test
    fun providersScreen_rendersEditorialTopBarWithHeadingSemanticsAnd48dpBackButton() {
        var backClicks = 0
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ProvidersScreen(onBack = { backClicks += 1 })
            }
        }

        composeRule.onNodeWithText("Provedores de IA")
            .assertIsDisplayed()
            .assert(isHeading())

        composeRule.onNodeWithContentDescription("Voltar")
            .assertIsDisplayed()
            .assert(hasRole(Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, backClicks)
    }

    @Test
    fun secretTextField_multilinePreservesNewlinesWhenMaskedAndRestoresOnToggle() {
        var value by mutableStateOf("sk-one\nsk-two\nsk-three")
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                SecretTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = "Chave de API",
                    placeholder = "Cole uma ou mais chaves",
                    singleLine = false,
                    maxLines = 4,
                )
            }
        }

        val field = composeRule.onNodeWithText("Chave de API")
        assertEquals("••••••\n••••••\n••••••••", field.renderedText())

        composeRule.onNodeWithContentDescription("Mostrar").performClick()
        assertEquals("sk-one\nsk-two\nsk-three", field.renderedText())

        composeRule.onNodeWithContentDescription("Ocultar").performClick()
        assertEquals("••••••\n••••••\n••••••••", field.renderedText())
    }

    @Test
    fun providerFields_apiKeyFieldUsesDefaultImeActionKeepsFocusOnNewlineAndShowsLiveCount() {
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ProviderFields(
                    row = ProviderRow(Provider.OPENAI, hasKey = false, baseUrl = null, check = Check.Idle, loaded = true),
                    validationError = null,
                    saveConfirmation = null,
                    onSave = { _, _, _, _, _, _, _, _ -> null },
                    onResetTuning = {},
                    onClearFeedback = {},
                    onVerify = {},
                    onRequestRemoveKey = {},
                )
            }
        }

        val apiKeyField = composeRule.onNodeWithText("Chave de API")
        val urlField = composeRule.onNodeWithText("URL base (opcional)")

        apiKeyField
            .assertIsDisplayed()
            .assert(hasImeAction(ImeAction.Default))
            .performClick()
            .assertIsFocused()

        apiKeyField.performTextInput("sk-one\nsk-two\nsk-three")
        composeRule.waitForIdle()

        apiKeyField.assertIsFocused()
        urlField.assertIsNotFocused()
        assertEquals("••••••\n••••••\n••••••••", apiKeyField.renderedText())
        composeRule.onNodeWithText("3 chaves prontas para salvar", substring = true)
            .assertIsDisplayed()
    }
}
