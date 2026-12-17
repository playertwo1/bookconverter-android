package io.github.playertwo1.bookconverter.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExportCacheDirsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun allWorkflowSubdirectoriesAreDistinctChildrenOfCacheExports() {
        val cacheDir = tempFolder.newFolder("cache")
        val exportsRoot = File(cacheDir, "exports")

        val scannedPdf = ExportCacheDirs.scannedPdf(cacheDir)
        val pdfConversion = ExportCacheDirs.pdfConversion(cacheDir)
        val review = ExportCacheDirs.review(cacheDir)
        val quickTranslate = ExportCacheDirs.quickTranslate(cacheDir)
        val driveUploads = ExportCacheDirs.driveUploads(cacheDir)

        assertEquals(exportsRoot, ExportCacheDirs.root(cacheDir))
        assertEquals(File(exportsRoot, "scanned_pdf"), scannedPdf)
        assertEquals(File(exportsRoot, "pdf_conversion"), pdfConversion)
        assertEquals(File(exportsRoot, "review"), review)
        assertEquals(File(exportsRoot, "quick_translate"), quickTranslate)
        assertEquals(File(exportsRoot, "drive_uploads"), driveUploads)

        val allDirs = listOf(scannedPdf, pdfConversion, review, quickTranslate, driveUploads)
        assertEquals(5, allDirs.map { it.canonicalPath }.toSet().size)
        allDirs.forEach { dir ->
            assertEquals(exportsRoot.canonicalFile, dir.parentFile?.canonicalFile)
        }
    }

    @Test
    fun sharedFilesInScannedPdfAndReviewAreUnderFileProviderExportsRoot() {
        val cacheDir = tempFolder.newFolder("cache")
        val exportsRoot = ExportCacheDirs.root(cacheDir).apply { mkdirs() }
        val scannedPdfFile = File(ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }, "documento.pdf").apply {
            writeText("pdf-bytes")
        }
        val reviewEpubFile = File(ExportCacheDirs.review(cacheDir).apply { mkdirs() }, "livro-pt-BR.epub").apply {
            writeText("epub-bytes")
        }

        val rootPrefix = exportsRoot.canonicalPath + File.separator
        assertTrue(scannedPdfFile.canonicalPath.startsWith(rootPrefix))
        assertTrue(reviewEpubFile.canonicalPath.startsWith(rootPrefix))
    }
}
