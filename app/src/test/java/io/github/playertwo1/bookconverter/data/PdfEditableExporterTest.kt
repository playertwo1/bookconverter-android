package io.github.playertwo1.bookconverter.data

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PdfEditableExporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun samplePages() = listOf(
        ReviewedPdfPage(stableId = "p1", sourcePage = 1, text = "Primeiro parágrafo"),
        ReviewedPdfPage(stableId = "p2", sourcePage = 2, text = "Segundo parágrafo", unreadableMarker = "[borrado]"),
    )

    @Test
    fun capabilityCheckRequiresApi35AndSExtension13() {
        assertFalse(
            PdfEditableExporter.isTextLayerVerificationSupported(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                sExtensionVersionProvider = { 13 },
            ),
        )
        assertFalse(
            PdfEditableExporter.isTextLayerVerificationSupported(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                sExtensionVersionProvider = { 12 },
            ),
        )
        assertTrue(
            PdfEditableExporter.isTextLayerVerificationSupported(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                sExtensionVersionProvider = { 13 },
            ),
        )
        assertTrue(
            PdfEditableExporter.isTextLayerVerificationSupported(
                sdkInt = 36,
                sExtensionVersionProvider = { 15 },
            ),
        )
    }

    @Test
    fun writeOnApi34RunsStructuralValidationAndReturnsUnverifiedReport() {
        val output = File(tmp.root, "livro_api34.pdf")
        var structuralCalled = false
        var textLayerVerifierCalled = false

        val report = PdfEditableExporter.writeInternal(
            sourcePageCount = 2,
            pages = samplePages(),
            title = "Livro Teste",
            output = output,
            textLayerVerificationSupported = false,
            pdfWriter = { text, out, _ ->
                out.write("%PDF-1.4\n$text".toByteArray(Charsets.UTF_8))
            },
            textLayerVerifier = { _, _ -> textLayerVerifierCalled = true },
            structuralValidator = { file ->
                PdfEditableExporter.validatePdfHeaderAndNonEmpty(file)
                structuralCalled = true
            },
        )

        assertTrue(output.exists())
        assertTrue(structuralCalled)
        assertFalse(textLayerVerifierCalled)
        assertEquals(2, report.pages)
        assertFalse(report.extractedTextVerified)
        assertTrue(report.textBytes > 0L)
    }

    @Test
    fun writeOnApi35RunsTextLayerVerificationAndReturnsVerifiedReport() {
        val output = File(tmp.root, "livro_api35.pdf")
        var structuralCalled = false
        var verifiedTexts: List<String> = emptyList()

        val report = PdfEditableExporter.writeInternal(
            sourcePageCount = 2,
            pages = samplePages(),
            title = "Livro Teste",
            output = output,
            textLayerVerificationSupported = true,
            pdfWriter = { text, out, _ ->
                out.write("%PDF-1.4\n$text".toByteArray(Charsets.UTF_8))
            },
            textLayerVerifier = { _, expected -> verifiedTexts = expected },
            structuralValidator = { structuralCalled = true },
        )

        assertTrue(output.exists())
        assertFalse(structuralCalled)
        assertEquals(listOf("Primeiro parágrafo", "Segundo parágrafo", "[borrado]"), verifiedTexts)
        assertEquals(2, report.pages)
        assertTrue(report.extractedTextVerified)
    }

    @Test
    fun writeOnApi34DeletesStagedFileWhenHeaderValidationFails() {
        val outDir = tmp.newFolder("bad-header")
        val output = File(outDir, "invalido.pdf")

        var caught: IOException? = null
        try {
            PdfEditableExporter.writeInternal(
                sourcePageCount = 2,
                pages = samplePages(),
                title = "Livro Teste",
                output = output,
                textLayerVerificationSupported = false,
                pdfWriter = { _, out, _ -> out.write("NOT_A_PDF".toByteArray(Charsets.UTF_8)) },
                structuralValidator = PdfEditableExporter::validatePdfHeaderAndNonEmpty,
            )
        } catch (e: IOException) {
            caught = e
        }

        assertTrue("Expected IOException for invalid PDF header", caught != null)
        assertFalse(output.exists())
        assertTrue("Staged temp file must be cleaned up", outDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun validatePdfHeaderAndNonEmptyRejectsEmptyFile() {
        val emptyFile = tmp.newFile("empty.pdf")
        var caught: IOException? = null
        try {
            PdfEditableExporter.validatePdfHeaderAndNonEmpty(emptyFile)
        } catch (e: IOException) {
            caught = e
        }
        assertTrue(caught != null)
    }
}
