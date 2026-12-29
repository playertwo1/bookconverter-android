package io.github.playertwo1.bookconverter.core.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.ServerSocket
import java.net.SocketTimeoutException

/** Kept after Google Drive OAuth2 login. Secret: stored encrypted, never logged. */
data class GoogleDriveTokens(
    val clientId: String,
    val clientSecret: String?,
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val email: String? = null,
) {
    /** Refresh early so a request never leaves with a token about to expire. */
    fun expiresSoon(now: Long = System.currentTimeMillis() / 1000): Boolean = now >= expiresAt - 60

    fun toJson(): String = buildJsonObject {
        put("clientId", clientId)
        clientSecret?.let { put("clientSecret", it) }
        put("accessToken", accessToken)
        put("refreshToken", refreshToken)
        put("expiresAt", expiresAt)
        email?.let { put("email", it) }
    }.toString()

    /** Redacted on purpose: data class toString must never expose tokens. */
    override fun toString(): String = "GoogleDriveTokens(email=$email, expiresAt=$expiresAt)"

    companion object {
        fun fromJson(s: String): GoogleDriveTokens {
            val o = parseJsonObject(s, status = null)
            fun requiredString(k: String) = o.stringOrNull(k)
                ?: throw ProviderError(null, "Tokens do Google Drive sem campo '$k'", ErrorKind.BAD_OUTPUT)
            val expiresAt = o.longOrNull("expiresAt")
                ?: throw ProviderError(null, "Tokens do Google Drive sem campo 'expiresAt'", ErrorKind.BAD_OUTPUT)
            return GoogleDriveTokens(
                clientId = requiredString("clientId"),
                clientSecret = o.stringOrNull("clientSecret"),
                accessToken = requiredString("accessToken"),
                refreshToken = requiredString("refreshToken"),
                expiresAt = expiresAt,
                email = o.stringOrNull("email"),
            )
        }
    }
}

/** One sign-in attempt; lives only in memory between opening the browser and the loopback callback. */
class PendingGoogleSignIn(
    val url: String,
    val redirectUri: String,
    val clientId: String,
    val clientSecret: String?,
    val state: String,
    val verifier: String,
)

/**
 * Google Drive OAuth2 with PKCE and loopback callback on 127.0.0.1.
 */
class GoogleDriveAuth(
    private val authEndpoint: String = "https://accounts.google.com/o/oauth2/v2/auth",
    private val tokenEndpoint: String = "https://oauth2.googleapis.com/token",
    private val userInfoEndpoint: String = "https://www.googleapis.com/oauth2/v2/userinfo",
    private val http: OkHttpClient = io.github.playertwo1.bookconverter.core.provider.http,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {

    fun start(port: Int, clientId: String, clientSecret: String? = null): PendingGoogleSignIn {
        val redirectUri = OAuthLoopback.redirectUri(port)
        val state = OAuthLoopback.randomToken()
        val verifier = OAuthLoopback.randomToken(48)
        val challenge = OAuthLoopback.pkceChallenge(verifier)
        val params = listOf(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to SCOPE_DRIVE,
            "access_type" to "offline",
            "prompt" to "consent",
            "state" to state,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
        )
        val query = OAuthLoopback.encodeQuery(params)
        val separator = if (authEndpoint.contains("?")) "&" else "?"
        val url = "$authEndpoint$separator$query"
        return PendingGoogleSignIn(url, redirectUri, clientId, clientSecret, state, verifier)
    }

    fun finish(pending: PendingGoogleSignIn, callback: Map<String, String>): GoogleDriveTokens {
        val code = OAuthLoopback.validateCallback(pending.state, callback)

        val formBuilder = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", pending.clientId)
            .add("code", code)
            .add("code_verifier", pending.verifier)
            .add("redirect_uri", pending.redirectUri)
        if (!pending.clientSecret.isNullOrBlank()) {
            formBuilder.add("client_secret", pending.clientSecret)
        }

        val tokenReq = Request.Builder().url(tokenEndpoint).post(formBuilder.build()).build()
        val tokenRes = executeJson(http, tokenReq, classifyError = ::classifyAuthError)

        val accessToken = tokenRes.stringOrNull("access_token")
            ?: throw ProviderError(null, "Resposta sem access_token", ErrorKind.SIGNED_OUT)
        val refreshToken = tokenRes.stringOrNull("refresh_token")
            ?: throw ProviderError(null, "Resposta sem refresh_token", ErrorKind.SIGNED_OUT)
        val expiresIn = tokenRes.longOrNull("expires_in") ?: 3600L
        val expiresAt = now() + expiresIn

        val email = if (userInfoEndpoint.isNotBlank()) {
            try {
                val userReq = Request.Builder().url(userInfoEndpoint).header("Authorization", "Bearer $accessToken").get().build()
                val userRes = executeJson(http, userReq, classifyError = ::classifyAuthError)
                userRes.stringOrNull("email")
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        return GoogleDriveTokens(
            clientId = pending.clientId,
            clientSecret = pending.clientSecret,
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAt = expiresAt,
            email = email,
        )
    }

    fun refresh(tokens: GoogleDriveTokens): GoogleDriveTokens {
        val formBuilder = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", tokens.clientId)
            .add("refresh_token", tokens.refreshToken)
        if (!tokens.clientSecret.isNullOrBlank()) {
            formBuilder.add("client_secret", tokens.clientSecret)
        }

        val req = Request.Builder().url(tokenEndpoint).post(formBuilder.build()).build()
        val res = executeJson(http, req, classifyError = ::classifyAuthError)

        val accessToken = res.stringOrNull("access_token")
            ?: throw ProviderError(null, "Resposta sem access_token", ErrorKind.SIGNED_OUT)
        val newRefreshToken = res.stringOrNull("refresh_token") ?: tokens.refreshToken
        val expiresIn = res.longOrNull("expires_in") ?: 3600L

        return tokens.copy(
            accessToken = accessToken,
            refreshToken = newRefreshToken,
            expiresAt = now() + expiresIn,
        )
    }

    fun revoke(tokens: GoogleDriveTokens) {
        val form = FormBody.Builder().add("token", tokens.refreshToken).build()
        val req = Request.Builder().url("https://oauth2.googleapis.com/revoke").post(form).build()
        try {
            http.newCall(req).execute().close()
        } catch (_: Exception) {}
    }

    private fun classifyAuthError(status: Int, body: String): ErrorKind = if (status in 400..499) ErrorKind.SIGNED_OUT else classify(status, body)

    companion object {
        const val SCOPE_DRIVE = "https://www.googleapis.com/auth/drive"
        const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
        const val PREFERRED_PORT = OAuthLoopback.PREFERRED_PORT
        private const val CALLBACK_HEADING = "Login do Google Drive recebido"

        /** Binds the loopback listener; 1455 when free, otherwise any port. */
        fun listen(): ServerSocket = OAuthLoopback.listen()

        /**
         * Serves the loopback until /auth/callback arrives and returns its query.
         * Throws [SocketTimeoutException] after [timeoutMs].
         */
        fun awaitCallback(server: ServerSocket, timeoutMs: Int = OAuthLoopback.DEFAULT_TIMEOUT_MS): Map<String, String> = OAuthLoopback.awaitCallback(server, CALLBACK_HEADING, timeoutMs)
    }
}

data class DriveAccountInfo(val email: String, val displayName: String?)
data class DriveFolder(val id: String, val name: String)
data class DriveFolderMetadata(val id: String, val name: String, val trashed: Boolean, val appMarker: String?)
data class DriveUploadedFile(val id: String, val name: String, val webViewLink: String?)

/**
 * Google Drive REST API v3 client for folder operations and multipart file uploads.
 */
class GoogleDriveApi(
    private val baseUrl: String = "https://www.googleapis.com",
    private val http: OkHttpClient = io.github.playertwo1.bookconverter.core.provider.http,
) {

    fun getAboutUser(accessToken: String): DriveAccountInfo {
        val base = baseUrl.trimEnd('/')
        val url = "$base/drive/v3/about".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "user(emailAddress,displayName)")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        val res = executeJson(http, req, classifyError = ::classifyApiError)
        val user = res.objectOrNull("user")
            ?: throw ProviderError(null, "Resposta do Google Drive sem dados do usuário", ErrorKind.BAD_OUTPUT)
        val email = user.stringOrNull("emailAddress")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw ProviderError(null, "Conta Google Drive sem e-mail", ErrorKind.BAD_OUTPUT)
        val displayName = user.stringOrNull("displayName")?.trim()?.takeIf { it.isNotEmpty() }
        return DriveAccountInfo(email = email, displayName = displayName)
    }

    fun getFolderMetadata(accessToken: String, folderId: String): DriveFolderMetadata? {
        val base = baseUrl.trimEnd('/')
        val url = "$base/drive/v3/files/$folderId".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "id,name,mimeType,trashed,appProperties")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        val res = try {
            executeJson(http, req, classifyError = ::classifyApiError)
        } catch (e: ProviderError) {
            if (e.status == 404) return null
            throw e
        }
        val mimeType = res.stringOrNull("mimeType")
        if (mimeType != null && mimeType != FOLDER_MIME_TYPE) return null
        val id = res.stringOrNull("id") ?: return null
        val name = res.stringOrNull("name").orEmpty()
        val trashed = res.booleanOrNull("trashed") ?: false
        val appMarker = res.objectOrNull("appProperties")?.stringOrNull(APP_FOLDER_MARKER_KEY)
        return DriveFolderMetadata(
            id = id,
            name = name,
            trashed = trashed,
            appMarker = appMarker,
        )
    }

    fun findAppFolder(
        accessToken: String,
        appMarker: String = APP_FOLDER_MARKER_VALUE,
    ): DriveFolder? {
        val escapedMarker = appMarker.replace("'", "\\'")
        val q = "mimeType='$FOLDER_MIME_TYPE' and trashed=false and appProperties has { key='$APP_FOLDER_MARKER_KEY' and value='$escapedMarker' }"
        val base = baseUrl.trimEnd('/')
        val url = "$base/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("fields", "files(id, name, appProperties)")
            .addQueryParameter("orderBy", "createdTime asc")
            .addQueryParameter("pageSize", "1")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        val res = executeJson(http, req, classifyError = ::classifyApiError)
        val files = res.arrayOrNull("files").orEmpty()
        return files.firstNotNullOfOrNull { elem ->
            val o = elem.asJsonObjectOrNull() ?: return@firstNotNullOfOrNull null
            val id = o.stringOrNull("id") ?: return@firstNotNullOfOrNull null
            DriveFolder(
                id = id,
                name = o.stringOrNull("name").orEmpty(),
            )
        }
    }

    fun createAppFolder(
        accessToken: String,
        name: String = DEFAULT_APP_FOLDER_NAME,
        appMarker: String = APP_FOLDER_MARKER_VALUE,
    ): DriveFolder {
        val body = buildJsonObject {
            put("name", name)
            put("mimeType", FOLDER_MIME_TYPE)
            putJsonObject("appProperties") {
                put(APP_FOLDER_MARKER_KEY, appMarker)
            }
        }
        val base = baseUrl.trimEnd('/')
        val url = "$base/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "id,name")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        val res = executeJson(http, req, classifyError = ::classifyApiError)
        return DriveFolder(
            id = res.stringOrNull("id") ?: throw ProviderError(null, "Resposta sem id", ErrorKind.BAD_OUTPUT),
            name = res.stringOrNull("name") ?: name,
        )
    }

    fun ensureAppFolder(
        accessToken: String,
        cachedFolderId: String? = null,
        name: String = DEFAULT_APP_FOLDER_NAME,
        appMarker: String = APP_FOLDER_MARKER_VALUE,
    ): DriveFolder {
        if (!cachedFolderId.isNullOrBlank() && cachedFolderId != "root") {
            val cached = getFolderMetadata(accessToken, cachedFolderId)
            if (cached != null && !cached.trashed && cached.appMarker == appMarker) {
                return DriveFolder(id = cached.id, name = cached.name)
            }
        }
        return findAppFolder(accessToken, appMarker)
            ?: createAppFolder(accessToken, name = name, appMarker = appMarker)
    }

    fun listFolders(accessToken: String, parentId: String = "root"): List<DriveFolder> {
        val q = "mimeType='application/vnd.google-apps.folder' and trashed=false and '$parentId' in parents"
        val base = baseUrl.trimEnd('/')
        val url = "$base/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("fields", "files(id, name)")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        val res = executeJson(http, req, classifyError = ::classifyApiError)
        val files = res.arrayOrNull("files").orEmpty()
        return files.mapNotNull { elem ->
            val o = elem.asJsonObjectOrNull() ?: return@mapNotNull null
            val id = o.stringOrNull("id") ?: return@mapNotNull null
            DriveFolder(
                id = id,
                name = o.stringOrNull("name").orEmpty(),
            )
        }
    }

    fun createFolder(accessToken: String, name: String, parentId: String = "root"): DriveFolder {
        val body = buildJsonObject {
            put("name", name)
            put("mimeType", "application/vnd.google-apps.folder")
            putJsonArray("parents") { add(parentId) }
        }
        val base = baseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$base/drive/v3/files")
            .header("Authorization", "Bearer $accessToken")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        val res = executeJson(http, req, classifyError = ::classifyApiError)
        return DriveFolder(
            id = res.stringOrNull("id") ?: throw ProviderError(null, "Resposta sem id", ErrorKind.BAD_OUTPUT),
            name = res.stringOrNull("name") ?: name,
        )
    }

    fun findUploadedFileByRevision(
        accessToken: String,
        folderId: String?,
        revisionKey: String,
    ): DriveUploadedFile? {
        val trimmedKey = revisionKey.trim().takeIf { it.isNotEmpty() } ?: return null
        val escapedKey = trimmedKey.replace("'", "\\'")
        val baseQuery = "appProperties has { key='$REVISION_KEY_PROPERTY' and value='$escapedKey' } and trashed=false"
        val q = if (!folderId.isNullOrBlank() && folderId != "root") {
            val escapedFolder = folderId.replace("'", "\\'")
            "$baseQuery and '$escapedFolder' in parents"
        } else {
            baseQuery
        }
        val base = baseUrl.trimEnd('/')
        val url = "$base/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("fields", "files(id, name, webViewLink)")
            .addQueryParameter("orderBy", "createdTime desc")
            .addQueryParameter("pageSize", "1")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        val res = executeJson(http, req, classifyError = ::classifyApiError)
        val files = res.arrayOrNull("files").orEmpty()
        return files.firstNotNullOfOrNull { elem ->
            val o = elem.asJsonObjectOrNull() ?: return@firstNotNullOfOrNull null
            val id = o.stringOrNull("id") ?: return@firstNotNullOfOrNull null
            DriveUploadedFile(
                id = id,
                name = o.stringOrNull("name").orEmpty(),
                webViewLink = o.stringOrNull("webViewLink"),
            )
        }
    }

    fun uploadFile(
        accessToken: String,
        folderId: String?,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        revisionKey: String? = null,
    ): DriveUploadedFile {
        val mediaType = mimeType.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
        return uploadMultipart(accessToken, folderId, fileName, bytes.toRequestBody(mediaType), revisionKey)
    }

    fun uploadFile(
        accessToken: String,
        folderId: String?,
        fileName: String,
        mimeType: String,
        file: File,
        revisionKey: String? = null,
    ): DriveUploadedFile {
        val mediaType = mimeType.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
        return if (file.length() > MULTIPART_UPLOAD_LIMIT_BYTES) {
            uploadResumable(accessToken, folderId, fileName, mediaType, file, revisionKey)
        } else {
            uploadMultipart(accessToken, folderId, fileName, file.asRequestBody(mediaType), revisionKey)
        }
    }

    private fun buildUploadMetadata(
        fileName: String,
        folderId: String?,
        revisionKey: String? = null,
    ): JsonObject = buildJsonObject {
        put("name", fileName)
        if (!folderId.isNullOrBlank()) {
            putJsonArray("parents") { add(folderId) }
        }
        val trimmedKey = revisionKey?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedKey != null) {
            putJsonObject("appProperties") {
                put(REVISION_KEY_PROPERTY, trimmedKey)
            }
        }
    }

    private fun uploadMultipart(
        accessToken: String,
        folderId: String?,
        fileName: String,
        fileBody: RequestBody,
        revisionKey: String? = null,
    ): DriveUploadedFile {
        val metadata = buildUploadMetadata(fileName, folderId, revisionKey)
        val metadataBody = metadata.toString().toRequestBody(JSON_TYPE)

        val multipart = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadataBody)
            .addPart(fileBody)
            .build()

        val base = baseUrl.trimEnd('/')
        val url = "$base/upload/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id,name,webViewLink")
            .build()

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .post(multipart)
            .build()

        return parseUploadedFile(executeJson(http, req, classifyError = ::classifyApiError), fileName)
    }

    private fun uploadResumable(
        accessToken: String,
        folderId: String?,
        fileName: String,
        mediaType: okhttp3.MediaType,
        file: File,
        revisionKey: String? = null,
    ): DriveUploadedFile {
        val metadata = buildUploadMetadata(fileName, folderId, revisionKey)
        val metadataBody = metadata.toString().toRequestBody(JSON_TYPE)

        val base = baseUrl.trimEnd('/')
        val initUrl = "$base/upload/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", "id,name,webViewLink")
            .build()

        val initReq = Request.Builder()
            .url(initUrl)
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", mediaType.toString())
            .header("X-Upload-Content-Length", file.length().toString())
            .post(metadataBody)
            .build()

        val sessionUrl = executeRaw(http, initReq, classifyError = ::classifyApiError).use {
            val location = it.header("Location")?.takeIf { loc -> loc.isNotBlank() }
                ?: throw ProviderError(it.code, "Resposta sem cabeçalho Location para upload resumable", ErrorKind.BAD_OUTPUT)
            initUrl.resolve(location)
                ?: throw ProviderError(it.code, "Cabeçalho Location inválido para upload resumable", ErrorKind.BAD_OUTPUT)
        }

        val putReq = Request.Builder()
            .url(sessionUrl)
            .put(file.asRequestBody(mediaType))
            .build()

        return parseUploadedFile(executeJson(http, putReq, classifyError = ::classifyApiError), fileName)
    }

    private fun parseUploadedFile(res: JsonObject, fallbackName: String): DriveUploadedFile = DriveUploadedFile(
        id = res.stringOrNull("id") ?: throw ProviderError(null, "Resposta sem id", ErrorKind.BAD_OUTPUT),
        name = res.stringOrNull("name") ?: fallbackName,
        webViewLink = res.stringOrNull("webViewLink"),
    )

    private fun classifyApiError(status: Int, body: String): ErrorKind = when {
        status == 401 -> ErrorKind.SIGNED_OUT
        status == 403 -> if (DRIVE_QUOTA_ERROR.containsMatchIn(body)) ErrorKind.RATE_LIMIT else ErrorKind.SIGNED_OUT
        status == 404 -> ErrorKind.OTHER
        status == 429 -> ErrorKind.RATE_LIMIT
        status >= 500 -> ErrorKind.SERVER
        else -> classify(status, body)
    }

    companion object {
        const val SCOPE_DRIVE_FILE = GoogleDriveAuth.SCOPE_DRIVE_FILE
        const val DEFAULT_APP_FOLDER_NAME = "BookConverter"
        const val APP_FOLDER_MARKER_KEY = "bookconverterAppFolder"
        const val APP_FOLDER_MARKER_VALUE = "v1"
        const val REVISION_KEY_PROPERTY = "bookconverterRevisionKey"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        const val MULTIPART_UPLOAD_LIMIT_BYTES = 5L * 1024L * 1024L
        private val DRIVE_QUOTA_ERROR = Regex(
            """rateLimitExceeded|userRateLimitExceeded|quotaExceeded|dailyLimitExceeded|sharingRateLimitExceeded""",
            RegexOption.IGNORE_CASE,
        )
    }
}
