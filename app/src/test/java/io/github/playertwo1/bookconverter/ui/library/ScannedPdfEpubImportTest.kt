package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.data.ReviewedPdfPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class ScannedPdfEpubImportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun packageReviewedPagesAsEpubProducesVerifiedEpubWithIncompleteMarkers() {
        val output = File(tmp.root, "scanned.epub")
        val pages = listOf(
            ReviewedPdfPage(stableId = "p2", sourcePage = 2, text = "", unreadableMarker = "Página ilegível"),
            ReviewedPdfPage(stableId = "p1", sourcePage = 1, text = "Primeiro parágrafo.\n\nSegundo parágrafo."),
            ReviewedPdfPage(stableId = "p3", sourcePage = 3, text = "", unreadableMarker = null),
        )

        packageReviewedPagesAsEpub(
            pages = pages,
            title = "Livro Escaneado",
            output = output,
            language = "pt-BR",
        )

        assertTrue(output.isFile)
        Epub.open(output).use { epub ->
            assertEquals("Livro Escaneado", epub.title)
            assertEquals(3, epub.spine.size)
            val verification = epub.verify()
            assertTrue("Expected extracted blocks", verification.blocks >= 3)
        }
    }

    @Test
    fun performScannedPdfEpubLibraryImportOpensBookAndCleansTempDir() = runBlocking {
        val exportsDir = tmp.newFolder("exports")
        val uiState = MutableStateFlow(ScannedPdfUiState(step = ScannedPdfStep.EXPORTED, isBusy = true, title = "Duna"))
        val activeDirs = ConcurrentHashMap.newKeySet<String>()
        val generation = AtomicLong(1L)
        var importedId: Long? = null
        var capturedTempFile: File? = null

        performScannedPdfEpubLibraryImport(
            context = ScannedPdfExportContext(
                generation = 1L,
                activeGeneration = generation,
                uiState = uiState,
                exportsDir = exportsDir,
                activeExportDirs = activeDirs,
            ),
            safeFileName = "Duna",
            flushPendingSave = {},
            packageEpub = { tempFile ->
                capturedTempFile = tempFile
                packageReviewedPagesAsEpub(
                    pages = listOf(ReviewedPdfPage("p1", 1, "Texto da página 1.")),
                    title = "Duna",
                    output = tempFile,
                )
            },
            importIntoLibrary = { tempFile, fileName ->
                assertTrue(tempFile.isFile)
                assertEquals("Duna.epub", fileName)
                42L
            },
            onImported = { id -> importedId = id },
            ioDispatcher = Dispatchers.Unconfined,
        )

        assertEquals(42L, importedId)
        assertFalse(uiState.value.isBusy)
        assertNull(uiState.value.errorMessage)
        assertNotNull(capturedTempFile)
        assertFalse("Temp EPUB must be cleaned up after import", capturedTempFile!!.exists())
        assertTrue("Isolated cache folder must be cleaned up", exportsDir.listFiles().orEmpty().isEmpty())
        assertTrue(activeDirs.isEmpty())
    }

    @Test
    fun performScannedPdfEpubLibraryImportPreservesSessionAndCleansTempDirOnFailure() = runBlocking {
        val exportsDir = tmp.newFolder("exports-fail")
        val uiState = MutableStateFlow(ScannedPdfUiState(step = ScannedPdfStep.REVIEW, isBusy = true, title = "Duna"))
        val activeDirs = ConcurrentHashMap.newKeySet<String>()
        val generation = AtomicLong(1L)
        var importedCalled = false

        performScannedPdfEpubLibraryImport(
            context = ScannedPdfExportContext(
                generation = 1L,
                activeGeneration = generation,
                uiState = uiState,
                exportsDir = exportsDir,
                activeExportDirs = activeDirs,
            ),
            safeFileName = "Duna",
            flushPendingSave = {},
            packageEpub = { tempFile ->
                tempFile.writeText("partial")
                throw IOException("Falha simulada ao empacotar")
            },
            importIntoLibrary = { _, _ -> 99L },
            onImported = { importedCalled = true },
            ioDispatcher = Dispatchers.Unconfined,
        )

        assertFalse(importedCalled)
        assertEquals(ScannedPdfStep.REVIEW, uiState.value.step)
        assertFalse(uiState.value.isBusy)
        assertEquals("Falha simulada ao empacotar", uiState.value.errorMessage)
        assertTrue("Isolated cache folder must be cleaned up on failure", exportsDir.listFiles().orEmpty().isEmpty())
        assertTrue(activeDirs.isEmpty())
    }
}
