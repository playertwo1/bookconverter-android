package io.github.playertwo1.bookconverter.ui.settings

import android.content.Intent
import io.github.playertwo1.bookconverter.core.provider.DriveAccountInfo
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.PendingGoogleSignIn
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.update.UpdateCheckResult
import io.github.playertwo1.bookconverter.data.BackupSummary
import io.github.playertwo1.bookconverter.data.DriveUploadStatus
import io.github.playertwo1.bookconverter.data.DriveUploadTask
import io.github.playertwo1.bookconverter.data.NativeDriveAuthResult
import io.github.playertwo1.bookconverter.data.NativeDriveConnection
import io.github.playertwo1.bookconverter.data.RestoreResult
import io.github.playertwo1.bookconverter.ui.theme.EditorialTone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

class SettingsDriveNativeTest {

    private class FakeStore(
        isConnected: Boolean = false,
        accountEmail: String? = null,
        override var selectedFolderName: String = DRIVE_ROOT_FOLDER_NAME,
        var selectedFolderId: String = DRIVE_ROOT_FOLDER_ID,
    ) : DriveSettingsGateway {
        private var connectedBacking = isConnected
        private var emailBacking = accountEmail
        override var autoUploadOnComplete: Boolean = false
        override var clientId: String = ""
        override val hasClientSecret: Boolean = false
        override val isConnected: Boolean get() = connectedBacking
        override val accountEmail: String? get() = emailBacking
        override fun readClientSecret(): String = ""
        override fun writeClientSecret(secret: String) = Unit
        override fun saveTokens(tokens: GoogleDriveTokens) = Unit
        override fun setFolder(id: String, name: String) {
            selectedFolderId = id
            selectedFolderName = name
        }

        override fun clearAuth() {
            connectedBacking = false
            emailBacking = null
        }

        override suspend fun listFolders(parentId: String): List<DriveFolder> = emptyList()
        override suspend fun createFolder(name: String, parentId: String): DriveFolder = DriveFolder("id", name)

        var uploadTestFileBlock: suspend () -> DriveUploadedFile = {
            DriveUploadedFile("test-file-1", "bookconverter-teste.txt", null)
        }

        override suspend fun connectNativeAccount(accessToken: String): NativeDriveConnection {
            connectedBacking = true
            emailBacking = "native@example.com"
            selectedFolderId = "app-folder-1"
            selectedFolderName = "BookConverter"
            return NativeDriveConnection(
                account = DriveAccountInfo("native@example.com", "Native User"),
                folder = DriveFolder("app-folder-1", "BookConverter"),
            )
        }

        override suspend fun uploadTestFile(): DriveUploadedFile = uploadTestFileBlock()
    }

    private class FakeNativeAuth(
        var authorizeBlock: suspend () -> NativeDriveAuthResult = {
            NativeDriveAuthResult.Authorized("native-token-1")
        },
        var parseResultBlock: (Int, Intent?) -> NativeDriveAuthResult = { _, _ ->
            NativeDriveAuthResult.Cancelled
        },
    ) : DriveNativeAuthGateway {
        override suspend fun authorize(accountName: String?): NativeDriveAuthResult = authorizeBlock()
        override fun parseActivityResult(resultCode: Int, data: Intent?): NativeDriveAuthResult = parseResultBlock(resultCode, data)
    }

    private fun createController(
        scope: CoroutineScope,
        driveStore: FakeStore = FakeStore(),
        nativeAuth: FakeNativeAuth = FakeNativeAuth(),
        driveUploadQueue: DriveUploadQueueGateway = NoOpDriveUploadQueueGateway,
    ): SettingsController = SettingsController(
        scope = scope,
        appVersion = "1.8.0",
        driveStore = driveStore,
        hardcoverStore = object : HardcoverTokenGateway {
            override fun hasToken(): Boolean = false
            override fun setToken(token: String?) = Unit
        },
        driveOAuth = object : DriveOAuthGateway {
            override fun listen(): ServerSocket = ServerSocket(0)
            override fun start(port: Int, clientId: String, clientSecret: String?): PendingGoogleSignIn = error("unused")
            override fun openBrowser(url: String) = Unit
            override fun awaitCallback(server: ServerSocket): Map<String, String> = emptyMap()
            override suspend fun awaitForeground() = Unit
            override fun finish(pending: PendingGoogleSignIn, callback: Map<String, String>): GoogleDriveTokens = error("unused")
        },
        backupGateway = object : BackupGateway {
            override suspend fun exportBackup(uriString: String): BackupSummary = BackupSummary(0, 0, 0, 0L)
            override suspend fun restoreBackup(uriString: String): RestoreResult = RestoreResult(0, true)
        },
        updateGateway = object : UpdateGateway {
            override fun checkForUpdate(currentVersion: String): UpdateCheckResult = UpdateCheckResult.UpToDate(currentVersion, currentVersion)
        },
        openExternalBrowser = {},
        driveNativeAuth = nativeAuth,
        driveUploadQueue = driveUploadQueue,
        ioDispatcher = Dispatchers.IO,
        mainDispatcher = Dispatchers.Unconfined,
    )

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    @Test
    fun nativeConnectSuccessConfiguresAccountAndBookConverterFolderWithoutAutoUpload() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeStore()
            val nativeAuth = FakeNativeAuth(
                authorizeBlock = { NativeDriveAuthResult.Authorized("tok-native") },
            )
            val controller = createController(scope, driveStore = driveStore, nativeAuth = nativeAuth)

            controller.connectGoogleDriveNative()
            waitUntil { controller.uiState.value.isDriveConnected && !controller.uiState.value.isDriveLoading }

            val state = controller.uiState.value
            assertEquals("native@example.com", state.driveEmail)
            assertEquals("BookConverter", state.driveFolderName)
            assertFalse(state.driveAutoUpload)
            assertEquals("Google Drive conectado com sucesso!", state.driveStatusMessage)
            assertNull(state.driveErrorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun nativeConnectCancelledDoesNotEnableAutoUploadAndShowsClearMessage() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeStore()
            val nativeAuth = FakeNativeAuth(
                authorizeBlock = { NativeDriveAuthResult.Cancelled },
            )
            val controller = createController(scope, driveStore = driveStore, nativeAuth = nativeAuth)

            controller.connectGoogleDriveNative()
            waitUntil { !controller.uiState.value.isDriveLoading && controller.uiState.value.driveErrorMessage != null }

            val state = controller.uiState.value
            assertFalse(state.isDriveConnected)
            assertFalse(state.driveAutoUpload)
            assertFalse(driveStore.autoUploadOnComplete)
            assertTrue(state.driveErrorMessage!!.contains("cancelada", ignoreCase = true))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun nativeConnectPlayServicesUnavailableAndConfigErrorShowClearGuidance() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeStore()
            val nativeAuth = FakeNativeAuth(
                authorizeBlock = {
                    NativeDriveAuthResult.PlayServicesUnavailable("Google Play Services indisponível neste aparelho.")
                },
            )
            val controller = createController(scope, driveStore = driveStore, nativeAuth = nativeAuth)

            controller.connectGoogleDriveNative()
            waitUntil { !controller.uiState.value.isDriveLoading && controller.uiState.value.driveErrorMessage != null }
            assertFalse(controller.uiState.value.isDriveConnected)
            assertEquals("Google Play Services indisponível neste aparelho.", controller.uiState.value.driveErrorMessage)

            nativeAuth.authorizeBlock = {
                NativeDriveAuthResult.ConfigurationError("Configuração OAuth Android ausente.")
            }
            controller.connectGoogleDriveNative()
            waitUntil {
                !controller.uiState.value.isDriveLoading &&
                    controller.uiState.value.driveErrorMessage == "Configuração OAuth Android ausente."
            }
            assertFalse(controller.uiState.value.isDriveConnected)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sendDriveTestFileReportsSuccessAndHandlesExpiredSession() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeStore(
                isConnected = true,
                accountEmail = "native@example.com",
                selectedFolderId = "fold-bc",
                selectedFolderName = "BookConverter",
            )
            val controller = createController(scope, driveStore = driveStore)
            waitUntil { controller.uiState.value.isDriveConnected }

            controller.sendDriveTestFile()
            waitUntil { !controller.uiState.value.isDriveTestingUpload && controller.uiState.value.driveStatusMessage != null }
            assertEquals(
                "Arquivo de teste enviado para BookConverter: bookconverter-teste.txt",
                controller.uiState.value.driveStatusMessage,
            )
            assertNull(controller.uiState.value.driveErrorMessage)

            driveStore.uploadTestFileBlock = { throw ProviderError(401, "Invalid", ErrorKind.SIGNED_OUT) }
            controller.sendDriveTestFile()
            waitUntil { !controller.uiState.value.isDriveTestingUpload && controller.uiState.value.driveErrorMessage != null }
            assertTrue(controller.uiState.value.driveErrorMessage!!.contains("Reconectar"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun observePendingUploadsExposesPermanentFailuresAndAffectedBookTitles() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val tasksFlow = MutableStateFlow(
                listOf(
                    DriveUploadTask(
                        id = 1L,
                        jobId = 10L,
                        bookId = 100L,
                        bookTitle = "Duna",
                        fileName = "duna.epub",
                        outputRevisionKey = "rev-1",
                        accountEmail = "native@example.com",
                        targetFolderId = "fold-bc",
                        targetFolderName = "BookConverter",
                        status = DriveUploadStatus.NEEDS_RECONNECT,
                        lastError = "Reconectar para enviar",
                        createdAt = 1000L,
                        updatedAt = 2000L,
                    ),
                    DriveUploadTask(
                        id = 2L,
                        jobId = 11L,
                        bookId = 101L,
                        bookTitle = "O Problema dos Três Corpos",
                        fileName = "tres-corpos.epub",
                        outputRevisionKey = "rev-2",
                        accountEmail = "native@example.com",
                        targetFolderId = "fold-bc",
                        targetFolderName = "BookConverter",
                        status = DriveUploadStatus.FAILED_PERMANENT,
                        lastError = "Arquivo original do livro não encontrado no aparelho.",
                        createdAt = 1001L,
                        updatedAt = 2001L,
                    ),
                ),
            )
            val queueGateway = object : DriveUploadQueueGateway {
                override fun observePendingTasks(): Flow<List<DriveUploadTask>> = tasksFlow
                override suspend fun reconcilePendingUploads() = Unit
                override suspend fun requeueAndSchedulePending() = Unit
                override suspend fun recreateFolderAndResume(): DriveFolder = DriveFolder("fold-bc", "BookConverter")
                override suspend fun disconnectAndCancelPending() = Unit
            }
            val driveStore = FakeStore(
                isConnected = true,
                accountEmail = "native@example.com",
                selectedFolderId = "fold-bc",
                selectedFolderName = "BookConverter",
            )
            val controller = createController(
                scope = scope,
                driveStore = driveStore,
                driveUploadQueue = queueGateway,
            )
            waitUntil {
                controller.uiState.value.driveNeedsReconnectCount == 1 &&
                    controller.uiState.value.drivePermanentFailuresCount == 1
            }

            val state = controller.uiState.value
            assertEquals(1, state.driveNeedsReconnectCount)
            assertEquals(1, state.drivePermanentFailuresCount)
            assertEquals(listOf("Duna"), state.driveReconnectBookTitles)
            assertEquals(listOf("O Problema dos Três Corpos"), state.drivePermanentFailureBookTitles)
            assertTrue(state.driveFolderInaccessibleBookTitles.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resolveDriveHealthBadgeNeverShowsConnectedWhileBlockedOrPermanentlyFailed() {
        val healthy = resolveDriveHealthBadge(SettingsUiState(isDriveConnected = true))
        assertTrue(healthy.isHealthy)
        assertEquals("Conectado", healthy.label)
        assertEquals(EditorialTone.Positive, healthy.tone)

        val needsReconnect = resolveDriveHealthBadge(
            SettingsUiState(isDriveConnected = true, driveNeedsReconnectCount = 1),
        )
        assertFalse(needsReconnect.isHealthy)
        assertEquals("Atenção", needsReconnect.label)
        assertEquals(EditorialTone.Danger, needsReconnect.tone)

        val folderInaccessible = resolveDriveHealthBadge(
            SettingsUiState(isDriveConnected = true, driveFolderInaccessibleCount = 2),
        )
        assertFalse(folderInaccessible.isHealthy)
        assertEquals("Atenção", folderInaccessible.label)
        assertEquals(EditorialTone.Danger, folderInaccessible.tone)

        val permanentFailure = resolveDriveHealthBadge(
            SettingsUiState(isDriveConnected = true, drivePermanentFailuresCount = 1),
        )
        assertFalse(permanentFailure.isHealthy)
        assertEquals("Atenção", permanentFailure.label)
        assertEquals(EditorialTone.Danger, permanentFailure.tone)

        assertEquals(
            "Duna, Fundação e mais 1",
            formatAffectedBooksSummary(listOf("Duna", "Fundação", "Neuromancer")),
        )
    }

    @Test
    fun observePendingUploadsRefiltersImmediatelyWhenDriveEmailLoadsOrChanges() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val tasksFlow = MutableStateFlow(
                listOf(
                    DriveUploadTask(
                        id = 1L,
                        jobId = 10L,
                        bookId = 1L,
                        bookTitle = "Duna",
                        fileName = "Duna-pt-BR.epub",
                        outputRevisionKey = "rev-a",
                        accountEmail = "alice@example.com",
                        targetFolderId = "fold-a",
                        targetFolderName = "BookConverter",
                        status = DriveUploadStatus.PENDING,
                        createdAt = 1000L,
                        updatedAt = 1000L,
                    ),
                    DriveUploadTask(
                        id = 2L,
                        jobId = 11L,
                        bookId = 2L,
                        bookTitle = "Fundação",
                        fileName = "Fundacao-pt-BR.epub",
                        outputRevisionKey = "rev-b",
                        accountEmail = "bob@example.com",
                        targetFolderId = "fold-b",
                        targetFolderName = "BookConverter",
                        status = DriveUploadStatus.NEEDS_RECONNECT,
                        createdAt = 1000L,
                        updatedAt = 1000L,
                    ),
                ),
            )
            val queueGateway = object : DriveUploadQueueGateway {
                override fun observePendingTasks(): Flow<List<DriveUploadTask>> = tasksFlow
                override suspend fun reconcilePendingUploads() = Unit
                override suspend fun requeueAndSchedulePending() = Unit
                override suspend fun recreateFolderAndResume(): DriveFolder = DriveFolder("id", "BookConverter")
                override suspend fun disconnectAndCancelPending() = Unit
            }
            val uiState = MutableStateFlow(SettingsUiState(isDriveConnected = true, driveEmail = ""))
            val helper = NativeDriveSettingsHelper(
                driveStore = FakeStore(),
                driveNativeAuth = FakeNativeAuth(),
                driveUploadQueue = queueGateway,
                ioDispatcher = Dispatchers.Unconfined,
            )

            helper.observePendingUploads(scope, uiState)
            waitUntil {
                uiState.value.drivePendingUploadsCount == 1 && uiState.value.driveNeedsReconnectCount == 1
            }

            // Email finishes loading as alice@example.com without any new Room emission
            uiState.value = uiState.value.copy(driveEmail = "alice@example.com")
            waitUntil {
                uiState.value.drivePendingUploadsCount == 1 && uiState.value.driveNeedsReconnectCount == 0
            }

            // Account switches to bob@example.com without any new Room emission
            uiState.value = uiState.value.copy(driveEmail = "bob@example.com")
            waitUntil {
                uiState.value.drivePendingUploadsCount == 0 &&
                    uiState.value.driveNeedsReconnectCount == 1 &&
                    uiState.value.driveReconnectBookTitles == listOf("Fundação")
            }
        } finally {
            scope.cancel()
        }
    }
}
