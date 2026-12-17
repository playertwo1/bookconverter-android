package io.github.playertwo1.bookconverter.ui.quicktranslate

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickTranslateClipboardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeClipboard(
        override val nativeClipboard: NativeClipboard,
        var currentEntry: ClipEntry? = null,
    ) : Clipboard {
        override suspend fun getClipEntry(): ClipEntry? = currentEntry

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            currentEntry = clipEntry
        }
    }

    private fun createAppAndClipboard(initialEntry: ClipEntry? = null): Pair<Application, FakeClipboard> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nativeClipboard = app.getSystemService(ClipboardManager::class.java)
            ?: error("ClipboardManager unavailable")
        return app to FakeClipboard(nativeClipboard = nativeClipboard, currentEntry = initialEntry)
    }

    @Test
    fun paste_withPlainText_setsSourceText() {
        val (app, fakeClipboard) = createAppAndClipboard(
            initialEntry = ClipEntry(ClipData.newPlainText("plain text", "Call me Ishmael.")),
        )
        val viewModel = QuickTranslateViewModel(app)

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    QuickTranslateScreen(onBack = {}, viewModel = viewModel)
                }
            }
        }

        composeRule.onNodeWithText("Colar").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("Call me Ishmael.", viewModel.state.value.sourceText)
    }

    @Test
    fun paste_withEmptyBlankOrNonTextClip_keepsExistingSourceText() {
        val (app, fakeClipboard) = createAppAndClipboard(initialEntry = null)
        val viewModel = QuickTranslateViewModel(app).apply {
            setSourceText("Existing source text")
        }

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    QuickTranslateScreen(onBack = {}, viewModel = viewModel)
                }
            }
        }

        // Null clip entry
        composeRule.onNodeWithText("Colar").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Existing source text", viewModel.state.value.sourceText)

        // Blank-only text clip
        fakeClipboard.currentEntry = ClipEntry(ClipData.newPlainText("plain text", "   \n\t  "))
        composeRule.onNodeWithText("Colar").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Existing source text", viewModel.state.value.sourceText)

        // Non-text clip (item.text is null)
        fakeClipboard.currentEntry = ClipEntry(
            ClipData.newRawUri("uri", Uri.parse("content://example/item/1")),
        )
        composeRule.onNodeWithText("Colar").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Existing source text", viewModel.state.value.sourceText)
    }

    @Test
    fun copy_withTranslatedText_writesPlainTextToClipboard() {
        val (app, fakeClipboard) = createAppAndClipboard(initialEntry = null)
        val viewModel = QuickTranslateViewModel(app).apply {
            setTranslatedText("Chame-me de Ismael.")
        }

        composeRule.setContent {
            BookconverterTheme(themeMode = AppThemeMode.AMOLED) {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    QuickTranslateScreen(onBack = {}, viewModel = viewModel)
                }
            }
        }

        composeRule.onNodeWithText("Copiar").performScrollTo().performClick()
        composeRule.waitForIdle()

        val copied = fakeClipboard.currentEntry?.clipData
        assertNotNull(copied)
        assertEquals(1, copied!!.itemCount)
        assertEquals("Chame-me de Ismael.", copied.getItemAt(0)?.text?.toString())
    }
}
