package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.content.SharedPreferences
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveApi
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveAuth
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Settings and credentials for Google Drive backup / sync.
 * Tokens and client secrets are AES-GCM encrypted in Keystore and stored in private SharedPreferences.
 * Zero tokens or secrets are ever logged.
 */
class GoogleDriveSettings internal constructor(
    private val prefs: SharedPreferences,
    private val cipher: KeystorePrefsCipher,
    private val auth: GoogleDriveAuth = GoogleDriveAuth(),
    private val api: GoogleDriveApi = GoogleDriveApi(),
) {
    constructor(
        context: Context,
        auth: GoogleDriveAuth = GoogleDriveAuth(),
        api: GoogleDriveApi = GoogleDriveApi(),
    ) : this(
        prefs = context.applicationContext.getSharedPreferences("google_drive", Context.MODE_PRIVATE),
        auth = auth,
        api = api,
    )

    private constructor(
        prefs: SharedPreferences,
        auth: GoogleDriveAuth,
        api: GoogleDriveApi,
    ) : this(
        prefs = prefs,
        cipher = KeystorePrefsCipher(prefs, ALIAS),
        auth = auth,
        api = api,
    )

    var tokens: GoogleDriveTokens?
        get() = TOKEN_CACHE.get(prefs, cipher)
        set(v) = TOKEN_CACHE.set(prefs, cipher, v)

    var clientId: String
        get() = prefs.getString(KEY_CLIENT_ID, "") ?: ""
        set(v) = prefs.edit().putString(KEY_CLIENT_ID, v.trim()).apply()

    val hasClientSecret: Boolean
        get() = !prefs.getString(KEY_CLIENT_SECRET, null).isNullOrBlank()

    var clientSecret: String
        get() = cipher.decrypt(KEY_CLIENT_SECRET) ?: prefs.getString(KEY_CLIENT_SECRET, "") ?: ""
        set(v) {
            val trimmed = v.trim()
            if (trimmed.isEmpty()) {
                prefs.edit().remove(KEY_CLIENT_SECRET).apply()
            } else {
                prefs.edit().putString(KEY_CLIENT_SECRET, cipher.encrypt(trimmed)).apply()
            }
        }

    var selectedFolderId: String
        get() = prefs.getString(KEY_FOLDER_ID, "root") ?: "root"
        set(v) = prefs.edit().putString(KEY_FOLDER_ID, v).apply()

    var selectedFolderName: String
        get() = prefs.getString(KEY_FOLDER_NAME, "Meu Drive (raiz)") ?: "Meu Drive (raiz)"
        set(v) = prefs.edit().putString(KEY_FOLDER_NAME, v).apply()

    var autoUploadOnComplete: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPLOAD, false)
        set(v) = prefs.edit().putBoolean(KEY_AUTO_UPLOAD, v).apply()

    val isConnected: Boolean
        get() = tokens != null

    fun setFolder(id: String, name: String) {
        prefs.edit()
            .putString(KEY_FOLDER_ID, id)
            .putString(KEY_FOLDER_NAME, name)
            .apply()
    }

    fun clearAuth() {
        tokens = null
    }

    suspend fun validAccessToken(): String? = withContext(Dispatchers.IO) {
        TOKEN_CACHE.withFreshValue(
            prefs = prefs,
            cipher = cipher,
            isFresh = { !it.expiresSoon() },
            onMissing = { null },
            onFresh = { it.accessToken },
            refresh = { t ->
                try {
                    val refreshed = auth.refresh(t)
                    tokens = refreshed
                    refreshed.accessToken
                } catch (e: ProviderError) {
                    if (e.kind == ErrorKind.SIGNED_OUT || e.status == 400 || e.status == 401) {
                        clearAuth()
                    }
                    null
                } catch (_: Exception) {
                    null
                }
            },
        )
    }

    suspend fun listFolders(parentId: String = "root"): List<DriveFolder> = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        api.listFolders(token, parentId)
    }

    suspend fun createFolder(name: String, parentId: String = "root"): DriveFolder = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        api.createFolder(token, name, parentId)
    }

    suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        val folderId = selectedFolderId.takeIf { it.isNotBlank() && it != "root" }
        api.uploadFile(token, folderId, fileName, mimeType, bytes)
    }

    suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        val folderId = selectedFolderId.takeIf { it.isNotBlank() && it != "root" }
        api.uploadFile(token, folderId, fileName, mimeType, file)
    }

    private companion object {
        const val ALIAS = "google-drive-tokens"
        const val KEY_TOKENS = "gdrive.tokens"
        const val KEY_CLIENT_ID = "gdrive.clientId"
        const val KEY_CLIENT_SECRET = "gdrive.clientSecret"
        const val KEY_FOLDER_ID = "gdrive.selectedFolderId"
        const val KEY_FOLDER_NAME = "gdrive.selectedFolderName"
        const val KEY_AUTO_UPLOAD = "gdrive.autoUploadOnComplete"

        val TOKEN_CACHE = EncryptedPrefsCache(
            key = KEY_TOKENS,
            serialize = GoogleDriveTokens::toJson,
            deserialize = GoogleDriveTokens::fromJson,
        )
    }
}
