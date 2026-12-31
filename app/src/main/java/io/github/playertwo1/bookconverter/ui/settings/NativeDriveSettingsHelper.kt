package io.github.playertwo1.bookconverter.ui.settings

import android.app.PendingIntent
import android.content.Intent
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.data.DriveUploadStatus
import io.github.playertwo1.bookconverter.data.NativeDriveAuthResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class NativeDriveSettingsHelper(
    private val driveStore: DriveSettingsGateway,
    private val driveNativeAuth: DriveNativeAuthGateway,
    private val driveUploadQueue: DriveUploadQueueGateway = NoOpDriveUploadQueueGateway,
    private val ioDispatcher: CoroutineDispatcher,
) {
    fun observePendingUploads(
        scope: CoroutineScope,
        uiState: MutableStateFlow<SettingsUiState>,
    ) {
        scope.launch {
            withContext(ioDispatcher) {
                driveUploadQueue.reconcilePendingUploads()
            }
        }
        scope.launch {
            val activeEmailFlow = uiState
                .map { state -> state.driveEmail.takeIf { it.isNotBlank() && it != "Conectado" } }
                .distinctUntilChanged()
            combine(
                driveUploadQueue.observePendingTasks(),
                activeEmailFlow,
            ) { tasks, activeEmail ->
                if (activeEmail != null) {
                    tasks.filter { it.accountEmail.equals(activeEmail, ignoreCase = true) }
                } else {
                    tasks
                }
            }.collect { relevant ->
                val permanentFailuresCount = relevant.count { t -> t.status == DriveUploadStatus.FAILED_PERMANENT }
                fun titlesWith(status: String) = relevant.filter { it.status == status }.map { it.bookTitle }.distinct()
                uiState.update {
                    it.copy(
                        drivePendingUploadsCount = relevant.count { t ->
                            t.status == DriveUploadStatus.PENDING || t.status == DriveUploadStatus.UPLOADING
                        },
                        driveNeedsReconnectCount = relevant.count { t -> t.status == DriveUploadStatus.NEEDS_RECONNECT },
                        driveFolderInaccessibleCount = relevant.count { t -> t.status == DriveUploadStatus.FOLDER_INACCESSIBLE },
                        driveFailedUploadsCount = relevant.count { t -> t.status == DriveUploadStatus.FAILED_RETRYABLE },
                        drivePermanentFailuresCount = permanentFailuresCount,
                        driveReconnectBookTitles = titlesWith(DriveUploadStatus.NEEDS_RECONNECT),
                        driveFolderInaccessibleBookTitles = titlesWith(DriveUploadStatus.FOLDER_INACCESSIBLE),
                        drivePermanentFailureBookTitles = titlesWith(DriveUploadStatus.FAILED_PERMANENT),
                    )
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun startConnect(
        scope: CoroutineScope,
        uiState: MutableStateFlow<SettingsUiState>,
        resolutionEvents: Channel<PendingIntent>,
        accountName: String? = null,
    ): Job {
        uiState.update {
            it.copy(
                isDriveLoading = true,
                driveStatusMessage = null,
                driveErrorMessage = null,
            )
        }
        return scope.launch {
            try {
                val result = withContext(ioDispatcher) {
                    driveNativeAuth.authorize(accountName)
                }
                handleResult(result, uiState, resolutionEvents)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState.update {
                    it.copy(
                        isDriveLoading = false,
                        driveErrorMessage = "Falha ao conectar: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun handleActivityResult(
        scope: CoroutineScope,
        resultCode: Int,
        data: Intent?,
        uiState: MutableStateFlow<SettingsUiState>,
        resolutionEvents: Channel<PendingIntent>,
    ): Job = scope.launch {
        try {
            val result = driveNativeAuth.parseActivityResult(resultCode, data)
            handleResult(result, uiState, resolutionEvents)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            uiState.update {
                it.copy(
                    isDriveLoading = false,
                    driveErrorMessage = "Falha ao concluir autorização: ${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
    }

    private suspend fun handleResult(
        result: NativeDriveAuthResult,
        uiState: MutableStateFlow<SettingsUiState>,
        resolutionEvents: Channel<PendingIntent>,
    ) {
        when (result) {
            is NativeDriveAuthResult.Authorized -> completeConnection(result.accessToken, uiState)
            is NativeDriveAuthResult.ResolutionRequired -> resolutionEvents.trySend(result.pendingIntent)
            NativeDriveAuthResult.Cancelled -> uiState.update {
                it.copy(
                    isDriveLoading = false,
                    driveStatusMessage = null,
                    driveErrorMessage = "Autorização cancelada. Nenhuma conta foi conectada e o envio automático continua desativado.",
                )
            }
            is NativeDriveAuthResult.PlayServicesUnavailable -> uiState.update {
                it.copy(isDriveLoading = false, driveStatusMessage = null, driveErrorMessage = result.message)
            }
            is NativeDriveAuthResult.ConfigurationError -> uiState.update {
                it.copy(isDriveLoading = false, driveStatusMessage = null, driveErrorMessage = result.message)
            }
            is NativeDriveAuthResult.Failed -> uiState.update {
                it.copy(isDriveLoading = false, driveStatusMessage = null, driveErrorMessage = result.message)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun completeConnection(
        accessToken: String,
        uiState: MutableStateFlow<SettingsUiState>,
    ) {
        try {
            val previousEmail = driveStore.accountEmail
            val hadLegacy = driveStore.hasLegacyCredentials
            val connection = withContext(ioDispatcher) {
                driveStore.connectNativeAccount(accessToken)
            }
            val switchedAccount = previousEmail != null &&
                !previousEmail.equals(connection.account.email, ignoreCase = true)
            if (hadLegacy) {
                withContext(ioDispatcher) {
                    driveStore.clearLegacyCredentials()
                }
            }
            withContext(ioDispatcher) {
                driveUploadQueue.requeueAndSchedulePending()
            }
            val statusMessage = when {
                hadLegacy ->
                    "Google Drive conectado! Credenciais antigas removidas; se desejar, revogue o acesso antigo nas configurações da sua conta Google."
                switchedAccount ->
                    "Conta alterada para ${connection.account.email}. Envio automático pausado até confirmação."
                else -> "Google Drive conectado com sucesso!"
            }
            uiState.update {
                it.copy(
                    isDriveConnected = true,
                    driveEmail = connection.account.email,
                    driveFolderName = connection.folder.name,
                    driveAutoUpload = if (switchedAccount) false else it.driveAutoUpload,
                    hasLegacyDriveCredentials = if (hadLegacy) false else it.hasLegacyDriveCredentials,
                    hasDriveClientSecret = if (hadLegacy) false else it.hasDriveClientSecret,
                    driveClientId = if (hadLegacy) "" else it.driveClientId,
                    isDriveLoading = false,
                    driveStatusMessage = statusMessage,
                    driveErrorMessage = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderError) {
            val message = if (e.kind == ErrorKind.SIGNED_OUT) {
                "Não foi possível verificar a conta do Google Drive. Tente reconectar."
            } else {
                e.userMessage
            }
            uiState.update { it.copy(isDriveLoading = false, driveErrorMessage = message) }
        } catch (e: Exception) {
            uiState.update {
                it.copy(
                    isDriveLoading = false,
                    driveErrorMessage = "Não foi possível verificar a conta do Google Drive: ${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun sendTestFile(
        scope: CoroutineScope,
        uiState: MutableStateFlow<SettingsUiState>,
    ) {
        if (uiState.value.isDriveTestingUpload) return
        uiState.update {
            it.copy(
                isDriveTestingUpload = true,
                driveStatusMessage = null,
                driveErrorMessage = null,
            )
        }
        scope.launch {
            try {
                val uploaded = withContext(ioDispatcher) {
                    driveStore.uploadTestFile()
                }
                uiState.update { state ->
                    state.copy(
                        driveStatusMessage = "Arquivo de teste enviado para ${state.driveFolderName}: ${uploaded.name}",
                        driveErrorMessage = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderError) {
                val message = if (e.kind == ErrorKind.SIGNED_OUT) {
                    "Sessão do Google Drive expirada. Toque em Reconectar para enviar."
                } else {
                    e.userMessage
                }
                uiState.update { it.copy(driveErrorMessage = message) }
            } catch (e: Exception) {
                uiState.update {
                    it.copy(
                        driveErrorMessage = "Falha ao enviar arquivo de teste: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            } finally {
                uiState.update { it.copy(isDriveTestingUpload = false) }
            }
        }
    }

    fun disconnect(
        scope: CoroutineScope,
        uiState: MutableStateFlow<SettingsUiState>,
        onBeforeDisconnect: () -> Unit,
    ): Job = scope.launch {
        onBeforeDisconnect()
        withContext(ioDispatcher) {
            driveUploadQueue.disconnectAndCancelPending()
            driveStore.clearAuth()
        }
        uiState.update {
            it.copy(
                isDriveConnected = false,
                driveEmail = "",
                driveStatusMessage = "Google Drive desconectado.",
                driveErrorMessage = null,
                showFolderDialog = false,
                isFoldersLoading = false,
            )
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun retryPendingUploads(
        scope: CoroutineScope,
        uiState: MutableStateFlow<SettingsUiState>,
    ) {
        if (uiState.value.isDriveUploadingPending) return
        uiState.update {
            it.copy(
                isDriveUploadingPending = true,
                driveStatusMessage = null,
                driveErrorMessage = null,
            )
        }
        scope.launch {
            try {
                withContext(ioDispatcher) {
                    driveUploadQueue.requeueAndSchedulePending()
                }
                uiState.update {
                    it.copy(
                        driveStatusMessage = "Envios pendentes reagendados para o Google Drive.",
                        driveErrorMessage = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState.update {
                    it.copy(
                        driveErrorMessage = "Falha ao reagendar envios: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            } finally {
                uiState.update { it.copy(isDriveUploadingPending = false) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun recreateFolder(
        scope: CoroutineScope,
        uiState: MutableStateFlow<SettingsUiState>,
    ) {
        if (uiState.value.isDriveLoading) return
        uiState.update {
            it.copy(
                isDriveLoading = true,
                driveStatusMessage = null,
                driveErrorMessage = null,
            )
        }
        scope.launch {
            try {
                val folder = withContext(ioDispatcher) {
                    driveUploadQueue.recreateFolderAndResume()
                }
                uiState.update {
                    it.copy(
                        driveFolderName = folder.name,
                        driveStatusMessage = "Pasta ${folder.name} recriada e envios retomados.",
                        driveErrorMessage = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderError) {
                val message = if (e.kind == ErrorKind.SIGNED_OUT) {
                    "Sessão expirada. Toque em Reconectar para recriar a pasta."
                } else {
                    e.userMessage
                }
                uiState.update { it.copy(driveErrorMessage = message) }
            } catch (e: Exception) {
                uiState.update {
                    it.copy(
                        driveErrorMessage = "Falha ao recriar pasta: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            } finally {
                uiState.update { it.copy(isDriveLoading = false) }
            }
        }
    }
}
