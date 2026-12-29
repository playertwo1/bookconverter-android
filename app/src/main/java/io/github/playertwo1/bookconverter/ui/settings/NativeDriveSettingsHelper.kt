package io.github.playertwo1.bookconverter.ui.settings

import android.app.PendingIntent
import android.content.Intent
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.data.NativeDriveAuthResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class NativeDriveSettingsHelper(
    private val driveStore: DriveSettingsGateway,
    private val driveNativeAuth: DriveNativeAuthGateway,
    private val ioDispatcher: CoroutineDispatcher,
) {
    @Suppress("TooGenericExceptionCaught")
    fun startConnect(
        scope: CoroutineScope,
        uiState: MutableStateFlow<SettingsUiState>,
        resolutionEvents: Channel<PendingIntent>,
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
                    driveNativeAuth.authorize()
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
            val connection = withContext(ioDispatcher) {
                driveStore.connectNativeAccount(accessToken)
            }
            uiState.update {
                it.copy(
                    isDriveConnected = true,
                    driveEmail = connection.account.email,
                    driveFolderName = connection.folder.name,
                    isDriveLoading = false,
                    driveStatusMessage = "Google Drive conectado com sucesso!",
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
}
