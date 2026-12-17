package io.github.playertwo1.bookconverter.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ScannedPdfRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun stagingThrottlesDiskSpacePollingToFourMiBIntervals() {
        val workDir = tempFolder.newFolder("throttled-polling")
        val payloadSize = 10 * 1024 * 1024 // 10 MiB (640 reads of 16 KiB)
        val payload = ByteArray(payloadSize) { (it % 251).toByte() }
        val spaceChecks = AtomicInteger(0)

        val (stagedFile, result) = stageStreamWithLimits(
            workDir = workDir,
            reportedSizeBytes = payloadSize.toLong(),
            usableSpaceProvider = {
                spaceChecks.incrementAndGet()
                200L * 1024 * 1024
            },
            openInput = { ByteArrayInputStream(payload) },
        )

        assertTrue(stagedFile.exists())
        assertEquals(payloadSize.toLong(), result.byteSize)
        assertEquals(payloadSize.toLong(), stagedFile.length())
        // 1 upfront check + 2 in-loop checks (at 4 MiB and 8 MiB) = 3 total (vs 641 unthrottled)
        assertEquals(3, spaceChecks.get())
    }

    @Test
    fun upfrontLowSpaceRejectionAbortsBeforeOpeningInputOrCreatingTempFile() {
        val workDir = tempFolder.newFolder("upfront-low-space")
        var inputOpened = false

        try {
            stageStreamWithLimits(
                workDir = workDir,
                reportedSizeBytes = null,
                usableSpaceProvider = { ScannedPdfRepository.MIN_FREE_BYTES - 1L },
                openInput = {
                    inputOpened = true
                    ByteArrayInputStream(ByteArray(1024))
                },
            )
            fail("Expected IOException for low upfront free space")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("Espaço livre insuficiente"))
        }

        assertFalse(inputOpened)
        assertEquals(0, workDir.listFiles()?.size ?: 0)
    }

    @Test
    fun upfrontCheckAccountsForReportedOpenableColumnsSize() {
        val workDir = tempFolder.newFolder("upfront-reported-size")
        val reportedSize = 30L * 1024 * 1024
        var inputOpened = false

        // 40 MiB free >= 20 MiB MIN_FREE_BYTES, but < 20 MiB + 30 MiB reported PDF size
        try {
            stageStreamWithLimits(
                workDir = workDir,
                reportedSizeBytes = reportedSize,
                usableSpaceProvider = { 40L * 1024 * 1024 },
                openInput = {
                    inputOpened = true
                    ByteArrayInputStream(ByteArray(1024))
                },
            )
            fail("Expected IOException when usable space is below MIN_FREE_BYTES + reported size")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("Espaço livre insuficiente"))
        }

        assertFalse(inputOpened)
        assertEquals(0, workDir.listFiles()?.size ?: 0)
    }

    @Test
    fun upfrontCheckRejectsReportedSizeAboveMaximumLimit() {
        val workDir = tempFolder.newFolder("upfront-oversize")
        var inputOpened = false

        try {
            stageStreamWithLimits(
                workDir = workDir,
                reportedSizeBytes = ScannedPdfRepository.MAX_SOURCE_PDF_BYTES + 1L,
                usableSpaceProvider = { 500L * 1024 * 1024 },
                openInput = {
                    inputOpened = true
                    ByteArrayInputStream(ByteArray(1024))
                },
            )
            fail("Expected IOException when reported size exceeds 100 MiB")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("100 MiB"))
        }

        assertFalse(inputOpened)
        assertEquals(0, workDir.listFiles()?.size ?: 0)
    }

    @Test
    fun midCopySpaceDropAbortsStagingAndDeletesTempFile() {
        val workDir = tempFolder.newFolder("mid-copy-low-space")
        val payload = ByteArray(9 * 1024 * 1024) { 0x2A }
        val calls = AtomicInteger(0)

        try {
            stageStreamWithLimits(
                workDir = workDir,
                reportedSizeBytes = null,
                usableSpaceProvider = {
                    // 1st call (upfront): plenty of space
                    // 2nd call (at 4 MiB): still plenty
                    // 3rd call (at 8 MiB): disk space drops below MIN_FREE_BYTES
                    if (calls.incrementAndGet() >= 3) {
                        ScannedPdfRepository.MIN_FREE_BYTES - 1L
                    } else {
                        200L * 1024 * 1024
                    }
                },
                openInput = { ByteArrayInputStream(payload) },
            )
            fail("Expected IOException when disk space drops mid-copy")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("Espaço insuficiente durante a leitura"))
        }

        assertEquals(3, calls.get())
        assertEquals("Temp stage file must be deleted on error", 0, workDir.listFiles()?.size ?: 0)
    }

    @Test
    fun renderSessionSerializesConcurrentPageRequestsWithMutex() = runBlocking {
        val activeRenders = AtomicInteger(0)
        val maxConcurrentRenders = AtomicInteger(0)
        val totalRenders = AtomicInteger(0)
        val closeCalls = AtomicInteger(0)

        val backend = object : PdfPageRenderBackend<String> {
            override val pageCount: Int = 8

            override fun renderPage(pageNumber: Int, maxDimensionPx: Int): String {
                val active = activeRenders.incrementAndGet()
                maxConcurrentRenders.accumulateAndGet(active, ::maxOf)
                try {
                    Thread.sleep(15)
                    totalRenders.incrementAndGet()
                    return "page-$pageNumber-$maxDimensionPx"
                } finally {
                    activeRenders.decrementAndGet()
                }
            }

            override fun close() {
                closeCalls.incrementAndGet()
            }
        }

        SerializedRenderSession(backend).use { session ->
            val results = coroutineScope {
                (1..8).map { pageNum ->
                    async(Dispatchers.IO) {
                        session.renderPage(pageNum, ScannedPdfRepository.MAX_RENDER_DIMENSION_PX)
                    }
                }.map { it.await() }
            }
            assertEquals((1..8).map { "page-$it-${ScannedPdfRepository.MAX_RENDER_DIMENSION_PX}" }, results)
        }

        assertEquals("PdfRenderer.Page must never be opened concurrently", 1, maxConcurrentRenders.get())
        assertEquals(8, totalRenders.get())
        assertEquals(1, closeCalls.get())
    }

    @Test
    fun renderSessionClosesResourcesOnBatchErrorAndRejectsSubsequentRenders() = runBlocking {
        val closeCalls = AtomicInteger(0)
        val renderedPages = mutableListOf<Int>()

        val backend = object : PdfPageRenderBackend<ByteArray> {
            override val pageCount: Int = 5

            override fun renderPage(pageNumber: Int, maxDimensionPx: Int): ByteArray {
                renderedPages += pageNumber
                if (pageNumber == 3) {
                    throw IOException("Falha simulada na página 3")
                }
                return ByteArray(1024)
            }

            override fun close() {
                closeCalls.incrementAndGet()
            }
        }

        val session = SerializedRenderSession(backend)
        try {
            session.use { s ->
                for (page in 1..5) {
                    s.renderPage(page, ScannedPdfRepository.MAX_RENDER_DIMENSION_PX)
                }
            }
            fail("Expected IOException from page 3")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("página 3"))
        }

        assertEquals(listOf(1, 2, 3), renderedPages)
        assertEquals(1, closeCalls.get())

        // Repeated close must be idempotent
        session.close()
        assertEquals(1, closeCalls.get())

        // Subsequent render after close must fail cleanly
        try {
            session.renderPage(1, ScannedPdfRepository.MAX_RENDER_DIMENSION_PX)
            fail("Expected IllegalStateException after session close")
        } catch (error: IllegalStateException) {
            assertTrue(error.message.orEmpty().contains("encerrada"))
        }
    }

    @Test
    fun renderSessionClosesResourcesOnCoroutineCancellation() = runBlocking {
        val closeCalls = AtomicInteger(0)
        val page1Rendered = CountDownLatch(1)
        val allowPage2ToStart = CountDownLatch(1)

        val backend = object : PdfPageRenderBackend<ByteArray> {
            override val pageCount: Int = 5

            override fun renderPage(pageNumber: Int, maxDimensionPx: Int): ByteArray {
                if (pageNumber == 1) {
                    page1Rendered.countDown()
                    allowPage2ToStart.await(5, TimeUnit.SECONDS)
                }
                return ByteArray(512)
            }

            override fun close() {
                closeCalls.incrementAndGet()
            }
        }

        var caughtCancellation = false
        val job = launch(Dispatchers.IO) {
            try {
                SerializedRenderSession(backend).use { session ->
                    for (page in 1..5) {
                        ensureActive()
                        session.renderPage(page, ScannedPdfRepository.MAX_RENDER_DIMENSION_PX)
                    }
                }
            } catch (cancel: CancellationException) {
                caughtCancellation = true
                throw cancel
            }
        }

        assertTrue(page1Rendered.await(5, TimeUnit.SECONDS))
        job.cancel()
        allowPage2ToStart.countDown()
        job.join()

        assertTrue(caughtCancellation)
        assertEquals("Session must close native resources on cancellation", 1, closeCalls.get())
    }
}
