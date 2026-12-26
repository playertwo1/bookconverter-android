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
import java.lang.ref.WeakReference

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
        get() {
            val raw = prefs.getString(KEY_TOKENS, null)
            if (raw == null) {
                clearCachedTokensIfMatches(prefs)
                return null
            }
            val cached = cachedTokens
            if (cached != null && cached.matches(prefs, raw)) {
                return cached.tokens
            }
            val decrypted = cipher.decrypt(KEY_TOKENS)
            if (decrypted == null) {
                clearCachedTokensIfMatches(prefs)
                return null
            }
            val parsed = runCatching { GoogleDriveTokens.fromJson(decrypted) }.getOrNull() ?: return null
            cachedTokens = CachedDriveTokens(WeakReference(prefs), raw, parsed)
            return parsed
        }
        set(v) {
            if (v == null) {
                clearCachedTokensIfMatches(prefs)
                prefs.edit().remove(KEY_TOKENS).commit()
            } else {
                val encrypted = cipher.encrypt(v.toJson())
                prefs.edit().putString(KEY_TOKENS, encrypted).commit()
                cachedTokens = CachedDriveTokens(WeakReference(prefs), encrypted, v)
            }
        }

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
        val current = tokens ?: return@withContext null
        if (!current.expiresSoon()) return@withContext current.accessToken
        synchronized(REFRESH_LOCK) {
            val t = tokens ?: return@withContext null
            if (!t.expiresSoon()) return@withContext t.accessToken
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
        }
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

    private class CachedDriveTokens(
        private val prefsRef: WeakReference<SharedPreferences>,
        val rawCiphertext: String,
        val tokens: GoogleDriveTokens,
    ) {
        fun matches(prefs: SharedPreferences, raw: String): Boolean = prefsRef.get() === prefs && rawCiphertext == raw

        fun belongsTo(prefs: SharedPreferences): Boolean = prefsRef.get() === prefs
    }

    private companion object {
        const val ALIAS = "google-drive-tokens"
        const val KEY_TOKENS = "gdrive.tokens"
        const val KEY_CLIENT_ID = "gdrive.clientId"
        const val KEY_CLIENT_SECRET = "gdrive.clientSecret"
        const val KEY_FOLDER_ID = "gdrive.selectedFolderId"
        const val KEY_FOLDER_NAME = "gdrive.selectedFolderName"
        const val KEY_AUTO_UPLOAD = "gdrive.autoUploadOnComplete"
        val REFRESH_LOCK = Any()

        @Volatile
        var cachedTokens: CachedDriveTokens? = null

        fun clearCachedTokensIfMatches(prefs: SharedPreferences) {
            if (cachedTokens?.belongsTo(prefs) == true) {
                cachedTokens = null
            }
        }
    }
}
