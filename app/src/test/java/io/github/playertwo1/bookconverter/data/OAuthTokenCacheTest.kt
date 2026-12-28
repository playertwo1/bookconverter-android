package io.github.playertwo1.bookconverter.data

import android.content.SharedPreferences
import com.sun.net.httpserver.HttpServer
import io.github.playertwo1.bookconverter.core.provider.ChatGptTokens
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveAuth
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class OAuthTokenCacheTest {

    @Test
    fun providerSettingsCachesValidChatGptTokensWithoutRepeatedDecryption() {
        val prefs = TestSharedPreferences()
        val key = generateAesKey()
        val decodeCount = AtomicInteger(0)
        val cipher = newCountingCipher(prefs, "provider-api-keys", key, decodeCount)
        val writer = ProviderSettings(prefs, cipher)

        val futureExpiry = (System.currentTimeMillis() / 1000L) + 3_600L
        val tokens = sampleChatGptTokens(accessToken = "at-cached-1", expiresAt = futureExpiry)
        writer.setChatGptTokens(tokens)

        val reader = ProviderSettings(prefs, newCountingCipher(prefs, "provider-api-keys", key, decodeCount))
        repeat(10) {
            assertEquals("at-cached-1", reader.chatGptAccessToken())
        }
        assertEquals(
            "Valid cached token should not trigger Base64 decode / AES decryption on repeated reads",
            0,
            decodeCount.get(),
        )
    }

    @Test
    fun providerSettingsRefreshesExactlyOnceUnderConcurrentCallsWhenExpiringSoon() {
        val prefs = TestSharedPreferences()
        val key = generateAesKey()
        val cipher = newCountingCipher(prefs, "provider-api-keys", key, AtomicInteger(0))
        val refreshCalls = AtomicInteger(0)
        val expiringSoon = sampleChatGptTokens(
            accessToken = "at-expiring",
            expiresAt = (System.currentTimeMillis() / 1000L) + 10L,
        )
        val refreshed = sampleChatGptTokens(
            accessToken = "at-refreshed",
            expiresAt = (System.currentTimeMillis() / 1000L) + 7_200L,
        )

        val settings = ProviderSettings(
            prefs = prefs,
            cipher = cipher,
            refreshTokens = {
                refreshCalls.incrementAndGet()
                Thread.sleep(30)
                refreshed
            },
        )
        settings.setChatGptTokens(expiringSoon)

        val threadCount = 8
        val startGate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threadCount)
        try {
            val futures = (0 until threadCount).map {
                pool.submit(
                    Callable {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        settings.chatGptAccessToken()
                    },
                )
            }
            startGate.countDown()
            val results = futures.map { it.get(10, TimeUnit.SECONDS) }
            assertTrue(results.all { it == "at-refreshed" })
            assertEquals(1, refreshCalls.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun providerSettingsInvalidatesCacheOnSecondInstanceUpdateOrSignOut() {
        val prefs = TestSharedPreferences()
        val key = generateAesKey()
        val instanceA = ProviderSettings(prefs, newCountingCipher(prefs, "provider-api-keys", key, AtomicInteger(0)))
        val instanceB = ProviderSettings(prefs, newCountingCipher(prefs, "provider-api-keys", key, AtomicInteger(0)))

        val futureExpiry = (System.currentTimeMillis() / 1000L) + 3_600L
        instanceA.setChatGptTokens(sampleChatGptTokens(accessToken = "at-one", expiresAt = futureExpiry))
        assertEquals("at-one", instanceA.chatGptAccessToken())

        instanceB.setChatGptTokens(sampleChatGptTokens(accessToken = "at-two", expiresAt = futureExpiry))
        assertEquals("at-two", instanceA.chatGptAccessToken())

        instanceB.setChatGptTokens(null)
        assertNull(instanceA.chatGptTokens())
    }

    @Test
    fun googleDriveSettingsCachesTokensAcrossIsConnectedAndEmailReadsAndInvalidatesOnClear() {
        val prefs = TestSharedPreferences()
        val key = generateAesKey()
        val decodeCount = AtomicInteger(0)
        val cipher = newCountingCipher(prefs, "google-drive-tokens", key, decodeCount)
        val tokens = GoogleDriveTokens(
            clientId = "cid",
            clientSecret = "csec",
            accessToken = "ya29.drive-token",
            refreshToken = "1//refresh",
            expiresAt = (System.currentTimeMillis() / 1000L) + 3_600L,
            email = "reader@example.com",
        )

        // Seed raw encrypted preference directly so first read is a cold cache miss
        prefs.edit().putString("gdrive.tokens", cipher.encrypt(tokens.toJson())).commit()

        val settingsA = GoogleDriveSettings(prefs, cipher)
        val settingsB = GoogleDriveSettings(prefs, newCountingCipher(prefs, "google-drive-tokens", key, decodeCount))

        assertTrue(settingsA.isConnected)
        assertEquals("reader@example.com", settingsA.tokens?.email)
        assertEquals("reader@example.com", settingsB.tokens?.email)
        // Cold read decodes IV + ciphertext once (2 Base64 decodes); subsequent reads decode 0 times
        assertEquals(2, decodeCount.get())

        val rotated = tokens.copy(email = "updated@example.com", accessToken = "ya29.rotated")
        settingsB.tokens = rotated
        assertEquals("updated@example.com", settingsA.tokens?.email)
        assertEquals(2, decodeCount.get())

        settingsB.clearAuth()
        assertFalse(settingsA.isConnected)
        assertNull(settingsA.tokens)
    }

    @Test
    fun coldCacheMissReadsSharedPreferencesExactlyOnce() {
        val prefs = TestSharedPreferences()
        val key = generateAesKey()
        val cipher = newCountingCipher(prefs, "provider-api-keys", key, AtomicInteger(0))
        val tokens = sampleChatGptTokens(
            accessToken = "at-cold-single-read",
            expiresAt = (System.currentTimeMillis() / 1000L) + 3_600L,
        )
        prefs.edit().putString("oauth.CHATGPT", cipher.encrypt(tokens.toJson())).commit()
        prefs.getStringCalls.set(0)

        val settings = ProviderSettings(prefs, cipher)
        val loaded = settings.chatGptTokens()
        assertEquals("at-cold-single-read", loaded?.accessToken)
        assertEquals(
            "Cold miss should read ciphertext from SharedPreferences once and pass it to decryptStored",
            1,
            prefs.getStringCalls.get(),
        )
    }

    @Test
    fun chatGptAndGoogleDriveRefreshLocksAreIsolated() {
        val chatPrefs = TestSharedPreferences()
        val drivePrefs = TestSharedPreferences()
        val key = generateAesKey()
        val chatEnteredRefresh = CountDownLatch(1)
        val releaseChatRefresh = CountDownLatch(1)
        val expiringSoon = (System.currentTimeMillis() / 1000L) + 5L
        val freshExpiry = (System.currentTimeMillis() / 1000L) + 3_600L

        val chatSettings = ProviderSettings(
            prefs = chatPrefs,
            cipher = newCountingCipher(chatPrefs, "provider-api-keys", key, AtomicInteger(0)),
            refreshTokens = {
                chatEnteredRefresh.countDown()
                assertTrue(releaseChatRefresh.await(5, TimeUnit.SECONDS))
                sampleChatGptTokens(accessToken = "at-chat-refreshed", expiresAt = freshExpiry)
            },
        )
        chatSettings.setChatGptTokens(sampleChatGptTokens(accessToken = "at-chat-old", expiresAt = expiringSoon))

        val driveTokens = GoogleDriveTokens(
            clientId = "cid",
            clientSecret = "csec",
            accessToken = "ya29.drive-old",
            refreshToken = "1//refresh",
            expiresAt = expiringSoon,
            email = "drive@example.com",
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/token") { exchange ->
            val body = """{"access_token":"ya29.drive-fresh","expires_in":3600}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val driveSettings = GoogleDriveSettings(
            prefs = drivePrefs,
            cipher = newCountingCipher(drivePrefs, "google-drive-tokens", key, AtomicInteger(0)),
            auth = GoogleDriveAuth(tokenEndpoint = "http://127.0.0.1:${server.address.port}/token"),
        )
        driveSettings.tokens = driveTokens

        val pool = Executors.newFixedThreadPool(2)
        try {
            val chatFuture = pool.submit(Callable { chatSettings.chatGptAccessToken() })
            assertTrue("ChatGPT refresh should start", chatEnteredRefresh.await(5, TimeUnit.SECONDS))

            // While ChatGPT holds its refresh lock, Google Drive refresh must complete without blocking
            val driveFuture = pool.submit(Callable { runBlocking { driveSettings.validAccessToken() } })
            assertEquals("ya29.drive-fresh", driveFuture.get(3, TimeUnit.SECONDS))

            releaseChatRefresh.countDown()
            assertEquals("at-chat-refreshed", chatFuture.get(5, TimeUnit.SECONDS))
        } finally {
            releaseChatRefresh.countDown()
            pool.shutdownNow()
            server.stop(0)
        }
    }

    private fun sampleChatGptTokens(accessToken: String, expiresAt: Long) = ChatGptTokens(
        clientId = "client-1",
        subject = "sub-1",
        email = "user@example.com",
        idToken = "id-token",
        accessToken = accessToken,
        refreshToken = "refresh-token",
        expiresAt = expiresAt,
        scopes = "openid email",
    )

    private fun generateAesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun newCountingCipher(
        prefs: SharedPreferences,
        alias: String,
        key: SecretKey,
        decodeCount: AtomicInteger,
    ): KeystorePrefsCipher = KeystorePrefsCipher(
        prefs = prefs,
        alias = alias,
        keyProvider = { key },
        encodeBase64 = { Base64.getEncoder().encodeToString(it) },
        decodeBase64 = {
            decodeCount.incrementAndGet()
            Base64.getDecoder().decode(it)
        },
    )

    private class TestSharedPreferences : SharedPreferences {
        private val data = ConcurrentHashMap<String, Any?>()
        val getStringCalls = AtomicInteger(0)

        override fun getAll(): MutableMap<String, *> = HashMap(data)

        override fun getString(key: String?, defValue: String?): String? {
            getStringCalls.incrementAndGet()
            return (if (key != null) data[key] as? String else null) ?: defValue
        }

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

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = values?.toMutableSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = null
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) target.clear()
                updates.forEach { (k, v) ->
                    if (v == null) target.remove(k) else target[k] = v
                }
            }
        }
    }
}
