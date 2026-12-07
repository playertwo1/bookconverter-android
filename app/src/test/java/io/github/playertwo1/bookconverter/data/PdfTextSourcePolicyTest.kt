package io.github.playertwo1.bookconverter.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class PdfTextSourcePolicyTest {

    @Test
    fun api34IsExplicitlyUnavailableAndApi35PlusIsSupported() {
        assertFalse(PdfTextSourceFactory.isSupportedApi(34))
        assertTrue(PdfTextSourceFactory.isSupportedApi(35))
        assertTrue(PdfTextSourceFactory.isSupportedApi(36))

        try {
            PdfTextSourceFactory.validateApi(34)
            fail("API 34 deve recusar extração local")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("Android 15"))
        }

        PdfTextSourceFactory.validateApi(35)
    }

    @Test
    fun validatesPdfHeaderAndPilotLimits() {
        PdfTextSourceFactory.validatePdfHeader("%PDF-1.7".toByteArray(Charsets.US_ASCII), 5)
        PdfTextSourceFactory.validateSizeLimit(null)
        PdfTextSourceFactory.validateSizeLimit(PdfTextSourceFactory.MAX_FILE_BYTES)
        PdfTextSourceFactory.validatePageCount(1)
        PdfTextSourceFactory.validatePageCount(PdfTextSourceFactory.MAX_PAGES)

        try {
            PdfTextSourceFactory.validatePdfHeader("PK\u0003\u0004\u0014".toByteArray(Charsets.US_ASCII), 5)
            fail("Cabeçalho não-PDF deve ser rejeitado")
        } catch (_: IOException) {
            // expected
        }

        try {
            PdfTextSourceFactory.validateSizeLimit(PdfTextSourceFactory.MAX_FILE_BYTES + 1)
            fail("PDF acima de 100 MiB deve ser rejeitado")
        } catch (_: IOException) {
            // expected
        }

        try {
            PdfTextSourceFactory.validatePageCount(0)
            fail("0 páginas deve ser rejeitado")
        } catch (_: IOException) {
            // expected
        }

        try {
            PdfTextSourceFactory.validatePageCount(PdfTextSourceFactory.MAX_PAGES + 1)
            fail("Mais de 500 páginas deve ser rejeitado")
        } catch (_: IOException) {
            // expected
        }
    }
}
