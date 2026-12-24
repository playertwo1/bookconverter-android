package io.github.playertwo1.bookconverter.ui.settings

import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.PendingGoogleSignIn
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.update.GitHubRelease
import io.github.playertwo1.bookconverter.core.update.UpdateCheckResult
import io.github.playertwo1.bookconverter.data.BackupSummary
import io.github.playertwo1.bookconverter.data.RestoreResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SettingsViewModelTest {

    private class FakeDriveStore(
        isConnected: Boolean = false,
        accountEmail: String? = null,
        override var selectedFolderName: String = DRIVE_ROOT_FOLDER_NAME,
        var selectedFolderId: String = DRIVE_ROOT_FOLDER_ID,
        override var autoUploadOnComplete: Boolean = false,
        override var clientId: String = "",
        var storedSecret: String = "",
        var listFoldersBlock: suspend (String) -> List<DriveFolder> = { emptyList() },
        var createFolderBlock: suspend (String, String) -> DriveFolder = { name, _ -> DriveFolder("new-id", name) },
        var onBlockingCall: (String) -> Unit = {},
    ) : DriveSettingsGateway {
        private var connectedBacking: Boolean = isConnected
        private var emailBacking: String? = accountEmail
        var readClientSecretCalls: Int = 0
        var savedTokens: GoogleDriveTokens? = null

        override val isConnected: Boolean
            get() {
                onBlockingCall("isConnected")
                return connectedBacking
            }

        override val accountEmail: String?
            get() {
                onBlockingCall("accountEmail")
                return emailBacking
            }

        override val hasClientSecret: Boolean
            get() = storedSecret.isNotBlank()

        override fun readClientSecret(): String {
            onBlockingCall("readClientSecret")
            readClientSecretCalls++
            return storedSecret
        }

        override fun writeClientSecret(secret: String) {
            onBlockingCall("writeClientSecret")
            storedSecret = secret.trim()
        }

        override fun saveTokens(tokens: GoogleDriveTokens) {
            onBlockingCall("saveTokens")
            savedTokens = tokens
            connectedBacking = true
            emailBacking = tokens.email
        }

        override fun setFolder(id: String, name: String) {
            selectedFolderId = id
            selectedFolderName = name
        }

        override fun clearAuth() {
            onBlockingCall("clearAuth")
            savedTokens = null
            connectedBacking = false
            emailBacking = null
        }

        override suspend fun listFolders(parentId: String): List<DriveFolder> = listFoldersBlock(parentId)
        override suspend fun createFolder(name: String, parentId: String): DriveFolder = createFolderBlock(name, parentId)
    }

    private class FakeHardcoverStore(
        var storedToken: String? = null,
        var onCall: (String) -> Unit = {},
    ) : HardcoverTokenGateway {
        override fun hasToken(): Boolean {
            onCall("hasToken")
            return !storedToken.isNullOrBlank()
        }

        override fun setToken(token: String?) {
            onCall("setToken")
            storedToken = token?.trim()?.ifEmpty { null }
        }
    }

    private class FakeDriveOAuth(
        var listenBlock: () -> ServerSocket = { ServerSocket(0) },
        var startBlock: (Int, String, String?) -> PendingGoogleSignIn = { port, clientId, secret ->
            PendingGoogleSignIn(
                url = "https://accounts.google.com/o/oauth2/v2/auth?port=$port",
                redirectUri = "http://127.0.0.1:$port/auth/callback",
                clientId = clientId,
                clientSecret = secret,
                state = "state-1",
                verifier = "verifier-1",
            )
        },
        var openBrowserBlock: (String) -> Unit = {},
        var awaitCallbackBlock: (ServerSocket) -> Map<String, String> = { mapOf("code" to "abc", "state" to "state-1") },
        var awaitForegroundBlock: suspend () -> Unit = {},
        var finishBlock: (PendingGoogleSignIn, Map<String, String>) -> GoogleDriveTokens = { pending, _ ->
            GoogleDriveTokens(
                clientId = pending.clientId,
                clientSecret = pending.clientSecret,
                accessToken = "access-tok",
                refreshToken = "refresh-tok",
                expiresAt = Long.MAX_VALUE,
                email = "reader@example.com",
            )
        },
    ) : DriveOAuthGateway {
        override fun listen(): ServerSocket = listenBlock()
        override fun start(port: Int, clientId: String, clientSecret: String?): PendingGoogleSignIn = startBlock(port, clientId, clientSecret)
        override fun openBrowser(url: String) = openBrowserBlock(url)
        override fun awaitCallback(server: ServerSocket): Map<String, String> = awaitCallbackBlock(server)
        override suspend fun awaitForeground() = awaitForegroundBlock()
        override fun finish(pending: PendingGoogleSignIn, callback: Map<String, String>): GoogleDriveTokens = finishBlock(pending, callback)
    }

    private class FakeBackupGateway(
        var exportBlock: suspend (String) -> BackupSummary = { BackupSummary(3, 1, 2, 1024L) },
        var restoreBlock: suspend (String) -> RestoreResult = { RestoreResult(5, true) },
    ) : BackupGateway {
        override suspend fun exportBackup(uriString: String): BackupSummary = exportBlock(uriString)
        override suspend fun restoreBackup(uriString: String): RestoreResult = restoreBlock(uriString)
    }

    private class FakeUpdateGateway(
        var checkBlock: (String) -> UpdateCheckResult = { UpdateCheckResult.UpToDate(it, "v1.2.1") },
    ) : UpdateGateway {
        override fun checkForUpdate(currentVersion: String): UpdateCheckResult = checkBlock(currentVersion)
    }

    private fun createController(
        scope: CoroutineScope,
        driveStore: FakeDriveStore = FakeDriveStore(),
        hardcoverStore: FakeHardcoverStore = FakeHardcoverStore(),
        driveOAuth: FakeDriveOAuth = FakeDriveOAuth(),
        backupGateway: FakeBackupGateway = FakeBackupGateway(),
        updateGateway: FakeUpdateGateway = FakeUpdateGateway(),
        openExternalBrowser: (String) -> Unit = {},
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): SettingsController = SettingsController(
        scope = scope,
        appVersion = "1.2.1",
        driveStore = driveStore,
        hardcoverStore = hardcoverStore,
        driveOAuth = driveOAuth,
        backupGateway = backupGateway,
        updateGateway = updateGateway,
        openExternalBrowser = openExternalBrowser,
        ioDispatcher = ioDispatcher,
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
    fun initialStateExposesHasDriveClientSecretWithoutDecryptingSecret() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeDriveStore(
                clientId = "cid-123",
                storedSecret = "super-secret-value",
            )
            val controller = createController(scope, driveStore = driveStore)
            waitUntil { controller.uiState.value.driveClientId == "cid-123" }

            val state = controller.uiState.value
            assertTrue("hasDriveClientSecret must be true when a secret is stored", state.hasDriveClientSecret)
            assertEquals("cid-123", state.driveClientId)
            assertEquals("Secret must not be decrypted during initialization", 0, driveStore.readClientSecretCalls)
            assertFalse(
                "SettingsUiState must never contain plaintext secret in toString()",
                state.toString().contains("super-secret-value"),
            )
            val fieldNames = SettingsUiState::class.java.declaredFields.map { it.name }
            assertFalse("SettingsUiState must not declare a driveClientSecret field", fieldNames.contains("driveClientSecret"))
            assertFalse("SettingsUiState must not declare a hardcoverToken field", fieldNames.contains("hardcoverToken"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun hardcoverTokenSaveClearAndRemoveTransitions() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val hardcoverStore = FakeHardcoverStore()
            val controller = createController(scope, hardcoverStore = hardcoverStore)

            assertFalse(controller.uiState.value.hasHardcoverToken)
            assertFalse(controller.saveHardcoverToken("   "))
            assertFalse(controller.uiState.value.hasHardcoverToken)

            assertTrue(controller.saveHardcoverToken("  hc_token_123  "))
            waitUntil { controller.uiState.value.hasHardcoverToken }
            assertEquals("hc_token_123", hardcoverStore.storedToken)
            assertTrue(controller.uiState.value.hasHardcoverToken)
            assertEquals("Token da Hardcover salvo.", controller.uiState.value.hardcoverStatusMessage)

            controller.clearHardcoverStatus()
            assertNull(controller.uiState.value.hardcoverStatusMessage)

            controller.removeHardcoverToken()
            waitUntil { !controller.uiState.value.hasHardcoverToken && controller.uiState.value.hardcoverStatusMessage != null }
            assertNull(hardcoverStore.storedToken)
            assertFalse(controller.uiState.value.hasHardcoverToken)
            assertEquals("Token da Hardcover removido.", controller.uiState.value.hardcoverStatusMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun connectGoogleDriveKeepsStoredSecretWhenInputIsBlank() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val capturedSecret = AtomicReference<String?>(null)
            val driveStore = FakeDriveStore(
                clientId = "client-1.apps.googleusercontent.com",
                storedSecret = "stored-secret-xyz",
            )
            val oauth = FakeDriveOAuth(
                startBlock = { port, clientId, secret ->
                    capturedSecret.set(secret)
                    PendingGoogleSignIn(
                        url = "https://accounts.google.com/o/oauth2/v2/auth?port=$port",
                        redirectUri = "http://127.0.0.1:$port/auth/callback",
                        clientId = clientId,
                        clientSecret = secret,
                        state = "s1",
                        verifier = "v1",
                    )
                },
            )
            val controller = createController(scope, driveStore = driveStore, driveOAuth = oauth)
            waitUntil { controller.uiState.value.driveClientId == "client-1.apps.googleusercontent.com" }

            controller.connectGoogleDrive(typedClientSecret = "")
            waitUntil { controller.uiState.value.isDriveConnected && !controller.uiState.value.isDriveLoading }

            assertEquals("stored-secret-xyz", capturedSecret.get())
            assertEquals("stored-secret-xyz", driveStore.storedSecret)
            assertTrue(controller.uiState.value.hasDriveClientSecret)
            assertEquals("reader@example.com", controller.uiState.value.driveEmail)
            assertEquals("Google Drive conectado com sucesso!", controller.uiState.value.driveStatusMessage)
            assertNull(controller.uiState.value.driveErrorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun connectGoogleDriveReplacesStoredSecretWhenTyped() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val capturedSecret = AtomicReference<String?>(null)
            val driveStore = FakeDriveStore(
                clientId = "client-1.apps.googleusercontent.com",
                storedSecret = "old-secret",
            )
            val oauth = FakeDriveOAuth(
                startBlock = { port, clientId, secret ->
                    capturedSecret.set(secret)
                    PendingGoogleSignIn(
                        url = "https://accounts.google.com/o/oauth2/v2/auth?port=$port",
                        redirectUri = "http://127.0.0.1:$port/auth/callback",
                        clientId = clientId,
                        clientSecret = secret,
                        state = "s1",
                        verifier = "v1",
                    )
                },
            )
            val controller = createController(scope, driveStore = driveStore, driveOAuth = oauth)
            waitUntil { controller.uiState.value.driveClientId == "client-1.apps.googleusercontent.com" }

            controller.connectGoogleDrive(typedClientSecret = "  new-secret-999  ")
            waitUntil { controller.uiState.value.isDriveConnected && !controller.uiState.value.isDriveLoading }

            assertEquals("new-secret-999", capturedSecret.get())
            assertEquals("new-secret-999", driveStore.storedSecret)
            assertTrue(controller.uiState.value.hasDriveClientSecret)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelDriveSignInClosesSocketAndSetsNoErrorBanner() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val socketOpened = CountDownLatch(1)
            val socketRef = AtomicReference<ServerSocket?>(null)
            val driveStore = FakeDriveStore(clientId = "client-1.apps.googleusercontent.com")
            val oauth = FakeDriveOAuth(
                listenBlock = {
                    ServerSocket(0).also { socketRef.set(it) }
                },
                awaitCallbackBlock = { server ->
                    socketOpened.countDown()
                    try {
                        server.accept()
                        emptyMap()
                    } catch (e: SocketException) {
                        throw e
                    }
                },
            )
            val controller = createController(scope, driveStore = driveStore, driveOAuth = oauth)
            waitUntil { controller.uiState.value.driveClientId == "client-1.apps.googleusercontent.com" }

            controller.connectGoogleDrive("")
            assertTrue("OAuth listener should start accepting", socketOpened.await(3, TimeUnit.SECONDS))
            assertTrue(controller.uiState.value.isDriveLoading)

            controller.cancelDriveSignIn()
            waitUntil { !controller.uiState.value.isDriveLoading }

            assertTrue("ServerSocket must be closed on cancel", socketRef.get()!!.isClosed)
            assertNull("Cancellation must not show an error banner", controller.uiState.value.driveErrorMessage)
            assertFalse(controller.uiState.value.isDriveConnected)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun clearClosesActiveOAuthSocketWithoutError() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val socketOpened = CountDownLatch(1)
            val socketRef = AtomicReference<ServerSocket?>(null)
            val driveStore = FakeDriveStore(clientId = "client-1.apps.googleusercontent.com")
            val oauth = FakeDriveOAuth(
                listenBlock = { ServerSocket(0).also { socketRef.set(it) } },
                awaitCallbackBlock = { server ->
                    socketOpened.countDown()
                    server.accept()
                    emptyMap()
                },
            )
            val controller = createController(scope, driveStore = driveStore, driveOAuth = oauth)
            waitUntil { controller.uiState.value.driveClientId == "client-1.apps.googleusercontent.com" }

            controller.connectGoogleDrive("")
            assertTrue(socketOpened.await(3, TimeUnit.SECONDS))

            controller.clear()
            assertTrue("ServerSocket must be closed on onCleared()/clear()", socketRef.get()!!.isClosed)
            assertNull(controller.uiState.value.driveErrorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unexpectedSocketExceptionOnOpenListenerOrFinishSetsDriveErrorMessage() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeDriveStore(clientId = "client-1.apps.googleusercontent.com")
            val openListenerOAuth = FakeDriveOAuth(
                awaitCallbackBlock = { server ->
                    assertFalse("ServerSocket should still be open for unexpected error", server.isClosed)
                    throw SocketException("Broken pipe")
                },
            )
            val controller1 = createController(scope, driveStore = driveStore, driveOAuth = openListenerOAuth)
            waitUntil { controller1.uiState.value.driveClientId == "client-1.apps.googleusercontent.com" }

            controller1.connectGoogleDrive("")
            waitUntil { !controller1.uiState.value.isDriveLoading && controller1.uiState.value.driveErrorMessage != null }

            assertEquals("Falha ao conectar: Broken pipe", controller1.uiState.value.driveErrorMessage)
            assertFalse(controller1.uiState.value.isDriveConnected)

            val finishSocketErrorOAuth = FakeDriveOAuth(
                finishBlock = { _, _ -> throw SocketException("Connection reset") },
            )
            val controller2 = createController(scope, driveStore = driveStore, driveOAuth = finishSocketErrorOAuth)
            waitUntil { controller2.uiState.value.driveClientId == "client-1.apps.googleusercontent.com" }

            controller2.connectGoogleDrive("")
            waitUntil { !controller2.uiState.value.isDriveLoading && controller2.uiState.value.driveErrorMessage != null }

            assertEquals("Falha ao conectar: Connection reset", controller2.uiState.value.driveErrorMessage)
            assertFalse(controller2.uiState.value.isDriveConnected)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationExceptionPropagatesWithoutSettingErrorInFolderLoading() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val loadingStarted = CountDownLatch(1)
            val driveStore = FakeDriveStore(
                isConnected = true,
                listFoldersBlock = {
                    loadingStarted.countDown()
                    delay(10_000L)
                    emptyList()
                },
            )
            val controller = createController(scope, driveStore = driveStore)

            controller.openFolderPicker()
            assertTrue(loadingStarted.await(3, TimeUnit.SECONDS))
            assertTrue(controller.uiState.value.isFoldersLoading)

            controller.dismissFolderPicker()
            delay(50L)

            assertFalse(controller.uiState.value.showFolderDialog)
            assertFalse(controller.uiState.value.isFoldersLoading)
            assertNull("Cancelling folder load must not surface foldersError", controller.uiState.value.foldersError)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationExceptionPropagatesInOAuthForegroundWait() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeDriveStore(clientId = "client-1.apps.googleusercontent.com")
            val oauth = FakeDriveOAuth(
                awaitForegroundBlock = {
                    throw CancellationException("Simulated lifecycle cancellation")
                },
            )
            val controller = createController(scope, driveStore = driveStore, driveOAuth = oauth)
            waitUntil { controller.uiState.value.driveClientId == "client-1.apps.googleusercontent.com" }

            controller.connectGoogleDrive("")
            waitUntil { !controller.uiState.value.isDriveLoading }

            assertNull("CancellationException must not set driveErrorMessage", controller.uiState.value.driveErrorMessage)
            assertFalse(controller.uiState.value.isDriveConnected)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun folderPickerNavigationAndCreationUpdatesSelectedFolder() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeDriveStore(
                isConnected = true,
                listFoldersBlock = { parentId ->
                    when (parentId) {
                        DRIVE_ROOT_FOLDER_ID -> listOf(DriveFolder("books-id", "Livros"))
                        "books-id" -> listOf(DriveFolder("scifi-id", "Ficção"))
                        else -> emptyList()
                    }
                },
                createFolderBlock = { name, parentId ->
                    assertEquals("books-id", parentId)
                    DriveFolder("created-id", name)
                },
            )
            val controller = createController(scope, driveStore = driveStore)

            controller.openFolderPicker()
            waitUntil { !controller.uiState.value.isFoldersLoading && controller.uiState.value.foldersList.size == 1 }
            assertEquals("Livros", controller.uiState.value.foldersList.first().name)

            controller.navigateToFolder(DriveFolder("books-id", "Livros"))
            waitUntil {
                !controller.uiState.value.isFoldersLoading &&
                    controller.uiState.value.currentBrowseId == "books-id" &&
                    controller.uiState.value.foldersList.firstOrNull()?.id == "scifi-id"
            }

            val createdCallbackFired = AtomicBoolean(false)
            controller.createDriveFolder("  Traduzidos  ") { createdCallbackFired.set(true) }
            waitUntil { !controller.uiState.value.isCreatingFolder && !controller.uiState.value.showFolderDialog }

            assertTrue(createdCallbackFired.get())
            assertEquals("Traduzidos", controller.uiState.value.driveFolderName)
            assertEquals("created-id", driveStore.selectedFolderId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backupExportRestoreAndCancellationBehavior() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val backupGateway = FakeBackupGateway(
                exportBlock = { BackupSummary(booksCount = 4, seriesCount = 2, jobsCount = 3, sizeBytes = 2048L) },
                restoreBlock = { RestoreResult(restoredBooks = 4, dbRestored = true) },
            )
            val controller = createController(scope, backupGateway = backupGateway)

            controller.exportBackup("content://backup/export.zip")
            waitUntil { !controller.uiState.value.isBackupLoading && controller.uiState.value.backupStatusMessage != null }
            assertEquals("Backup salvo: 4 livros, 2 séries, 3 traduções", controller.uiState.value.backupStatusMessage)
            assertNull(controller.uiState.value.backupErrorMessage)

            controller.restoreBackup("content://backup/restore.zip")
            waitUntil {
                !controller.uiState.value.isBackupLoading &&
                    controller.uiState.value.backupStatusMessage == "Restaurado: 4 livros e banco de dados."
            }
            assertNull(controller.uiState.value.backupErrorMessage)

            backupGateway.exportBlock = { throw CancellationException("cancelled export") }
            controller.exportBackup("content://backup/cancelled.zip")
            waitUntil { !controller.uiState.value.isBackupLoading }
            assertNull("CancellationException must not set backupErrorMessage", controller.uiState.value.backupErrorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun updateCheckAndExternalBrowserFallbackTransitions() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val release = GitHubRelease(
                tagName = "v1.3.0",
                name = "v1.3.0",
                releaseNotes = "Melhorias",
                htmlUrl = "https://github.com/playertwo1/bookconverter-android/releases/tag/v1.3.0",
                apkDownloadUrl = "https://github.com/playertwo1/bookconverter-android/releases/download/v1.3.0/app.apk",
            )
            val updateGateway = FakeUpdateGateway(
                checkBlock = { UpdateCheckResult.UpdateAvailable(it, release) },
            )
            val controller = createController(
                scope = scope,
                updateGateway = updateGateway,
                openExternalBrowser = { throw IllegalStateException("No browser") },
            )

            controller.checkForUpdate()
            waitUntil { !controller.uiState.value.isCheckingUpdate && controller.uiState.value.updateResult != null }
            assertTrue(controller.uiState.value.updateResult is UpdateCheckResult.UpdateAvailable)

            controller.openExternalUrl(release.htmlUrl)
            val failed = controller.uiState.value.updateResult as UpdateCheckResult.Failed
            assertEquals("Não foi possível abrir o navegador.", failed.message)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun disconnectDriveAndProviderErrorTransitions() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val driveStore = FakeDriveStore(
                isConnected = true,
                accountEmail = "user@example.com",
                clientId = "cid-1",
            )
            val providerError = ProviderError(401, "Acesso negado", ErrorKind.SIGNED_OUT)
            val oauth = FakeDriveOAuth(
                finishBlock = { _, _ -> throw providerError },
            )
            val controller = createController(scope, driveStore = driveStore, driveOAuth = oauth)
            waitUntil { controller.uiState.value.isDriveConnected && controller.uiState.value.driveClientId == "cid-1" }

            controller.setDriveAutoUpload(true)
            assertTrue(controller.uiState.value.driveAutoUpload)
            assertTrue(driveStore.autoUploadOnComplete)

            controller.disconnectDrive()
            waitUntil { !controller.uiState.value.isDriveConnected && controller.uiState.value.driveStatusMessage != null }
            assertFalse(controller.uiState.value.isDriveConnected)
            assertEquals("", controller.uiState.value.driveEmail)
            assertEquals("Google Drive desconectado.", controller.uiState.value.driveStatusMessage)

            controller.connectGoogleDrive("")
            waitUntil { !controller.uiState.value.isDriveLoading && controller.uiState.value.driveErrorMessage != null }
            assertEquals(providerError.userMessage, controller.uiState.value.driveErrorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun initTokenWritesAndDriveAuthPersistenceRunOnIoDispatcher() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-settings-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorded = CopyOnWriteArrayList<Pair<String, String>>()
            val driveStore = FakeDriveStore(
                isConnected = true,
                accountEmail = "user@example.com",
                clientId = "cid-io",
                storedSecret = "init-secret",
                onBlockingCall = { op -> recorded += op to Thread.currentThread().name },
            )
            val hardcoverStore = FakeHardcoverStore(
                storedToken = "initial-hc",
                onCall = { op -> recorded += op to Thread.currentThread().name },
            )

            val controller = createController(
                scope = scope,
                driveStore = driveStore,
                hardcoverStore = hardcoverStore,
                ioDispatcher = ioDispatcher,
            )
            waitUntil { controller.uiState.value.isDriveConnected && controller.uiState.value.hasHardcoverToken }

            assertTrue(controller.saveHardcoverToken("new-hc"))
            waitUntil { hardcoverStore.storedToken == "new-hc" }

            controller.removeHardcoverToken()
            waitUntil { hardcoverStore.storedToken == null && !controller.uiState.value.hasHardcoverToken }

            controller.disconnectDrive()
            waitUntil { !controller.uiState.value.isDriveConnected }

            controller.connectGoogleDrive("new-drive-secret")
            waitUntil { controller.uiState.value.isDriveConnected && !controller.uiState.value.isDriveLoading }

            assertTrue(recorded.isNotEmpty())
            assertTrue(
                "Expected all store operations to run on test-settings-io, got: $recorded",
                recorded.all { (_, threadName) -> threadName.startsWith("test-settings-io") },
            )
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun disconnectDriveDeduplicatesConcurrentCalls() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-disconnect-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val clearCalls = AtomicInteger(0)
            val driveStore = FakeDriveStore(
                isConnected = true,
                accountEmail = "user@example.com",
                onBlockingCall = { op ->
                    if (op == "clearAuth") {
                        clearCalls.incrementAndGet()
                        entered.countDown()
                        release.await(3, TimeUnit.SECONDS)
                    }
                },
            )
            val controller = createController(scope, driveStore = driveStore, ioDispatcher = ioDispatcher)
            waitUntil { controller.uiState.value.isDriveConnected }

            controller.disconnectDrive()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            controller.disconnectDrive()
            release.countDown()

            waitUntil { !controller.uiState.value.isDriveConnected }
            assertEquals("Duplicate disconnectDrive while in-flight must be ignored", 1, clearCalls.get())
        } finally {
            scope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun restoreBackupEmitsOneShotCompletionEventOnSuccessAndNotOnFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val backupGateway = FakeBackupGateway(
                restoreBlock = { RestoreResult(restoredBooks = 3, dbRestored = true) },
            )
            val controller = createController(scope, backupGateway = backupGateway)
            val receivedEvents = mutableListOf<String>()
            val collectorJob = scope.launch {
                controller.restoreCompletedEvents.collect { receivedEvents += it }
            }

            controller.restoreBackup("content://backup/good.zip")
            waitUntil { !controller.uiState.value.isBackupLoading && receivedEvents.size == 1 }
            assertEquals(listOf("Restaurado: 3 livros e banco de dados."), receivedEvents)

            backupGateway.restoreBlock = { throw IllegalStateException("Arquivo de banco de dados corrompido") }
            controller.restoreBackup("content://backup/corrupt.zip")
            waitUntil { !controller.uiState.value.isBackupLoading && controller.uiState.value.backupErrorMessage != null }
            assertEquals(1, receivedEvents.size)
            assertEquals("Arquivo de banco de dados corrompido", controller.uiState.value.backupErrorMessage)

            backupGateway.restoreBlock = { throw CancellationException("cancelled restore") }
            controller.restoreBackup("content://backup/cancelled.zip")
            waitUntil { !controller.uiState.value.isBackupLoading }
            assertEquals(1, receivedEvents.size)

            collectorJob.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun confirmSelectedFolderIgnoresCallWhileLoadingCreatingOrOnError() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val listEntered = CountDownLatch(1)
            val listRelease = CountDownLatch(1)
            val createEntered = CountDownLatch(1)
            val createRelease = CountDownLatch(1)
            var shouldFailList = false
            val driveStore = FakeDriveStore(
                isConnected = true,
                selectedFolderId = DRIVE_ROOT_FOLDER_ID,
                selectedFolderName = DRIVE_ROOT_FOLDER_NAME,
                listFoldersBlock = { parentId ->
                    if (shouldFailList) {
                        throw IllegalStateException("Falha de rede")
                    }
                    if (parentId == "sub-1") {
                        listEntered.countDown()
                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                            listRelease.await(3, TimeUnit.SECONDS)
                        }
                    }
                    listOf(DriveFolder("sub-1", "Livros"))
                },
                createFolderBlock = { name, _ ->
                    createEntered.countDown()
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        createRelease.await(3, TimeUnit.SECONDS)
                    }
                    DriveFolder("created-1", name)
                },
            )
            val controller = createController(scope, driveStore = driveStore)
            waitUntil { controller.uiState.value.isDriveConnected }

            controller.openFolderPicker()
            waitUntil { controller.uiState.value.showFolderDialog && !controller.uiState.value.isFoldersLoading }

            // Navigate into sub-1 while load is blocked -> confirmSelectedFolder must be ignored.
            controller.navigateToFolder(DriveFolder("sub-1", "Livros"))
            assertTrue(listEntered.await(3, TimeUnit.SECONDS))
            assertTrue(controller.uiState.value.isFoldersLoading)
            controller.confirmSelectedFolder()
            assertTrue("Dialog must remain open while loading", controller.uiState.value.showFolderDialog)
            assertEquals(DRIVE_ROOT_FOLDER_ID, driveStore.selectedFolderId)

            listRelease.countDown()
            waitUntil { !controller.uiState.value.isFoldersLoading }

            // While creating a folder -> confirmSelectedFolder must be ignored.
            controller.createDriveFolder("Nova")
            assertTrue(createEntered.await(3, TimeUnit.SECONDS))
            assertTrue(controller.uiState.value.isCreatingFolder)
            controller.confirmSelectedFolder()
            assertTrue("Dialog must remain open while creating folder", controller.uiState.value.showFolderDialog)
            assertEquals(DRIVE_ROOT_FOLDER_ID, driveStore.selectedFolderId)

            createRelease.countDown()
            waitUntil { !controller.uiState.value.isCreatingFolder && !controller.uiState.value.showFolderDialog }
            assertEquals("created-1", driveStore.selectedFolderId)

            // Re-open with failing listFolders -> confirmSelectedFolder must be ignored on error.
            shouldFailList = true
            controller.openFolderPicker()
            waitUntil { !controller.uiState.value.isFoldersLoading && controller.uiState.value.foldersError != null }
            controller.confirmSelectedFolder()
            assertTrue("Dialog must remain open on error", controller.uiState.value.showFolderDialog)
            assertEquals("created-1", driveStore.selectedFolderId)

            // Retry succeeds -> confirmSelectedFolder persists and closes.
            shouldFailList = false
            controller.retryLoadFolders()
            waitUntil { !controller.uiState.value.isFoldersLoading && controller.uiState.value.foldersError == null }
            controller.confirmSelectedFolder()
            assertFalse(controller.uiState.value.showFolderDialog)
            assertEquals(DRIVE_ROOT_FOLDER_ID, driveStore.selectedFolderId)
        } finally {
            scope.cancel()
        }
    }
}
