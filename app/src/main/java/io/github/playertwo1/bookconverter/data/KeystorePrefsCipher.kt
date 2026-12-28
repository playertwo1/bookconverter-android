package io.github.playertwo1.bookconverter.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Shared Android Keystore AES-GCM helper for encrypting values stored in [SharedPreferences].
 * Decryption failures (for example after restoring preferences to a device without the Keystore key)
 * remove the unreadable entry and return null.
 */
internal class KeystorePrefsCipher internal constructor(
    private val prefs: SharedPreferences,
    private val alias: String,
    private val keyProvider: ((String) -> SecretKey)?,
    private val encodeBase64: (ByteArray) -> String,
    private val decodeBase64: (String) -> ByteArray,
) {
    @Volatile
    private var cachedInjectedKey: SecretKey? = null

    constructor(prefs: SharedPreferences, alias: String) : this(
        prefs = prefs,
        alias = alias,
        keyProvider = null,
        encodeBase64 = { Base64.encodeToString(it, Base64.NO_WRAP) },
        decodeBase64 = { Base64.decode(it, Base64.NO_WRAP) },
    )

    fun decrypt(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return decryptStored(name, stored)
    }

    fun decryptStored(name: String, stored: String): String? {
        val (iv, ct) = try {
            val parts = stored.split(':')
            require(parts.size == 2)
            decodeBase64(parts[0]) to decodeBase64(parts[1])
        } catch (_: IllegalArgumentException) {
            prefs.edit().remove(name).apply()
            return null
        }
        val key = try {
            secretKey()
        } catch (_: Exception) {
            return null
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            prefs.edit().remove(name).apply()
            null
        } catch (_: IllegalArgumentException) {
            prefs.edit().remove(name).apply()
            null
        }
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return encodeBase64(cipher.iv) + ":" + encodeBase64(ct)
    }

    private fun secretKey(): SecretKey {
        keyProvider?.let { provider ->
            cachedInjectedKey?.let { return it }
            return synchronized(KEY_LOCK) {
                cachedInjectedKey?.let { return@synchronized it }
                provider(alias).also { cachedInjectedKey = it }
            }
        }
        KEY_CACHE[alias]?.let { return it }
        return synchronized(KEY_LOCK) {
            KEY_CACHE[alias]?.let { return@synchronized it }
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: generateAesKey()
            KEY_CACHE[alias] = key
            key
        }
    }

    private fun generateAesKey(): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val KEY_LOCK = Any()
        val KEY_CACHE = ConcurrentHashMap<String, SecretKey>()
    }
}
