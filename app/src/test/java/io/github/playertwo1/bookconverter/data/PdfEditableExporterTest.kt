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

    @Test
    fun verifyExtractedTextContainsAllHandlesSequentialDuplicateNfkcAndOutOfOrderText() {
        val extracted = buildString {
            append("Página 1\n")
            append("Capítulo  ﬁnal   com   espaços\n\n")
            append("Página 2\n")
            append("Trecho repetido\n\n")
            append("Página 3\n")
            append("Trecho repetido\n")
            append("[borrado]")
        }

        // Sequential + NFKC ligature + duplicate pages + whitespace-only expected skipped
        PdfEditableExporter.verifyExtractedTextContainsAll(
            extracted = extracted,
            expectedTexts = listOf(
                "Capítulo final com espaços",
                "   ",
                "Trecho repetido",
                "Trecho repetido",
                "[borrado]",
            ),
        )

        // Out-of-order fallback preserves exact contains equivalence
        PdfEditableExporter.verifyExtractedTextContainsAll(
            extracted = extracted,
            expectedTexts = listOf(
                "[borrado]",
                "Capítulo final com espaços",
            ),
        )
    }

    @Test
    fun verifyExtractedTextContainsAllThrowsOnMissingOrBlankText() {
        var missingError: IOException? = null
        try {
            PdfEditableExporter.verifyExtractedTextContainsAll(
                extracted = "Página 1\nConteúdo parcial",
                expectedTexts = listOf("Conteúdo parcial", "Trecho ausente"),
            )
        } catch (e: IOException) {
            missingError = e
        }
        assertTrue(
            "Expected missing text IOException",
            missingError?.message.orEmpty().contains("não contém toda a transcrição revisada"),
        )

        var blankError: IOException? = null
        try {
            PdfEditableExporter.verifyExtractedTextContainsAll(
                extracted = "   \n\t  ",
                expectedTexts = listOf("   "),
            )
        } catch (e: IOException) {
            blankError = e
        }
        assertTrue(
            "Expected blank text IOException",
            blankError?.message.orEmpty().contains("texto visível e extraível"),
        )
    }

    @Test
    fun verifyExtractedTextContainsAllScalesLinearlyOn500Page4MiBDocument() {
        val pageCount = PdfEditableExporter.MAX_PAGES
        val filler = "Palavra de exemplo para simular texto revisado em português. ".repeat(120)
        val expectedTexts = ArrayList<String>(pageCount * 2)
        val extracted = buildString(4 * 1024 * 1024) {
            for (page in 1..pageCount) {
                val pageBody = "Página $page início $filler fim-$page"
                val marker = "nota-$page"
                expectedTexts += pageBody
                expectedTexts += marker
                append("Página ").append(page).append('\n')
                append(pageBody).append('\n')
                append('[').append(marker).append("]\n\n")
            }
        }

        val startNanos = System.nanoTime()
        PdfEditableExporter.verifyExtractedTextContainsAll(extracted, expectedTexts)
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L

        assertTrue(
            "Expected linear 500-page verification to finish well under 5000ms, took ${elapsedMillis}ms",
            elapsedMillis < 5_000L,
        )
    }

    @Test
    fun writeDeletesStagedFileAndSkipsPostWriteValidationWhenWriterAbortsEarlyAtPageLimit() {
        val outDir = tmp.newFolder("early-limit-abort")
        val output = File(outDir, "oversized.pdf")
        var structuralCalled = false
        var textLayerVerifierCalled = false
        var caught: IOException? = null

        try {
            PdfEditableExporter.writeInternal(
                sourcePageCount = 2,
                pages = samplePages(),
                title = "Livro Grande",
                output = output,
                textLayerVerificationSupported = false,
                pdfWriter = { _, _, _ ->
                    throw IOException("PDF ultrapassa o limite de ${PdfEditableExporter.MAX_PAGES} páginas")
                },
                textLayerVerifier = { _, _ -> textLayerVerifierCalled = true },
                structuralValidator = { structuralCalled = true },
            )
        } catch (e: IOException) {
            caught = e
        }

        assertTrue("Expected IOException from early page-limit abort", caught != null)
        assertFalse(structuralCalled)
        assertFalse(textLayerVerifierCalled)
        assertFalse(output.exists())
        assertTrue("Staged temp file must be deleted on early abort", outDir.listFiles().orEmpty().isEmpty())
    }
}
