package io.github.playertwo1.bookconverter.ui.review

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelectable
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReviewExportScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleBook() = Book(
        id = 1L,
        title = "Moby-Dick",
        author = "Herman Melville",
        language = "en",
        format = "EPUB",
        sha256 = "sha-moby",
        privatePath = "/tmp/moby.epub",
        sourceName = "moby.epub",
        sizeBytes = 2048L,
        importedAt = 1L,
    )

    private fun sampleJob(blockTotal: Int) = TranslationJob(
        id = 10L,
        bookId = 1L,
        status = "COMPLETED",
        provider = "OPENAI",
        modelId = "gpt-4o-mini",
        blockTotal = blockTotal,
        createdAt = 1L,
        updatedAt = 2L,
    )

    private fun baseUiState(blocks: List<ReviewBlockItem>): ReviewExportUiState {
        val translatedCount = blocks.count { !it.translatedText.isNullOrBlank() }
        return ReviewExportUiState(
            isLoading = false,
            book = sampleBook(),
            job = sampleJob(blocks.size),
            blocks = blocks,
            filteredBlocks = blocks,
            totalBlocksCount = blocks.size,
            translatedBlocksCount = translatedCount,
        )
    }

    @Test
    fun editDialog_forTranslatedBlock_displaysOriginalTextAndEditableTranslation() {
        val block = ReviewBlockItem(
            chunkId = 1L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "Call me Ishmael.",
            translatedText = "Chame-me de Ismael.",
            status = "COMPLETED",
        )
        var savedTriple: Triple<Long, Int, String>? = null

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = baseUiState(listOf(block)),
                    onBack = {},
                    onSaveEditedBlock = { chunkId, blockIdx, text ->
                        savedTriple = Triple(chunkId, blockIdx, text)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("review_blocks_list")
            .performScrollToNode(hasContentDescription("Editar bloco #1"))
        composeRule.onNodeWithContentDescription("Editar bloco #1").performClick()

        composeRule.onNodeWithText("Editar Bloco #1").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_dialog_original_text")
            .assertIsDisplayed()
            .assertTextContains("Call me Ishmael.")
        composeRule.onNodeWithTag("edit_dialog_translation_field")
            .assertIsDisplayed()
            .assertTextContains("Chame-me de Ismael.")

        composeRule.onNodeWithTag("edit_dialog_translation_field")
            .performTextReplacement("Pode me chamar de Ismael.")
        composeRule.onNodeWithContentDescription("Salvar edição do bloco").performClick()

        assertEquals(Triple(1L, 0, "Pode me chamar de Ismael."), savedTriple)
    }

    @Test
    fun editDialog_forUntranslatedBlock_showsWarningLeavesFieldEmptyAndSupportsExplicitCopy() {
        val pendingBlock = ReviewBlockItem(
            chunkId = 2L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "Some years ago—never mind how long precisely.",
            translatedText = null,
            status = "PENDING",
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = baseUiState(listOf(pendingBlock)),
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("review_blocks_list")
            .performScrollToNode(hasContentDescription("Editar bloco #1"))
        composeRule.onNodeWithContentDescription("Editar bloco #1").performClick()

        composeRule.onNodeWithText("Bloco pendente · ainda não traduzido").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_dialog_original_text")
            .assertIsDisplayed()
            .assertTextContains("Some years ago—never mind how long precisely.")
        composeRule.onNodeWithTag("edit_dialog_translation_field")
            .assertIsDisplayed()
            .assertTextEquals("Digite a tradução em pt-BR…", "")

        composeRule.onNodeWithContentDescription("Copiar texto original para o campo de tradução")
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithTag("edit_dialog_translation_field")
            .assertTextContains("Some years ago—never mind how long precisely.")
    }

    @Test
    fun scrolledToBottom_retranslateError_showsViewportSnackbarAndRetries() {
        val blocks = (1..20).map { idx ->
            ReviewBlockItem(
                chunkId = idx.toLong(),
                chunkIndex = idx - 1,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = idx,
                originalText = "Original paragraph #$idx for scrolling test.",
                translatedText = "Parágrafo traduzido #$idx para teste de rolagem.",
                status = "COMPLETED",
            )
        }
        var state by mutableStateOf(baseUiState(blocks))
        val retriedActions = mutableListOf<ReviewBlockRetryAction>()

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = state,
                    onBack = {},
                    onRetranslateBlock = { chunkId, blockIdx ->
                        state = state.copy(
                            blockFeedback = ReviewBlockFeedback(
                                id = 1L,
                                message = "Limite de requisições excedido",
                                isError = true,
                                retryAction = ReviewBlockRetryAction.RetranslateBlock(chunkId, blockIdx),
                            ),
                        )
                    },
                    onConsumeBlockFeedback = { id ->
                        if (state.blockFeedback?.id == id) {
                            state = state.copy(blockFeedback = null)
                        }
                    },
                    onRetryBlockFeedback = { action ->
                        retriedActions.add(action)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("review_blocks_list")
            .performScrollToNode(hasContentDescription("Retraduzir bloco #20"))
        composeRule.onNodeWithContentDescription("Retraduzir bloco #20").performClick()

        composeRule.onNodeWithText("Limite de requisições excedido").assertIsDisplayed()
        composeRule.onNodeWithText("Tentar novamente").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(ReviewBlockRetryAction.RetranslateBlock(chunkId = 20L, blockInChunkIndex = 0)),
            retriedActions,
        )
        assertNull(state.blockFeedback)
    }

    @Test
    fun scrolledToBottom_saveSuccess_showsConfirmationSnackbarAndClearsWhenDismissed() {
        val blocks = (1..20).map { idx ->
            ReviewBlockItem(
                chunkId = idx.toLong(),
                chunkIndex = idx - 1,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = idx,
                originalText = "Original paragraph #$idx.",
                translatedText = "Parágrafo traduzido #$idx.",
                status = "COMPLETED",
            )
        }
        var state by mutableStateOf(baseUiState(blocks))

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = state,
                    onBack = {},
                    onSaveEditedBlock = { _, _, _ ->
                        state = state.copy(
                            blockFeedback = ReviewBlockFeedback(
                                id = 1L,
                                message = "Bloco atualizado com sucesso!",
                                isError = false,
                            ),
                        )
                    },
                    onConsumeBlockFeedback = { id ->
                        if (state.blockFeedback?.id == id) {
                            state = state.copy(blockFeedback = null)
                        }
                    },
                )
            }
        }

        composeRule.onNodeWithTag("review_blocks_list")
            .performScrollToNode(hasText("Bloco #20"))
        composeRule.onNodeWithContentDescription("Editar bloco #20").performClick()
        composeRule.onNodeWithContentDescription("Salvar edição do bloco").performClick()

        composeRule.onNodeWithText("Bloco atualizado com sucesso!").assertIsDisplayed()

        // Advance past SnackbarDuration.Short (4000ms) so it auto-dismisses and clears feedback.
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()

        assertNull(state.blockFeedback)
    }

    @Test
    fun editDialog_withUnsavedChanges_promptsDiscardConfirmationOnCancel() {
        val block = ReviewBlockItem(
            chunkId = 1L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "Call me Ishmael.",
            translatedText = "Chame-me de Ismael.",
            status = "COMPLETED",
        )

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = baseUiState(listOf(block)),
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("review_blocks_list")
            .performScrollToNode(hasContentDescription("Editar bloco #1"))
        composeRule.onNodeWithContentDescription("Editar bloco #1").performClick()

        composeRule.onNodeWithTag("edit_dialog_translation_field")
            .performTextReplacement("Texto alterado sem salvar")
        composeRule.onNodeWithText("Cancelar").performClick()

        composeRule.onNodeWithText("Descartar alterações?").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Descartar alterações do bloco").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Editar Bloco #1").assertDoesNotExist()
    }

    @Test
    fun bilingualStylePanel_enforcesTouchTargetsRadioRolesAndCssStateDescription() {
        var style by mutableStateOf(BilingualStyleConfig())
        val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                BilingualStylePanel(
                    style = style,
                    enabled = true,
                    onSelectPlacement = { style = style.copy(placement = it) },
                    onSelectPreset = { style = style.copy(preset = it) },
                    onSelectOriginalColor = { style = style.copy(originalColorHex = it) },
                    onSelectTranslatedColor = { style = style.copy(translatedColorHex = it) },
                    onCustomCssChange = { style = style.copy(customCss = it) },
                    onSelectColumnGapPercent = { style = style.copy(columnGapPercent = it) },
                    onReset = { style = BilingualStyleConfig() },
                )
            }
        }

        // Reset button enforces 48dp minimum touch target height.
        composeRule.onNodeWithText("Restaurar padrão")
            .assertHeightIsAtLeast(minHeight)

        // Placement group exposes Role.RadioButton, selectable state, and 48dp height.
        composeRule.onNodeWithText("Abaixo do original")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsSelected()
        composeRule.onNodeWithText("Espaço entre colunas").assertDoesNotExist()

        composeRule.onNodeWithText("À direita do original")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithText("À direita do original").assertIsSelected()
        assertEquals(BilingualPlacement.RIGHT, style.placement)

        // Column gap selector appears for side-by-side modes and enforces 48dp radio pills.
        composeRule.onNodeWithText("Espaço entre colunas").assertIsDisplayed()
        composeRule.onNodeWithText("4%")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsSelected()
        composeRule.onNodeWithText("8%")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithText("8%").assertIsSelected()
        assertEquals(8, style.columnGapPercent)

        composeRule.onNodeWithText("À esquerda do original")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithText("À esquerda do original").assertIsSelected()
        assertEquals(BilingualPlacement.LEFT, style.placement)

        composeRule.onNodeWithText("Acima do original")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithText("Acima do original").assertIsSelected()
        composeRule.onNodeWithText("Abaixo do original").assertIsNotSelected()
        composeRule.onNodeWithText("Espaço entre colunas").assertDoesNotExist()
        assertEquals(BilingualPlacement.ABOVE, style.placement)

        // Preset group exposes Role.RadioButton, selectable state, and 48dp height.
        BilingualStylePreset.entries.forEach { preset ->
            composeRule.onNodeWithText(preset.displayLabel())
                .assertHeightIsAtLeast(minHeight)
                .assert(radioRole)
                .assertIsSelectable()
        }
        composeRule.onNodeWithText("Clássico").assertIsSelected()
        composeRule.onNodeWithText("Itálico").assertIsNotSelected().performClick()
        composeRule.onNodeWithText("Itálico").assertIsSelected()
        composeRule.onNodeWithText("Clássico").assertIsNotSelected()
        assertEquals(BilingualStylePreset.ITALIC_SUBTLE, style.preset)

        // Swatch pills expose Modifier.selectable with Role.RadioButton and 48dp height.
        composeRule.onNodeWithContentDescription("Cor da tradução: Padrão")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsSelected()
        composeRule.onNodeWithContentDescription("Cor da tradução: Verde")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithContentDescription("Cor da tradução: Verde").assertIsSelected()
        composeRule.onNodeWithContentDescription("Cor da tradução: Padrão").assertIsNotSelected()
        assertEquals("#065F46", style.translatedColorHex)

        composeRule.onNodeWithContentDescription("Cor do original: Escuro")
            .assertHeightIsAtLeast(minHeight)
            .assert(radioRole)
            .assertIsSelectable()
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithContentDescription("Cor do original: Escuro").assertIsSelected()
        assertEquals("#1F2937", style.originalColorHex)

        // Collapsible CSS row enforces 48dp height and toggles Expandido/Recolhido stateDescription.
        composeRule.onNodeWithText("CSS personalizado (avançado)", substring = true)
            .assertHeightIsAtLeast(minHeight)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Recolhido"))
            .performClick()
        composeRule.onNodeWithText("CSS personalizado (avançado)", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expandido"))
        composeRule.onNodeWithTag("bilingual_custom_css_field").assertIsDisplayed()
        composeRule.onNodeWithText(".bc-bilingual-trans", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("parágrafos traduzidos", substring = true).assertIsDisplayed()
    }

    @Test
    fun defaultRevisarTab_pinsTopBarTabsAndReviewToolbarWhileScrollingBlocks() {
        val blocks = (1..20).map { idx ->
            ReviewBlockItem(
                chunkId = idx.toLong(),
                chunkIndex = idx - 1,
                spineIndex = if (idx <= 10) 0 else 1,
                blockInChunkIndex = 0,
                globalIndex = idx,
                originalText = "Original paragraph #$idx.",
                translatedText = "Parágrafo traduzido #$idx.",
                status = "COMPLETED",
            )
        }
        val chapters = listOf(
            ReviewChapterOption(spineIndex = 0, title = "Capítulo 1", blockCount = 10),
            ReviewChapterOption(spineIndex = 1, title = "Capítulo 2", blockCount = 10),
        )
        var findReplaceOpened = false

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = baseUiState(blocks).copy(
                        chapters = chapters,
                        chapterTitlesBySpine = mapOf(0 to "Capítulo 1", 1 to "Capítulo 2"),
                    ),
                    onBack = {},
                    onOpenFindAndReplace = { findReplaceOpened = true },
                )
            }
        }

        // First load defaults to Revisar tab with first block visible and export controls hidden.
        composeRule.onNodeWithTag("review_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("review_tab_revisar").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("review_tab_exportar").assertIsDisplayed().assertIsNotSelected()
        composeRule.onNodeWithText("Parágrafo traduzido #1.").assertIsDisplayed()
        composeRule.onNodeWithTag("export_save_epub_button").assertDoesNotExist()

        // Scroll to bottom block #20: tabs, search, chapter selector, and find-and-replace stay visible.
        composeRule.onNodeWithTag("review_blocks_list")
            .performScrollToNode(hasText("Bloco #20"))
        composeRule.onNodeWithTag("review_tab_revisar").assertIsDisplayed()
        composeRule.onNodeWithTag("review_tab_exportar").assertIsDisplayed()
        composeRule.onNodeWithTag("review_search_field").assertIsDisplayed()
        composeRule.onNodeWithTag("review_chapter_selector_button").assertIsDisplayed()
        composeRule.onNodeWithTag("review_find_replace_button").assertIsDisplayed().performClick()
        assertTrue(findReplaceOpened)

        // Collapsible filter pills expand on demand.
        composeRule.onNodeWithTag("review_filter_pills_row").assertDoesNotExist()
        composeRule.onNodeWithTag("review_filters_toggle").performClick()
        composeRule.onNodeWithTag("review_filter_pills_row").assertIsDisplayed()
        composeRule.onNodeWithText("Todos (20)").assertIsDisplayed()
    }

    @Test
    fun exportarTab_bilingualModeKeepsSaveEpubReachableAndOpensStyleDialogOnDemand() {
        val block = ReviewBlockItem(
            chunkId = 1L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "Call me Ishmael.",
            translatedText = "Chame-me de Ismael.",
            status = "COMPLETED",
        )
        var state by mutableStateOf(baseUiState(listOf(block)))

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = state,
                    onBack = {},
                    onSetExportMode = { mode -> state = state.copy(exportMode = mode) },
                )
            }
        }

        composeRule.onNodeWithTag("review_tab_exportar").performClick()
        composeRule.onNodeWithText("Bilíngue").performClick()

        // Primary Save EPUB button stays visible without inline bilingual style swatches/CSS.
        composeRule.onNodeWithTag("export_save_epub_button").assertIsDisplayed()
        composeRule.onNodeWithTag("bilingual_style_summary_row").assertIsDisplayed()
        composeRule.onNodeWithTag("bilingual_style_panel").assertDoesNotExist()

        // Opening the style editor shows the full panel inside a dialog.
        composeRule.onNodeWithTag("bilingual_style_open_button").performClick()
        composeRule.onNodeWithTag("bilingual_style_panel").assertIsDisplayed()
        composeRule.onNodeWithText("Concluir").performClick()
        composeRule.onNodeWithTag("bilingual_style_panel").assertDoesNotExist()
    }

    @Test
    fun exportarTab_hidesDriveUploadButtonsWhenDisconnectedAndOpensSettings() {
        val block = ReviewBlockItem(
            chunkId = 1L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "Call me Ishmael.",
            translatedText = "Chame-me de Ismael.",
            status = "COMPLETED",
        )
        var state by mutableStateOf(baseUiState(listOf(block)).copy(isDriveConnected = false))
        var settingsOpened = false

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = state,
                    onBack = {},
                    onOpenSettings = { settingsOpened = true },
                )
            }
        }

        composeRule.onNodeWithTag("review_tab_exportar").performClick()

        composeRule.onNodeWithTag("export_drive_epub_button").assertDoesNotExist()
        composeRule.onNodeWithTag("export_drive_pdf_button").assertDoesNotExist()
        composeRule.onNodeWithTag("review_export_list")
            .performScrollToNode(hasText("Conectar em Ajustes"))
        composeRule.onNodeWithTag("drive_open_settings_button")
            .assertIsDisplayed()
            .performClick()
        assertTrue(settingsOpened)

        // When Drive becomes connected, both upload buttons render and the prompt disappears.
        state = state.copy(isDriveConnected = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drive_disconnected_prompt").assertDoesNotExist()
        composeRule.onNodeWithTag("export_drive_epub_button").assertExists()
        composeRule.onNodeWithTag("export_drive_pdf_button").assertExists()
    }

    @Test
    fun retranslateAll_withoutFilters_opensWholeBookDialogAndDispatchesAllBlockKeys() {
        val blocks = listOf(
            ReviewBlockItem(
                chunkId = 1L,
                chunkIndex = 0,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = 1,
                originalText = "Call me Ishmael.",
                translatedText = "Chame-me de Ismael.",
                status = "COMPLETED",
            ),
            ReviewBlockItem(
                chunkId = 2L,
                chunkIndex = 1,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = 2,
                originalText = "Some years ago.",
                translatedText = null,
                status = "PENDING",
            ),
            ReviewBlockItem(
                chunkId = 3L,
                chunkIndex = 2,
                spineIndex = 1,
                blockInChunkIndex = 1,
                globalIndex = 3,
                originalText = "Whenever I find myself growing grim.",
                translatedText = "Sempre que me vejo ficando sombrio.",
                status = "COMPLETED",
            ),
        )
        var dispatchedTargets: List<ReviewBlockKey>? = null

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = baseUiState(blocks),
                    onBack = {},
                    onStartBatchRetranslation = { targets -> dispatchedTargets = targets },
                )
            }
        }

        composeRule.onNodeWithTag("review_retranslate_all_button")
            .assertIsDisplayed()
            .assertTextContains("Retraduzir tudo (3)")
            .performClick()

        composeRule.onNodeWithText("Retraduzir tudo (3 blocos)?").assertIsDisplayed()
        composeRule.onNodeWithText("Escopo ativo: Todos os blocos do livro (3)").assertIsDisplayed()
        composeRule.onNodeWithText("incluindo 2 já traduzido(s)", substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag("review_batch_confirm_button")
            .assertIsDisplayed()
            .assertTextContains("Retraduzir tudo")
            .performClick()

        assertEquals(
            listOf(
                ReviewBlockKey(1L, 0),
                ReviewBlockKey(2L, 0),
                ReviewBlockKey(3L, 1),
            ),
            dispatchedTargets,
        )
    }

    @Test
    fun retranslateAll_withActiveFilterSubsetAndEmpty_staysVisibleAndDispatchesAllBlockKeys() {
        val b1 = ReviewBlockItem(
            chunkId = 1L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "First translated.",
            translatedText = "Primeiro traduzido.",
            status = "COMPLETED",
        )
        val b2 = ReviewBlockItem(
            chunkId = 2L,
            chunkIndex = 1,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 2,
            originalText = "Second pending.",
            translatedText = null,
            status = "PENDING",
        )
        val b3 = ReviewBlockItem(
            chunkId = 3L,
            chunkIndex = 2,
            spineIndex = 1,
            blockInChunkIndex = 0,
            globalIndex = 3,
            originalText = "Third translated.",
            translatedText = "Terceiro traduzido.",
            status = "COMPLETED",
        )
        val allBlocks = listOf(b1, b2, b3)
        val allKeys = listOf(
            ReviewBlockKey(1L, 0),
            ReviewBlockKey(2L, 0),
            ReviewBlockKey(3L, 0),
        )
        var state by mutableStateOf(
            baseUiState(allBlocks).copy(
                filter = ReviewFilter.TRADUZIDOS,
                filteredBlocks = listOf(b1, b3),
            ),
        )
        val dispatchedBatches = mutableListOf<List<ReviewBlockKey>>()

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = state,
                    onBack = {},
                    onStartBatchRetranslation = { targets -> dispatchedBatches.add(targets) },
                )
            }
        }

        // With filtered subset active, both filtered and Retraduzir tudo buttons are visible.
        composeRule.onNodeWithTag("review_retranslate_filtered_button")
            .assertIsDisplayed()
            .assertTextContains("Retraduzir filtrados (2)")
            .performClick()

        composeRule.onNodeWithText("Retraduzir 2 blocos?").assertIsDisplayed()
        composeRule.onNodeWithText("Escopo ativo: Apenas traduzidos").assertIsDisplayed()
        composeRule.onNodeWithTag("review_batch_confirm_button").performClick()

        assertEquals(
            listOf(listOf(ReviewBlockKey(1L, 0), ReviewBlockKey(3L, 0))),
            dispatchedBatches,
        )

        composeRule.onNodeWithTag("review_retranslate_all_button")
            .assertIsDisplayed()
            .assertTextContains("Retraduzir tudo (3)")
            .performClick()

        composeRule.onNodeWithText("Escopo ativo: Todos os blocos do livro (3)").assertIsDisplayed()
        composeRule.onNodeWithTag("review_batch_confirm_button").performClick()

        assertEquals(
            listOf(
                listOf(ReviewBlockKey(1L, 0), ReviewBlockKey(3L, 0)),
                allKeys,
            ),
            dispatchedBatches,
        )

        // With active filter yielding an empty list, Retraduzir tudo remains visible and dispatches all keys.
        state = baseUiState(allBlocks).copy(
            filter = ReviewFilter.PENDENTES,
            searchQuery = "inexistente",
            filteredBlocks = emptyList(),
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("review_retranslate_filtered_button").assertDoesNotExist()
        composeRule.onNodeWithTag("review_retranslate_all_button")
            .assertIsDisplayed()
            .assertTextContains("Retraduzir tudo (3)")
            .performClick()

        composeRule.onNodeWithText("Escopo ativo: Todos os blocos do livro (3)").assertIsDisplayed()
        composeRule.onNodeWithTag("review_batch_confirm_button").performClick()

        assertEquals(
            listOf(
                listOf(ReviewBlockKey(1L, 0), ReviewBlockKey(3L, 0)),
                allKeys,
                allKeys,
            ),
            dispatchedBatches,
        )
    }

    @Test
    fun retranslateAll_singleBlockUsesSingularCopyAndHidesWhenBusyOrJobRunning() {
        val singleBlock = ReviewBlockItem(
            chunkId = 7L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "Call me Ishmael.",
            translatedText = "Chame-me de Ismael.",
            status = "COMPLETED",
        )
        var state by mutableStateOf(baseUiState(listOf(singleBlock)))
        val dispatched = mutableListOf<List<ReviewBlockKey>>()

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                ReviewExportContent(
                    uiState = state,
                    onBack = {},
                    onStartBatchRetranslation = { targets -> dispatched.add(targets) },
                )
            }
        }

        composeRule.onNodeWithContentDescription("Retraduzir o único bloco do livro")
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithText("Retraduzir tudo (1 bloco)?").assertIsDisplayed()
        composeRule.onNodeWithText("O bloco do livro (já traduzido) será retraduzido", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Confirmar retradução do único bloco do livro")
            .performClick()

        assertEquals(listOf(listOf(ReviewBlockKey(7L, 0))), dispatched)

        // Hidden while local busy operation is active.
        state = baseUiState(listOf(singleBlock)).copy(isExporting = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_retranslate_all_button").assertDoesNotExist()

        // Hidden while background translation job is actively running.
        state = baseUiState(listOf(singleBlock)).copy(
            job = sampleJob(1).copy(status = JobStatus.RUNNING),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_retranslate_all_button").assertDoesNotExist()
    }
}
