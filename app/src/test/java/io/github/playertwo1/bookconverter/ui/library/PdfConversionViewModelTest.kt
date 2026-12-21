package io.github.playertwo1.bookconverter.ui.library

import io.github.playertwo1.bookconverter.data.ExportCacheDirs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class PdfConversionViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sweepStalePdfConversionCacheDeletesExpiredEntriesAndPreservesFreshAndSiblingExports() {
        val cacheDir = tempFolder.newFolder("pdf-cache")
        val cutoff = 1_700_000_000_000L
        val expiredTime = cutoff - 60_000L
        val freshTime = cutoff + 60_000L

        val expiredConvertDir = File(cacheDir, "pdf-convert-old").apply {
            mkdirs()
            File(this, "page-1.txt").writeText("old page")
            setLastModified(expiredTime)
        }
        val freshConvertDir = File(cacheDir, "pdf-convert-fresh").apply {
            mkdirs()
            File(this, "page-1.txt").writeText("fresh page")
            setLastModified(freshTime)
        }
        val expiredSource = File(cacheDir, "pdf-source-old.pdf").apply {
            writeText("old pdf")
            setLastModified(expiredTime)
        }
        val freshSource = File(cacheDir, "pdf-source-fresh.pdf").apply {
            writeText("fresh pdf")
            setLastModified(freshTime)
        }
        val unrelatedOld = File(cacheDir, "other-cache.tmp").apply {
            writeText("unrelated")
            setLastModified(expiredTime)
        }

        val exportsRoot = ExportCacheDirs.root(cacheDir).apply { mkdirs() }
        val pdfConversionDir = ExportCacheDirs.pdfConversion(cacheDir).apply { mkdirs() }
        val scannedPdfDir = ExportCacheDirs.scannedPdf(cacheDir).apply { mkdirs() }
        val reviewDir = ExportCacheDirs.review(cacheDir).apply { mkdirs() }
        val quickTranslateDir = ExportCacheDirs.quickTranslate(cacheDir).apply { mkdirs() }
        val driveUploadsDir = ExportCacheDirs.driveUploads(cacheDir).apply { mkdirs() }

        val expiredConvertedEpub = File(pdfConversionDir, "converted-old.epub").apply {
            writeText("old epub")
            setLastModified(expiredTime)
        }
        val expiredStagedEpub = File(pdfConversionDir, ".pdf-epub-old.epub").apply {
            writeText("old staged epub")
            setLastModified(expiredTime)
        }
        val freshConvertedEpub = File(pdfConversionDir, "converted-fresh.epub").apply {
            writeText("fresh epub")
            setLastModified(freshTime)
        }

        val scannedSibling = File(scannedPdfDir, "scanned.pdf").apply {
            writeText("scanned")
            setLastModified(expiredTime)
        }
        val reviewSibling = File(reviewDir, "review.epub").apply {
            writeText("review")
            setLastModified(expiredTime)
        }
        val quickTranslateSibling = File(quickTranslateDir, "quick.pdf").apply {
            writeText("quick")
            setLastModified(expiredTime)
        }
        val driveUploadSibling = File(driveUploadsDir, "drive.epub").apply {
            writeText("drive")
            setLastModified(expiredTime)
        }
        val exportsRootFile = File(exportsRoot, "legacy.tmp").apply {
            writeText("root")
            setLastModified(expiredTime)
        }

        sweepStalePdfConversionCache(cacheDir = cacheDir, cutoffMillis = cutoff)

        assertFalse(expiredConvertDir.exists())
        assertFalse(expiredSource.exists())
        assertFalse(expiredConvertedEpub.exists())
        assertFalse(expiredStagedEpub.exists())

        assertTrue(pdfConversionDir.isDirectory)
        assertTrue(freshConvertDir.exists())
        assertTrue(freshSource.exists())
        assertTrue(unrelatedOld.exists())
        assertTrue(freshConvertedEpub.exists())

        assertTrue(scannedSibling.exists())
        assertTrue(reviewSibling.exists())
        assertTrue(quickTranslateSibling.exists())
        assertTrue(driveUploadSibling.exists())
        assertTrue(exportsRootFile.exists())
    }

    @Test
    fun sweepStalePdfConversionCacheIsSafeNoOpWhenExportDirIsMissing() {
        val cacheDir = tempFolder.newFolder("missing-export-dir")
        val exportDir = ExportCacheDirs.pdfConversion(cacheDir)
        assertFalse(exportDir.exists())

        sweepStalePdfConversionCache(cacheDir = cacheDir, cutoffMillis = System.currentTimeMillis())

        assertFalse(exportDir.exists())
    }

    @Test
    fun cancelAndDeleteOnIoWaitsForPreviousJobBeforeDeletingOnIoDispatcher() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "pdf-cleanup-io-worker")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val sessionDir = tempFolder.newFolder("pdf-convert-active").apply {
                File(this, "page-1.txt").writeText("hello")
            }
            val sourceFile = tempFolder.newFile("pdf-source-active.pdf").apply {
                writeText("%PDF-1.7")
            }

            val workerStarted = CountDownLatch(1)
            val allowWorkerExit = CountDownLatch(1)
            val filesExistedOnWorkerExit = AtomicBoolean(false)

            val previousJob = launch(Dispatchers.Default) {
                workerStarted.countDown()
                try {
                    while (true) {
                        kotlinx.coroutines.delay(10L)
                    }
                } finally {
                    allowWorkerExit.await(5, TimeUnit.SECONDS)
                    filesExistedOnWorkerExit.set(sessionDir.exists() && sourceFile.exists())
                }
            }
            assertTrue(workerStarted.await(5, TimeUnit.SECONDS))

            val cleanupThread = AtomicReference<String?>(null)
            val trackedDir = object : File(sessionDir.absolutePath) {
                override fun delete(): Boolean {
                    cleanupThread.compareAndSet(null, Thread.currentThread().name)
                    return super.delete()
                }
            }

            val cleanupJob = launch(start = CoroutineStart.UNDISPATCHED) {
                cancelAndDeleteOnIo(
                    previousJob = previousJob,
                    files = listOf(trackedDir, sourceFile),
                    ioDispatcher = ioDispatcher,
                )
            }

            // While previousJob is still unwinding, files must remain intact.
            assertTrue(sessionDir.exists())
            assertTrue(sourceFile.exists())

            allowWorkerExit.countDown()
            cleanupJob.join()

            assertTrue("Previous job must observe files before cleanup deletes them", filesExistedOnWorkerExit.get())
            assertFalse(sessionDir.exists())
            assertFalse(sourceFile.exists())
            val threadName = cleanupThread.get().orEmpty()
            assertTrue(
                "Expected deletion on IO worker thread, got '$threadName'",
                threadName.startsWith("pdf-cleanup-io-worker"),
            )
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun teardownOnClearedJoinsPreviousJobBeforeDeletingFiles() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "pdf-teardown-io")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val outputFile = tempFolder.newFile("converted-teardown.epub").apply {
                writeText("epub")
            }
            val started = CountDownLatch(1)
            val allowFinish = CountDownLatch(1)
            val existedWhenFinishing = AtomicBoolean(false)

            val activeJob = launch(Dispatchers.Default) {
                started.countDown()
                try {
                    while (true) {
                        kotlinx.coroutines.delay(10L)
                    }
                } finally {
                    allowFinish.await(5, TimeUnit.SECONDS)
                    existedWhenFinishing.set(outputFile.exists())
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))

            val teardownJob = teardownOnCleared(
                previousJob = activeJob,
                files = listOf(outputFile),
                ioDispatcher = ioDispatcher,
            )

            assertTrue(outputFile.exists())
            allowFinish.countDown()
            teardownJob.join()

            assertTrue(existedWhenFinishing.get())
            assertFalse(outputFile.exists())
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun stagePdfWithCleanupDeletesStagedPrivateCopyOnCancellation() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "pdf-stage-io")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val cacheDir = tempFolder.newFolder("stage-cancel")
            val stagedFileRef = AtomicReference<File?>(null)
            val stagingEntered = CountDownLatch(1)
            val releaseStage = CountDownLatch(1)
            val readCalled = AtomicBoolean(false)
            val caughtCancellation = AtomicBoolean(false)

            val stageJob = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    stagePdfWithCleanup(
                        ioDispatcher = ioDispatcher,
                        stageCopy = {
                            val file = File.createTempFile("pdf-source-", ".pdf", cacheDir).apply {
                                writeText("%PDF-1.7 staged")
                            }
                            stagedFileRef.set(file)
                            stagingEntered.countDown()
                            releaseStage.await(5, TimeUnit.SECONDS)
                            file
                        },
                        readCopy = {
                            readCalled.set(true)
                            "unexpected"
                        },
                    )
                } catch (cancel: CancellationException) {
                    caughtCancellation.set(true)
                    throw cancel
                }
            }

            assertTrue(stagingEntered.await(5, TimeUnit.SECONDS))
            val stagedFile = stagedFileRef.get()!!
            assertTrue(stagedFile.exists())

            stageJob.cancel()
            releaseStage.countDown()
            stageJob.join()

            assertTrue("CancellationException should propagate out of stagePdfWithCleanup", caughtCancellation.get())
            assertFalse("readCopy must not run after cancellation", readCalled.get())
            assertFalse("Staged privateCopy must be deleted on cancellation", stagedFile.exists())
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun stagePdfWithCleanupDeletesStagedPrivateCopyOnReadFailure() = runBlocking {
        val cacheDir = tempFolder.newFolder("stage-failure")
        val stagedFileRef = AtomicReference<File?>(null)

        try {
            stagePdfWithCleanup<String>(
                ioDispatcher = Dispatchers.IO,
                stageCopy = {
                    File.createTempFile("pdf-source-", ".pdf", cacheDir).apply {
                        writeText("%PDF-1.7")
                        stagedFileRef.set(this)
                    }
                },
                readCopy = {
                    throw IOException("Corrupted PDF")
                },
            )
            fail("Expected IOException")
        } catch (error: IOException) {
            assertEquals("Corrupted PDF", error.message)
        }

        val stagedFile = stagedFileRef.get()!!
        assertFalse("Staged privateCopy must be deleted when readCopy fails", stagedFile.exists())
    }

    @Test
    fun runAddToLibraryRethrowsCancellationExceptionWithoutSettingErrorFeedback() = runBlocking {
        val state = MutableStateFlow(PdfConversionUiState(title = "Livro"))
        var onAddedCalled = false

        try {
            runAddToLibrary(
                state = state,
                ioDispatcher = Dispatchers.IO,
                importAction = { throw CancellationException("cancelled import") },
                onAdded = { onAddedCalled = true },
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }

        assertFalse(onAddedCalled)
        assertNull("Cancellation must not overwrite feedback with an error banner", state.value.feedback)
    }

    @Test
    fun runAddToLibraryMapsNonCancellationExceptionToErrorFeedback() = runBlocking {
        val state = MutableStateFlow(PdfConversionUiState(title = "Livro"))

        runAddToLibrary(
            state = state,
            ioDispatcher = Dispatchers.IO,
            importAction = { throw IOException("Falha ao importar") },
            onAdded = { fail("onAdded must not be invoked on error") },
        )

        assertTrue(state.value.feedback is PdfConversionFeedback.Error)
        assertEquals("Falha ao importar", state.value.feedback?.message)
        assertFalse(state.value.busy)
    }

    @Test
    fun runSaveToRethrowsCancellationExceptionWithoutSettingErrorFeedback() = runBlocking {
        val state = MutableStateFlow(PdfConversionUiState(title = "Livro"))

        try {
            runSaveTo(
                state = state,
                ioDispatcher = Dispatchers.IO,
                saveAction = { throw CancellationException("cancelled save") },
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }

        assertNull("Cancellation must not overwrite feedback with an error banner", state.value.feedback)
    }

    @Test
    fun runSaveToMapsNonCancellationExceptionToErrorFeedbackAndReturnsFalse() = runBlocking {
        val state = MutableStateFlow(PdfConversionUiState(title = "Livro"))

        val saved = runSaveTo(
            state = state,
            ioDispatcher = Dispatchers.IO,
            saveAction = { throw IOException("Sem permissão") },
        )

        assertFalse(saved)
        assertTrue(state.value.feedback is PdfConversionFeedback.Error)
        assertEquals("Sem permissão", state.value.feedback?.message)
    }
}
