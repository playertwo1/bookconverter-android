package io.github.playertwo1.bookconverter.ui.series

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.core.metadata.AggregatedBookCandidate
import io.github.playertwo1.bookconverter.core.metadata.FieldOption
import io.github.playertwo1.bookconverter.core.metadata.FieldProposal
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookMetadataLookupDialogBackRoutingTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun systemBack_onReviewStepReturnsToSearchStepAndOnSearchStepDismisses() {
        val candidate = AggregatedBookCandidate(
            id = "cand-dune",
            sources = setOf(MetadataSource.OPEN_LIBRARY),
            fields = mapOf(
                MetadataField.TITLE to FieldProposal(
                    field = MetadataField.TITLE,
                    selectedValue = "Dune Messiah",
                    selectedSource = MetadataSource.OPEN_LIBRARY,
                    options = listOf(FieldOption("Dune Messiah", MetadataSource.OPEN_LIBRARY)),
                ),
                MetadataField.AUTHOR to FieldProposal(
                    field = MetadataField.AUTHOR,
                    selectedValue = "Frank Herbert",
                    selectedSource = MetadataSource.OPEN_LIBRARY,
                    options = listOf(FieldOption("Frank Herbert", MetadataSource.OPEN_LIBRARY)),
                ),
            ),
        )
        val lookupState = BookMetadataLookupUiState(
            hasSearched = true,
            candidates = listOf(candidate),
        )
        var cancelSearchCalls = 0
        var dismissCalls = 0

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                BookMetadataLookupDialog(
                    books = emptyList(),
                    initialBook = null,
                    existingSeries = null,
                    currentSeriesName = "Duna",
                    currentSeriesAuthor = "Frank Herbert",
                    lookupState = lookupState,
                    onSearch = { _, _, _ -> },
                    onCancelSearch = { cancelSearchCalls++ },
                    onConfirm = { _, _ -> },
                    onDismiss = { dismissCalls++ },
                )
            }
        }

        // Open candidate review step from search results.
        composeRule.onNodeWithText("Dune Messiah").performScrollTo().performClick()
        composeRule.onNodeWithText("Revisar informações").assertIsDisplayed()

        // First system back returns from LookupReviewStep to LookupSearchStep
        // without canceling or dismissing, keeping query inputs and results intact.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Revisar informações").assertDoesNotExist()
        composeRule.onNodeWithText("Duna").assertIsDisplayed()
        composeRule.onNodeWithText("Dune Messiah").performScrollTo().assertIsDisplayed()
        assertEquals(0, cancelSearchCalls)
        assertEquals(0, dismissCalls)

        // Second system back on LookupSearchStep cancels search and dismisses the dialog.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()

        assertEquals(1, cancelSearchCalls)
        assertEquals(1, dismissCalls)
    }
}
