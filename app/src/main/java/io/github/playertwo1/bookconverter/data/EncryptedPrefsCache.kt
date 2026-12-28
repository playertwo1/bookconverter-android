package io.github.playertwo1.bookconverter.data

import android.content.SharedPreferences
import java.lang.ref.WeakReference

/**
 * Shared read-through/write-through cache and double-checked refresh lock for AES-GCM encrypted
 * JSON blobs stored in [SharedPreferences].
 *
 * Each settings store owns its own [EncryptedPrefsCache] instance so refreshes in one store
 * never block another.
 */
internal class EncryptedPrefsCache<T : Any>(
    private val key: String,
    private val serialize: (T) -> String,
    private val deserialize: (String) -> T,
) {
    private class Entry<T : Any>(
        private val prefsRef: WeakReference<SharedPreferences>,
        val rawCiphertext: String,
        val value: T,
    ) {
        fun matches(prefs: SharedPreferences, raw: String): Boolean = prefsRef.get() === prefs && rawCiphertext == raw

        fun belongsTo(prefs: SharedPreferences): Boolean = prefsRef.get() === prefs
    }

    @PublishedApi
    internal val refreshLock = Any()

    @Volatile
    private var cached: Entry<T>? = null

    fun get(prefs: SharedPreferences, cipher: KeystorePrefsCipher): T? {
        val raw = prefs.getString(key, null)
        if (raw == null) {
            clearIfMatches(prefs)
            return null
        }
        val hit = cached
        if (hit != null && hit.matches(prefs, raw)) {
            return hit.value
        }
        val decrypted = cipher.decryptStored(key, raw)
        val parsed = if (decrypted != null) {
            runCatching { deserialize(decrypted) }.getOrNull()
        } else {
            clearIfMatches(prefs)
            null
        }
        if (parsed != null) {
            cached = Entry(WeakReference(prefs), raw, parsed)
        }
        return parsed
    }

    fun set(
        prefs: SharedPreferences,
        cipher: KeystorePrefsCipher,
        value: T?,
        onClear: SharedPreferences.Editor.() -> Unit = {},
    ) {
        if (value == null) {
            clearIfMatches(prefs)
            prefs.edit().remove(key).apply(onClear).commit()
        } else {
            val encrypted = cipher.encrypt(serialize(value))
            prefs.edit().putString(key, encrypted).commit()
            cached = Entry(WeakReference(prefs), encrypted, value)
        }
    }

    inline fun <R> withFreshValue(
        prefs: SharedPreferences,
        cipher: KeystorePrefsCipher,
        isFresh: (T) -> Boolean,
        onMissing: () -> R,
        onFresh: (T) -> R,
        refresh: (T) -> R,
    ): R {
        val current = get(prefs, cipher)
        if (current != null && isFresh(current)) {
            return onFresh(current)
        }
        return synchronized(refreshLock) {
            val latest = get(prefs, cipher) ?: return@synchronized onMissing()
            if (isFresh(latest)) return@synchronized onFresh(latest)
            refresh(latest)
        }
    }

    private fun clearIfMatches(prefs: SharedPreferences) {
        if (cached?.belongsTo(prefs) == true) {
            cached = null
        }
    }
}
