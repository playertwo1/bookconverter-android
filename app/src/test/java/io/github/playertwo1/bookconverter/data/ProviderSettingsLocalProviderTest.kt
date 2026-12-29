package io.github.playertwo1.bookconverter.data

import android.content.SharedPreferences
import io.github.playertwo1.bookconverter.core.provider.LocalLlmClient
import io.github.playertwo1.bookconverter.core.provider.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.KeyGenerator

class ProviderSettingsLocalProviderTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            return (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        }
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply {
                if (key != null) {
                    pending.remove(key)
                    removals += key
                }
            }
            override fun clear() = apply {
                clearAll = true
                pending.clear()
                removals.clear()
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private fun newSettings(): ProviderSettings {
        val prefs = InMemorySharedPreferences()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = KeystorePrefsCipher(
            prefs = prefs,
            alias = "test-alias",
            keyProvider = { key },
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) },
        )
        return ProviderSettings(prefs = prefs, cipher = cipher)
    }

    @Test
    fun localProviderIsConfiguredByBaseUrlWithoutApiKeyAndCreatesClient() {
        val settings = newSettings()

        assertFalse(settings.hasKey(Provider.LOCAL))
        assertFalse(settings.hasStoredApiKey(Provider.LOCAL))
        assertNull(settings.client(Provider.LOCAL))

        assertTrue(settings.setBaseUrl(Provider.LOCAL, "http://192.168.1.50:11434/v1/"))
        assertEquals("http://192.168.1.50:11434/v1", settings.baseUrl(Provider.LOCAL))
        assertTrue(settings.hasKey(Provider.LOCAL))
        assertFalse(settings.hasStoredApiKey(Provider.LOCAL))

        val client = settings.client(Provider.LOCAL)
        assertNotNull(client)
        assertTrue(client is LocalLlmClient)
    }

    @Test
    fun localProviderRejectsPublicHttpWhileCloudProvidersRejectAllHttpAndKeepSeparateConfig() {
        val settings = newSettings()

        assertFalse(settings.setBaseUrl(Provider.LOCAL, "http://example.com/v1"))
        assertFalse(settings.hasKey(Provider.LOCAL))
        assertNull(settings.client(Provider.LOCAL))

        // Configure both OpenRouter (cloud) and Local / Ollama simultaneously without overwriting each other.
        settings.setKey(Provider.OPENROUTER, "sk-or-cloud")
        assertFalse(settings.setBaseUrl(Provider.OPENROUTER, "http://localhost:11434/v1"))
        assertTrue(settings.setBaseUrl(Provider.OPENROUTER, "https://openrouter.ai/api/v1"))
        assertTrue(settings.setBaseUrl(Provider.LOCAL, "http://localhost:11434/v1"))

        assertTrue(settings.hasKey(Provider.OPENROUTER))
        assertTrue(settings.hasKey(Provider.LOCAL))
        assertEquals("https://openrouter.ai/api/v1", settings.baseUrl(Provider.OPENROUTER))
        assertEquals("http://localhost:11434/v1", settings.baseUrl(Provider.LOCAL))
        assertNotNull(settings.client(Provider.OPENROUTER))
        assertNotNull(settings.client(Provider.LOCAL))
        assertNull(Provider.LOCAL.privacyUrl)
        assertNotNull(Provider.OPENROUTER.privacyUrl)
    }
}
