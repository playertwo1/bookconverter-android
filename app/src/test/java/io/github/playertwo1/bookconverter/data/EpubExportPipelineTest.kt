package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.core.epub.ChunkTranslationInput
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.epub.ExportValidationReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EpubExportPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeTitleReplacesUnsafeCharsTrimsTruncatesAndFallsBack() {
        assertEquals("Dom_Casmurro", EpubExportPipeline.sanitizeTitle("Dom Casmurro"))
        assertEquals("A_Hora_da_Estrela__v1.2-final", EpubExportPipeline.sanitizeTitle("  A Hora da Estrela: v1.2-final!  "))
        assertEquals("livro", EpubExportPipeline.sanitizeTitle(null))
        assertEquals("livro", EpubExportPipeline.sanitizeTitle(""))
        assertEquals("livro", EpubExportPipeline.sanitizeTitle("   "))
        assertEquals("livro", EpubExportPipeline.sanitizeTitle("!!!***???"))
        assertEquals("livro", EpubExportPipeline.sanitizeTitle("___"))

        val longTitle = "A".repeat(80)
        assertEquals("A".repeat(50), EpubExportPipeline.sanitizeTitle(longTitle))
    }

    @Test
    fun epubFileNameFormatsMonolingualAndBilingualModes() {
        assertEquals("Dom_Casmurro-pt-BR.epub", EpubExportPipeline.epubFileName("Dom_Casmurro"))
        assertEquals(
            "Dom_Casmurro-pt-BR.epub",
            EpubExportPipeline.epubFileName("Dom_Casmurro", EpubExportMode.MONOLINGUAL),
        )
        assertEquals(
            "Dom_Casmurro-bilingual.epub",
            EpubExportPipeline.epubFileName("Dom_Casmurro", EpubExportMode.BILINGUAL),
        )
    }

    @Test
    fun toChunkInputsMapsAllFieldsAndPreservesOrder() {
        val chunks = listOf(
            TranslationChunk(
                id = 1L,
                jobId = 10L,
                chunkIndex = 0,
                spineIndex = 2,
                startBlockIndex = 0,
                endBlockIndex = 3,
                blockCount = 4,
                sourceText = "source-1",
                translatedText = "translated-1",
                updatedAt = 100L,
            ),
            TranslationChunk(
                id = 2L,
                jobId = 10L,
                chunkIndex = 1,
                spineIndex = 2,
                startBlockIndex = 4,
                endBlockIndex = 5,
                blockCount = 2,
                sourceText = "source-2",
                translatedText = null,
                updatedAt = 200L,
            ),
        )

        val expected = listOf(
            ChunkTranslationInput(
                spineIndex = 2,
                startBlockIndex = 0,
                endBlockIndex = 3,
                blockCount = 4,
                translatedText = "translated-1",
            ),
            ChunkTranslationInput(
                spineIndex = 2,
                startBlockIndex = 4,
                endBlockIndex = 5,
                blockCount = 2,
                translatedText = null,
            ),
        )

        assertEquals(expected, EpubExportPipeline.toChunkInputs(chunks))
        assertEquals(emptyList<ChunkTranslationInput>(), EpubExportPipeline.toChunkInputs(emptyList()))
    }

    @Test
    fun withTempExportCreatesDirRunsBlockAndDeletesTempFileOnSuccess() {
        val originalFile = tempFolder.newFile("original.epub")
        val exportsDir = File(tempFolder.root, "exports/review")
        val expectedReport = validReport()
        var stagedFileRef: File? = null
        var receivedMode: EpubExportMode? = null
        var receivedStyle: BilingualStyleConfig? = null
        var receivedChunkCount = -1
        val customStyle = BilingualStyleConfig(
            placement = BilingualPlacement.ABOVE,
            preset = BilingualStylePreset.ITALIC_SUBTLE,
            translatedColorHex = "#1D4ED8",
        )

        val result = EpubExportPipeline.withTempExport(
            originalFile = originalFile,
            exportsDir = exportsDir,
            tempFileName = "tmp_export_1.epub",
            chunks = listOf(sampleChunk()),
            mode = EpubExportMode.BILINGUAL,
            bilingualStyle = customStyle,
            exporter = { orig, out, inputs, mode, style ->
                assertEquals(originalFile, orig)
                receivedChunkCount = inputs.size
                receivedMode = mode
                receivedStyle = style
                out.writeText("epub-bytes")
                expectedReport
            },
        ) { tempFile, report ->
            stagedFileRef = tempFile
            assertTrue("Exports dir should exist", exportsDir.isDirectory)
            assertTrue("Temp file should exist inside block", tempFile.exists())
            assertEquals("epub-bytes", tempFile.readText())
            assertSame(expectedReport, report)
            "copied"
        }

        assertEquals("copied", result)
        assertEquals(1, receivedChunkCount)
        assertEquals(EpubExportMode.BILINGUAL, receivedMode)
        assertEquals(customStyle, receivedStyle)
        assertFalse("Temp file must be deleted after block returns", stagedFileRef!!.exists())
    }

    @Test
    fun withTempExportDeletesTempFileWhenBlockThrows() {
        val originalFile = tempFolder.newFile("original.epub")
        val exportsDir = File(tempFolder.root, "exports/drive_uploads")
        val expectedTempFile = File(exportsDir, "tmp_drive_1.epub")

        try {
            EpubExportPipeline.withTempExport(
                originalFile = originalFile,
                exportsDir = exportsDir,
                tempFileName = expectedTempFile.name,
                chunks = listOf(sampleChunk()),
                exporter = { _, out, _, _, _ ->
                    out.writeText("epub-bytes")
                    validReport()
                },
            ) { tempFile, _ ->
                assertTrue(tempFile.exists())
                throw IllegalStateException("upload failed")
            }
            fail("Expected block exception to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("upload failed", e.message)
        }

        assertFalse("Temp file must be deleted when block throws", expectedTempFile.exists())
    }

    @Test
    fun withTempExportInvokesInvalidCallbackThrowsValidationErrorAndDeletesTempFile() {
        val originalFile = tempFolder.newFile("original.epub")
        val exportsDir = File(tempFolder.root, "exports/review")
        val expectedTempFile = File(exportsDir, "tmp_invalid.epub")
        val invalid = invalidReport(listOf("spine divergente", "bloco ausente"))
        var callbackReport: ExportValidationReport? = null
        var blockInvoked = false

        try {
            EpubExportPipeline.withTempExport(
                originalFile = originalFile,
                exportsDir = exportsDir,
                tempFileName = expectedTempFile.name,
                chunks = listOf(sampleChunk()),
                onInvalidReport = { callbackReport = it },
                exporter = { _, out, _, _, _ ->
                    out.writeText("broken-epub")
                    invalid
                },
            ) { _, _ ->
                blockInvoked = true
            }
            fail("Expected validation failure to throw")
        } catch (e: IllegalStateException) {
            assertEquals(
                "EPUB não aprovado na validação: spine divergente; bloco ausente",
                e.message,
            )
        }

        assertFalse("Caller block must not run for invalid EPUB", blockInvoked)
        assertSame(invalid, callbackReport)
        assertFalse("Temp file must be deleted on invalid report", expectedTempFile.exists())
    }

    @Test
    fun withTempExportThrowsWhenOriginalFileIsMissing() {
        val missingFile = File(tempFolder.root, "missing.epub")
        val exportsDir = File(tempFolder.root, "exports/never_created")

        try {
            EpubExportPipeline.withTempExport(
                originalFile = missingFile,
                exportsDir = exportsDir,
                tempFileName = "tmp.epub",
                chunks = emptyList(),
                exporter = { _, _, _, _, _ -> fail("Exporter should not be called") as Nothing },
            ) { _, _ -> }
            fail("Expected missing original file error")
        } catch (e: IllegalStateException) {
            assertEquals("Arquivo original não encontrado: ${missingFile.path}", e.message)
        }

        assertFalse("Cache dir should not be created when original file is missing", exportsDir.exists())
    }

    @Test
    fun exportToFileKeepsValidFileAndDeletesInvalidFile() {
        val originalFile = tempFolder.newFile("original.epub")
        val exportsDir = File(tempFolder.root, "exports/review")

        val validOut = File(exportsDir, "Dom_Casmurro-pt-BR.epub")
        val valid = validReport()
        var forwardedStyle: BilingualStyleConfig? = null
        val customStyle = BilingualStyleConfig(
            placement = BilingualPlacement.ABOVE,
            preset = BilingualStylePreset.INDENTED_CARD,
            originalColorHex = "#1F2937",
            translatedColorHex = "#047857",
            customCss = "letter-spacing: 0.02em;",
        )
        val returnedValid = EpubExportPipeline.exportToFile(
            originalFile = originalFile,
            outputFile = validOut,
            chunks = listOf(sampleChunk()),
            mode = EpubExportMode.MONOLINGUAL,
            bilingualStyle = customStyle,
            exporter = { _, out, _, _, style ->
                forwardedStyle = style
                out.writeText("valid-epub")
                valid
            },
        )
        assertSame(valid, returnedValid)
        assertEquals(customStyle, forwardedStyle)
        assertTrue("Valid exported file must be kept for sharing", validOut.exists())

        val invalidOut = File(exportsDir, "Dom_Casmurro-bilingual.epub")
        val invalid = invalidReport(listOf("estrutura inválida"))
        val returnedInvalid = EpubExportPipeline.exportToFile(
            originalFile = originalFile,
            outputFile = invalidOut,
            chunks = listOf(sampleChunk()),
            mode = EpubExportMode.BILINGUAL,
            exporter = { _, out, _, _, _ ->
                out.writeText("invalid-epub")
                invalid
            },
        )
        assertSame(invalid, returnedInvalid)
        assertFalse("Invalid exported file must be deleted", invalidOut.exists())
    }

    @Test
    fun exportToFileThrowsWhenOriginalFileIsMissing() {
        val missingFile = File(tempFolder.root, "missing.epub")
        val outFile = File(tempFolder.root, "exports/review/out.epub")

        try {
            EpubExportPipeline.exportToFile(
                originalFile = missingFile,
                outputFile = outFile,
                chunks = emptyList(),
                exporter = { _, _, _, _, _ -> fail("Exporter should not be called") as Nothing },
            )
            fail("Expected missing original file error")
        } catch (e: IllegalStateException) {
            assertEquals("Arquivo original não encontrado: ${missingFile.path}", e.message)
        }

        assertFalse(outFile.exists())
    }

    private fun sampleChunk(): TranslationChunk = TranslationChunk(
        id = 1L,
        jobId = 1L,
        chunkIndex = 0,
        spineIndex = 0,
        startBlockIndex = 0,
        endBlockIndex = 0,
        blockCount = 1,
        sourceText = "Hello",
        translatedText = "Olá",
        updatedAt = 0L,
    )

    private fun validReport(): ExportValidationReport = ExportValidationReport(
        valid = true,
        spineCountOriginal = 1,
        spineCountExported = 1,
        totalBlocks = 1,
        translatedBlocks = 1,
        untranslatedBlocks = 0,
        issues = emptyList(),
    )

    private fun invalidReport(issues: List<String>): ExportValidationReport = ExportValidationReport(
        valid = false,
        spineCountOriginal = 1,
        spineCountExported = 0,
        totalBlocks = 1,
        translatedBlocks = 0,
        untranslatedBlocks = 1,
        issues = issues,
    )
}
