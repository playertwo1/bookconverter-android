package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdaptiveFormDialogTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun adaptiveFormDialog_scrollsToBottomFieldAndErrorInShortViewportWithPinnedActions() {
        var name by mutableStateOf("")
        var author by mutableStateOf("")
        var summary by mutableStateOf("")
        var styleNotes by mutableStateOf("")
        lateinit var scrollState: ScrollState

        composeRule.setContent {
            scrollState = rememberScrollState()
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                AdaptiveFormDialog(
                    title = "Nova série",
                    onDismissRequest = {},
                    modifier = Modifier.heightIn(max = 280.dp),
                    scrollState = scrollState,
                    confirmButton = {
                        PrimaryButton(onClick = {}) {
                            Text("Criar")
                        }
                    },
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Nome da série") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = author,
                        onValueChange = { author = it },
                        label = { Text("Autor (opcional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = summary,
                        onValueChange = { summary = it },
                        label = { Text("Resumo breve da série (opcional)") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = styleNotes,
                        onValueChange = { styleNotes = it },
                        label = { Text("Notas de estilo (opcional)") },
                        minLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("style_notes_field"),
                    )
                    Text(
                        text = "O nome da série é obrigatório.",
                        color = BookconverterTheme.colors.danger,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .testTag("validation_error"),
                    )
                }
            }
        }

        composeRule.waitForIdle()

        // Title and action buttons stay pinned outside the scroll container and meet 48dp height.
        composeRule.onNodeWithText("Nova série").assertIsDisplayed()
        composeRule.onNodeWithText("Criar")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(AdaptiveControlsDefaults.MinTouchTargetHeight)
        composeRule.onNodeWithText("Cancelar")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(AdaptiveControlsDefaults.MinTouchTargetHeight)

        // Short viewport makes the inner form scrollable.
        assertTrue("Expected form content to be scrollable in short viewport", scrollState.maxValue > 0)

        // Scrolling reveals the bottom field and validation error without losing header/footer.
        composeRule.onNodeWithTag("style_notes_field").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("validation_error").performScrollTo().assertIsDisplayed()
        assertTrue("Expected scroll position to advance", scrollState.value > 0)

        composeRule.onNodeWithText("Nova série").assertIsDisplayed()
        composeRule.onNodeWithText("Criar").assertIsDisplayed()
        composeRule.onNodeWithText("Cancelar").assertIsDisplayed()
    }
}
