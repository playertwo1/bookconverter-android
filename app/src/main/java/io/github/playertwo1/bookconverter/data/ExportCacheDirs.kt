package io.github.playertwo1.bookconverter.data

import java.io.File

internal object ExportCacheDirs {
    const val EXPORTS_ROOT = "exports"
    const val SCANNED_PDF = "scanned_pdf"
    const val PDF_CONVERSION = "pdf_conversion"
    const val REVIEW = "review"
    const val QUICK_TRANSLATE = "quick_translate"
    const val DRIVE_UPLOADS = "drive_uploads"

    fun root(cacheDir: File): File = File(cacheDir, EXPORTS_ROOT)

    fun scannedPdf(cacheDir: File): File = File(root(cacheDir), SCANNED_PDF)

    fun pdfConversion(cacheDir: File): File = File(root(cacheDir), PDF_CONVERSION)

    fun review(cacheDir: File): File = File(root(cacheDir), REVIEW)

    fun quickTranslate(cacheDir: File): File = File(root(cacheDir), QUICK_TRANSLATE)

    fun driveUploads(cacheDir: File): File = File(root(cacheDir), DRIVE_UPLOADS)
}
