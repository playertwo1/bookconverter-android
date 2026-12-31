package io.github.playertwo1.bookconverter.ui.library

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelectable
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.data.ScannedPageStatus
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScannedPdfScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun hasRole(role: Role): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun hasStateDescription(expected: String): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)

    private fun isSelectableGroup(): SemanticsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)

    private fun samplePages(count: Int): List<ScannedPageUi> = (1..count).map { pageNum ->
        val status = when {
            pageNum % 4 == 1 -> ScannedPageStatus.APPROVED
            pageNum % 4 == 2 -> ScannedPageStatus.TRANSCRIBED
            pageNum % 4 == 3 -> ScannedPageStatus.FAILED
            else -> ScannedPageStatus.PENDING
        }
        ScannedPageUi(
            pageNumber = pageNum,
            stableId = "p$pageNum",
            selected = pageNum <= 2,
            status = status,
            text = if (status == ScannedPageStatus.APPROVED || status == ScannedPageStatus.TRANSCRIBED) {
                "Texto da página $pageNum"
            } else {
                ""
            },
        )
    }

    private fun SemanticsNodeInteraction.assertNoTextOverflow() {
        val node = fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config[SemanticsActions.GetTextLayoutResult]
        action.action?.invoke(results)
        assertTrue("Expected TextLayoutResult for chip node", results.isNotEmpty())
        results.forEach { layoutResult ->
            assertFalse(
                "Chip label '${layoutResult.layoutInput.text}' must not overflow or ellipsize",
                layoutResult.hasVisualOverflow,
            )
        }
    }

    @Test
    fun configureStep_pageChipsWrapWithoutTruncationAt360dpAnd130PercentFontScale() {
        var fontScale by mutableStateOf(1.0f)
        val state = ScannedPdfUiState(
            step = ScannedPdfStep.CONFIGURE,
            displayName = "livro.pdf",
            title = "Livro Escaneado",
            pageCount = 120,
            codexConnected = true,
            selectedModel = "gpt-5",
            pages = samplePages(120),
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                    Box(
                        modifier = Modifier
                            .width(360.dp)
                            .fillMaxHeight()
                            .testTag("phone_360"),
                    ) {
                        ScannedPdfScreen(
                            uiState = state,
                            previewState = ScannedPreviewState.Idle,
                            onBack = {},
                            onPickPdf = {},
                            onExportToSaf = {},
                            onSharePdf = {},
                            onEvent = {},
                        )
                    }
                }
            }
        }

        listOf(1.0f, 1.3f).forEach { scale ->
            fontScale = scale
            composeRule.waitForIdle()

            val containerBounds = composeRule.onNodeWithTag("phone_360").getUnclippedBoundsInRoot()
            val chipStrip = composeRule.onNodeWithTag("configure_page_chips").performScrollTo()

            listOf(1, 25, 100, 120).forEach { pageNum ->
                chipStrip.performScrollToIndex(pageNum - 1)
                val pageLabel = "$pageNum"
                val node = composeRule.onNodeWithText(pageLabel)
                node
                    .assert(hasRole(Role.Checkbox))
                    .assertIsToggleable()
                    .assertNoTextOverflow()

                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue(
                    "Chip $pageLabel width (${bounds.right - bounds.left}) must be >= 48.dp at scale $scale",
                    bounds.right - bounds.left >= 48.dp,
                )
                assertTrue(
                    "Chip $pageLabel height (${bounds.bottom - bounds.top}) must be >= 48.dp at scale $scale",
                    bounds.bottom - bounds.top >= 48.dp,
                )
                assertTrue(
                    "Chip $pageLabel right (${bounds.right}) must fit within 360dp container (${containerBounds.right}) at scale $scale",
                    bounds.right <= containerBounds.right,
                )
            }
        }
    }

    @Test
    fun reviewStep_pageChipsWrapWithStatusSemanticsAt360dpAnd130PercentFontScale() {
        var fontScale by mutableStateOf(1.0f)
        val state = ScannedPdfUiState(
            step = ScannedPdfStep.REVIEW,
            displayName = "livro.pdf",
            title = "Livro Escaneado",
            pageCount = 120,
            activeReviewPage = 1,
            pages = samplePages(120),
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                    Box(
                        modifier = Modifier
                            .width(360.dp)
                            .fillMaxHeight()
                            .testTag("phone_360"),
                    ) {
                        ScannedPdfScreen(
                            uiState = state,
                            previewState = ScannedPreviewState.Idle,
                            onBack = {},
                            onPickPdf = {},
                            onExportToSaf = {},
                            onSharePdf = {},
                            onEvent = {},
                        )
                    }
                }
            }
        }

        val expectedStatuses = mapOf(
            1 to "Aprovada",
            26 to "Transcrita",
            99 to "Falhou",
            120 to "Pendente",
        )

        listOf(1.0f, 1.3f).forEach { scale ->
            fontScale = scale
            composeRule.waitForIdle()

            val containerBounds = composeRule.onNodeWithTag("phone_360").getUnclippedBoundsInRoot()
            val chipStrip = composeRule.onNodeWithTag("review_page_chips").performScrollTo()

            expectedStatuses.forEach { (pageNum, expectedStatus) ->
                chipStrip.performScrollToIndex(pageNum - 1)
                val pageLabel = "$pageNum"
                val node = composeRule.onNodeWithText(pageLabel)
                node
                    .assert(hasRole(Role.RadioButton))
                    .assertIsSelectable()
                    .assert(hasStateDescription(expectedStatus))
                    .assert(hasAnyAncestor(isSelectableGroup()))
                    .assertNoTextOverflow()

                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue(
                    "Review chip $pageLabel width (${bounds.right - bounds.left}) must be >= 48.dp at scale $scale",
                    bounds.right - bounds.left >= 48.dp,
                )
                assertTrue(
                    "Review chip $pageLabel height (${bounds.bottom - bounds.top}) must be >= 48.dp at scale $scale",
                    bounds.bottom - bounds.top >= 48.dp,
                )
                assertTrue(
                    "Review chip $pageLabel right (${bounds.right}) must fit within 360dp container (${containerBounds.right}) at scale $scale",
                    bounds.right <= containerBounds.right,
                )
            }
        }
    }

    @Test
    fun reviewStep_discardSessionRequiresConfirmationAndCancelLeavesSessionUntouched() {
        val events = mutableListOf<ScannedPdfEvent>()
        val state = ScannedPdfUiState(
            step = ScannedPdfStep.REVIEW,
            displayName = "livro.pdf",
            title = "Livro Escaneado",
            pageCount = 2,
            activeReviewPage = 1,
            pages = samplePages(2),
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ScannedPdfScreen(
                    uiState = state,
                    previewState = ScannedPreviewState.Idle,
                    onBack = {},
                    onPickPdf = {},
                    onExportToSaf = {},
                    onSharePdf = {},
                    onEvent = { events += it },
                )
            }
        }

        // First tap opens confirmation dialog without dispatching DiscardSession
        composeRule.onNodeWithText("Descartar sessão").performScrollTo().performClick()
        composeRule.onNodeWithText("Descartar sessão?").assertIsDisplayed()
        assertTrue("DiscardSession must not fire before confirmation", events.isEmpty())

        // Cancel dismisses dialog and keeps session intact
        composeRule.onNodeWithText("Cancelar").performClick()
        composeRule.onNodeWithText("Descartar sessão?").assertDoesNotExist()
        assertTrue("DiscardSession must not fire on cancel", events.isEmpty())

        // Confirm dispatches DiscardSession
        composeRule.onNodeWithText("Descartar sessão").performScrollTo().performClick()
        composeRule.onNodeWithText("Descartar sessão?").assertIsDisplayed()
        composeRule.onNodeWithText("Descartar").performClick()
        composeRule.onNodeWithText("Descartar sessão?").assertDoesNotExist()
        assertEquals(listOf(ScannedPdfEvent.DiscardSession), events)
    }

    @Test
    fun exportedStep_convertAnotherPdfRequiresConfirmationAndCancelLeavesSessionUntouched() {
        val events = mutableListOf<ScannedPdfEvent>()
        val state = ScannedPdfUiState(
            step = ScannedPdfStep.EXPORTED,
            displayName = "livro.pdf",
            title = "Livro Escaneado",
            pageCount = 2,
            canShareOrSave = true,
            exportedReportSummary = "2 páginas exportadas.",
            pages = samplePages(2),
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ScannedPdfScreen(
                    uiState = state,
                    previewState = ScannedPreviewState.Idle,
                    onBack = {},
                    onPickPdf = {},
                    onExportToSaf = {},
                    onSharePdf = {},
                    onEvent = { events += it },
                )
            }
        }

        // First tap opens confirmation dialog without dispatching DiscardSession
        composeRule.onNodeWithText("Converter outro PDF").performScrollTo().performClick()
        composeRule.onNodeWithText("Descartar sessão?").assertIsDisplayed()
        assertTrue("DiscardSession must not fire before confirmation", events.isEmpty())

        // Cancel dismisses dialog and keeps session intact
        composeRule.onNodeWithText("Cancelar").performClick()
        composeRule.onNodeWithText("Descartar sessão?").assertDoesNotExist()
        assertTrue("DiscardSession must not fire on cancel", events.isEmpty())

        // Confirm dispatches DiscardSession
        composeRule.onNodeWithText("Converter outro PDF").performScrollTo().performClick()
        composeRule.onNodeWithText("Descartar sessão?").assertIsDisplayed()
        composeRule.onNodeWithText("Descartar").performClick()
        composeRule.onNodeWithText("Descartar sessão?").assertDoesNotExist()
        assertEquals(listOf(ScannedPdfEvent.DiscardSession), events)
    }

    @Test
    fun reviewAndExportedSteps_directEpubImportRespectsPrerequisitesAndTriggersCallback() {
        var addToLibraryClicks = 0
        var step by mutableStateOf(ScannedPdfStep.REVIEW)
        var partialExportConfirmed by mutableStateOf(false)

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ScannedPdfScreen(
                    uiState = ScannedPdfUiState(
                        step = step,
                        displayName = "livro.pdf",
                        title = "Livro Escaneado",
                        pageCount = 4,
                        activeReviewPage = 1,
                        partialExportConfirmed = partialExportConfirmed,
                        canShareOrSave = true,
                        pages = samplePages(4),
                    ),
                    previewState = ScannedPreviewState.Idle,
                    onBack = {},
                    onPickPdf = {},
                    onExportToSaf = {},
                    onSharePdf = {},
                    onAddToLibrary = { addToLibraryClicks++ },
                    onEvent = {},
                )
            }
        }

        // Missing pages + partialExportConfirmed = false keeps EPUB import disabled with hint
        composeRule.onNodeWithTag("review_export_hint").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Adicionar à biblioteca (EPUB)").performScrollTo().assertIsNotEnabled()

        // Confirming partial export enables EPUB import on ReviewStep
        partialExportConfirmed = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Adicionar à biblioteca (EPUB)")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertEquals(1, addToLibraryClicks)

        // ExportedStep also triggers direct EPUB import
        step = ScannedPdfStep.EXPORTED
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Adicionar à biblioteca (EPUB)")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertEquals(2, addToLibraryClicks)
    }

    @Test
    fun transcribingStep_topBarAndSystemBackInterceptAndConfirmCancelsBeforeExit() {
        val actions = mutableListOf<String>()
        val state = ScannedPdfUiState(
            step = ScannedPdfStep.TRANSCRIBING,
            displayName = "livro.pdf",
            title = "Livro Escaneado",
            pageCount = 5,
            progressCurrent = 2,
            progressTotal = 5,
            pages = samplePages(5),
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ScannedPdfScreen(
                    uiState = state,
                    previewState = ScannedPreviewState.Idle,
                    onBack = { actions += "back" },
                    onPickPdf = {},
                    onExportToSaf = {},
                    onSharePdf = {},
                    onEvent = { event ->
                        if (event == ScannedPdfEvent.CancelProcessing) {
                            actions += "cancel"
                        }
                    },
                )
            }
        }

        // Top-bar back opens confirmation dialog
        composeRule.onNodeWithContentDescription("Voltar").performClick()
        composeRule.onNodeWithText("Cancelar transcrição e sair?").assertIsDisplayed()
        assertTrue(actions.isEmpty())

        // Staying dismisses dialog without cancelling or navigating back
        composeRule.onNodeWithText("Continuar").performClick()
        composeRule.onNodeWithText("Cancelar transcrição e sair?").assertDoesNotExist()
        assertTrue(actions.isEmpty())

        // System back also opens confirmation dialog
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cancelar transcrição e sair?").assertIsDisplayed()
        assertTrue(actions.isEmpty())

        // Confirming cancels processing before invoking onBack
        composeRule.onNodeWithText("Cancelar e sair").performClick()
        composeRule.onNodeWithText("Cancelar transcrição e sair?").assertDoesNotExist()
        assertEquals(listOf("cancel", "back"), actions)
    }

    @Test
    fun nonTranscribingSteps_topBarAndSystemBackCloseImmediatelyWithoutDialog() {
        var currentStep by mutableStateOf(ScannedPdfStep.SELECT_PDF)
        var backCalls = 0
        var cancelCalls = 0

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ScannedPdfScreen(
                    uiState = ScannedPdfUiState(
                        step = currentStep,
                        displayName = "livro.pdf",
                        title = "Livro Escaneado",
                        pageCount = 2,
                        pages = samplePages(2),
                    ),
                    previewState = ScannedPreviewState.Idle,
                    onBack = { backCalls++ },
                    onPickPdf = {},
                    onExportToSaf = {},
                    onSharePdf = {},
                    onEvent = { event ->
                        if (event == ScannedPdfEvent.CancelProcessing) cancelCalls++
                    },
                )
            }
        }

        val immediateSteps = listOf(
            ScannedPdfStep.SELECT_PDF,
            ScannedPdfStep.CONFIGURE,
            ScannedPdfStep.REVIEW,
            ScannedPdfStep.EXPORTED,
        )

        var expectedBackCalls = 0
        immediateSteps.forEach { step ->
            currentStep = step
            composeRule.waitForIdle()

            composeRule.onNodeWithContentDescription("Voltar").performClick()
            expectedBackCalls++
            assertEquals("Top-bar back should close immediately on $step", expectedBackCalls, backCalls)
            composeRule.onNodeWithText("Cancelar transcrição e sair?").assertDoesNotExist()

            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            composeRule.waitForIdle()
            expectedBackCalls++
            assertEquals("System back should close immediately on $step", expectedBackCalls, backCalls)
            composeRule.onNodeWithText("Cancelar transcrição e sair?").assertDoesNotExist()
        }

        assertEquals(0, cancelCalls)
    }

    @Test
    fun configureStep_rangeInputDeselectAllAndPrerequisiteHintsWorkOn500PageBook() {
        val events = mutableListOf<ScannedPdfEvent>()
        val state = ScannedPdfUiState(
            step = ScannedPdfStep.CONFIGURE,
            displayName = "livro_500.pdf",
            title = "Livro Longo",
            pageCount = 500,
            codexConnected = true,
            modelsState = ScannedPdfModelsState.Ready(listOf("gpt-5")),
            selectedModel = "gpt-5",
            externalConsentChecked = false,
            quotaConsentChecked = false,
            errorMessage = "Erro fixo no topo",
            pages = samplePages(500),
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.LIGHT) {
                ScannedPdfScreen(
                    uiState = state,
                    previewState = ScannedPreviewState.Idle,
                    onBack = {},
                    onPickPdf = {},
                    onExportToSaf = {},
                    onSharePdf = {},
                    onEvent = { events += it },
                )
            }
        }

        // Pinned step indicator and error banner stay visible
        composeRule.onNodeWithTag("scanned_pdf_step_indicator").assertIsDisplayed()
        composeRule.onNodeWithText("Erro fixo no topo").assertIsDisplayed()

        // Range input and Desmarcar todas dispatch events
        composeRule.onNodeWithTag("page_range_input").performScrollTo().performTextInput("1-5, 10")
        composeRule.onNodeWithTag("apply_page_range_button").performScrollTo().performClick()
        composeRule.onNodeWithText("Desmarcar todas").performScrollTo().performClick()

        // Prerequisite hint is shown while consent is unchecked
        composeRule.onNodeWithTag("configure_send_hint").performScrollTo().assertIsDisplayed()
        assertTrue(events.contains(ScannedPdfEvent.ApplyPageRange("1-5, 10")))
        assertTrue(events.contains(ScannedPdfEvent.DeselectAllPages))
    }

    @Test
    fun reviewStep_steppersPreviewStatesAndAndroid14NoticesRenderCorrectly() {
        val events = mutableListOf<ScannedPdfEvent>()
        var previewState by mutableStateOf<ScannedPreviewState>(ScannedPreviewState.Loading(2))
        var step by mutableStateOf(ScannedPdfStep.SELECT_PDF)

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ScannedPdfScreen(
                    uiState = ScannedPdfUiState(
                        step = step,
                        displayName = "livro.pdf",
                        title = "Livro Escaneado",
                        pageCount = 5,
                        activeReviewPage = 2,
                        pages = samplePages(5),
                        textLayerVerificationSupported = false,
                    ),
                    previewState = previewState,
                    onBack = {},
                    onPickPdf = {},
                    onExportToSaf = {},
                    onSharePdf = {},
                    onEvent = { events += it },
                )
            }
        }

        // Android 14 notice on SelectPdfStep
        composeRule.onNodeWithTag("android14_verification_notice").assertIsDisplayed()

        // Review step loading & failed retry states + steppers
        step = ScannedPdfStep.REVIEW
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_loading").performScrollTo().assertIsDisplayed()

        previewState = ScannedPreviewState.Failed(2, "Falha ao renderizar")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_error").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Tentar novamente").performScrollTo().performClick()
        assertTrue(events.contains(ScannedPdfEvent.RetryPreview))

        composeRule.onNodeWithText("Anterior").performScrollTo().performClick()
        composeRule.onNodeWithText("Próxima").performScrollTo().performClick()
        assertTrue(events.contains(ScannedPdfEvent.SelectReviewPage(1)))
        assertTrue(events.contains(ScannedPdfEvent.SelectReviewPage(3)))

        // Android 14 notice on ExportedStep
        step = ScannedPdfStep.EXPORTED
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("android14_exported_verification_notice").assertIsDisplayed()
    }

    @Test
    fun transcribingAndReviewSteps_showBatchProgressAndFailedPageRetry() {
        val events = mutableListOf<ScannedPdfEvent>()
        var step by mutableStateOf(ScannedPdfStep.CONFIGURE)

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ScannedPdfScreen(
                    uiState = ScannedPdfUiState(
                        step = step,
                        displayName = "livro.pdf",
                        title = "Livro Escaneado",
                        pageCount = 12,
                        codexConnected = true,
                        selectedModel = "gpt-5",
                        activeReviewPage = 3,
                        progressCurrent = 4,
                        progressTotal = 12,
                        transcriptionPhase = ScannedTranscriptionPhase.TRANSCRIBING,
                        currentBatch = 2,
                        totalBatches = 3,
                        statusText = "Transcrevendo lote 2 de 3…",
                        pages = samplePages(12).map { page ->
                            if (page.pageNumber == 3) {
                                page.copy(
                                    status = ScannedPageStatus.FAILED,
                                    error = "Tempo limite excedido na página 3",
                                )
                            } else {
                                page
                            }
                        },
                    ),
                    previewState = ScannedPreviewState.Idle,
                    onBack = {},
                    onPickPdf = {},
                    onExportToSaf = {},
                    onSharePdf = {},
                    onEvent = { events += it },
                )
            }
        }

        composeRule.onNodeWithText("Documentos grandes são enviados automaticamente em lotes de até 16 MiB.")
            .performScrollTo()
            .assertIsDisplayed()

        step = ScannedPdfStep.TRANSCRIBING
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Lote 2 de 3").assertIsDisplayed()
        composeRule.onNodeWithText("Página 4 de 12").assertIsDisplayed()
        composeRule.onNodeWithText("Transcrevendo lote 2 de 3…").assertIsDisplayed()

        step = ScannedPdfStep.REVIEW
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Tempo limite excedido na página 3").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Tentar novamente esta página").performScrollTo().performClick()
        assertTrue(events.contains(ScannedPdfEvent.RedoPage(3)))
    }
}
