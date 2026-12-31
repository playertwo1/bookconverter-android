package io.github.playertwo1.bookconverter.data

import android.content.SharedPreferences
import com.sun.net.httpserver.HttpServer
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.DriveFolderMetadata
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveApi
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator

class DriveUploadCoordinatorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class InMemoryDriveUploadDao : DriveUploadDao {
        val rows = mutableListOf<DriveUploadTask>()
        private val flow = MutableStateFlow<List<DriveUploadTask>>(emptyList())
        private var nextId = 1L

        private fun emit() {
            flow.value = rows.toList()
        }

        override suspend fun insertOrIgnore(task: DriveUploadTask): Long {
            val duplicate = rows.any {
                it.accountEmail == task.accountEmail &&
                    it.jobId == task.jobId &&
                    it.outputRevisionKey == task.outputRevisionKey
            }
            if (duplicate) return -1L
            val id = if (task.id != 0L) task.id else nextId++
            rows += task.copy(id = id)
            emit()
            return id
        }

        override fun observeAll(): Flow<List<DriveUploadTask>> = flow

        override fun observePendingTasks(): Flow<List<DriveUploadTask>> = flow.map { list ->
            list.filter {
                it.status in setOf(
                    DriveUploadStatus.PENDING,
                    DriveUploadStatus.UPLOADING,
                    DriveUploadStatus.NEEDS_RECONNECT,
                    DriveUploadStatus.FOLDER_INACCESSIBLE,
                    DriveUploadStatus.FAILED_RETRYABLE,
                    DriveUploadStatus.FAILED_PERMANENT,
                )
            }
        }

        override suspend fun pendingForAccount(accountEmail: String): List<DriveUploadTask> = rows.filter { it.accountEmail == accountEmail && it.status == DriveUploadStatus.PENDING }

        override suspend fun byId(id: Long): DriveUploadTask? = rows.firstOrNull { it.id == id }

        override suspend fun claimForUpload(id: Long, updatedAt: Long): Int {
            val idx = rows.indexOfFirst { it.id == id && it.status == DriveUploadStatus.PENDING }
            if (idx < 0) return 0
            rows[idx] = rows[idx].copy(status = DriveUploadStatus.UPLOADING, updatedAt = updatedAt)
            emit()
            return 1
        }

        override suspend fun markStatus(
            id: Long,
            status: String,
            attemptCount: Int,
            lastError: String?,
            updatedAt: Long,
        ): Int {
            val idx = rows.indexOfFirst { it.id == id && it.status != DriveUploadStatus.CANCELLED }
            if (idx < 0) return 0
            rows[idx] = rows[idx].copy(
                status = status,
                attemptCount = attemptCount,
                lastError = lastError,
                updatedAt = updatedAt,
            )
            emit()
            return 1
        }

        override suspend fun markCompleted(id: Long, remoteFileId: String?, updatedAt: Long): Int {
            val idx = rows.indexOfFirst { it.id == id && it.status != DriveUploadStatus.CANCELLED }
            if (idx < 0) return 0
            rows[idx] = rows[idx].copy(
                status = DriveUploadStatus.COMPLETED,
                remoteFileId = remoteFileId,
                lastError = null,
                updatedAt = updatedAt,
            )
            emit()
            return 1
        }

        override suspend fun resetStaleUploading(updatedAt: Long): Int {
            var count = 0
            for (i in rows.indices) {
                if (rows[i].status == DriveUploadStatus.UPLOADING) {
                    rows[i] = rows[i].copy(status = DriveUploadStatus.PENDING, updatedAt = updatedAt)
                    count++
                }
            }
            if (count > 0) emit()
            return count
        }

        override suspend fun cancelPendingForAccount(accountEmail: String, updatedAt: Long): Int {
            var count = 0
            val cancellable = setOf(
                DriveUploadStatus.PENDING,
                DriveUploadStatus.UPLOADING,
                DriveUploadStatus.NEEDS_RECONNECT,
                DriveUploadStatus.FOLDER_INACCESSIBLE,
                DriveUploadStatus.FAILED_RETRYABLE,
                DriveUploadStatus.FAILED_PERMANENT,
            )
            for (i in rows.indices) {
                if (rows[i].accountEmail == accountEmail && rows[i].status in cancellable) {
                    rows[i] = rows[i].copy(status = DriveUploadStatus.CANCELLED, updatedAt = updatedAt)
                    count++
                }
            }
            if (count > 0) emit()
            return count
        }

        override suspend fun requeueTask(id: Long, updatedAt: Long): Int {
            val requeueable = setOf(
                DriveUploadStatus.FAILED_RETRYABLE,
                DriveUploadStatus.FAILED_PERMANENT,
                DriveUploadStatus.NEEDS_RECONNECT,
                DriveUploadStatus.FOLDER_INACCESSIBLE,
            )
            val idx = rows.indexOfFirst { it.id == id && it.status in requeueable }
            if (idx < 0) return 0
            rows[idx] = rows[idx].copy(
                status = DriveUploadStatus.PENDING,
                attemptCount = 0,
                lastError = null,
                updatedAt = updatedAt,
            )
            emit()
            return 1
        }

        override suspend fun dismissTask(id: Long, updatedAt: Long): Int {
            val dismissible = setOf(
                DriveUploadStatus.PENDING,
                DriveUploadStatus.NEEDS_RECONNECT,
                DriveUploadStatus.FOLDER_INACCESSIBLE,
                DriveUploadStatus.FAILED_RETRYABLE,
                DriveUploadStatus.FAILED_PERMANENT,
            )
            val idx = rows.indexOfFirst { it.id == id && it.status in dismissible }
            if (idx < 0) return 0
            rows[idx] = rows[idx].copy(
                status = DriveUploadStatus.CANCELLED,
                updatedAt = updatedAt,
            )
            emit()
            return 1
        }

        override suspend fun updateFolderForAccount(
            accountEmail: String,
            folderId: String,
            folderName: String,
            updatedAt: Long,
        ): Int {
            var count = 0
            val updatable = setOf(
                DriveUploadStatus.PENDING,
                DriveUploadStatus.FOLDER_INACCESSIBLE,
                DriveUploadStatus.FAILED_RETRYABLE,
            )
            for (i in rows.indices) {
                val t = rows[i]
                if (t.accountEmail == accountEmail && t.status in updatable) {
                    rows[i] = t.copy(
                        targetFolderId = folderId,
                        targetFolderName = folderName,
                        status = if (t.status == DriveUploadStatus.FOLDER_INACCESSIBLE) DriveUploadStatus.PENDING else t.status,
                        lastError = if (t.status == DriveUploadStatus.FOLDER_INACCESSIBLE) null else t.lastError,
                        updatedAt = updatedAt,
                    )
                    count++
                }
            }
            if (count > 0) emit()
            return count
        }

        override suspend fun requeueRecoverableForAccount(accountEmail: String, updatedAt: Long): Int {
            var count = 0
            for (i in rows.indices) {
                val t = rows[i]
                if (t.accountEmail == accountEmail &&
                    (t.status == DriveUploadStatus.NEEDS_RECONNECT || t.status == DriveUploadStatus.FAILED_RETRYABLE)
                ) {
                    rows[i] = t.copy(
                        status = DriveUploadStatus.PENDING,
                        attemptCount = 0,
                        lastError = null,
                        updatedAt = updatedAt,
                    )
                    count++
                }
            }
            if (count > 0) emit()
            return count
        }
    }

    private class FakeBackend(
        override var isConnected: Boolean = true,
        override var accountEmail: String? = "user@gmail.com",
        override var selectedFolderId: String = "folder-bc",
        override var selectedFolderName: String = "BookConverter",
        override var autoUploadOnComplete: Boolean = true,
        override var hasLegacyCredentials: Boolean = false,
    ) : DriveUploadBackend {
        var ensureTokenBlock: suspend () -> DriveTokenResult = { DriveTokenResult.Token("tok-1") }
        var reauthBlock: suspend () -> DriveTokenResult = { DriveTokenResult.NeedsReconnect("Reconectar para enviar") }
        var folderMetaBlock: suspend (String, String) -> DriveFolderMetadata? = { _, id ->
            DriveFolderMetadata(id, selectedFolderName, trashed = false, appMarker = "v1")
        }
        var findByRevisionBlock: suspend (String, String?, String) -> DriveUploadedFile? = { _, _, _ -> null }
        var uploadBlock: suspend (String, String?, String, String, File, String) -> DriveUploadedFile =
            { _, _, name, _, _, _ -> DriveUploadedFile("remote-1", name, null) }
        var recreateFolderBlock: suspend () -> DriveFolder = { DriveFolder("folder-new", "BookConverter") }
        var clearAuthCalls = 0
        var clearLegacyCalls = 0
        var uploadCalls = 0
        val uploadedFolderIds = mutableListOf<String?>()

        override suspend fun ensureAccessToken(): DriveTokenResult = ensureTokenBlock()
        override suspend fun reauthorizeAfter401(): DriveTokenResult = reauthBlock()
        override suspend fun getFolderMetadata(accessToken: String, folderId: String): DriveFolderMetadata? = folderMetaBlock(accessToken, folderId)
        override suspend fun findUploadedFileByRevision(
            accessToken: String,
            folderId: String?,
            revisionKey: String,
        ): DriveUploadedFile? = findByRevisionBlock(accessToken, folderId, revisionKey)

        override suspend fun uploadFile(
            accessToken: String,
            folderId: String?,
            fileName: String,
            mimeType: String,
            file: File,
            revisionKey: String,
        ): DriveUploadedFile {
            uploadCalls++
            uploadedFolderIds += folderId
            return uploadBlock(accessToken, folderId, fileName, mimeType, file, revisionKey)
        }

        override suspend fun recreateAppFolder(): DriveFolder = recreateFolderBlock()
        override fun clearAuth() {
            clearAuthCalls++
            isConnected = false
            accountEmail = null
        }
        override fun clearLegacyCredentials() {
            clearLegacyCalls++
            hasLegacyCredentials = false
        }
    }

    private fun createValidEpubFile(name: String = "book.epub"): File {
        val file = tmp.newFile(name)
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """<package version="2.0" xmlns="http://www.idpf.org/opf" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Duna</dc:title><dc:language>en</dc:language><dc:identifier id="id">duna-1</dc:identifier></metadata><manifest><item id="p1" href="part.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="p1"/></spine></package>""".toByteArray(),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/part.xhtml"))
            zip.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Hello world.</p></body></html>""".toByteArray())
            zip.closeEntry()
        }
        file.writeBytes(bos.toByteArray())
        return file
    }

    private fun sampleBook(epubFile: File) = Book(
        id = 1L,
        title = "Duna",
        author = "Frank Herbert",
        language = "en",
        format = "EPUB",
        sha256 = "sha-duna",
        privatePath = epubFile.absolutePath,
        sourceName = "duna.epub",
        sizeBytes = epubFile.length(),
        importedAt = 1000L,
    )

    private fun sampleCompletedJob() = TranslationJob(
        id = 10L,
        bookId = 1L,
        status = JobStatus.COMPLETED,
        provider = "OPENAI",
        modelId = "gpt-4o",
        blockTotal = 1,
        blockDone = 1,
        createdAt = 1000L,
        updatedAt = 2000L,
    )

    private fun sampleCompletedChunk() = TranslationChunk(
        id = 100L,
        jobId = 10L,
        chunkIndex = 0,
        spineIndex = 0,
        startBlockIndex = 0,
        endBlockIndex = 0,
        blockCount = 1,
        sourceText = "⟦1⟧Hello world.",
        translatedText = "⟦1⟧Olá mundo.",
        status = ChunkStatus.COMPLETED,
        updatedAt = 2000L,
    )

    private fun newCoordinator(
        driveDao: InMemoryDriveUploadDao,
        backend: DriveUploadBackend,
        book: Book? = null,
        job: TranslationJob? = sampleCompletedJob(),
        chunks: List<TranslationChunk> = listOf(sampleCompletedChunk()),
        scheduleWorker: (Boolean) -> Unit = {},
        cancelWorker: () -> Unit = {},
        isWorkerRunning: suspend () -> Boolean = { false },
        clearAttentionNotification: () -> Unit = {},
        now: () -> Long = { 5000L },
    ): DriveUploadCoordinator = DriveUploadCoordinator(
        driveUploads = driveDao,
        findBook = { id -> if (book != null && book.id == id) book else null },
        findJob = { id -> if (job != null && job.id == id) job else null },
        findChunks = { id -> if (job != null && job.id == id) chunks else emptyList() },
        backend = backend,
        exportsDir = tmp.newFolder("exports-${System.nanoTime()}"),
        scheduleWorker = scheduleWorker,
        cancelWorker = cancelWorker,
        isWorkerRunning = isWorkerRunning,
        clearAttentionNotification = clearAttentionNotification,
        now = now,
    )

    @Test
    fun enqueueUploadDoesNotAffectCompletedTranslationAndDeduplicatesByRevisionKey() = runBlocking {
        val epub = createValidEpubFile()
        val driveDao = InMemoryDriveUploadDao()
        val job = sampleCompletedJob()
        val backend = FakeBackend()
        var scheduledCount = 0

        val coordinator = newCoordinator(
            driveDao = driveDao,
            backend = backend,
            book = sampleBook(epub),
            job = job,
            scheduleWorker = { scheduledCount++ },
        )

        assertTrue(coordinator.enqueueUploadForCompletedJob(10L))
        assertFalse("Duplicate enqueue for same revision must be ignored", coordinator.enqueueUploadForCompletedJob(10L))
        assertEquals(1, driveDao.rows.size)
        assertEquals(DriveUploadStatus.PENDING, driveDao.rows[0].status)
        assertEquals(JobStatus.COMPLETED, job.status)
        assertTrue(scheduledCount >= 1)

        backend.findByRevisionBlock = { _, _, _ ->
            DriveUploadedFile("remote-existing", "Duna-pt-BR.epub", null)
        }
        val outcome = coordinator.processPendingUploads()
        assertEquals(DriveProcessOutcome.DONE, outcome)
        assertEquals(0, backend.uploadCalls)
        assertEquals(DriveUploadStatus.COMPLETED, driveDao.rows[0].status)
        assertEquals("remote-existing", driveDao.rows[0].remoteFileId)
    }

    @Test
    fun uploadInterruptedByProcessDeathIsPickedUpAgain() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        val backend = FakeBackend()
        val coordinator = newCoordinator(driveDao = driveDao, backend = backend, book = sampleBook(createValidEpubFile()))
        coordinator.enqueueUploadForCompletedJob(10L)
        driveDao.rows[0] = driveDao.rows[0].copy(status = DriveUploadStatus.UPLOADING)

        coordinator.processPendingUploads()

        assertEquals(1, backend.uploadCalls)
        assertEquals(DriveUploadStatus.COMPLETED, driveDao.rows[0].status)
    }

    @Test
    fun onlyNewTasksAskForAnotherRunBehindARunningWorker() = runBlocking {
        val scheduled = mutableListOf<Boolean>()
        val coordinator = newCoordinator(
            driveDao = InMemoryDriveUploadDao(),
            backend = FakeBackend(),
            book = sampleBook(createValidEpubFile()),
            scheduleWorker = { newTask -> scheduled += newTask },
        )

        coordinator.enqueueUploadForCompletedJob(10L)
        coordinator.enqueueUploadForCompletedJob(10L)
        coordinator.reconcilePendingUploads()

        assertEquals(listOf(true, false, false), scheduled)
    }

    @Test
    fun error401RetriesOnceAndMarksNeedsReconnectIfStillUnauthorized() = runBlocking {
        val epub = createValidEpubFile()
        val book = sampleBook(epub)
        val driveDao = InMemoryDriveUploadDao()
        val backend = FakeBackend()
        val coordinator = newCoordinator(driveDao = driveDao, backend = backend, book = book)

        coordinator.enqueueUploadForCompletedJob(10L)

        var reauthCalls = 0
        backend.reauthBlock = {
            reauthCalls++
            DriveTokenResult.Token("tok-refreshed")
        }
        backend.uploadBlock = { token, _, _, _, _, _ ->
            if (token == "tok-1") {
                throw ProviderError(401, "Expired", ErrorKind.SIGNED_OUT)
            } else {
                DriveUploadedFile("remote-after-retry", "Duna-pt-BR.epub", null)
            }
        }

        val outcome1 = coordinator.processPendingUploads()
        assertEquals(DriveProcessOutcome.DONE, outcome1)
        assertEquals(1, reauthCalls)
        assertEquals(2, backend.uploadCalls)
        assertEquals(DriveUploadStatus.COMPLETED, driveDao.rows[0].status)

        val driveDao2 = InMemoryDriveUploadDao()
        val backend2 = FakeBackend()
        backend2.reauthBlock = { DriveTokenResult.NeedsReconnect("Reconectar para enviar") }
        backend2.uploadBlock = { _, _, _, _, _, _ -> throw ProviderError(401, "Revoked", ErrorKind.SIGNED_OUT) }
        val coordinator2 = newCoordinator(driveDao = driveDao2, backend = backend2, book = book)
        coordinator2.enqueueUploadForCompletedJob(10L)
        val outcome2 = coordinator2.processPendingUploads()
        assertEquals(DriveProcessOutcome.DONE, outcome2)
        assertEquals(DriveUploadStatus.NEEDS_RECONNECT, driveDao2.rows[0].status)
        assertEquals("Reconectar para enviar", driveDao2.rows[0].lastError)
    }

    @Test
    fun error404MarksFolderInaccessibleWithoutFallingBackToRoot() = runBlocking {
        val epub = createValidEpubFile()
        val driveDao = InMemoryDriveUploadDao()
        val backend = FakeBackend(selectedFolderId = "missing-folder", selectedFolderName = "BookConverter")
        backend.folderMetaBlock = { _, _ -> null }

        val coordinator = newCoordinator(driveDao = driveDao, backend = backend, book = sampleBook(epub))

        coordinator.enqueueUploadForCompletedJob(10L)
        val outcome = coordinator.processPendingUploads()
        assertEquals(DriveProcessOutcome.DONE, outcome)
        assertEquals(0, backend.uploadCalls)
        assertFalse("Must never fall back to root", backend.uploadedFolderIds.contains("root"))
        assertEquals(DriveUploadStatus.FOLDER_INACCESSIBLE, driveDao.rows[0].status)
    }

    @Test
    fun retryable429And5xxStopAtFailedRetryableAfterMaxAttempts() = runBlocking {
        val epub = createValidEpubFile()
        val driveDao = InMemoryDriveUploadDao()
        val backend = FakeBackend()
        backend.uploadBlock = { _, _, _, _, _, _ ->
            throw ProviderError(429, "Rate limit", ErrorKind.RATE_LIMIT)
        }

        val coordinator = newCoordinator(driveDao = driveDao, backend = backend, book = sampleBook(epub))

        coordinator.enqueueUploadForCompletedJob(10L)
        assertEquals(DriveProcessOutcome.RETRY, coordinator.processPendingUploads())
        assertEquals(1, driveDao.rows[0].attemptCount)
        assertEquals(DriveUploadStatus.PENDING, driveDao.rows[0].status)

        assertEquals(DriveProcessOutcome.RETRY, coordinator.processPendingUploads())
        assertEquals(2, driveDao.rows[0].attemptCount)
        assertEquals(DriveUploadStatus.PENDING, driveDao.rows[0].status)

        assertEquals(DriveProcessOutcome.DONE, coordinator.processPendingUploads())
        assertEquals(3, driveDao.rows[0].attemptCount)
        assertEquals(DriveUploadStatus.FAILED_RETRYABLE, driveDao.rows[0].status)
    }

    @Test
    fun accountSwitchDoesNotTransferPendingTasksAndSuspendsAutoUpload() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        val epub = createValidEpubFile()
        val prefs = InMemoryPrefs()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = KeystorePrefsCipher(
            prefs = prefs,
            alias = "test-switch",
            keyProvider = { key },
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) },
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var currentEmail = "conta1@gmail.com"
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.rawPath
            exchange.requestBody.readBytes()
            val body = when (path) {
                "/drive/v3/about" -> """{"user":{"emailAddress":"$currentEmail"}}"""
                "/drive/v3/files" -> """{"files":[{"id":"bc-$currentEmail","name":"BookConverter"}]}"""
                else -> "{}"
            }
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val api = GoogleDriveApi(baseUrl = "http://127.0.0.1:${server.address.port}")
            val settings = GoogleDriveSettings(prefs, cipher, api = api)
            settings.connectNativeAccount("tok-1")
            settings.autoUploadOnComplete = true

            val coordinator = newCoordinator(
                driveDao = driveDao,
                backend = GoogleDriveSettingsBackend(settings, api),
                book = sampleBook(epub),
            )
            assertTrue(coordinator.enqueueUploadForCompletedJob(10L))
            assertEquals("conta1@gmail.com", driveDao.rows[0].accountEmail)

            currentEmail = "conta2@gmail.com"
            settings.connectNativeAccount("tok-2")
            assertFalse("Auto-upload must be suspended on account switch", settings.autoUploadOnComplete)
            assertEquals(0, driveDao.pendingForAccount("conta2@gmail.com").size)
            assertEquals(1, driveDao.pendingForAccount("conta1@gmail.com").size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun legacyCredentialsAreClearedAfterExplicitClearAndDisconnectCancelsLocalQueueOnly() = runBlocking {
        val prefs = InMemoryPrefs()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = KeystorePrefsCipher(
            prefs = prefs,
            alias = "test-legacy",
            keyProvider = { key },
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) },
        )
        val settings = GoogleDriveSettings(prefs, cipher)
        settings.clientId = "old-cid"
        settings.clientSecret = "old-secret"
        settings.tokens = GoogleDriveTokens("old-cid", "old-secret", "acc", "ref", 2_000_000_000L, "old@gmail.com")
        assertTrue(settings.hasLegacyCredentials)

        settings.clearLegacyCredentials()
        assertFalse(settings.hasLegacyCredentials)
        assertEquals("", settings.clientId)
        assertFalse(settings.hasClientSecret)
        assertNull(settings.tokens)

        val driveDao = InMemoryDriveUploadDao()
        val backend = FakeBackend(isConnected = true, accountEmail = "user@gmail.com")
        var cancelledWorker = false
        val coordinator = newCoordinator(
            driveDao = driveDao,
            backend = backend,
            cancelWorker = { cancelledWorker = true },
            now = { 6000L },
        )
        driveDao.insertOrIgnore(
            DriveUploadTask(
                jobId = 10L,
                bookId = 1L,
                bookTitle = "Duna",
                fileName = "Duna-pt-BR.epub",
                outputRevisionKey = "rev-1",
                accountEmail = "user@gmail.com",
                targetFolderId = "fold-1",
                targetFolderName = "BookConverter",
                status = DriveUploadStatus.PENDING,
                createdAt = 1000L,
                updatedAt = 1000L,
            ),
        )

        coordinator.disconnectAndCancelPending()
        assertEquals(DriveUploadStatus.CANCELLED, driveDao.rows[0].status)
        assertEquals(1, backend.clearAuthCalls)
        assertTrue(cancelledWorker)
        assertFalse(backend.isConnected)
    }

    @Test
    fun reconcilePendingUploadsRecoversStaleUploadingAfterProcessDeath() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        driveDao.insertOrIgnore(
            DriveUploadTask(
                jobId = 10L,
                bookId = 1L,
                bookTitle = "Duna",
                fileName = "Duna-pt-BR.epub",
                outputRevisionKey = "rev-crash",
                accountEmail = "user@gmail.com",
                targetFolderId = "fold-1",
                targetFolderName = "BookConverter",
                status = DriveUploadStatus.UPLOADING,
                createdAt = 1000L,
                updatedAt = 1000L,
            ),
        )
        var scheduled = false
        val coordinator = newCoordinator(
            driveDao = driveDao,
            backend = FakeBackend(isConnected = true, accountEmail = "user@gmail.com"),
            scheduleWorker = { scheduled = true },
            now = { 9000L },
        )

        coordinator.reconcilePendingUploads()
        assertEquals(DriveUploadStatus.PENDING, driveDao.rows[0].status)
        assertTrue(scheduled)
    }

    @Test
    fun reconcilePendingUploadsKeepsUploadingRowIntactWhileWorkerIsRunning() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        driveDao.insertOrIgnore(
            DriveUploadTask(
                jobId = 10L,
                bookId = 1L,
                bookTitle = "Duna",
                fileName = "Duna-pt-BR.epub",
                outputRevisionKey = "rev-active",
                accountEmail = "user@gmail.com",
                targetFolderId = "fold-1",
                targetFolderName = "BookConverter",
                status = DriveUploadStatus.UPLOADING,
                createdAt = 1000L,
                updatedAt = 1000L,
            ),
        )
        var scheduled = false
        val coordinator = newCoordinator(
            driveDao = driveDao,
            backend = FakeBackend(isConnected = true, accountEmail = "user@gmail.com"),
            scheduleWorker = { scheduled = true },
            isWorkerRunning = { true },
            now = { 9000L },
        )

        coordinator.reconcilePendingUploads()
        assertEquals(DriveUploadStatus.UPLOADING, driveDao.rows[0].status)
        assertFalse(scheduled)
    }

    @Test
    fun permanentFailureRemainsObservedInQueueAndCanBeRetriedOrDismissed() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        val missingFile = File(tmp.root, "missing.epub")
        val missingBook = sampleBook(missingFile).copy(
            title = "O Problema dos Três Corpos",
            author = "Cixin Liu",
            privatePath = missingFile.absolutePath,
        )
        val job = sampleCompletedJob()
        var scheduleCalls = 0
        val coordinator = newCoordinator(
            driveDao = driveDao,
            backend = FakeBackend(),
            book = missingBook,
            job = job,
            scheduleWorker = { scheduleCalls++ },
            now = { 5000L },
        )

        coordinator.enqueueUploadForCompletedJob(10L)
        val report = coordinator.processPendingUploadsWithReport()
        assertEquals(DriveProcessOutcome.DONE, report.outcome)
        assertEquals(1, report.failedPermanent.size)
        assertEquals("O Problema dos Três Corpos", report.failedPermanent.first().bookTitle)
        assertEquals(
            "Arquivo original do livro não encontrado no aparelho.",
            report.failedPermanent.first().lastError,
        )

        val observed = driveDao.observePendingTasks().first()
        assertEquals(1, observed.size)
        assertEquals(DriveUploadStatus.FAILED_PERMANENT, observed.first().status)
        assertEquals("O Problema dos Três Corpos", observed.first().bookTitle)

        val taskId = observed.first().id
        val previousSchedules = scheduleCalls
        assertTrue(coordinator.retryTask(taskId))
        assertEquals(previousSchedules + 1, scheduleCalls)
        assertEquals(DriveUploadStatus.PENDING, driveDao.byId(taskId)?.status)
        assertNull(driveDao.byId(taskId)?.lastError)

        assertTrue(coordinator.dismissTask(taskId))
        assertEquals(DriveUploadStatus.CANCELLED, driveDao.byId(taskId)?.status)
        assertTrue(driveDao.observePendingTasks().first().isEmpty())
    }

    private fun queuedTask(
        jobId: Long,
        accountEmail: String = "user@gmail.com",
        status: String = DriveUploadStatus.PENDING,
        attemptCount: Int = 0,
    ) = DriveUploadTask(
        jobId = jobId,
        bookId = 1L,
        bookTitle = "Livro $jobId",
        fileName = "livro-$jobId.epub",
        outputRevisionKey = "rev-$jobId",
        accountEmail = accountEmail,
        targetFolderId = "fold-1",
        targetFolderName = "BookConverter",
        status = status,
        attemptCount = attemptCount,
        createdAt = 1000L,
        updatedAt = 1000L,
    )

    @Test
    fun taskDismissedWhileWorkerIsBusyIsNeverUploaded() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        val firstId = driveDao.insertOrIgnore(queuedTask(jobId = 10L))
        val secondId = driveDao.insertOrIgnore(queuedTask(jobId = 11L))
        val backend = FakeBackend()
        val coordinator = newCoordinator(driveDao = driveDao, backend = backend)
        val lookedUp = mutableListOf<String>()
        backend.findByRevisionBlock = { _, _, revisionKey ->
            lookedUp += revisionKey
            if (revisionKey == "rev-10") assertTrue(coordinator.dismissTask(secondId))
            DriveUploadedFile("remote-$revisionKey", "x.epub", null)
        }

        val report = coordinator.processPendingUploadsWithReport()

        assertEquals(listOf("rev-10"), lookedUp)
        assertEquals(DriveUploadStatus.COMPLETED, driveDao.byId(firstId)?.status)
        assertEquals(DriveUploadStatus.CANCELLED, driveDao.byId(secondId)?.status)
        assertEquals(listOf(firstId), report.completed.map { it.taskId })
    }

    @Test
    fun retryFailsWithoutRequeuingWhenAccountIsDisconnectedOrDifferent() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        val taskId = driveDao.insertOrIgnore(
            queuedTask(jobId = 10L, accountEmail = "outra@example.com", status = DriveUploadStatus.FAILED_RETRYABLE),
        )
        val backend = FakeBackend()
        var scheduleCalls = 0
        val coordinator = newCoordinator(driveDao = driveDao, backend = backend, scheduleWorker = { scheduleCalls++ })

        val otherAccount = runCatching { coordinator.retryTask(taskId) }.exceptionOrNull()
        assertTrue(otherAccount?.message.orEmpty().contains("outra@example.com"))

        backend.clearAuth()
        val disconnected = runCatching { coordinator.retryTask(taskId) }.exceptionOrNull()
        assertTrue(disconnected?.message.orEmpty().contains("desconectado"))

        assertEquals(DriveUploadStatus.FAILED_RETRYABLE, driveDao.byId(taskId)?.status)
        assertEquals(0, scheduleCalls)
    }

    @Test
    fun exhaustedRetriesNeedAttentionButEarlierAttemptsDoNot() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        driveDao.insertOrIgnore(queuedTask(jobId = 10L, attemptCount = DriveUploadCoordinator.MAX_RETRY_ATTEMPTS - 2))
        val backend = FakeBackend()
        backend.ensureTokenBlock = { DriveTokenResult.RetryableError("Sem internet") }
        val coordinator = newCoordinator(driveDao = driveDao, backend = backend)

        val early = coordinator.processPendingUploadsWithReport()
        assertEquals(DriveProcessOutcome.RETRY, early.outcome)
        assertTrue(early.attentionItems.isEmpty())

        val last = coordinator.processPendingUploadsWithReport()
        assertEquals(DriveProcessOutcome.DONE, last.outcome)
        assertEquals(listOf("Livro 10"), last.attentionItems.map { it.bookTitle })
        assertEquals(DriveUploadStatus.FAILED_RETRYABLE, last.attentionItems.single().status)
    }

    @Test
    fun resolvingTheQueueFromTheAppClearsTheAttentionNotification() = runBlocking {
        val driveDao = InMemoryDriveUploadDao()
        val retryId = driveDao.insertOrIgnore(queuedTask(jobId = 10L, status = DriveUploadStatus.FAILED_RETRYABLE))
        val dismissId = driveDao.insertOrIgnore(queuedTask(jobId = 11L, status = DriveUploadStatus.FAILED_PERMANENT))
        var cleared = 0
        val coordinator = newCoordinator(
            driveDao = driveDao,
            backend = FakeBackend(),
            clearAttentionNotification = { cleared++ },
        )

        assertTrue(coordinator.retryTask(retryId))
        assertEquals(1, cleared)
        assertTrue(coordinator.dismissTask(dismissId))
        assertEquals(2, cleared)
        assertFalse(coordinator.dismissTask(dismissId))
        assertEquals(2, cleared)
        coordinator.requeueAndSchedulePending()
        assertEquals(3, cleared)
        coordinator.recreateFolderAndResume()
        assertEquals(4, cleared)
        coordinator.disconnectAndCancelPending()
        assertEquals(5, cleared)
    }

    private class InMemoryPrefs : SharedPreferences {
        private val data = ConcurrentHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (if (key != null) data[key] as? String else null) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (if (key != null) data[key] as? MutableSet<String> else null) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (if (key != null) data[key] as? Int else null) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (if (key != null) data[key] as? Long else null) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (if (key != null) data[key] as? Float else null) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (if (key != null) data[key] as? Boolean else null) ?: defValue
        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor(data)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private class Editor(private val target: ConcurrentHashMap<String, Any?>) : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) updates[key] = values?.toMutableSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) updates[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) target.clear()
                updates.forEach { (k, v) -> if (v == null) target.remove(k) else target[k] = v }
            }
        }
    }
}
