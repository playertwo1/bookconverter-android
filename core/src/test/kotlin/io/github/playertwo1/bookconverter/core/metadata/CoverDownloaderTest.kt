package io.github.playertwo1.bookconverter.core.metadata

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverDownloaderTest {

    private val jpegSample = byteArrayOf(
        0xFF.toByte(),
        0xD8.toByte(),
        0xFF.toByte(),
        0xE0.toByte(),
        0x00,
        0x10,
        'J'.code.toByte(),
        'F'.code.toByte(),
    )
    private val pngSample = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
        0x00,
        0x00,
        0x00,
        0x0D,
    )
    private val webpSample = byteArrayOf(
        'R'.code.toByte(),
        'I'.code.toByte(),
        'F'.code.toByte(),
        'F'.code.toByte(),
        0x24,
        0x00,
        0x00,
        0x00,
        'W'.code.toByte(),
        'E'.code.toByte(),
        'B'.code.toByte(),
        'P'.code.toByte(),
    )

    @Test
    fun allowlistAcceptsOnlyHttpsOnAuthorizedHosts() {
        assertTrue(CoverDownloader.isAllowedCoverUrl("https://covers.openlibrary.org/b/isbn/9780441172719-L.jpg?default=false".toHttpUrl()))
        assertTrue(CoverDownloader.isAllowedCoverUrl("https://archive.org/download/cover.jpg".toHttpUrl()))
        assertTrue(CoverDownloader.isAllowedCoverUrl("https://ia800100.us.archive.org/12/items/cover.jpg".toHttpUrl()))

        assertFalse(CoverDownloader.isAllowedCoverUrl("http://covers.openlibrary.org/b/isbn/9780441172719-L.jpg".toHttpUrl()))
        assertFalse(CoverDownloader.isAllowedCoverUrl("https://evil.com/cover.jpg".toHttpUrl()))
        assertFalse(CoverDownloader.isAllowedCoverUrl("https://notarchive.org/cover.jpg".toHttpUrl()))
        assertFalse(CoverDownloader.isAllowedCoverUrl("https://covers.openlibrary.org.evil.com/cover.jpg".toHttpUrl()))
    }

    @Test
    fun resolveConfirmedEditionCoverUrlPrefersCoverIdThenIsbn() {
        assertEquals(
            "https://covers.openlibrary.org/b/id/12345-L.jpg?default=false",
            CoverDownloader.resolveConfirmedEditionCoverUrl(coverId = 12345L, isbn = "9780441172719"),
        )
        assertEquals(
            "https://covers.openlibrary.org/b/isbn/9780441172719-L.jpg?default=false",
            CoverDownloader.resolveConfirmedEditionCoverUrl(coverId = null, isbn = "978-0-441-17271-9"),
        )
        assertNull(CoverDownloader.resolveConfirmedEditionCoverUrl(coverId = null, isbn = null))
    }

    @Test
    fun rejectsHttpAndUnauthorizedHostBeforeNetworkCall() = runBlocking {
        val downloader = CoverDownloader()
        val httpResult = downloader.download("http://covers.openlibrary.org/b/id/1-L.jpg")
        assertTrue(httpResult is CoverDownloadResult.Invalid)

        val evilResult = downloader.download("https://evil.example.org/cover.jpg")
        assertTrue(evilResult is CoverDownloadResult.Invalid)
    }

    @Test
    fun rejectsRedirectToUnauthorizedHostOrHttpDowngrade() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", "https://evil.example.org/cover.jpg"),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", "http://covers.openlibrary.org/b/id/1-L.jpg"),
            )
            server.start()

            val mockHost = server.hostName
            val downloader = CoverDownloader(
                client = OkHttpClient(),
                userAgent = "Test/1.0",
                urlValidator = { url ->
                    (url.host == mockHost) || CoverDownloader.isAllowedCoverUrl(url)
                },
            )

            val r1 = downloader.download(server.url("/cover.jpg").toString())
            assertTrue(r1 is CoverDownloadResult.Invalid)

            val r2 = downloader.download(server.url("/cover2.jpg").toString())
            assertTrue(r2 is CoverDownloadResult.Invalid)
        }
    }

    @Test
    fun returnsNotFoundOn404() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.start()

            val downloader = CoverDownloader(
                client = OkHttpClient(),
                userAgent = "Test/1.0",
                urlValidator = { it.host == server.hostName },
            )
            val result = downloader.download(server.url("/missing.jpg").toString())
            assertEquals(CoverDownloadResult.NotFound, result)
        }
    }

    @Test
    fun rejectsPayloadExceeding5MiB() = runBlocking {
        MockWebServer().use { server ->
            val overLimit = ByteArray((CoverDownloader.MAX_COVER_BYTES + 1024).toInt())
            overLimit[0] = 0xFF.toByte()
            overLimit[1] = 0xD8.toByte()
            overLimit[2] = 0xFF.toByte()
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "image/jpeg")
                    .setBody(Buffer().write(overLimit)),
            )
            server.start()

            val downloader = CoverDownloader(
                client = OkHttpClient(),
                userAgent = "Test/1.0",
                urlValidator = { it.host == server.hostName },
            )
            val result = downloader.download(server.url("/huge.jpg").toString())
            assertTrue(result is CoverDownloadResult.Invalid)
        }
    }

    @Test
    fun rejectsInvalidContentTypeAndInvalidMagicBytes() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("<html>not an image</html>"),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "image/jpeg")
                    .setBody("GIF89a_fake_image"),
            )
            server.start()

            val downloader = CoverDownloader(
                client = OkHttpClient(),
                userAgent = "Test/1.0",
                urlValidator = { it.host == server.hostName },
            )

            assertTrue(downloader.download(server.url("/html").toString()) is CoverDownloadResult.Invalid)
            assertTrue(downloader.download(server.url("/fakejpg").toString()) is CoverDownloadResult.Invalid)
        }
    }

    @Test
    fun downloadsValidJpegPngAndWebp() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "image/jpeg")
                    .setBody(Buffer().write(jpegSample)),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(pngSample)),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "image/webp")
                    .setBody(Buffer().write(webpSample)),
            )
            server.start()

            val downloader = CoverDownloader(
                client = OkHttpClient(),
                userAgent = "Test/1.0",
                urlValidator = { it.host == server.hostName },
            )

            val jpg = downloader.download(server.url("/a.jpg").toString()) as CoverDownloadResult.Success
            assertEquals("jpg", jpg.extension)
            assertArrayEquals(jpegSample, jpg.bytes)

            val png = downloader.download(server.url("/b.png").toString()) as CoverDownloadResult.Success
            assertEquals("png", png.extension)
            assertArrayEquals(pngSample, png.bytes)

            val webp = downloader.download(server.url("/c.webp").toString()) as CoverDownloadResult.Success
            assertEquals("webp", webp.extension)
            assertArrayEquals(webpSample, webp.bytes)
        }
    }
}
