package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.data.BilingualStylePreferencesCodec
import io.github.playertwo1.bookconverter.ui.theme.DarkBookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.LightBookconverterColors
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
            BilingualStylePreferencesCodec.KEY_COLUMN_GAP_PERCENT to "not-an-int",
        )
        val restored = BilingualStylePreferencesCodec.read { k -> corrupt[k] }
        assertEquals(BilingualStyleConfig(), restored)
    }

    @Test
    fun preferencesCodecRoundTripsSideBySidePlacementAndColumnGapWithClamping() {
        val store = mutableMapOf<String, String>()
        val rightConfig = BilingualStyleConfig(
            placement = BilingualPlacement.RIGHT,
            preset = BilingualStylePreset.MINIMAL,
            columnGapPercent = 8,
        )
        BilingualStylePreferencesCodec.write(
            config = rightConfig,
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )
        assertEquals("8", store[BilingualStylePreferencesCodec.KEY_COLUMN_GAP_PERCENT])
        val restoredRight = BilingualStylePreferencesCodec.read { k -> store[k] }
        assertEquals(BilingualPlacement.RIGHT, restoredRight.placement)
        assertEquals(8, restoredRight.columnGapPercent)

        // Out-of-range values are clamped on both write and read.
        val leftOutOfRange = BilingualStyleConfig(
            placement = BilingualPlacement.LEFT,
            columnGapPercent = 99,
        )
        BilingualStylePreferencesCodec.write(
            config = leftOutOfRange,
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )
        assertEquals(
            BilingualStyleConfig.MAX_COLUMN_GAP_PERCENT.toString(),
            store[BilingualStylePreferencesCodec.KEY_COLUMN_GAP_PERCENT],
        )
        assertEquals(
            BilingualStyleConfig.MAX_COLUMN_GAP_PERCENT,
            BilingualStylePreferencesCodec.read { k -> store[k] }.columnGapPercent,
        )

        store[BilingualStylePreferencesCodec.KEY_COLUMN_GAP_PERCENT] = "-5"
        assertEquals(
            BilingualStyleConfig.MIN_COLUMN_GAP_PERCENT,
            BilingualStylePreferencesCodec.read { k -> store[k] }.columnGapPercent,
        )

        // Reset removes optional column gap key when returning to default.
        BilingualStylePreferencesCodec.write(
            config = BilingualStyleConfig(),
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )
        assertFalse(store.containsKey(BilingualStylePreferencesCodec.KEY_COLUMN_GAP_PERCENT))
        assertEquals(BilingualStyleConfig(), BilingualStylePreferencesCodec.read { k -> store[k] })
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

    @Test
    fun allColorSwatchesMeetWcagAaContrastOnLightPreviewSurfaceAtMinimumAlpha() {
        val minPresetAlpha = 0.82f
        val wcagAaFloor = 4.5

        val greenSwatch = TRANSLATED_COLOR_SWATCHES.first { it.label == "Verde" }
        assertEquals("#065F46", greenSwatch.hex)

        val allSwatches = TRANSLATED_COLOR_SWATCHES + ORIGINAL_COLOR_SWATCHES
        allSwatches.forEach { swatch ->
            val color = parseHexColorOrNull(swatch.hex) ?: LightBookconverterColors.textPrimary
            val dimmedRatio = wcagContrastRatio(
                foreground = color,
                background = LightBookconverterColors.surface,
                foregroundAlpha = minPresetAlpha,
            )
            assertTrue(
                "Expected swatch '${swatch.label}' (${swatch.hex ?: "default"}) to have >= $wcagAaFloor:1 contrast at $minPresetAlpha alpha on #FFFFFF, got $dimmedRatio",
                dimmedRatio >= wcagAaFloor,
            )
            val opaqueRatio = wcagContrastRatio(
                foreground = color,
                background = LightBookconverterColors.surface,
                foregroundAlpha = 1f,
            )
            assertTrue(
                "Expected swatch '${swatch.label}' (${swatch.hex ?: "default"}) to have >= $wcagAaFloor:1 opaque contrast on #FFFFFF, got $opaqueRatio",
                opaqueRatio >= wcagAaFloor,
            )
        }

        BilingualStylePreset.entries.forEach { preset ->
            TRANSLATED_COLOR_SWATCHES.forEach { transSwatch ->
                val palette = resolveBilingualPreviewPalette(
                    BilingualStyleConfig(
                        preset = preset,
                        translatedColorHex = transSwatch.hex,
                    ),
                )
                assertEquals(LightBookconverterColors.surface, palette.surface)
                assertEquals(LightBookconverterColors.stroke, palette.stroke)
                assertTrue(
                    wcagContrastRatio(palette.origColor, palette.surface) >= wcagAaFloor,
                )
                assertTrue(
                    wcagContrastRatio(palette.transColor, palette.surface, palette.transAlpha) >= wcagAaFloor,
                )
            }
        }
    }

    @Test
    fun previewPaletteFallsBackToDarkSurfaceForLightCustomCssColor() {
        val lightCssPalette = resolveBilingualPreviewPalette(
            BilingualStyleConfig(customCss = "color: #FFFFFF;"),
        )
        assertEquals(DarkBookconverterColors.surface, lightCssPalette.surface)
        assertEquals(DarkBookconverterColors.stroke, lightCssPalette.stroke)
        assertEquals(DarkBookconverterColors.textPrimary, lightCssPalette.origColor)
        assertTrue(
            wcagContrastRatio(
                foreground = lightCssPalette.transColor,
                background = lightCssPalette.surface,
                foregroundAlpha = lightCssPalette.transAlpha,
            ) >= 4.5,
        )

        val darkCssPalette = resolveBilingualPreviewPalette(
            BilingualStyleConfig(customCss = "color: #1D4ED8;"),
        )
        assertEquals(LightBookconverterColors.surface, darkCssPalette.surface)
        assertEquals(LightBookconverterColors.stroke, darkCssPalette.stroke)
    }

    @Test
    fun summaryLabelDescribesPresetPlacementAndCustomizations() {
        val defaultSummary = BilingualStyleConfig().summaryLabel()
        assertEquals("Clássico · Abaixo do original", defaultSummary)

        val customSummary = BilingualStyleConfig(
            placement = BilingualPlacement.ABOVE,
            preset = BilingualStylePreset.ITALIC_SUBTLE,
            translatedColorHex = "#1D4ED8",
            customCss = "letter-spacing: 0.02em;",
        ).summaryLabel()
        assertEquals("Itálico · Acima do original · Cores personalizadas · CSS ativo", customSummary)

        val rightSummary = BilingualStyleConfig(
            placement = BilingualPlacement.RIGHT,
            preset = BilingualStylePreset.CLASSIC_BORDER,
            columnGapPercent = 6,
        ).summaryLabel()
        assertEquals("Clássico · À direita do original · Espaço 6%", rightSummary)

        val leftSummary = BilingualStyleConfig(
            placement = BilingualPlacement.LEFT,
            preset = BilingualStylePreset.MINIMAL,
        ).summaryLabel()
        assertEquals("Minimal · À esquerda do original · Espaço 4%", leftSummary)
        assertTrue(BilingualPlacement.entries.all { it.displayLabel().isNotBlank() })
    }

    @Test
    fun bilingualStylePanelCopyDoesNotExposeInternalCssClassName() {
        val candidates = listOf(
            java.io.File("src/main/java/io/github/playertwo1/bookconverter/ui/review/BilingualStylePanel.kt"),
            java.io.File("app/src/main/java/io/github/playertwo1/bookconverter/ui/review/BilingualStylePanel.kt"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("BilingualStylePanel.kt not found")
        val source = file.readText()
        assertFalse(
            "User-facing copy must not expose internal CSS class .bc-bilingual-trans",
            source.contains(".bc-bilingual-trans"),
        )
    }

    @Test
    fun bilingualStyleConfigSaverRoundTripsAndClampsColumnGap() {
        val scope = androidx.compose.runtime.saveable.SaverScope { true }
        val custom = BilingualStyleConfig(
            placement = BilingualPlacement.RIGHT,
            preset = BilingualStylePreset.INDENTED_CARD,
            originalColorHex = "#1F2937",
            translatedColorHex = "#1D4ED8",
            customCss = "font-style: italic;",
            columnGapPercent = 99,
        )
        val saved = with(BilingualStyleConfigSaver) { scope.save(custom) }
        assertNotNull(saved)
        val restored = BilingualStyleConfigSaver.restore(saved!!)
        assertEquals(
            custom.copy(columnGapPercent = BilingualStyleConfig.MAX_COLUMN_GAP_PERCENT),
            restored,
        )
    }

    @Test
    fun bilingualExportRowOrderingAndDialogContractsHold() {
        fun resolve(path: String): String {
            val file = listOf(java.io.File("src/main/java/$path"), java.io.File("app/src/main/java/$path"))
                .firstOrNull { it.isFile }
                ?: error("$path not found")
            return file.readText()
        }

        val screenSrc = resolve("io/github/playertwo1/bookconverter/ui/review/ReviewExportScreen.kt")
        val summaryIdx = screenSrc.indexOf("BilingualStyleSummaryRow(")
        val saveBtnIdx = screenSrc.indexOf("testTag(\"export_save_epub_button\")")
        assertTrue("BilingualStyleSummaryRow must render before export_save_epub_button", summaryIdx in 0 until saveBtnIdx)

        val panelSrc = resolve("io/github/playertwo1/bookconverter/ui/review/BilingualStylePanel.kt")
        val dialogSection = panelSrc.substringAfter("internal fun BilingualStyleDialog(")
            .substringBefore("private fun BilingualStylePreviewHeader(")
        assertTrue("BilingualStyleDialog must expose Aplicar button", dialogSection.contains("Text(\"Aplicar\""))
        assertFalse("BilingualStyleDialog must keep Cancelar dismiss button", dialogSection.contains("dismissButton = null"))
        assertTrue("BilingualStyleDialog must pin BilingualStylePreviewHeader", dialogSection.contains("pinnedHeader = {"))

        val vmSrc = resolve("io/github/playertwo1/bookconverter/ui/review/ReviewExportViewModel.kt")
        assertTrue(
            "ReviewExportViewModel must expose applyBilingualStyle(config: BilingualStyleConfig)",
            vmSrc.contains("fun applyBilingualStyle(config: BilingualStyleConfig)"),
        )
    }
}
