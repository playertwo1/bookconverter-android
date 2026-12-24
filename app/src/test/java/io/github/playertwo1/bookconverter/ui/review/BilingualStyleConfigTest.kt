package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.data.BilingualStylePreferencesCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BilingualStyleConfigTest {

    @Test
    fun preferencesCodecRoundTripsAndResetsCleanly() {
        val store = mutableMapOf<String, String>()
        val custom = BilingualStyleConfig(
            placement = BilingualPlacement.ABOVE,
            preset = BilingualStylePreset.ITALIC_SUBTLE,
            originalColorHex = "#1f2937",
            translatedColorHex = "#1d4ed8",
            customCss = "letter-spacing: 0.02em;",
        )

        BilingualStylePreferencesCodec.write(
            config = custom,
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )

        val restored = BilingualStylePreferencesCodec.read { k -> store[k] }
        assertEquals(BilingualPlacement.ABOVE, restored.placement)
        assertEquals(BilingualStylePreset.ITALIC_SUBTLE, restored.preset)
        assertEquals("#1F2937", restored.originalColorHex)
        assertEquals("#1D4ED8", restored.translatedColorHex)
        assertEquals("letter-spacing: 0.02em;", restored.customCss)

        // Reset removes optional fields and restores default values.
        BilingualStylePreferencesCodec.write(
            config = BilingualStyleConfig(),
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )
        assertFalse(store.containsKey(BilingualStylePreferencesCodec.KEY_ORIGINAL_COLOR))
        assertFalse(store.containsKey(BilingualStylePreferencesCodec.KEY_TRANSLATED_COLOR))
        assertFalse(store.containsKey(BilingualStylePreferencesCodec.KEY_CUSTOM_CSS))
        assertEquals(BilingualStyleConfig(), BilingualStylePreferencesCodec.read { k -> store[k] })
    }

    @Test
    fun preferencesCodecFallsBackGracefullyOnCorruptValues() {
        val corrupt = mapOf(
            BilingualStylePreferencesCodec.KEY_PLACEMENT to "UNKNOWN_PLACEMENT",
            BilingualStylePreferencesCodec.KEY_PRESET to "UNKNOWN_PRESET",
            BilingualStylePreferencesCodec.KEY_ORIGINAL_COLOR to "not-a-color",
            BilingualStylePreferencesCodec.KEY_TRANSLATED_COLOR to "javascript:alert(1)",
        )
        val restored = BilingualStylePreferencesCodec.read { k -> corrupt[k] }
        assertEquals(BilingualStyleConfig(), restored)
    }

    @Test
    fun actionRunnerUpdatesBilingualStyleIndependently() {
        val runner = ReviewExportActionRunner()
        assertEquals(BilingualStyleConfig(), runner.state.value.bilingualStyle)

        val updated = BilingualStyleConfig(
            placement = BilingualPlacement.ABOVE,
            preset = BilingualStylePreset.INDENTED_CARD,
            translatedColorHex = "#047857",
        )
        runner.setBilingualStyle(updated)
        assertEquals(updated, runner.state.value.bilingualStyle)
    }

    @Test
    fun previewHelpersParseSafeCssCuesAndHexColors() {
        val cues = parseCustomCssPreviewCues("font-style: italic; font-weight: bold; opacity: 0.7; color: #1d4ed8; </style>")
        assertEquals("#1D4ED8", cues.colorHex)
        assertEquals(true, cues.italic)
        assertEquals(true, cues.bold)
        assertEquals(0.7f, cues.opacity!!, 0.001f)

        assertNotNull(parseHexColorOrNull("#1D4ED8"))
        assertNotNull(parseHexColorOrNull("#abc"))
        assertNull(parseHexColorOrNull("red"))
        assertNull(parseHexColorOrNull(null))
        assertTrue(BilingualStylePreset.entries.all { it.displayLabel().isNotBlank() })
    }
}
