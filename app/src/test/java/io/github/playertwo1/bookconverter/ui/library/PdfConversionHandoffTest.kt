package io.github.playertwo1.bookconverter.ui.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfConversionHandoffTest {

    private val forbiddenTerms = listOf(
        "bridge privada",
        "bridge multimodal",
        "Codex",
        "Claude Code",
        "Antigravity",
    )

    private fun resolveLibraryUiDir(): File {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/ui/library"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/ui/library"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("ui/library directory not found from ${File(".").absolutePath}")
    }

    @Test
    fun scannedPdfUnavailableMessageUsesPlainPortugueseWithoutInternalJargon() {
        assertTrue(
            "Message should guide users to the scanned PDF flow",
            SCANNED_PDF_UNAVAILABLE_MESSAGE.contains("PDF escaneado", ignoreCase = true),
        )
        forbiddenTerms.forEach { term ->
            assertFalse(
                "SCANNED_PDF_UNAVAILABLE_MESSAGE must not mention '$term'",
                SCANNED_PDF_UNAVAILABLE_MESSAGE.contains(term, ignoreCase = true),
            )
        }
    }

    @Test
    fun pdfConversionSourcesContainNoBridgeJargonOrHardcodedAndroid14() {
        val uiLibraryDir = resolveLibraryUiDir()
        val screenSrc = File(uiLibraryDir, "PdfConversionScreen.kt").readText()
        val viewModelSrc = File(uiLibraryDir, "PdfConversionViewModel.kt").readText()

        listOf("PdfConversionScreen.kt" to screenSrc, "PdfConversionViewModel.kt" to viewModelSrc).forEach { (name, src) ->
            forbiddenTerms.forEach { term ->
                assertFalse(
                    "$name must not contain internal jargon '$term'",
                    src.contains(term, ignoreCase = true),
                )
            }
        }

        assertFalse(
            "PdfConversionScreen.kt must not hardcode 'Android 14 / API 34'",
            screenSrc.contains("Android 14 / API 34"),
        )
        assertTrue(
            "PdfConversionScreen.kt must offer the scanned PDF handoff button label",
            screenSrc.contains("Continuar no fluxo de PDF escaneado"),
        )
    }

    @Test
    fun formatUnsupportedApiMessageUsesDynamicReleaseAndSdkInt() {
        val api34 = formatUnsupportedApiMessage(release = "14", sdkInt = 34)
        assertTrue(api34.contains("(Android 14 / API 34)"))
        assertTrue(api34.contains("Android 15 (API 35)"))

        val api33 = formatUnsupportedApiMessage(release = "13", sdkInt = 33)
        assertTrue(api33.contains("(Android 13 / API 33)"))

        val blankRelease = formatUnsupportedApiMessage(release = " ", sdkInt = 34)
        assertTrue(blankRelease.contains("(API 34)"))
        assertFalse(blankRelease.contains("Android  /"))
    }

    @Test
    fun uiStateDefaultsSourceUriToNull() {
        val state = PdfConversionUiState()
        assertNull(state.sourceUri)
    }
}
