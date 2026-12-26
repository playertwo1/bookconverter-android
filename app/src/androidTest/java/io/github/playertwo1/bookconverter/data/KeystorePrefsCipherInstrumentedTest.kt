package io.github.playertwo1.bookconverter.data

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class KeystorePrefsCipherInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun roundTripAndCorruptEntryRemovalWorkWithAndroidKeyStore() {
        val prefs = context.getSharedPreferences("keystore_cipher_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val cipher = KeystorePrefsCipher(prefs, "test-keystore-cipher-alias-a")

        val secret = "test-secret-value-12345"
        prefs.edit().putString("entry", cipher.encrypt(secret)).commit()
        assertEquals(secret, cipher.decrypt("entry"))

        prefs.edit().putString("corrupt", "not-valid-iv:not-valid-ciphertext").commit()
        assertTrue(prefs.contains("corrupt"))
        assertNull(cipher.decrypt("corrupt"))
        assertFalse(prefs.contains("corrupt"))

        prefs.edit().clear().commit()
    }

    @Test
    fun isolatedAliasesCannotDecryptEachOthersEntries() {
        val prefs = context.getSharedPreferences("keystore_cipher_isolation_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val cipherA = KeystorePrefsCipher(prefs, "test-keystore-cipher-alias-a")
        val cipherB = KeystorePrefsCipher(prefs, "test-keystore-cipher-alias-b")

        val secret = "alias-a-only-secret"
        prefs.edit().putString("entry", cipherA.encrypt(secret)).commit()
        assertEquals(secret, cipherA.decrypt("entry"))

        assertNull(cipherB.decrypt("entry"))
        assertFalse(prefs.contains("entry"))

        prefs.edit().clear().commit()
    }

    @Test
    fun googleDriveSettingsRoundTripsAndRemovesCorruptTokens() {
        val settings = GoogleDriveSettings(context)
        val tokens = GoogleDriveTokens(
            clientId = "test-client-id",
            clientSecret = "test-client-secret-NOT-REAL",
            accessToken = "ya29.test-access-NOT-REAL",
            refreshToken = "1//test-refresh-NOT-REAL",
            expiresAt = 4_000_000_000L,
            email = "reader@example.com",
        )
        try {
            settings.tokens = tokens
            settings.clientSecret = " test-client-secret-NOT-REAL "

            val otherInstance = GoogleDriveSettings(context)
            assertTrue(otherInstance.isConnected)
            assertEquals("reader@example.com", otherInstance.tokens?.email)
            assertEquals(tokens, otherInstance.tokens)
            assertEquals("test-client-secret-NOT-REAL", GoogleDriveSettings(context).clientSecret)

            val prefsFile = File(context.dataDir, "shared_prefs/google_drive.xml")
            val deadline = System.currentTimeMillis() + 5_000
            while (!(prefsFile.exists() && prefsFile.readText().contains("gdrive.tokens")) && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            assertTrue(prefsFile.readText().contains("gdrive.tokens"))
            assertFalse(prefsFile.readText().contains("NOT-REAL"))

            val rawPrefs = context.getSharedPreferences("google_drive", Context.MODE_PRIVATE)
            rawPrefs.edit().putString("gdrive.tokens", "corrupt:payload").commit()
            assertNull(settings.tokens)
            assertFalse(rawPrefs.contains("gdrive.tokens"))
        } finally {
            settings.tokens = null
            settings.clientSecret = ""
        }
    }
}
