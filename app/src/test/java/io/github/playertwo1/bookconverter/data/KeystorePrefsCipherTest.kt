package io.github.playertwo1.bookconverter.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class KeystorePrefsCipherTest {

    @Test
    fun encryptAndDecryptRoundTripUsesColonDelimitedIvAndCiphertext() {
        val prefs = InMemorySharedPreferences()
        val keyStore = InMemoryKeyStore()
        val cipher = newCipher(prefs, "provider-api-keys", keyStore)

        val secret = "sk-test-NOT-A-REAL-KEY-çãé-🚀"
        val encrypted1 = cipher.encrypt(secret)
        val encrypted2 = cipher.encrypt(secret)

        assertNotEquals(encrypted1, encrypted2)
        assertFalse(encrypted1.contains("NOT-A-REAL-KEY"))
        val parts = encrypted1.split(':')
        assertEquals(2, parts.size)
        assertTrue(parts[0].isNotBlank())
        assertTrue(parts[1].isNotBlank())

        prefs.edit().putString("key.OPENAI", encrypted1).apply()
        assertEquals(secret, cipher.decrypt("key.OPENAI"))
        assertTrue(prefs.contains("key.OPENAI"))
    }

    @Test
    fun decryptReturnsNullWhenKeyIsMissing() {
        val prefs = InMemorySharedPreferences()
        val cipher = newCipher(prefs, "provider-api-keys", InMemoryKeyStore())

        assertNull(cipher.decrypt("key.MISSING"))
        assertFalse(prefs.contains("key.MISSING"))
    }

    @Test
    fun decryptRemovesCorruptEntriesAndReturnsNull() {
        val prefs = InMemorySharedPreferences()
        val keyStore = InMemoryKeyStore()
        val cipher = newCipher(prefs, "google-drive-tokens", keyStore)

        val valid = cipher.encrypt("valid-secret")
        val (iv, ct) = valid.split(':')
        val tamperedCt = Base64.getEncoder().encodeToString(
            Base64.getDecoder().decode(ct).apply { this[0] = (this[0].toInt() xor 0xFF).toByte() },
        )

        val corruptSamples = mapOf(
            "no_colon" to "not-colon-separated",
            "extra_colon" to "$iv:$ct:extra",
            "invalid_base64" to "%%%:$$$",
            "tampered_gcm_tag" to "$iv:$tamperedCt",
            "empty" to "",
        )

        corruptSamples.forEach { (key, value) ->
            prefs.edit().putString(key, value).apply()
            assertTrue("expected $key to exist before decrypt", prefs.contains(key))
            assertNull("expected null for corrupt entry $key", cipher.decrypt(key))
            assertFalse("expected corrupt entry $key to be removed", prefs.contains(key))
        }
    }

    @Test
    fun decryptWithDifferentAliasFailsAndRemovesUnreadableEntry() {
        val prefs = InMemorySharedPreferences()
        val keyStore = InMemoryKeyStore()
        val providerCipher = newCipher(prefs, "provider-api-keys", keyStore)
        val driveCipher = newCipher(prefs, "google-drive-tokens", keyStore)

        val secret = "isolated-credential-value"
        prefs.edit().putString("shared.entry", providerCipher.encrypt(secret)).apply()

        assertEquals(secret, providerCipher.decrypt("shared.entry"))
        assertNull(driveCipher.decrypt("shared.entry"))
        assertFalse(prefs.contains("shared.entry"))
    }

    @Test
    fun concurrentAccessSharesSynchronizedKeyProvisioning() {
        val prefs = InMemorySharedPreferences()
        val keyStore = InMemoryKeyStore()
        val activeProvisioners = AtomicInteger(0)
        val maxConcurrentProvisioners = AtomicInteger(0)
        val threadCount = 8
        val startGate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threadCount)

        try {
            val tasks = (0 until threadCount).map { idx ->
                Callable {
                    val cipher = KeystorePrefsCipher(
                        prefs = prefs,
                        alias = "concurrent-alias",
                        keyProvider = { alias ->
                            val current = activeProvisioners.incrementAndGet()
                            maxConcurrentProvisioners.accumulateAndGet(current, ::maxOf)
                            try {
                                Thread.sleep(10)
                                keyStore.getOrCreate(alias)
                            } finally {
                                activeProvisioners.decrementAndGet()
                            }
                        },
                        encodeBase64 = { Base64.getEncoder().encodeToString(it) },
                        decodeBase64 = { Base64.getDecoder().decode(it) },
                    )
                    assertTrue(startGate.await(5, TimeUnit.SECONDS))
                    val plain = "secret-$idx"
                    val encrypted = cipher.encrypt(plain)
                    prefs.edit().putString("entry.$idx", encrypted).apply()
                    assertEquals(plain, cipher.decrypt("entry.$idx"))
                }
            }
            val futures = tasks.map { pool.submit(it) }
            startGate.countDown()
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, maxConcurrentProvisioners.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun secretKeyIsResolvedOncePerCipherInstanceAcrossRepeatedEncryptAndDecryptCalls() {
        val prefs = InMemorySharedPreferences()
        val keyStore = InMemoryKeyStore()
        val resolutions = AtomicInteger(0)
        val cipher = KeystorePrefsCipher(
            prefs = prefs,
            alias = "cached-alias",
            keyProvider = { alias ->
                resolutions.incrementAndGet()
                keyStore.getOrCreate(alias)
            },
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) },
        )

        repeat(5) { idx ->
            val encrypted = cipher.encrypt("payload-$idx")
            prefs.edit().putString("k.$idx", encrypted).apply()
            assertEquals("payload-$idx", cipher.decrypt("k.$idx"))
        }

        assertEquals(1, resolutions.get())
    }

    @Test
    fun transientKeystoreErrorDoesNotDeleteValidPreference() {
        val prefs = InMemorySharedPreferences()
        val keyStore = InMemoryKeyStore()
        val writer = newCipher(prefs, "transient-alias", keyStore)
        val encrypted = writer.encrypt("keep-this-secret")
        prefs.edit().putString("entry", encrypted).apply()

        val failingReader = KeystorePrefsCipher(
            prefs = prefs,
            alias = "transient-alias",
            keyProvider = { throw IllegalStateException("Keystore temporarily unavailable") },
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) },
        )

        assertNull(failingReader.decrypt("entry"))
        assertTrue("Transient Keystore error must not remove valid entry", prefs.contains("entry"))
        assertEquals("keep-this-secret", writer.decrypt("entry"))
    }

    private fun newCipher(
        prefs: SharedPreferences,
        alias: String,
        keyStore: InMemoryKeyStore,
    ): KeystorePrefsCipher = KeystorePrefsCipher(
        prefs = prefs,
        alias = alias,
        keyProvider = keyStore::getOrCreate,
        encodeBase64 = { Base64.getEncoder().encodeToString(it) },
        decodeBase64 = { Base64.getDecoder().decode(it) },
    )

    private class InMemoryKeyStore {
        private val keys = ConcurrentHashMap<String, SecretKey>()

        fun getOrCreate(alias: String): SecretKey = keys.computeIfAbsent(alias) {
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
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
