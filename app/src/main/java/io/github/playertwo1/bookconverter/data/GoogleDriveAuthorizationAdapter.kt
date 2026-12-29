package io.github.playertwo1.bookconverter.data

import android.accounts.Account
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

sealed interface NativeDriveAuthResult {
    data class Authorized(val accessToken: String) : NativeDriveAuthResult {
        override fun toString(): String = "Authorized(accessToken=***)"
    }
    data class ResolutionRequired(val pendingIntent: PendingIntent) : NativeDriveAuthResult
    data object Cancelled : NativeDriveAuthResult
    data class PlayServicesUnavailable(val message: String) : NativeDriveAuthResult
    data class ConfigurationError(val message: String) : NativeDriveAuthResult
    data class Failed(val message: String) : NativeDriveAuthResult
}

interface NativeDriveAuthClient {
    fun isPlayServicesAvailable(): Boolean

    /** Authorizes [accountName] when given; otherwise Play Services decides which account to use. */
    suspend fun authorize(accountName: String? = null): NativeDriveAuthResult

    /** Drops a token the Drive API rejected, so the next [authorize] does not return it again. */
    suspend fun clearToken(accessToken: String) = Unit
    fun parseActivityResult(intent: Intent?): NativeDriveAuthResult

    fun parseActivityResult(resultCode: Int, data: Intent?): NativeDriveAuthResult {
        if (resultCode == Activity.RESULT_CANCELED && data == null) {
            return NativeDriveAuthResult.Cancelled
        }
        return parseActivityResult(data)
    }
}

class PlayServicesDriveAuthClient(
    context: Context,
    private val apiAvailability: GoogleApiAvailability = GoogleApiAvailability.getInstance(),
) : NativeDriveAuthClient {

    private val appContext = context.applicationContext
    private val authorizationClient: AuthorizationClient by lazy {
        Identity.getAuthorizationClient(appContext)
    }

    override fun isPlayServicesAvailable(): Boolean = apiAvailability.isGooglePlayServicesAvailable(appContext) == ConnectionResult.SUCCESS

    @Suppress("TooGenericExceptionCaught")
    override suspend fun authorize(accountName: String?): NativeDriveAuthResult {
        if (!isPlayServicesAvailable()) {
            return NativeDriveAuthResult.PlayServicesUnavailable(PLAY_SERVICES_UNAVAILABLE_MESSAGE)
        }
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(GoogleDriveApi.SCOPE_DRIVE_FILE)))
            .apply { if (!accountName.isNullOrBlank()) setAccount(Account(accountName, GOOGLE_ACCOUNT_TYPE)) }
            .build()
        return try {
            val result = authorizationClient.authorize(request).await()
            mapAuthorizationResult(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            mapApiException(e)
        } catch (e: Exception) {
            NativeDriveAuthResult.Failed(
                "Falha ao autorizar o Google Drive: ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    override suspend fun clearToken(accessToken: String) {
        if (!isPlayServicesAvailable()) return
        try {
            authorizationClient.clearToken(ClearTokenRequest.builder().setToken(accessToken).build()).await()
        } catch (_: ApiException) {
            // Best effort: without it the next authorize may repeat the token and ask to reconnect.
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun parseActivityResult(intent: Intent?): NativeDriveAuthResult {
        if (intent == null) {
            return NativeDriveAuthResult.Cancelled
        }
        return try {
            val result = authorizationClient.getAuthorizationResultFromIntent(intent)
            mapAuthorizationResult(result)
        } catch (e: ApiException) {
            mapApiException(e)
        } catch (e: Exception) {
            NativeDriveAuthResult.Failed(
                "Falha ao concluir autorização do Google Drive: ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    private fun mapAuthorizationResult(result: AuthorizationResult): NativeDriveAuthResult {
        if (result.hasResolution()) {
            val pendingIntent = result.pendingIntent
                ?: return NativeDriveAuthResult.Failed(
                    "Não foi possível abrir a tela de autorização do Google.",
                )
            return NativeDriveAuthResult.ResolutionRequired(pendingIntent)
        }
        val token = result.accessToken?.trim()?.takeIf { it.isNotEmpty() }
            ?: return NativeDriveAuthResult.Failed(
                "O Google não retornou um token de acesso válido.",
            )
        return NativeDriveAuthResult.Authorized(token)
    }

    private fun mapApiException(e: ApiException): NativeDriveAuthResult = when (e.statusCode) {
        CommonStatusCodes.CANCELED -> NativeDriveAuthResult.Cancelled
        CommonStatusCodes.DEVELOPER_ERROR -> NativeDriveAuthResult.ConfigurationError(CONFIGURATION_ERROR_MESSAGE)
        CommonStatusCodes.NETWORK_ERROR,
        CommonStatusCodes.TIMEOUT,
        -> NativeDriveAuthResult.Failed(
            "Sem conexão com a internet para autorizar o Google Drive.",
        )
        ConnectionResult.SERVICE_MISSING,
        ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED,
        ConnectionResult.SERVICE_DISABLED,
        ConnectionResult.SERVICE_INVALID,
        CommonStatusCodes.API_NOT_CONNECTED,
        -> NativeDriveAuthResult.PlayServicesUnavailable(PLAY_SERVICES_UNAVAILABLE_MESSAGE)
        else -> NativeDriveAuthResult.Failed(
            "Falha ao autorizar o Google Drive (código ${e.statusCode}).",
        )
    }

    companion object {
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
        private const val PLAY_SERVICES_UNAVAILABLE_MESSAGE =
            "Google Play Services indisponível neste aparelho. O uso local da biblioteca e a exportação manual continuam funcionando."
        private const val CONFIGURATION_ERROR_MESSAGE =
            "Configuração OAuth Android ausente ou inválida no Google Cloud Console " +
                "(verifique o pacote io.github.playertwo1.bookconverter e o SHA-1 da assinatura; veja docs/GOOGLE_DRIVE_SETUP.md)."
    }
}
