package io.github.playertwo1.bookconverter.data

import android.content.SharedPreferences
import io.github.playertwo1.bookconverter.core.provider.ChatGptClient
import io.github.playertwo1.bookconverter.core.provider.ChatGptTokens
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.RotatingProviderClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator

class ProviderSettingsKeyPoolTest {

    @Test
    fun parseApiKeysSplitsCommasAndNewlinesTrimsDropsBlanksAndDeduplicatesInOrder() {
        assertEquals(emptyList<String>(), parseApiKeys(null))
        assertEquals(emptyList<String>(), parseApiKeys(""))
        assertEquals(emptyList<String>(), parseApiKeys(" , \n , \r\n "))
        assertEquals(listOf("sk-only"), parseApiKeys("  sk-only  "))
        assertEquals(
            listOf("sk-1", "sk-2", "sk-3"),
            parseApiKeys(" sk-1 , sk-2\nsk-1\r\n , sk-3 , , sk-2 "),
        )
    }

    @Test
    fun singleKeyInstallRemainsBackwardCompatibleAndReturnsSingleClient() {
        val prefs = InMemorySharedPreferences()
        val cipher = newCipher(prefs)
        val settings = ProviderSettings(prefs, cipher)

        // Simulate a legacy single-key encrypted entry written directly under key.OPENAI.
        prefs.edit().putString("key.OPENAI", cipher.encrypt("sk-legacy-1")).commit()

        assertTrue(settings.hasKey(Provider.OPENAI))
        assertEquals("sk-legacy-1", settings.key(Provider.OPENAI))
        assertEquals(listOf("sk-legacy-1"), settings.keys(Provider.OPENAI))
        assertEquals(1, settings.keyCount(Provider.OPENAI))

        val client = settings.client(Provider.OPENAI)
        assertNotNull(client)
        assertFalse("Single key must not wrap in RotatingProviderClient", client is RotatingProviderClient)
    }

    @Test
    fun multiKeyPoolNormalizesDeduplicatesAndBuildsRotatingProviderClient() {
        val prefs = InMemorySharedPreferences()
        val settings = ProviderSettings(prefs, newCipher(prefs))

        settings.setKey(Provider.GEMINI, " gk-1 , gk-2 \n gk-1 \r\n gk-3 , ")

        assertTrue(settings.hasKey(Provider.GEMINI))
        assertEquals("gk-1", settings.key(Provider.GEMINI))
        assertEquals(listOf("gk-1", "gk-2", "gk-3"), settings.keys(Provider.GEMINI))
        assertEquals(3, settings.keyCount(Provider.GEMINI))

        val client = settings.client(Provider.GEMINI)
        assertTrue("Multiple keys must return RotatingProviderClient", client is RotatingProviderClient)
        assertEquals(3, (client as RotatingProviderClient).poolSize)

        // Clearing with delimiters-only or blank removes stored key.
        settings.setKey(Provider.GEMINI, " , \n ")
        assertFalse(settings.hasKey(Provider.GEMINI))
        assertNull(settings.key(Provider.GEMINI))
        assertEquals(emptyList<String>(), settings.keys(Provider.GEMINI))
        assertEquals(0, settings.keyCount(Provider.GEMINI))
        assertNull(settings.client(Provider.GEMINI))
    }

    @Test
    fun chatGptOAuthRemainsUnchangedByMultiKeyPool() {
        val prefs = InMemorySharedPreferences()
        val settings = ProviderSettings(prefs, newCipher(prefs))

        assertEquals(0, settings.keyCount(Provider.CHATGPT))
        settings.setChatGptTokens(
            ChatGptTokens(
                clientId = "cid",
                subject = "sub",
                email = "reader@example.com",
                idToken = "id",
                accessToken = "access",
                refreshToken = "refresh",
                expiresAt = Long.MAX_VALUE,
                scopes = "openid",
            ),
        )
        assertTrue(settings.hasKey(Provider.CHATGPT))
        assertEquals(1, settings.keyCount(Provider.CHATGPT))
        assertTrue(settings.client(Provider.CHATGPT) is ChatGptClient)
    }

    private fun newCipher(prefs: SharedPreferences): KeystorePrefsCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return KeystorePrefsCipher(
            prefs = prefs,
            alias = "provider-api-keys",
            keyProvider = { key },
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) },
        )
    }

    private class InMemorySharedPreferences : SharedPreferences {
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

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { if (key != null) updates[key] = values?.toMutableSet() }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?): SharedPreferences.Editor = apply { if (key != null) updates[key] = null }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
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
