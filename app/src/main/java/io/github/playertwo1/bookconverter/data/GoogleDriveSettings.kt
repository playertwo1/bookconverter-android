package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.content.SharedPreferences
import io.github.playertwo1.bookconverter.core.provider.DriveAccountInfo
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.DriveFolderMetadata
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveApi
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveAuth
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class DriveAuthMode {
    NONE,
    NATIVE_PLAY_SERVICES,
    LEGACY_LOOPBACK,
}

data class NativeDriveConnection(
    val account: DriveAccountInfo,
    val folder: DriveFolder,
)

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
    private val nativeAuthClient: NativeDriveAuthClient? = null,
) {
    constructor(
        context: Context,
        auth: GoogleDriveAuth = GoogleDriveAuth(),
        api: GoogleDriveApi = GoogleDriveApi(),
    ) : this(
        prefs = context.applicationContext.getSharedPreferences("google_drive", Context.MODE_PRIVATE),
        auth = auth,
        api = api,
        nativeAuthClient = PlayServicesDriveAuthClient(context.applicationContext),
    )

    private constructor(
        prefs: SharedPreferences,
        auth: GoogleDriveAuth,
        api: GoogleDriveApi,
        nativeAuthClient: NativeDriveAuthClient?,
    ) : this(
        prefs = prefs,
        cipher = KeystorePrefsCipher(prefs, ALIAS),
        auth = auth,
        api = api,
        nativeAuthClient = nativeAuthClient,
    )

    var tokens: GoogleDriveTokens?
        get() = TOKEN_CACHE.get(prefs, cipher)
        set(v) = TOKEN_CACHE.set(prefs, cipher, v)

    var authMode: DriveAuthMode
        get() {
            val raw = prefs.getString(KEY_AUTH_MODE, null)
            if (raw != null) {
                return DriveAuthMode.entries.firstOrNull { it.name == raw } ?: DriveAuthMode.NONE
            }
            return if (tokens != null) DriveAuthMode.LEGACY_LOOPBACK else DriveAuthMode.NONE
        }
        set(v) {
            prefs.edit().putString(KEY_AUTH_MODE, v.name).apply()
        }

    var nativeAccountEmail: String?
        get() = prefs.getString(KEY_NATIVE_EMAIL, null)?.takeIf { it.isNotBlank() }
        set(v) {
            val trimmed = v?.trim()?.takeIf { it.isNotEmpty() }
            if (trimmed == null) {
                prefs.edit().remove(KEY_NATIVE_EMAIL).apply()
            } else {
                prefs.edit().putString(KEY_NATIVE_EMAIL, trimmed).apply()
            }
        }

    var nativeDisplayName: String?
        get() = prefs.getString(KEY_NATIVE_DISPLAY_NAME, null)?.takeIf { it.isNotBlank() }
        set(v) {
            val trimmed = v?.trim()?.takeIf { it.isNotEmpty() }
            if (trimmed == null) {
                prefs.edit().remove(KEY_NATIVE_DISPLAY_NAME).apply()
            } else {
                prefs.edit().putString(KEY_NATIVE_DISPLAY_NAME, trimmed).apply()
            }
        }

    var nativeAccessToken: String?
        get() = cipher.decrypt(KEY_NATIVE_ACCESS_TOKEN)?.takeIf { it.isNotBlank() }
        set(v) {
            val trimmed = v?.trim()?.takeIf { it.isNotEmpty() }
            if (trimmed == null) {
                prefs.edit().remove(KEY_NATIVE_ACCESS_TOKEN).apply()
            } else {
                prefs.edit().putString(KEY_NATIVE_ACCESS_TOKEN, cipher.encrypt(trimmed)).apply()
            }
        }

    var clientId: String
        get() = prefs.getString(KEY_CLIENT_ID, "") ?: ""
        set(v) = prefs.edit().putString(KEY_CLIENT_ID, v.trim()).apply()

    val hasClientSecret: Boolean
        get() = !prefs.getString(KEY_CLIENT_SECRET, null).isNullOrBlank()

    val hasLegacyCredentials: Boolean
        get() = tokens != null || hasClientSecret || clientId.isNotBlank()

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
        get() = when (authMode) {
            DriveAuthMode.NATIVE_PLAY_SERVICES -> !nativeAccountEmail.isNullOrBlank()
            DriveAuthMode.LEGACY_LOOPBACK -> tokens != null
            DriveAuthMode.NONE -> false
        }

    val accountEmail: String?
        get() = when (authMode) {
            DriveAuthMode.NATIVE_PLAY_SERVICES -> nativeAccountEmail
            DriveAuthMode.LEGACY_LOOPBACK -> tokens?.email
            DriveAuthMode.NONE -> null
        }

    fun getAccountFolderId(email: String): String? = prefs.getString(accountFolderIdKey(email), null)?.takeIf { it.isNotBlank() }

    fun setAccountFolder(email: String, folderId: String, folderName: String) {
        prefs.edit()
            .putString(accountFolderIdKey(email), folderId)
            .putString(accountFolderNameKey(email), folderName)
            .apply()
    }

    fun setFolder(id: String, name: String) {
        prefs.edit()
            .putString(KEY_FOLDER_ID, id)
            .putString(KEY_FOLDER_NAME, name)
            .apply()
    }

    fun clearAuth() {
        tokens = null
        nativeAccessToken = null
        nativeAccountEmail = null
        nativeDisplayName = null
        authMode = DriveAuthMode.NONE
    }

    fun clearLegacyCredentials() {
        tokens = null
        prefs.edit()
            .remove(KEY_CLIENT_ID)
            .remove(KEY_CLIENT_SECRET)
            .apply()
    }

    suspend fun discardRejectedNativeToken() = withContext(Dispatchers.IO) {
        nativeAccessToken?.let { nativeAuthClient?.clearToken(it) }
        nativeAccessToken = null
    }

    suspend fun authorizeNative(): NativeDriveAuthResult = withContext(Dispatchers.IO) {
        nativeAuthClient?.authorize(nativeAccountEmail) ?: NativeDriveAuthResult.Failed("Autorização nativa indisponível.")
    }

    suspend fun connectNativeAccount(accessToken: String): NativeDriveConnection = withContext(Dispatchers.IO) {
        val previousEmail = accountEmail
        val account = api.getAboutUser(accessToken)
        val cachedFolderId = getAccountFolderId(account.email)
        val folder = api.ensureAppFolder(
            accessToken = accessToken,
            cachedFolderId = cachedFolderId,
            name = GoogleDriveApi.DEFAULT_APP_FOLDER_NAME,
        )
        if (previousEmail != null && !previousEmail.equals(account.email, ignoreCase = true)) {
            autoUploadOnComplete = false
        }
        nativeAccessToken = accessToken
        nativeAccountEmail = account.email
        nativeDisplayName = account.displayName
        authMode = DriveAuthMode.NATIVE_PLAY_SERVICES
        setAccountFolder(account.email, folder.id, folder.name)
        setFolder(folder.id, folder.name)
        NativeDriveConnection(account = account, folder = folder)
    }

    suspend fun getFolderMetadata(folderId: String): DriveFolderMetadata? = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        api.getFolderMetadata(token, folderId)
    }

    suspend fun recreateAppFolder(): DriveFolder = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        val email = accountEmail ?: throw ProviderError(401, "Conta Google Drive não identificada", ErrorKind.SIGNED_OUT)
        val folder = api.ensureAppFolder(
            accessToken = token,
            cachedFolderId = null,
            name = GoogleDriveApi.DEFAULT_APP_FOLDER_NAME,
        )
        setAccountFolder(email, folder.id, folder.name)
        setFolder(folder.id, folder.name)
        folder
    }

    suspend fun findUploadedFileByRevision(folderId: String?, revisionKey: String): DriveUploadedFile? = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        api.findUploadedFileByRevision(token, folderId, revisionKey)
    }

    suspend fun uploadToFolder(
        folderId: String?,
        fileName: String,
        mimeType: String,
        file: File,
        revisionKey: String? = null,
    ): DriveUploadedFile = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        api.uploadFile(token, folderId, fileName, mimeType, file, revisionKey)
    }

    suspend fun validAccessToken(): String? = withContext(Dispatchers.IO) {
        when (authMode) {
            DriveAuthMode.NATIVE_PLAY_SERVICES -> {
                // Play Services caches and renews the token. Our copy has no expiry date, so it is only
                // a fallback for a transient failure.
                when (val result = nativeAuthClient?.authorize(nativeAccountEmail)) {
                    is NativeDriveAuthResult.Authorized -> result.accessToken.also { nativeAccessToken = it }
                    is NativeDriveAuthResult.Failed, null -> nativeAccessToken
                    else -> null
                }
            }
            DriveAuthMode.LEGACY_LOOPBACK -> legacyValidAccessToken()
            DriveAuthMode.NONE -> null
        }
    }

    private fun legacyValidAccessToken(): String? = TOKEN_CACHE.withFreshValue(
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

    suspend fun uploadTestFile(): DriveUploadedFile = withContext(Dispatchers.IO) {
        val token = validAccessToken() ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        val folderId = selectedFolderId.takeIf { it.isNotBlank() && it != "root" }
        val content = "BookConverter — teste de conexão com o Google Drive.\n".toByteArray(Charsets.UTF_8)
        api.uploadFile(
            accessToken = token,
            folderId = folderId,
            fileName = TEST_FILE_NAME,
            mimeType = "text/plain",
            bytes = content,
        )
    }

    private fun accountFolderIdKey(email: String): String = "$KEY_ACCOUNT_FOLDER_ID_PREFIX${email.trim().lowercase()}"

    private fun accountFolderNameKey(email: String): String = "$KEY_ACCOUNT_FOLDER_NAME_PREFIX${email.trim().lowercase()}"

    private companion object {
        const val ALIAS = "google-drive-tokens"
        const val KEY_TOKENS = "gdrive.tokens"
        const val KEY_AUTH_MODE = "gdrive.authMode"
        const val KEY_NATIVE_EMAIL = "gdrive.nativeEmail"
        const val KEY_NATIVE_DISPLAY_NAME = "gdrive.nativeDisplayName"
        const val KEY_NATIVE_ACCESS_TOKEN = "gdrive.nativeAccessToken"
        const val KEY_CLIENT_ID = "gdrive.clientId"
        const val KEY_CLIENT_SECRET = "gdrive.clientSecret"
        const val KEY_FOLDER_ID = "gdrive.selectedFolderId"
        const val KEY_FOLDER_NAME = "gdrive.selectedFolderName"
        const val KEY_ACCOUNT_FOLDER_ID_PREFIX = "gdrive.accountFolderId."
        const val KEY_ACCOUNT_FOLDER_NAME_PREFIX = "gdrive.accountFolderName."
        const val KEY_AUTO_UPLOAD = "gdrive.autoUploadOnComplete"
        const val TEST_FILE_NAME = "bookconverter-teste.txt"

        val TOKEN_CACHE = EncryptedPrefsCache(
            key = KEY_TOKENS,
            serialize = GoogleDriveTokens::toJson,
            deserialize = GoogleDriveTokens::fromJson,
        )
    }
}
