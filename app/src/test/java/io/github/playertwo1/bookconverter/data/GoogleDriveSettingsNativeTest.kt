package io.github.playertwo1.bookconverter.data

import android.content.Intent
import android.content.SharedPreferences
import com.sun.net.httpserver.HttpServer
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveApi
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class GoogleDriveSettingsNativeTest {

    private lateinit var server: HttpServer
    private val responses = ConcurrentHashMap<String, MutableList<Pair<Int, String>>>()
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.rawPath + (exchange.requestURI.rawQuery?.let { "?$it" } ?: "")
            val method = exchange.requestMethod
            requests += method to path
            exchange.requestBody.readBytes()

            val key = "$method ${exchange.requestURI.rawPath}"
            val queue = responses[key]
            val (status, body) = if (!queue.isNullOrEmpty()) {
                queue.removeAt(0)
            } else {
                404 to """{"error":{"code":404,"message":"Not found"}}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun enqueue(method: String, path: String, status: Int, jsonBody: String) {
        responses.getOrPut("$method $path") { mutableListOf() }.add(status to jsonBody)
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.address.port}"

    private fun newSettings(
        prefs: SharedPreferences = InMemoryPrefs(),
        nativeAuthClient: NativeDriveAuthClient? = null,
    ): GoogleDriveSettings {
        val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = KeystorePrefsCipher(
            prefs = prefs,
            alias = "test-drive-native",
            keyProvider = { key },
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) },
        )
        return GoogleDriveSettings(
            prefs = prefs,
            cipher = cipher,
            api = GoogleDriveApi(baseUrl = baseUrl()),
            nativeAuthClient = nativeAuthClient,
        )
    }

    @Test
    fun connectNativeAccountVerifiesAboutUserAndReusesFolderWithoutDuplicating() = runBlocking {
        val prefs = InMemoryPrefs()
        val settings = newSettings(prefs)

        enqueue("GET", "/drive/v3/about", 200, """{"user":{"emailAddress":"leitor@gmail.com","displayName":"Leitor"}}""")
        enqueue("GET", "/drive/v3/files", 200, """{"files":[]}""")
        enqueue("POST", "/drive/v3/files", 200, """{"id":"bc-folder-1","name":"BookConverter"}""")

        val first = settings.connectNativeAccount("native-tok-1")
        assertEquals("leitor@gmail.com", first.account.email)
        assertEquals("bc-folder-1", first.folder.id)
        assertEquals("BookConverter", first.folder.name)
        assertTrue(settings.isConnected)
        assertEquals(DriveAuthMode.NATIVE_PLAY_SERVICES, settings.authMode)
        assertEquals("leitor@gmail.com", settings.accountEmail)
        assertEquals("bc-folder-1", settings.selectedFolderId)
        assertEquals("BookConverter", settings.selectedFolderName)
        assertEquals("bc-folder-1", settings.getAccountFolderId("leitor@gmail.com"))

        // Disconnect and reconnect same account -> should check cached folder metadata and NOT POST a new folder.
        settings.clearAuth()
        assertFalse(settings.isConnected)
        assertEquals(DriveAuthMode.NONE, settings.authMode)
        assertNull(settings.accountEmail)

        requests.clear()
        enqueue("GET", "/drive/v3/about", 200, """{"user":{"emailAddress":"leitor@gmail.com","displayName":"Leitor"}}""")
        enqueue(
            "GET",
            "/drive/v3/files/bc-folder-1",
            200,
            """{"id":"bc-folder-1","name":"BookConverter","mimeType":"application/vnd.google-apps.folder","trashed":false,"appProperties":{"bookconverterAppFolder":"v1"}}""",
        )

        val second = settings.connectNativeAccount("native-tok-2")
        assertEquals("bc-folder-1", second.folder.id)
        assertTrue(settings.isConnected)
        assertFalse(
            "Reconnect must not create a duplicate folder",
            requests.any { (method, _) -> method == "POST" },
        )
    }

    @Test
    fun connectNativeAccountDoesNotAssociateDestinationWhenAboutUserFails() = runBlocking {
        val settings = newSettings()
        enqueue("GET", "/drive/v3/about", 401, """{"error":{"code":401,"message":"Unauthorized"}}""")

        var thrown: ProviderError? = null
        try {
            settings.connectNativeAccount("bad-token")
        } catch (e: ProviderError) {
            thrown = e
        }

        assertNotNull(thrown)
        assertFalse(settings.isConnected)
        assertEquals(DriveAuthMode.NONE, settings.authMode)
        assertEquals("root", settings.selectedFolderId)
    }

    @Test
    fun legacyCredentialsRemainIntactWhenConnectingNativeAccount() = runBlocking {
        val prefs = InMemoryPrefs()
        val settings = newSettings(prefs)
        settings.clientId = "legacy-cid"
        settings.clientSecret = "legacy-secret"
        settings.tokens = GoogleDriveTokens(
            clientId = "legacy-cid",
            clientSecret = "legacy-secret",
            accessToken = "legacy-acc",
            refreshToken = "legacy-ref",
            expiresAt = 2_000_000_000L,
            email = "legacy@example.com",
        )
        assertEquals(DriveAuthMode.LEGACY_LOOPBACK, settings.authMode)

        enqueue("GET", "/drive/v3/about", 200, """{"user":{"emailAddress":"novo@gmail.com"}}""")
        enqueue("GET", "/drive/v3/files", 200, """{"files":[{"id":"bc-2","name":"BookConverter"}]}""")

        settings.connectNativeAccount("native-tok")

        assertEquals(DriveAuthMode.NATIVE_PLAY_SERVICES, settings.authMode)
        assertEquals("novo@gmail.com", settings.accountEmail)
        assertEquals("legacy-cid", settings.clientId)
        assertEquals("legacy-secret", settings.clientSecret)
        assertEquals("legacy-ref", settings.tokens?.refreshToken)
    }

    @Test
    fun uploadTestFileSendsSmallTextFileToConfiguredFolder() = runBlocking {
        val settings = newSettings()
        enqueue("GET", "/drive/v3/about", 200, """{"user":{"emailAddress":"leitor@gmail.com"}}""")
        enqueue("GET", "/drive/v3/files", 200, """{"files":[{"id":"bc-fold","name":"BookConverter"}]}""")
        settings.connectNativeAccount("native-tok-up")

        enqueue("POST", "/upload/drive/v3/files", 200, """{"id":"test-file-id","name":"bookconverter-teste.txt"}""")
        val uploaded = settings.uploadTestFile()

        assertEquals("test-file-id", uploaded.id)
        assertEquals("bookconverter-teste.txt", uploaded.name)
    }

    private class FakeAuthClient(var result: NativeDriveAuthResult) : NativeDriveAuthClient {
        val requestedAccounts = mutableListOf<String?>()
        val clearedTokens = mutableListOf<String>()
        override fun isPlayServicesAvailable(): Boolean = true
        override suspend fun authorize(accountName: String?): NativeDriveAuthResult {
            requestedAccounts += accountName
            return result
        }
        override suspend fun clearToken(accessToken: String) {
            clearedTokens += accessToken
        }
        override fun parseActivityResult(intent: Intent?): NativeDriveAuthResult = result
    }

    @Test
    fun nativeTokenIsRenewedForTheConnectedAccountAndOnlyReusedOnTransientFailure() = runBlocking {
        val auth = FakeAuthClient(NativeDriveAuthResult.Authorized("fresh-token"))
        val settings = newSettings(nativeAuthClient = auth)
        enqueue("GET", "/drive/v3/about", 200, """{"user":{"emailAddress":"leitor@gmail.com"}}""")
        enqueue("GET", "/drive/v3/files", 200, """{"files":[{"id":"bc-fold","name":"BookConverter"}]}""")
        settings.connectNativeAccount("expired-token")

        assertEquals("fresh-token", settings.validAccessToken())
        assertEquals(listOf<String?>("leitor@gmail.com"), auth.requestedAccounts)

        auth.result = NativeDriveAuthResult.Failed("sem rede")
        assertEquals("fresh-token", settings.validAccessToken())

        auth.result = NativeDriveAuthResult.Cancelled
        assertNull(settings.validAccessToken())
    }

    @Test
    fun rejectedNativeTokenIsClearedFromPlayServicesCache() = runBlocking {
        val auth = FakeAuthClient(NativeDriveAuthResult.Failed("sem rede"))
        val settings = newSettings(nativeAuthClient = auth)
        enqueue("GET", "/drive/v3/about", 200, """{"user":{"emailAddress":"leitor@gmail.com"}}""")
        enqueue("GET", "/drive/v3/files", 200, """{"files":[{"id":"bc-fold","name":"BookConverter"}]}""")
        settings.connectNativeAccount("rejected-token")

        settings.discardRejectedNativeToken()

        assertEquals(listOf("rejected-token"), auth.clearedTokens)
        assertNull(settings.validAccessToken())
    }

    private class InMemoryPrefs : SharedPreferences {
        private val data = ConcurrentHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (if (key != null) data[key] as? String else null) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (if (key != null) data[key] as? MutableSet<String> else null) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (if (key != null) data[key] as? Int else null) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (if (key != null) data[key] as? Long else null) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (if (key != null) data[key] as? Float else null) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (if (key != null) data[key] as? Boolean else null) ?: defValue

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor(data)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private class Editor(private val target: ConcurrentHashMap<String, Any?>) : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) updates[key] = values?.toMutableSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) updates[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) target.clear()
                updates.forEach { (k, v) -> if (v == null) target.remove(k) else target[k] = v }
            }
        }
    }
}
