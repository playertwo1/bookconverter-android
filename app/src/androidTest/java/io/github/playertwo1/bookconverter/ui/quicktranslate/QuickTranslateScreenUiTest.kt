package io.github.playertwo1.bookconverter.ui.quicktranslate

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickTranslateScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun feedbackBannerStaysVisibleInFixedHeaderAndDismissesOnClick() {
        var clearedErrors = 0
        composeRule.setContent {
            BookconverterTheme {
                var uiState by remember {
                    mutableStateOf(
                        QuickTranslateUiState(
                            hasCredentials = true,
                            translatedText = "Linha traduzida\n".repeat(40),
                            errorMessage = "Erro ao enviar para o Google Drive",
                        ),
                    )
                }
                QuickTranslateContent(
                    state = uiState,
                    snackbarHostState = remember { SnackbarHostState() },
                    onBack = {},
                    onOpenProviders = {},
                    onTitleChange = {},
                    onSourceTextChange = {},
                    onClearSourceText = {},
                    onTranslatedTextChange = {},
                    onSelectProvider = {},
                    onSelectModel = {},
                    onRetryModels = {},
                    onSelectSeries = {},
                    onTranslate = {},
                    onCancelTranslation = {},
                    onClearError = {
                        clearedErrors++
                        uiState = uiState.copy(errorMessage = null)
                    },
                    onClearStatus = {},
                    onAcceptConsent = {},
                    onDismissConsent = {},
                    onCancelAllActiveWork = {},
                    onExportFormat = {},
                    onUploadToDrive = {},
                    onPasteClick = {},
                    onCopyClick = {},
                    onOpenPrivacyUrl = {},
                )
            }
        }

        composeRule.onNodeWithText("Erro ao enviar para o Google Drive").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Fechar mensagem").performClick()
        assertEquals(1, clearedErrors)
        composeRule.onNodeWithText("Erro ao enviar para o Google Drive").assertDoesNotExist()
    }

    @Test
    fun backButtonPromptsExitConfirmationWhenUnsavedAndCancelsWorkOnConfirm() {
        var backCalls = 0
        var cancelCalls = 0
        composeRule.setContent {
            BookconverterTheme {
                QuickTranslateContent(
                    state = QuickTranslateUiState(
                        hasCredentials = true,
                        translatedText = "Tradução pronta",
                        hasUnsavedTranslation = true,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onBack = { backCalls++ },
                    onOpenProviders = {},
                    onTitleChange = {},
                    onSourceTextChange = {},
                    onClearSourceText = {},
                    onTranslatedTextChange = {},
                    onSelectProvider = {},
                    onSelectModel = {},
                    onRetryModels = {},
                    onSelectSeries = {},
                    onTranslate = {},
                    onCancelTranslation = {},
                    onClearError = {},
                    onClearStatus = {},
                    onAcceptConsent = {},
                    onDismissConsent = {},
                    onCancelAllActiveWork = { cancelCalls++ },
                    onExportFormat = {},
                    onUploadToDrive = {},
                    onPasteClick = {},
                    onCopyClick = {},
                    onOpenPrivacyUrl = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("Voltar").performClick()
        composeRule.onNodeWithText("Descartar tradução não salva?").assertIsDisplayed()
        assertEquals(0, backCalls)

        composeRule.onNodeWithText("Continuar aqui").performClick()
        composeRule.onNodeWithText("Descartar tradução não salva?").assertDoesNotExist()
        assertEquals(0, backCalls)

        composeRule.onNodeWithContentDescription("Voltar").performClick()
        composeRule.onNodeWithText("Sair").performClick()
        assertEquals(1, cancelCalls)
        assertEquals(1, backCalls)
    }

    @Test
    fun pasteEmptyClipboardShowsSnackbarFeedback() {
        composeRule.setContent {
            BookconverterTheme {
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                QuickTranslateContent(
                    state = QuickTranslateUiState(hasCredentials = true),
                    snackbarHostState = snackbarHostState,
                    onBack = {},
                    onOpenProviders = {},
                    onTitleChange = {},
                    onSourceTextChange = {},
                    onClearSourceText = {},
                    onTranslatedTextChange = {},
                    onSelectProvider = {},
                    onSelectModel = {},
                    onRetryModels = {},
                    onSelectSeries = {},
                    onTranslate = {},
                    onCancelTranslation = {},
                    onClearError = {},
                    onClearStatus = {},
                    onAcceptConsent = {},
                    onDismissConsent = {},
                    onCancelAllActiveWork = {},
                    onExportFormat = {},
                    onUploadToDrive = {},
                    onPasteClick = {
                        scope.launch {
                            snackbarHostState.showSnackbar("Área de transferência vazia ou sem texto.")
                        }
                    },
                    onCopyClick = {},
                    onOpenPrivacyUrl = {},
                )
            }
        }

        composeRule.onNodeWithText("Colar").performClick()
        composeRule.onNodeWithText("Área de transferência vazia ou sem texto.").assertIsDisplayed()
    }
}
