package io.github.playertwo1.bookconverter.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfConversionScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun hasStateDescription(expected: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)

    private fun renderScreen(
        state: PdfConversionUiState,
        apiSupported: Boolean = true,
        onBack: () -> Unit = {},
        onSaveEpub: (String) -> Unit = {},
        onCancelCurrent: () -> Unit = {},
    ) {
        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                PdfConversionScreenContent(
                    state = state,
                    apiSupported = apiSupported,
                    onBack = onBack,
                    onSelectPdf = {},
                    onTitleChange = {},
                    onPreviewPageInputChange = {},
                    onInspectPage = {},
                    onAnalyzeDocument = {},
                    onIncompleteAllowedChange = {},
                    onOpenScannedPdf = {},
                    onCancelCurrent = onCancelCurrent,
                    onDismissFeedback = {},
                    onConvert = {},
                    onAddToLibrary = {},
                    onSaveEpub = onSaveEpub,
                    onShareEpub = {},
                )
            }
        }
    }

    @Test
    fun topBarDisplaysCompactBackButtonWith48dpTouchTargetBesideTitle() {
        var backClicks = 0
        renderScreen(
            state = PdfConversionUiState(),
            onBack = { backClicks++ },
        )

        composeRule.onNodeWithText("PDF em EPUB").assertIsDisplayed()
        composeRule.onNodeWithText("Voltar à biblioteca").assertDoesNotExist()

        val backButton = composeRule.onNodeWithContentDescription("Voltar")
        backButton.assertIsDisplayed()
        val bounds = backButton.getUnclippedBoundsInRoot()
        assertTrue("Back button width must be >= 48.dp", bounds.right - bounds.left >= 48.dp)
        assertTrue("Back button height must be >= 48.dp", bounds.bottom - bounds.top >= 48.dp)

        backButton.performClick()
        assertEquals(1, backClicks)
    }

    @Test
    fun pinnedStatusHeaderRemainsVisibleAboveListWhenScrolledDown() {
        val longPreviews = (1..8).map { pageNum ->
            PdfPagePreview(
                pageNumber = pageNum,
                text = (1..10).joinToString("\n") { line ->
                    "Página $pageNum linha $line com conteúdo extraído para testar rolagem."
                },
            )
        }
        val state = PdfConversionUiState(
            fileName = "livro.pdf",
            title = "Dom Casmurro",
            pageCount = 12,
            previews = longPreviews,
            busy = true,
            phase = "Analisando páginas",
            progress = 4,
            feedback = PdfConversionFeedback.Info("Operação em andamento."),
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                Box(
                    modifier = Modifier
                        .width(360.dp)
                        .height(640.dp),
                ) {
                    PdfConversionScreenContent(
                        state = state,
                        apiSupported = true,
                        onBack = {},
                        onSelectPdf = {},
                        onTitleChange = {},
                        onPreviewPageInputChange = {},
                        onInspectPage = {},
                        onAnalyzeDocument = {},
                        onIncompleteAllowedChange = {},
                        onOpenScannedPdf = {},
                        onCancelCurrent = {},
                        onDismissFeedback = {},
                        onConvert = {},
                        onAddToLibrary = {},
                        onSaveEpub = {},
                        onShareEpub = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("pdf_conversion_list")
            .performScrollToNode(hasText("Analisar páginas"))

        val listBounds = composeRule.onNodeWithTag("pdf_conversion_list").getUnclippedBoundsInRoot()
        val cancelBounds = composeRule.onNodeWithText("Cancelar operação")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val bannerBounds = composeRule.onNodeWithText("Operação em andamento.")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue(
            "Cancel button must remain pinned above LazyColumn",
            cancelBounds.bottom <= listBounds.top,
        )
        assertTrue(
            "Feedback banner must remain pinned above LazyColumn",
            bannerBounds.bottom <= listBounds.top,
        )
    }

    @Test
    fun longPreviewCardCollapsesToSixLinesAndTogglesWithStateDescription() {
        val longText = (1..14).joinToString("\n") { line ->
            "Linha $line de conteúdo extraído da página para testar recolhimento e expansão."
        }
        val state = PdfConversionUiState(
            fileName = "livro.pdf",
            title = "Dom Casmurro",
            pageCount = 5,
            previews = listOf(PdfPagePreview(1, longText)),
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                Box(modifier = Modifier.width(360.dp).height(640.dp)) {
                    PdfConversionScreenContent(
                        state = state,
                        apiSupported = true,
                        onBack = {},
                        onSelectPdf = {},
                        onTitleChange = {},
                        onPreviewPageInputChange = {},
                        onInspectPage = {},
                        onAnalyzeDocument = {},
                        onIncompleteAllowedChange = {},
                        onOpenScannedPdf = {},
                        onCancelCurrent = {},
                        onDismissFeedback = {},
                        onConvert = {},
                        onAddToLibrary = {},
                        onSaveEpub = {},
                        onShareEpub = {},
                    )
                }
            }
        }

        val expandToggle = composeRule.onNodeWithContentDescription("Expandir prévia da página 1")
        expandToggle
            .assertIsDisplayed()
            .assert(hasStateDescription("Recolhido"))

        val collapsedCardBounds = composeRule.onNodeWithTag("pdf_preview_card_1").getUnclippedBoundsInRoot()
        expandToggle.performClick()

        val collapseToggle = composeRule.onNodeWithContentDescription("Recolher prévia da página 1")
        collapseToggle
            .assertIsDisplayed()
            .assert(hasStateDescription("Expandido"))

        val expandedCardBounds = composeRule.onNodeWithTag("pdf_preview_card_1").getUnclippedBoundsInRoot()
        assertTrue(
            "Expanded preview card must grow taller than collapsed 6-line card",
            (expandedCardBounds.bottom - expandedCardBounds.top) > (collapsedCardBounds.bottom - collapsedCardBounds.top),
        )

        collapseToggle.performClick()
        composeRule.onNodeWithContentDescription("Expandir prévia da página 1")
            .assert(hasStateDescription("Recolhido"))
    }

    @Test
    fun validatedEpubDisplaysAndExportsSanitizedTitleInsteadOfUuidCacheFileName() {
        var exportedName: String? = null
        val uuidFile = File("/tmp/converted-123e4567-e89b-12d3-a456-426614174000.epub")
        val state = PdfConversionUiState(
            fileName = "livro.pdf",
            title = "Dom Casmurro",
            pageCount = 3,
            analysisComplete = true,
            outputFile = uuidFile,
        )

        renderScreen(
            state = state,
            onSaveEpub = { exportedName = it },
        )

        composeRule.onNodeWithTag("pdf_conversion_list")
            .performScrollToNode(hasText("Salvar EPUB…"))

        composeRule.onNodeWithText("EPUB validado: Dom Casmurro.epub").assertIsDisplayed()
        composeRule.onNodeWithText("EPUB validado: ${uuidFile.name}").assertDoesNotExist()

        composeRule.onNodeWithText("Salvar EPUB…").performClick()
        assertEquals("Dom Casmurro.epub", exportedName)
    }

    @Test
    fun textFieldsLockWhileBusyAndUnlockWhenIdle() {
        var isBusy by mutableStateOf(true)
        val baseState = PdfConversionUiState(
            fileName = "livro.pdf",
            title = "Dom Casmurro",
            pageCount = 10,
            previews = listOf(PdfPagePreview(1, "Texto curto.")),
            previewPageInput = "2",
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                PdfConversionScreenContent(
                    state = baseState.copy(busy = isBusy, phase = if (isBusy) "Analisando páginas" else null),
                    apiSupported = true,
                    onBack = {},
                    onSelectPdf = {},
                    onTitleChange = {},
                    onPreviewPageInputChange = {},
                    onInspectPage = {},
                    onAnalyzeDocument = {},
                    onIncompleteAllowedChange = {},
                    onOpenScannedPdf = {},
                    onCancelCurrent = {},
                    onDismissFeedback = {},
                    onConvert = {},
                    onAddToLibrary = {},
                    onSaveEpub = {},
                    onShareEpub = {},
                )
            }
        }

        composeRule.onNodeWithText("Título do EPUB").assertIsNotEnabled()
        composeRule.onNodeWithText("Conferir página").assertIsNotEnabled()

        isBusy = false
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Título do EPUB").assertIsEnabled()
        composeRule.onNodeWithText("Conferir página").assertIsEnabled()
    }

    @Test
    fun pageCheckRowWithErrorAlignsWithoutClippingAtDefaultAndLargeFontScales() {
        var fontScale by mutableStateOf(1.0f)
        val state = PdfConversionUiState(
            fileName = "livro.pdf",
            title = "Dom Casmurro",
            pageCount = 10,
            previews = listOf(PdfPagePreview(1, "Texto da página 1.")),
            previewPageInput = "99",
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                    Box(
                        modifier = Modifier
                            .width(360.dp)
                            .height(640.dp)
                            .testTag("phone_360"),
                    ) {
                        PdfConversionScreenContent(
                            state = state,
                            apiSupported = true,
                            onBack = {},
                            onSelectPdf = {},
                            onTitleChange = {},
                            onPreviewPageInputChange = {},
                            onInspectPage = {},
                            onAnalyzeDocument = {},
                            onIncompleteAllowedChange = {},
                            onOpenScannedPdf = {},
                            onCancelCurrent = {},
                            onDismissFeedback = {},
                            onConvert = {},
                            onAddToLibrary = {},
                            onSaveEpub = {},
                            onShareEpub = {},
                        )
                    }
                }
            }
        }

        listOf(1.0f, 1.3f).forEach { scale ->
            fontScale = scale
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("pdf_conversion_list")
                .performScrollToNode(hasText("Informe uma página entre 1 e 10."))

            val containerBounds = composeRule.onNodeWithTag("phone_360").getUnclippedBoundsInRoot()
            val lerBounds = composeRule.onNodeWithText("Ler")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            composeRule.onNodeWithText("Informe uma página entre 1 e 10.").assertIsDisplayed()

            assertTrue(
                "'Ler' button must fit within 360dp container at scale $scale",
                lerBounds.right <= containerBounds.right,
            )
            assertTrue(
                "'Ler' button height must be >= 48.dp at scale $scale",
                lerBounds.bottom - lerBounds.top >= 48.dp,
            )
        }
    }

    @Test
    fun incompletePagesToggleReportsContentDescriptionAndStateDescription() {
        val state = PdfConversionUiState(
            fileName = "livro.pdf",
            title = "Dom Casmurro",
            pageCount = 30,
            incompletePages = (1..25 step 2).toList(),
        )

        renderScreen(state = state)

        composeRule.onNodeWithTag("pdf_conversion_list")
            .performScrollToNode(hasText("Mostrar todas (+5)"))

        val expandNode = composeRule.onNodeWithContentDescription("Mostrar todas as páginas sem texto")
        expandNode
            .assertIsDisplayed()
            .assert(hasStateDescription("Recolhido"))

        expandNode.performClick()

        val collapseNode = composeRule.onNodeWithContentDescription("Recolher lista de páginas sem texto")
        collapseNode
            .assertIsDisplayed()
            .assert(hasStateDescription("Expandido"))
    }
}
