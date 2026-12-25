package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.data.DriveUploadGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ReviewExportDriveUploadTest {

    private class FakeReviewDriveGateway(
        private val connected: Boolean,
        private val folderName: String = "Livros Traduzidos",
        private val onCall: (String) -> Unit = {},
        private val onIsConnected: () -> Unit = {},
    ) : DriveUploadGateway {
        override val isConnected: Boolean
            get() {
                onCall("isConnected")
                onIsConnected()
                return connected
            }

        override val selectedFolderName: String
            get() {
                onCall("selectedFolderName")
                return folderName
            }

        override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile {
            onCall("uploadFile:$fileName")
            return DriveUploadedFile(id = "id-1", name = fileName, webViewLink = null)
        }

        override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile {
            onCall("uploadBytes:$fileName")
            return DriveUploadedFile(id = "id-2", name = fileName, webViewLink = null)
        }
    }

    @Test
    fun uploadToDriveRunsGatewayCreationConnectionCheckUploadAndFolderReadOnIoDispatcher() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-review-drive-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val recordedThreads = CopyOnWriteArrayList<Pair<String, String>>()

        try {
            val runner = ReviewExportActionRunner()
            val controller = ReviewDriveUploadController(
                scope = scope,
                actionRunner = runner,
                ioDispatcher = ioDispatcher,
                createDriveGateway = {
                    recordedThreads += "createDriveGateway" to Thread.currentThread().name
                    FakeReviewDriveGateway(
                        connected = true,
                        folderName = "Biblioteca",
                        onCall = { op -> recordedThreads += op to Thread.currentThread().name },
                    )
                },
            )

            val job = controller.uploadToDrive("EPUB") { drive ->
                recordedThreads += "performUpload" to Thread.currentThread().name
                drive.uploadToConfiguredFolder("Dom_Casmurro-pt-BR.epub", "application/epub+zip", byteArrayOf(1, 2, 3))
            }
            job?.join()

            assertFalse(runner.state.value.isExporting)
            assertNull(runner.state.value.exportProgressLabel)
            assertNull(runner.state.value.errorMessage)
            assertEquals(
                "Enviado para o Google Drive (Biblioteca): Dom_Casmurro-pt-BR.epub",
                runner.state.value.statusMessage,
            )

            val ops = recordedThreads.map { it.first }
            assertEquals(
                listOf("createDriveGateway", "isConnected", "performUpload", "uploadBytes:Dom_Casmurro-pt-BR.epub", "selectedFolderName"),
                ops,
            )
            val offIo = recordedThreads.filter { (_, thread) -> !thread.startsWith("test-review-drive-io") }
            assertTrue("All Drive operations must run on IO executor, but saw: $offIo", offIo.isEmpty())
        } finally {
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun uploadToDriveReportsDisconnectedErrorAndGuardsConcurrentTapsDuringAsyncCheck() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-review-drive-disconnected-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val checkStarted = CountDownLatch(1)
        val allowCheckFinish = CountDownLatch(1)
        val createCount = AtomicInteger(0)

        try {
            val runner = ReviewExportActionRunner()
            val controller = ReviewDriveUploadController(
                scope = scope,
                actionRunner = runner,
                ioDispatcher = ioDispatcher,
                createDriveGateway = {
                    createCount.incrementAndGet()
                    FakeReviewDriveGateway(
                        connected = false,
                        onIsConnected = {
                            checkStarted.countDown()
                            allowCheckFinish.await(5, TimeUnit.SECONDS)
                        },
                    )
                },
            )

            val firstJob = controller.uploadToDrive("PDF") {
                error("Upload should not run when disconnected")
            }
            assertTrue(checkStarted.await(5, TimeUnit.SECONDS))
            assertTrue(runner.state.value.isExporting)
            assertEquals(ReviewExportProgressLabels.uploadToDrive("PDF"), runner.state.value.exportProgressLabel)

            // Concurrent tap while isConnected is still running on IO must be ignored
            val secondJob = controller.uploadToDrive("PDF") {
                error("Duplicate upload should not start")
            }
            assertNull(secondJob)
            assertEquals(1, createCount.get())

            allowCheckFinish.countDown()
            firstJob?.join()

            assertFalse(runner.state.value.isExporting)
            assertNull(runner.state.value.exportProgressLabel)
            assertNull(runner.state.value.statusMessage)
            assertEquals("Conecte o Google Drive em Ajustes primeiro.", runner.state.value.errorMessage)
        } finally {
            allowCheckFinish.countDown()
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun uploadToDriveCancellationResetsExportingStateWithoutErrorMessage() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-review-drive-cancel-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val uploadStarted = CountDownLatch(1)

        try {
            val runner = ReviewExportActionRunner()
            val controller = ReviewDriveUploadController(
                scope = scope,
                actionRunner = runner,
                ioDispatcher = ioDispatcher,
                createDriveGateway = { FakeReviewDriveGateway(connected = true) },
            )

            val job = controller.uploadToDrive("DOCX") {
                uploadStarted.countDown()
                delay(10_000L)
                DriveUploadedFile(id = "id-3", name = "never.docx", webViewLink = null)
            }
            assertTrue(uploadStarted.await(5, TimeUnit.SECONDS))
            assertTrue(runner.state.value.isExporting)

            job?.cancel()
            job?.join()

            assertFalse(runner.state.value.isExporting)
            assertNull(runner.state.value.exportProgressLabel)
            assertNull(runner.state.value.errorMessage)
            assertNull(runner.state.value.statusMessage)
        } finally {
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun refreshConnectionStatusReadsGatewayOnIoAndReflectsStateTransitions() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-review-drive-refresh-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val recordedThreads = CopyOnWriteArrayList<Pair<String, String>>()
        var connectedFlag = false

        try {
            val runner = ReviewExportActionRunner()
            val controller = ReviewDriveUploadController(
                scope = scope,
                actionRunner = runner,
                ioDispatcher = ioDispatcher,
                createDriveGateway = {
                    recordedThreads += "createDriveGateway" to Thread.currentThread().name
                    FakeReviewDriveGateway(
                        connected = connectedFlag,
                        onCall = { op -> recordedThreads += op to Thread.currentThread().name },
                    )
                },
            )

            assertFalse(runner.state.value.isDriveConnected)

            controller.refreshConnectionStatus().join()
            assertFalse(runner.state.value.isDriveConnected)

            connectedFlag = true
            controller.refreshConnectionStatus().join()
            assertTrue(runner.state.value.isDriveConnected)

            connectedFlag = false
            controller.refreshConnectionStatus().join()
            assertFalse(runner.state.value.isDriveConnected)

            val offIo = recordedThreads.filter { (_, thread) -> !thread.startsWith("test-review-drive-refresh-io") }
            assertTrue("All Drive connection checks must run on IO executor, but saw: $offIo", offIo.isEmpty())
        } finally {
            scope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }
}
