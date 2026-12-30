package io.github.playertwo1.bookconverter.ui.settings

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.withStateAtLeast
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveAuth
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.PendingGoogleSignIn
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_ENABLED
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_PARAGRAPHS
import io.github.playertwo1.bookconverter.core.translate.clampSlidingWindowParagraphs
import io.github.playertwo1.bookconverter.core.update.GitHubUpdateChecker
import io.github.playertwo1.bookconverter.core.update.UpdateCheckResult
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.BackupManager
import io.github.playertwo1.bookconverter.data.BackupSummary
import io.github.playertwo1.bookconverter.data.CachedBookSummary
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import io.github.playertwo1.bookconverter.data.DriveUploadTask
import io.github.playertwo1.bookconverter.data.GoogleDriveSettings
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentMode
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentSettings
import io.github.playertwo1.bookconverter.data.NativeDriveAuthClient
import io.github.playertwo1.bookconverter.data.NativeDriveAuthResult
import io.github.playertwo1.bookconverter.data.NativeDriveConnection
import io.github.playertwo1.bookconverter.data.PlayServicesDriveAuthClient
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.RestoreResult
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.ThemePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException

const val DRIVE_ROOT_FOLDER_ID = "root"
const val DRIVE_ROOT_FOLDER_NAME = "Meu Drive (raiz)"

/**
 * Immutable UI state for [SettingsScreen].
 * Never holds plaintext secrets or tokens — only boolean presence flags and non-secret metadata.
 */
data class SettingsUiState(
    val appVersion: String = "",
    val hasHardcoverToken: Boolean = false,
    val hardcoverStatusMessage: String? = null,
    val isDriveConnected: Boolean = false,
    val driveEmail: String = "",
    val driveFolderName: String = DRIVE_ROOT_FOLDER_NAME,
    val driveAutoUpload: Boolean = false,
    val driveClientId: String = "",
    val hasDriveClientSecret: Boolean = false,
    val hasLegacyDriveCredentials: Boolean = false,
    val drivePendingUploadsCount: Int = 0,
    val driveNeedsReconnectCount: Int = 0,
    val driveFolderInaccessibleCount: Int = 0,
    val driveFailedUploadsCount: Int = 0,
    val drivePermanentFailuresCount: Int = 0,
    val driveReconnectBookTitles: List<String> = emptyList(),
    val driveFolderInaccessibleBookTitles: List<String> = emptyList(),
    val drivePermanentFailureBookTitles: List<String> = emptyList(),
    val isDriveUploadingPending: Boolean = false,
    val isDriveLoading: Boolean = false,
    val isDriveTestingUpload: Boolean = false,
    val driveStatusMessage: String? = null,
    val driveErrorMessage: String? = null,
    val showFolderDialog: Boolean = false,
    val currentBrowseId: String = DRIVE_ROOT_FOLDER_ID,
    val currentBrowseName: String = DRIVE_ROOT_FOLDER_NAME,
    val folderNavStack: List<Pair<String, String>> = emptyList(),
    val isFoldersLoading: Boolean = false,
    val isCreatingFolder: Boolean = false,
    val foldersError: String? = null,
    val foldersList: List<DriveFolder> = emptyList(),
    val isBackupLoading: Boolean = false,
    val backupLoadingMessage: String = "",
    val backupStatusMessage: String? = null,
    val backupErrorMessage: String? = null,
    val isCheckingUpdate: Boolean = false,
    val updateResult: UpdateCheckResult? = null,
    val useTranslationCacheByDefault: Boolean = true,
    val useSlidingWindowContextByDefault: Boolean = DEFAULT_SLIDING_WINDOW_ENABLED,
    val slidingWindowParagraphLimit: Int = DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
    val cachedEntriesCount: Int = 0,
    val cachedBooks: List<CachedBookSummary> = emptyList(),
    val isClearingCache: Boolean = false,
    val cacheStatusMessage: String? = null,
    val metadataEnrichmentMode: MetadataEnrichmentMode = MetadataEnrichmentMode.UNDECIDED,
)

internal interface DriveSettingsGateway {
    val isConnected: Boolean
    val accountEmail: String?
    val selectedFolderName: String
    var autoUploadOnComplete: Boolean
    var clientId: String
    val hasClientSecret: Boolean
    val hasLegacyCredentials: Boolean get() = false
    fun clearLegacyCredentials() {}
    fun readClientSecret(): String
    fun writeClientSecret(secret: String)
    fun saveTokens(tokens: GoogleDriveTokens)
    fun setFolder(id: String, name: String)
    fun clearAuth()
    suspend fun listFolders(parentId: String): List<DriveFolder>
    suspend fun createFolder(name: String, parentId: String): DriveFolder
    suspend fun connectNativeAccount(accessToken: String): NativeDriveConnection = throw UnsupportedOperationException("connectNativeAccount not implemented")
    suspend fun uploadTestFile(): DriveUploadedFile = throw UnsupportedOperationException("uploadTestFile not implemented")
}

internal interface DriveNativeAuthGateway {
    suspend fun authorize(accountName: String? = null): NativeDriveAuthResult
    fun parseActivityResult(resultCode: Int, data: Intent?): NativeDriveAuthResult
}

internal interface DriveUploadQueueGateway {
    fun observePendingTasks(): Flow<List<DriveUploadTask>>
    suspend fun reconcilePendingUploads()
    suspend fun requeueAndSchedulePending()
    suspend fun recreateFolderAndResume(): DriveFolder
    suspend fun disconnectAndCancelPending()
}

internal object NoOpDriveUploadQueueGateway : DriveUploadQueueGateway {
    override fun observePendingTasks(): Flow<List<DriveUploadTask>> = flowOf(emptyList())
    override suspend fun reconcilePendingUploads() = Unit
    override suspend fun requeueAndSchedulePending() = Unit
    override suspend fun recreateFolderAndResume(): DriveFolder = throw UnsupportedOperationException("recreateFolderAndResume not implemented")
    override suspend fun disconnectAndCancelPending() = Unit
}

internal object NoOpDriveNativeAuthGateway : DriveNativeAuthGateway {
    override suspend fun authorize(accountName: String?): NativeDriveAuthResult = NativeDriveAuthResult.Failed("Autorização nativa indisponível.")

    override fun parseActivityResult(resultCode: Int, data: Intent?): NativeDriveAuthResult = NativeDriveAuthResult.Cancelled
}

internal interface HardcoverTokenGateway {
    fun hasToken(): Boolean
    fun setToken(token: String?)
}

internal interface DriveOAuthGateway {
    fun listen(): ServerSocket
    fun start(port: Int, clientId: String, clientSecret: String?): PendingGoogleSignIn
    fun openBrowser(url: String)
    fun awaitCallback(server: ServerSocket): Map<String, String>
    suspend fun awaitForeground()
    fun finish(pending: PendingGoogleSignIn, callback: Map<String, String>): GoogleDriveTokens
}

internal interface BackupGateway {
    suspend fun exportBackup(uriString: String): BackupSummary
    suspend fun restoreBackup(uriString: String): RestoreResult
}

internal interface UpdateGateway {
    fun checkForUpdate(currentVersion: String): UpdateCheckResult
}

internal interface TranslationCacheGateway {
    var useCacheByDefault: Boolean
    var useSlidingWindowByDefault: Boolean
        get() = DEFAULT_SLIDING_WINDOW_ENABLED
        set(_) {}
    var slidingWindowParagraphLimit: Int
        get() = DEFAULT_SLIDING_WINDOW_PARAGRAPHS
        set(_) {}
    fun observeEntryCount(): Flow<Int>
    fun observeCachedBooks(): Flow<List<CachedBookSummary>>
    suspend fun clearAll()
    suspend fun clearForBook(bookId: Long)
}

internal object NoOpTranslationCacheGateway : TranslationCacheGateway {
    override var useCacheByDefault: Boolean = true
    override fun observeEntryCount(): Flow<Int> = flowOf(0)
    override fun observeCachedBooks(): Flow<List<CachedBookSummary>> = flowOf(emptyList())
    override suspend fun clearAll() = Unit
    override suspend fun clearForBook(bookId: Long) = Unit
}

private data class InitialSettingsSnapshot(
    val hasHardcoverToken: Boolean,
    val isDriveConnected: Boolean,
    val driveEmail: String,
    val driveFolderName: String,
    val driveAutoUpload: Boolean,
    val driveClientId: String,
    val hasDriveClientSecret: Boolean,
    val hasLegacyDriveCredentials: Boolean,
    val useTranslationCacheByDefault: Boolean,
    val useSlidingWindowContextByDefault: Boolean,
    val slidingWindowParagraphLimit: Int,
)

internal class SettingsController(
    private val scope: CoroutineScope,
    private val appVersion: String,
    private val driveStore: DriveSettingsGateway,
    private val hardcoverStore: HardcoverTokenGateway,
    private val driveOAuth: DriveOAuthGateway,
    private val backupGateway: BackupGateway,
    private val updateGateway: UpdateGateway,
    private val openExternalBrowser: (String) -> Unit,
    private val translationCache: TranslationCacheGateway = NoOpTranslationCacheGateway,
    private val driveNativeAuth: DriveNativeAuthGateway = NoOpDriveNativeAuthGateway,
    private val driveUploadQueue: DriveUploadQueueGateway = NoOpDriveUploadQueueGateway,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val _uiState = MutableStateFlow(SettingsUiState(appVersion = appVersion))
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _restoreCompletedEvents = Channel<String>(Channel.BUFFERED)
    val restoreCompletedEvents: Flow<String> = _restoreCompletedEvents.receiveAsFlow()

    private val _driveResolutionEvents = Channel<PendingIntent>(Channel.BUFFERED)
    val driveResolutionEvents: Flow<PendingIntent> = _driveResolutionEvents.receiveAsFlow()

    @Volatile
    private var driveServerListener: ServerSocket? = null
    private var driveSignInJob: Job? = null
    private var driveDisconnectJob: Job? = null
    private var folderLoadJob: Job? = null
    private var folderLoadSeq: Long = 0L

    private var hardcoverDirty = false
    private var driveAuthDirty = false
    private var driveClientIdDirty = false
    private var driveAutoUploadDirty = false
    private var driveFolderDirty = false
    private var cacheDefaultDirty = false
    private var slidingWindowDefaultDirty = false
    private var slidingWindowLimitDirty = false

    private val nativeDriveHelper = NativeDriveSettingsHelper(
        driveStore = driveStore,
        driveNativeAuth = driveNativeAuth,
        driveUploadQueue = driveUploadQueue,
        ioDispatcher = ioDispatcher,
    )

    init {
        scope.launch {
            val loaded = withContext(ioDispatcher) {
                val connected = driveStore.isConnected
                InitialSettingsSnapshot(
                    hasHardcoverToken = hardcoverStore.hasToken(),
                    isDriveConnected = connected,
                    driveEmail = if (connected) driveStore.accountEmail ?: "Conectado" else "",
                    driveFolderName = driveStore.selectedFolderName,
                    driveAutoUpload = driveStore.autoUploadOnComplete,
                    driveClientId = driveStore.clientId,
                    hasDriveClientSecret = driveStore.hasClientSecret,
                    hasLegacyDriveCredentials = driveStore.hasLegacyCredentials,
                    useTranslationCacheByDefault = translationCache.useCacheByDefault,
                    useSlidingWindowContextByDefault = translationCache.useSlidingWindowByDefault,
                    slidingWindowParagraphLimit = translationCache.slidingWindowParagraphLimit,
                )
            }
            _uiState.update { state ->
                state.copy(
                    hasHardcoverToken = if (hardcoverDirty) state.hasHardcoverToken else loaded.hasHardcoverToken,
                    isDriveConnected = if (driveAuthDirty) state.isDriveConnected else loaded.isDriveConnected,
                    driveEmail = if (driveAuthDirty) state.driveEmail else loaded.driveEmail,
                    driveFolderName = if (driveFolderDirty) state.driveFolderName else loaded.driveFolderName,
                    driveAutoUpload = if (driveAutoUploadDirty) state.driveAutoUpload else loaded.driveAutoUpload,
                    driveClientId = if (driveClientIdDirty) state.driveClientId else loaded.driveClientId,
                    hasDriveClientSecret = if (driveAuthDirty) state.hasDriveClientSecret else loaded.hasDriveClientSecret,
                    hasLegacyDriveCredentials = if (driveAuthDirty) state.hasLegacyDriveCredentials else loaded.hasLegacyDriveCredentials,
                    useTranslationCacheByDefault = if (cacheDefaultDirty) state.useTranslationCacheByDefault else loaded.useTranslationCacheByDefault,
                    useSlidingWindowContextByDefault = if (slidingWindowDefaultDirty) state.useSlidingWindowContextByDefault else loaded.useSlidingWindowContextByDefault,
                    slidingWindowParagraphLimit = if (slidingWindowLimitDirty) state.slidingWindowParagraphLimit else loaded.slidingWindowParagraphLimit,
                )
            }
        }
        nativeDriveHelper.observePendingUploads(scope, _uiState)
        scope.launch {
            combine(
                translationCache.observeEntryCount(),
                translationCache.observeCachedBooks(),
            ) { count, books -> count to books }
                .collect { (count, books) ->
                    _uiState.update {
                        it.copy(
                            cachedEntriesCount = count,
                            cachedBooks = books,
                        )
                    }
                }
        }
    }

    fun saveHardcoverToken(rawToken: String): Boolean {
        val trimmed = rawToken.trim()
        if (trimmed.isEmpty()) return false
        hardcoverDirty = true
        scope.launch {
            withContext(ioDispatcher) {
                hardcoverStore.setToken(trimmed)
            }
            _uiState.update {
                it.copy(
                    hasHardcoverToken = true,
                    hardcoverStatusMessage = "Token da Hardcover salvo.",
                )
            }
        }
        return true
    }

    fun clearHardcoverStatus() {
        _uiState.update { it.copy(hardcoverStatusMessage = null) }
    }

    fun removeHardcoverToken() {
        hardcoverDirty = true
        scope.launch {
            withContext(ioDispatcher) {
                hardcoverStore.setToken(null)
            }
            _uiState.update {
                it.copy(
                    hasHardcoverToken = false,
                    hardcoverStatusMessage = "Token da Hardcover removido.",
                )
            }
        }
    }

    fun updateDriveClientId(value: String) {
        driveClientIdDirty = true
        driveStore.clientId = value.trim()
        _uiState.update { it.copy(driveClientId = value) }
    }

    fun connectGoogleDrive(typedClientSecret: String) {
        if (driveSignInJob?.isActive == true) return
        val trimmedId = _uiState.value.driveClientId.trim()
        if (trimmedId.isEmpty()) {
            _uiState.update {
                it.copy(driveErrorMessage = "Informe o Client ID do Google Cloud Console.")
            }
            return
        }

        val trimmedSecret = typedClientSecret.trim()
        driveClientIdDirty = true
        driveAuthDirty = true

        _uiState.update {
            it.copy(
                driveClientId = trimmedId,
                hasDriveClientSecret = it.hasDriveClientSecret || trimmedSecret.isNotEmpty(),
                driveErrorMessage = null,
                driveStatusMessage = null,
                isDriveLoading = true,
            )
        }

        driveSignInJob = scope.launch {
            var server: ServerSocket? = null
            try {
                val effectiveSecret = withContext(ioDispatcher) {
                    driveStore.clientId = trimmedId
                    if (trimmedSecret.isNotEmpty()) {
                        driveStore.writeClientSecret(trimmedSecret)
                    }
                    trimmedSecret.ifEmpty { driveStore.readClientSecret().trim() }.ifEmpty { null }
                }

                server = withContext(ioDispatcher) { driveOAuth.listen() }
                driveServerListener = server

                val pending = driveOAuth.start(server.localPort, trimmedId, effectiveSecret)
                driveOAuth.openBrowser(pending.url)

                val callback = withContext(ioDispatcher) {
                    server.use {
                        try {
                            driveOAuth.awaitCallback(it)
                        } catch (e: SocketException) {
                            if (it.isClosed) throw CancellationException("Login cancelado pelo usuário", e)
                            throw e
                        }
                    }
                }
                withContext(mainDispatcher) {
                    driveOAuth.awaitForeground()
                }
                val tokens = withContext(ioDispatcher) {
                    driveOAuth.finish(pending, callback)
                }

                val (folderName, hasSecret) = withContext(ioDispatcher) {
                    driveStore.saveTokens(tokens)
                    Pair(
                        driveStore.selectedFolderName,
                        driveStore.hasClientSecret,
                    )
                }
                _uiState.update {
                    it.copy(
                        isDriveConnected = true,
                        driveEmail = tokens.email ?: "Conectado",
                        driveFolderName = folderName,
                        hasDriveClientSecret = hasSecret,
                        driveStatusMessage = "Google Drive conectado com sucesso!",
                        driveErrorMessage = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: SocketTimeoutException) {
                _uiState.update {
                    it.copy(driveErrorMessage = "Tempo limite esgotado para o login. Tente novamente.")
                }
            } catch (e: ProviderError) {
                _uiState.update {
                    it.copy(driveErrorMessage = e.userMessage)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(driveErrorMessage = "Falha ao conectar: " + (e.message ?: e.javaClass.simpleName))
                }
            } finally {
                runCatching { server?.close() }
                if (driveServerListener === server) {
                    driveServerListener = null
                }
                _uiState.update { it.copy(isDriveLoading = false) }
            }
        }
    }

    fun cancelDriveSignIn() {
        runCatching { driveServerListener?.close() }
        driveServerListener = null
        driveSignInJob?.cancel()
        driveSignInJob = null
        _uiState.update { it.copy(isDriveLoading = false) }
    }

    fun connectGoogleDriveNative(accountName: String? = null) {
        if (driveSignInJob?.isActive == true) return
        driveAuthDirty = true
        driveFolderDirty = true
        driveSignInJob = nativeDriveHelper.startConnect(scope, _uiState, _driveResolutionEvents, accountName)
    }

    fun onDriveAuthorizationResult(resultCode: Int, data: Intent?) {
        driveSignInJob?.cancel()
        driveAuthDirty = true
        driveFolderDirty = true
        driveSignInJob = nativeDriveHelper.handleActivityResult(
            scope = scope,
            resultCode = resultCode,
            data = data,
            uiState = _uiState,
            resolutionEvents = _driveResolutionEvents,
        )
    }

    fun sendDriveTestFile() {
        nativeDriveHelper.sendTestFile(scope, _uiState)
    }

    fun retryPendingDriveUploads() {
        nativeDriveHelper.retryPendingUploads(scope, _uiState)
    }

    fun recreateDriveFolder() {
        nativeDriveHelper.recreateFolder(scope, _uiState)
    }

    fun disconnectDrive() {
        if (driveDisconnectJob?.isActive == true) return
        driveAuthDirty = true
        driveDisconnectJob = nativeDriveHelper.disconnect(scope, _uiState) {
            folderLoadJob?.cancel()
            folderLoadJob = null
        }.also { job ->
            job.invokeOnCompletion {
                if (driveDisconnectJob === job) driveDisconnectJob = null
            }
        }
    }

    fun setDriveAutoUpload(enabled: Boolean) {
        driveAutoUploadDirty = true
        driveStore.autoUploadOnComplete = enabled
        _uiState.update { it.copy(driveAutoUpload = enabled) }
    }

    fun openFolderPicker() {
        _uiState.update {
            it.copy(
                showFolderDialog = true,
                currentBrowseId = DRIVE_ROOT_FOLDER_ID,
                currentBrowseName = DRIVE_ROOT_FOLDER_NAME,
                folderNavStack = emptyList(),
                foldersError = null,
                foldersList = emptyList(),
            )
        }
        loadFolders(DRIVE_ROOT_FOLDER_ID)
    }

    fun dismissFolderPicker() {
        if (_uiState.value.isCreatingFolder) return
        folderLoadJob?.cancel()
        folderLoadJob = null
        _uiState.update {
            it.copy(
                showFolderDialog = false,
                isFoldersLoading = false,
                foldersError = null,
            )
        }
    }

    fun navigateToFolder(folder: DriveFolder) {
        val current = _uiState.value
        _uiState.update {
            it.copy(
                folderNavStack = current.folderNavStack + (current.currentBrowseId to current.currentBrowseName),
                currentBrowseId = folder.id,
                currentBrowseName = folder.name,
            )
        }
        loadFolders(folder.id)
    }

    fun navigateFolderBack() {
        val stack = _uiState.value.folderNavStack
        val (targetId, targetName, newStack) = if (stack.isNotEmpty()) {
            val prev = stack.last()
            Triple(prev.first, prev.second, stack.dropLast(1))
        } else {
            Triple(DRIVE_ROOT_FOLDER_ID, DRIVE_ROOT_FOLDER_NAME, emptyList())
        }
        _uiState.update {
            it.copy(
                folderNavStack = newStack,
                currentBrowseId = targetId,
                currentBrowseName = targetName,
            )
        }
        loadFolders(targetId)
    }

    fun navigateFolderToRoot() {
        _uiState.update {
            it.copy(
                folderNavStack = emptyList(),
                currentBrowseId = DRIVE_ROOT_FOLDER_ID,
                currentBrowseName = DRIVE_ROOT_FOLDER_NAME,
            )
        }
        loadFolders(DRIVE_ROOT_FOLDER_ID)
    }

    fun retryLoadFolders() {
        loadFolders(_uiState.value.currentBrowseId)
    }

    private fun loadFolders(folderId: String) {
        folderLoadJob?.cancel()
        val seq = ++folderLoadSeq
        folderLoadJob = scope.launch {
            _uiState.update {
                it.copy(
                    isFoldersLoading = true,
                    foldersError = null,
                )
            }
            try {
                val folders = driveStore.listFolders(folderId)
                _uiState.update { it.copy(foldersList = folders) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(foldersError = e.message ?: "Erro ao carregar pastas")
                }
            } finally {
                if (folderLoadSeq == seq) {
                    _uiState.update { it.copy(isFoldersLoading = false) }
                }
            }
        }
    }

    fun createDriveFolder(rawName: String, onCreated: () -> Unit = {}) {
        val name = rawName.trim()
        if (name.isEmpty() || _uiState.value.isCreatingFolder) return
        val parentId = _uiState.value.currentBrowseId
        scope.launch {
            _uiState.update {
                it.copy(
                    isCreatingFolder = true,
                    foldersError = null,
                )
            }
            try {
                val created = driveStore.createFolder(name, parentId)
                driveFolderDirty = true
                driveStore.setFolder(created.id, created.name)
                _uiState.update {
                    it.copy(
                        driveFolderName = created.name,
                        showFolderDialog = false,
                    )
                }
                onCreated()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(foldersError = e.message ?: "Falha ao criar pasta")
                }
            } finally {
                _uiState.update { it.copy(isCreatingFolder = false) }
            }
        }
    }

    fun confirmSelectedFolder() {
        val current = _uiState.value
        if (current.isFoldersLoading || current.isCreatingFolder || current.foldersError != null) {
            return
        }
        driveFolderDirty = true
        driveStore.setFolder(current.currentBrowseId, current.currentBrowseName)
        folderLoadJob?.cancel()
        folderLoadJob = null
        _uiState.update {
            it.copy(
                driveFolderName = current.currentBrowseName,
                showFolderDialog = false,
                isFoldersLoading = false,
            )
        }
    }

    fun clearBackupMessages() {
        _uiState.update {
            it.copy(
                backupStatusMessage = null,
                backupErrorMessage = null,
            )
        }
    }

    fun exportBackup(uriString: String) {
        scope.launch {
            _uiState.update {
                it.copy(
                    isBackupLoading = true,
                    backupLoadingMessage = "Exportando backup...",
                    backupStatusMessage = null,
                    backupErrorMessage = null,
                )
            }
            try {
                val summary = backupGateway.exportBackup(uriString)
                _uiState.update {
                    it.copy(
                        backupStatusMessage = "Backup salvo: ${summary.booksCount} livros, ${summary.seriesCount} séries, ${summary.jobsCount} traduções",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(backupErrorMessage = e.message ?: "Falha ao exportar backup.")
                }
            } finally {
                _uiState.update { it.copy(isBackupLoading = false) }
            }
        }
    }

    fun restoreBackup(uriString: String) {
        scope.launch {
            _uiState.update {
                it.copy(
                    isBackupLoading = true,
                    backupLoadingMessage = "Restaurando backup...",
                    backupStatusMessage = null,
                    backupErrorMessage = null,
                )
            }
            try {
                val result = backupGateway.restoreBackup(uriString)
                val summaryMessage = "Restaurado: ${result.restoredBooks} livros e banco de dados."
                _uiState.update {
                    it.copy(
                        backupStatusMessage = summaryMessage,
                    )
                }
                _restoreCompletedEvents.trySend(summaryMessage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(backupErrorMessage = e.message ?: "Falha ao restaurar backup.")
                }
            } finally {
                _uiState.update { it.copy(isBackupLoading = false) }
            }
        }
    }

    fun checkForUpdate() {
        if (_uiState.value.isCheckingUpdate) return
        scope.launch {
            _uiState.update {
                it.copy(
                    isCheckingUpdate = true,
                    updateResult = null,
                )
            }
            try {
                val result = withContext(ioDispatcher) {
                    updateGateway.checkForUpdate(appVersion)
                }
                _uiState.update { it.copy(updateResult = result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(updateResult = UpdateCheckResult.Failed(e.message ?: "Falha ao verificar atualização."))
                }
            } finally {
                _uiState.update { it.copy(isCheckingUpdate = false) }
            }
        }
    }

    fun openExternalUrl(url: String) {
        try {
            openExternalBrowser(url)
        } catch (_: Exception) {
            _uiState.update {
                it.copy(updateResult = UpdateCheckResult.Failed("Não foi possível abrir o navegador."))
            }
        }
    }

    fun setUseTranslationCacheByDefault(enabled: Boolean) {
        cacheDefaultDirty = true
        translationCache.useCacheByDefault = enabled
        _uiState.update {
            it.copy(
                useTranslationCacheByDefault = enabled,
                cacheStatusMessage = null,
            )
        }
    }

    fun setUseSlidingWindowContextByDefault(enabled: Boolean) {
        slidingWindowDefaultDirty = true
        translationCache.useSlidingWindowByDefault = enabled
        _uiState.update { it.copy(useSlidingWindowContextByDefault = enabled) }
    }

    fun setSlidingWindowParagraphLimit(limit: Int) {
        val clamped = clampSlidingWindowParagraphs(limit)
        slidingWindowLimitDirty = true
        translationCache.slidingWindowParagraphLimit = clamped
        _uiState.update { it.copy(slidingWindowParagraphLimit = clamped) }
    }

    fun clearAllTranslationCache() {
        if (_uiState.value.isClearingCache) return
        scope.launch {
            _uiState.update { it.copy(isClearingCache = true, cacheStatusMessage = null) }
            try {
                withContext(ioDispatcher) {
                    translationCache.clearAll()
                }
                _uiState.update {
                    it.copy(cacheStatusMessage = "Todo o cache de traduções foi limpo.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(cacheStatusMessage = "Falha ao limpar cache: ${e.message ?: e.javaClass.simpleName}")
                }
            } finally {
                _uiState.update { it.copy(isClearingCache = false) }
            }
        }
    }

    fun clearTranslationCacheForBook(bookId: Long, bookTitle: String) {
        if (_uiState.value.isClearingCache) return
        scope.launch {
            _uiState.update { it.copy(isClearingCache = true, cacheStatusMessage = null) }
            try {
                withContext(ioDispatcher) {
                    translationCache.clearForBook(bookId)
                }
                _uiState.update {
                    it.copy(cacheStatusMessage = "Cache limpo para \"$bookTitle\".")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(cacheStatusMessage = "Falha ao limpar cache: ${e.message ?: e.javaClass.simpleName}")
                }
            } finally {
                _uiState.update { it.copy(isClearingCache = false) }
            }
        }
    }

    fun clear() {
        runCatching { driveServerListener?.close() }
        driveServerListener = null
        driveSignInJob?.cancel()
        driveSignInJob = null
        driveDisconnectJob?.cancel()
        driveDisconnectJob = null
        folderLoadJob?.cancel()
        folderLoadJob = null
    }
}

class SettingsViewModel(private val app: Application) : AndroidViewModel(app) {
    private val driveSettings = GoogleDriveSettings(app)
    private val providerSettings = ProviderSettings(app)
    private val enrichmentSettings = MetadataEnrichmentSettings(app)
    private val translationDao = AppDatabase.get(app).translations()
    private val driveUploadDao = AppDatabase.get(app).driveUploads()
    private val driveUploadCoordinator = DriveUploadCoordinator(app)
    private val updateChecker = GitHubUpdateChecker()
    private val appVersion: String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0L)).versionName.orEmpty()
    }.getOrDefault("")

    private val nativeAuthClient: NativeDriveAuthClient = PlayServicesDriveAuthClient(app)

    private val controller = SettingsController(
        scope = viewModelScope,
        appVersion = appVersion,
        driveStore = object : DriveSettingsGateway {
            override val isConnected: Boolean get() = driveSettings.isConnected
            override val accountEmail: String? get() = driveSettings.accountEmail
            override val selectedFolderName: String get() = driveSettings.selectedFolderName
            override var autoUploadOnComplete: Boolean
                get() = driveSettings.autoUploadOnComplete
                set(value) {
                    driveSettings.autoUploadOnComplete = value
                }
            override var clientId: String
                get() = driveSettings.clientId
                set(value) {
                    driveSettings.clientId = value
                }
            override val hasClientSecret: Boolean get() = driveSettings.hasClientSecret
            override val hasLegacyCredentials: Boolean get() = driveSettings.hasLegacyCredentials
            override fun clearLegacyCredentials() = driveSettings.clearLegacyCredentials()
            override fun readClientSecret(): String = driveSettings.clientSecret
            override fun writeClientSecret(secret: String) {
                driveSettings.clientSecret = secret
            }
            override fun saveTokens(tokens: GoogleDriveTokens) {
                driveSettings.tokens = tokens
            }
            override fun setFolder(id: String, name: String) = driveSettings.setFolder(id, name)
            override fun clearAuth() = driveSettings.clearAuth()
            override suspend fun listFolders(parentId: String): List<DriveFolder> = driveSettings.listFolders(parentId)
            override suspend fun createFolder(name: String, parentId: String): DriveFolder = driveSettings.createFolder(name, parentId)
            override suspend fun connectNativeAccount(accessToken: String): NativeDriveConnection = driveSettings.connectNativeAccount(accessToken)
            override suspend fun uploadTestFile(): DriveUploadedFile = driveSettings.uploadTestFile()
        },
        hardcoverStore = object : HardcoverTokenGateway {
            override fun hasToken(): Boolean = providerSettings.hasHardcoverToken()
            override fun setToken(token: String?) = providerSettings.setHardcoverToken(token)
        },
        driveOAuth = object : DriveOAuthGateway {
            private val auth = GoogleDriveAuth()
            override fun listen(): ServerSocket = GoogleDriveAuth.listen()
            override fun start(port: Int, clientId: String, clientSecret: String?): PendingGoogleSignIn = auth.start(port, clientId, clientSecret)
            override fun openBrowser(url: String) {
                val browserIntent = Intent(Intent.ACTION_VIEW, url.toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(browserIntent)
            }
            override fun awaitCallback(server: ServerSocket): Map<String, String> = GoogleDriveAuth.awaitCallback(server)
            override suspend fun awaitForeground() {
                ProcessLifecycleOwner.get().lifecycle.withStateAtLeast(Lifecycle.State.STARTED) {}
            }
            override fun finish(pending: PendingGoogleSignIn, callback: Map<String, String>): GoogleDriveTokens = auth.finish(pending, callback)
        },
        backupGateway = object : BackupGateway {
            override suspend fun exportBackup(uriString: String): BackupSummary = BackupManager.exportBackup(app, uriString.toUri())
            override suspend fun restoreBackup(uriString: String): RestoreResult = BackupManager.restoreBackup(app, uriString.toUri())
        },
        updateGateway = object : UpdateGateway {
            override fun checkForUpdate(currentVersion: String): UpdateCheckResult = updateChecker.checkForUpdate(currentVersion)
        },
        openExternalBrowser = { url ->
            app.startActivity(
                Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        },
        translationCache = object : TranslationCacheGateway {
            override var useCacheByDefault: Boolean
                get() = providerSettings.useTranslationCacheByDefault
                set(value) {
                    providerSettings.useTranslationCacheByDefault = value
                }

            override var useSlidingWindowByDefault: Boolean
                get() = providerSettings.useSlidingWindowContextByDefault
                set(value) {
                    providerSettings.useSlidingWindowContextByDefault = value
                }

            override var slidingWindowParagraphLimit: Int
                get() = providerSettings.slidingWindowParagraphLimit
                set(value) {
                    providerSettings.slidingWindowParagraphLimit = value
                }

            override fun observeEntryCount(): Flow<Int> = translationDao.observeCacheEntryCount()

            override fun observeCachedBooks(): Flow<List<CachedBookSummary>> = translationDao.observeCachedBooks()

            override suspend fun clearAll() {
                translationDao.clearAllCache()
            }

            override suspend fun clearForBook(bookId: Long) {
                translationDao.clearCacheForBook(bookId)
            }
        },
        driveNativeAuth = object : DriveNativeAuthGateway {
            override suspend fun authorize(accountName: String?): NativeDriveAuthResult = nativeAuthClient.authorize(accountName)
            override fun parseActivityResult(resultCode: Int, data: Intent?): NativeDriveAuthResult = nativeAuthClient.parseActivityResult(resultCode, data)
        },
        driveUploadQueue = object : DriveUploadQueueGateway {
            override fun observePendingTasks(): Flow<List<DriveUploadTask>> = driveUploadDao.observePendingTasks()
            override suspend fun reconcilePendingUploads() = driveUploadCoordinator.reconcilePendingUploads()
            override suspend fun requeueAndSchedulePending() = driveUploadCoordinator.requeueAndSchedulePending()
            override suspend fun recreateFolderAndResume(): DriveFolder = driveUploadCoordinator.recreateFolderAndResume()
            override suspend fun disconnectAndCancelPending() = driveUploadCoordinator.disconnectAndCancelPending()
        },
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        controller.uiState,
        enrichmentSettings.modeFlow,
    ) { st, mode ->
        st.copy(metadataEnrichmentMode = mode)
    }.stateIn(
        viewModelScope,
        kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000),
        controller.uiState.value.copy(metadataEnrichmentMode = enrichmentSettings.currentMode()),
    )
    val restoreCompletedEvents: Flow<String> = controller.restoreCompletedEvents
    val driveResolutionEvents: Flow<PendingIntent> = controller.driveResolutionEvents

    fun setMetadataEnrichmentMode(mode: MetadataEnrichmentMode) {
        enrichmentSettings.setMode(mode)
        when (mode) {
            MetadataEnrichmentMode.ONLINE_AUTO -> MetadataEnrichmentCoordinator.triggerReconcileAsync(app)
            MetadataEnrichmentMode.LOCAL_ONLY -> MetadataEnrichmentCoordinator.cancelAllPending(app)
            MetadataEnrichmentMode.UNDECIDED -> MetadataEnrichmentCoordinator.cancelAllPending(app)
        }
    }

    fun saveHardcoverToken(rawToken: String): Boolean = controller.saveHardcoverToken(rawToken)
    fun clearHardcoverStatus() = controller.clearHardcoverStatus()
    fun removeHardcoverToken() = controller.removeHardcoverToken()

    fun setThemeMode(mode: AppThemeMode) {
        ThemePreferences.setMode(app, mode)
    }

    fun updateDriveClientId(value: String) = controller.updateDriveClientId(value)
    fun connectGoogleDrive(typedClientSecret: String) = controller.connectGoogleDrive(typedClientSecret)
    fun cancelDriveSignIn() = controller.cancelDriveSignIn()
    fun isPlayServicesAvailable(): Boolean = nativeAuthClient.isPlayServicesAvailable()
    fun connectGoogleDriveNative(accountName: String? = null) = controller.connectGoogleDriveNative(accountName)
    fun onDriveAuthorizationResult(resultCode: Int, data: Intent?) = controller.onDriveAuthorizationResult(resultCode, data)
    fun sendDriveTestFile() = controller.sendDriveTestFile()
    fun retryPendingDriveUploads() = controller.retryPendingDriveUploads()
    fun recreateDriveFolder() = controller.recreateDriveFolder()
    fun disconnectDrive() = controller.disconnectDrive()
    fun setDriveAutoUpload(enabled: Boolean) = controller.setDriveAutoUpload(enabled)

    fun openFolderPicker() = controller.openFolderPicker()
    fun dismissFolderPicker() = controller.dismissFolderPicker()
    fun navigateToFolder(folder: DriveFolder) = controller.navigateToFolder(folder)
    fun navigateFolderBack() = controller.navigateFolderBack()
    fun navigateFolderToRoot() = controller.navigateFolderToRoot()
    fun retryLoadFolders() = controller.retryLoadFolders()
    fun createDriveFolder(rawName: String, onCreated: () -> Unit = {}) = controller.createDriveFolder(rawName, onCreated)
    fun confirmSelectedFolder() = controller.confirmSelectedFolder()

    fun clearBackupMessages() = controller.clearBackupMessages()
    fun exportBackup(uri: Uri) = controller.exportBackup(uri.toString())
    fun restoreBackup(uri: Uri) = controller.restoreBackup(uri.toString())

    fun checkForUpdate() = controller.checkForUpdate()
    fun openExternalUrl(url: String) = controller.openExternalUrl(url)

    fun setUseTranslationCacheByDefault(enabled: Boolean) = controller.setUseTranslationCacheByDefault(enabled)
    fun setUseSlidingWindowContextByDefault(enabled: Boolean) = controller.setUseSlidingWindowContextByDefault(enabled)
    fun setSlidingWindowParagraphLimit(limit: Int) = controller.setSlidingWindowParagraphLimit(limit)
    fun clearAllTranslationCache() = controller.clearAllTranslationCache()
    fun clearTranslationCacheForBook(bookId: Long, bookTitle: String) = controller.clearTranslationCacheForBook(bookId, bookTitle)

    override fun onCleared() {
        controller.clear()
    }
}
