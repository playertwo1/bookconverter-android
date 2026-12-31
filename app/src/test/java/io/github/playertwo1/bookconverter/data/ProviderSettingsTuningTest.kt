package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderSettingsTuningTest {

    @Test
    fun codecReturnsExistingDefaultsWhenUnset() {
        val intPrefs = mutableMapOf<String, Int>()
        val longPrefs = mutableMapOf<String, Long>()

        for (provider in Provider.entries) {
            val tuning = ProviderTuningPreferencesCodec.read(
                provider = provider,
                getInt = { key, default -> intPrefs[key] ?: default },
                getLong = { key, default -> longPrefs[key] ?: default },
            )
            assertEquals(4, tuning.maxConcurrency)
            assertEquals(0L, tuning.requestIntervalMs)
            assertEquals(3000, tuning.maxChunkChars)
            assertTrue(tuning.isDefault)
        }
    }

    @Test
    fun codecRoundTripsPerProviderAndResetsCleanly() {
        val intPrefs = mutableMapOf<String, Int>()
        val longPrefs = mutableMapOf<String, Long>()

        val geminiTuning = ProviderTuning(
            maxConcurrency = 1,
            requestIntervalMs = 4_000L,
            maxChunkChars = 2_000,
        )
        val openRouterTuning = ProviderTuning(
            maxConcurrency = 8,
            requestIntervalMs = 0L,
            maxChunkChars = 6_000,
        )

        ProviderTuningPreferencesCodec.write(
            provider = Provider.GEMINI,
            tuning = geminiTuning,
            putInt = { k, v -> intPrefs[k] = v },
            putLong = { k, v -> longPrefs[k] = v },
        )
        ProviderTuningPreferencesCodec.write(
            provider = Provider.OPENROUTER,
            tuning = openRouterTuning,
            putInt = { k, v -> intPrefs[k] = v },
            putLong = { k, v -> longPrefs[k] = v },
        )

        val restoredGemini = ProviderTuningPreferencesCodec.read(
            provider = Provider.GEMINI,
            getInt = { k, d -> intPrefs[k] ?: d },
            getLong = { k, d -> longPrefs[k] ?: d },
        )
        val restoredOpenRouter = ProviderTuningPreferencesCodec.read(
            provider = Provider.OPENROUTER,
            getInt = { k, d -> intPrefs[k] ?: d },
            getLong = { k, d -> longPrefs[k] ?: d },
        )
        val untouchedOpenAi = ProviderTuningPreferencesCodec.read(
            provider = Provider.OPENAI,
            getInt = { k, d -> intPrefs[k] ?: d },
            getLong = { k, d -> longPrefs[k] ?: d },
        )

        assertEquals(geminiTuning, restoredGemini)
        assertEquals(openRouterTuning, restoredOpenRouter)
        assertEquals(ProviderTuning(), untouchedOpenAi)
        assertFalse(restoredGemini.isDefault)

        ProviderTuningPreferencesCodec.reset(
            provider = Provider.GEMINI,
            remove = { key ->
                intPrefs.remove(key)
                longPrefs.remove(key)
            },
        )
        assertFalse(intPrefs.containsKey(ProviderTuningPreferencesCodec.concurrencyKey(Provider.GEMINI)))
        assertFalse(longPrefs.containsKey(ProviderTuningPreferencesCodec.intervalMsKey(Provider.GEMINI)))
        assertFalse(intPrefs.containsKey(ProviderTuningPreferencesCodec.chunkCharsKey(Provider.GEMINI)))
        assertEquals(
            ProviderTuning(),
            ProviderTuningPreferencesCodec.read(
                provider = Provider.GEMINI,
                getInt = { k, d -> intPrefs[k] ?: d },
                getLong = { k, d -> longPrefs[k] ?: d },
            ),
        )
        // Resetting Gemini must not affect OpenRouter.
        assertEquals(
            openRouterTuning,
            ProviderTuningPreferencesCodec.read(
                provider = Provider.OPENROUTER,
                getInt = { k, d -> intPrefs[k] ?: d },
                getLong = { k, d -> longPrefs[k] ?: d },
            ),
        )
    }

    @Test
    fun codecClampsOutOfRangeValuesOnWriteAndRead() {
        val intPrefs = mutableMapOf<String, Int>()
        val longPrefs = mutableMapOf<String, Long>()

        ProviderTuningPreferencesCodec.write(
            provider = Provider.CHATGPT,
            tuning = ProviderTuning(maxConcurrency = 0, requestIntervalMs = -100L, maxChunkChars = 10),
            putInt = { k, v -> intPrefs[k] = v },
            putLong = { k, v -> longPrefs[k] = v },
        )
        assertEquals(
            ProviderTuning(
                maxConcurrency = ProviderTuning.MIN_CONCURRENCY,
                requestIntervalMs = ProviderTuning.MIN_REQUEST_INTERVAL_MS,
                maxChunkChars = ProviderTuning.MIN_CHUNK_CHARS,
            ),
            ProviderTuningPreferencesCodec.read(
                provider = Provider.CHATGPT,
                getInt = { k, d -> intPrefs[k] ?: d },
                getLong = { k, d -> longPrefs[k] ?: d },
            ),
        )

        // Simulate corrupt/out-of-range prefs stored directly on disk.
        intPrefs[ProviderTuningPreferencesCodec.concurrencyKey(Provider.ANTHROPIC)] = 999
        longPrefs[ProviderTuningPreferencesCodec.intervalMsKey(Provider.ANTHROPIC)] = 999_999L
        intPrefs[ProviderTuningPreferencesCodec.chunkCharsKey(Provider.ANTHROPIC)] = 500_000
        assertEquals(
            ProviderTuning(
                maxConcurrency = ProviderTuning.MAX_CONCURRENCY,
                requestIntervalMs = ProviderTuning.MAX_REQUEST_INTERVAL_MS,
                maxChunkChars = ProviderTuning.MAX_CHUNK_CHARS,
            ),
            ProviderTuningPreferencesCodec.read(
                provider = Provider.ANTHROPIC,
                getInt = { k, d -> intPrefs[k] ?: d },
                getLong = { k, d -> longPrefs[k] ?: d },
            ),
        )
    }

    @Test
    fun codecRoundTripsClampsAndClearsSamplingFields() {
        val intPrefs = mutableMapOf<String, Int>()
        val longPrefs = mutableMapOf<String, Long>()
        val stringPrefs = mutableMapOf<String, String>()

        val custom = ProviderTuning(
            maxConcurrency = 4,
            requestIntervalMs = 0L,
            maxChunkChars = 3_000,
            temperature = 0.75,
            topP = 0.9,
        )
        assertFalse(custom.isDefault)

        ProviderTuningPreferencesCodec.write(
            provider = Provider.OPENAI,
            tuning = custom,
            putInt = { k, v -> intPrefs[k] = v },
            putLong = { k, v -> longPrefs[k] = v },
            putString = { k, v -> stringPrefs[k] = v },
            remove = { k ->
                intPrefs.remove(k)
                longPrefs.remove(k)
                stringPrefs.remove(k)
            },
        )
        val restored = ProviderTuningPreferencesCodec.read(
            provider = Provider.OPENAI,
            getInt = { k, d -> intPrefs[k] ?: d },
            getLong = { k, d -> longPrefs[k] ?: d },
            getString = { k -> stringPrefs[k] },
        )
        assertEquals(custom, restored)

        // Out-of-range values clamp to 0.0..2.0 and 0.0..1.0.
        ProviderTuningPreferencesCodec.write(
            provider = Provider.ANTHROPIC,
            tuning = ProviderTuning(temperature = 5.0, topP = -0.5),
            putInt = { k, v -> intPrefs[k] = v },
            putLong = { k, v -> longPrefs[k] = v },
            putString = { k, v -> stringPrefs[k] = v },
            remove = { k -> stringPrefs.remove(k) },
        )
        val clamped = ProviderTuningPreferencesCodec.read(
            provider = Provider.ANTHROPIC,
            getInt = { k, d -> intPrefs[k] ?: d },
            getLong = { k, d -> longPrefs[k] ?: d },
            getString = { k -> stringPrefs[k] },
        )
        assertEquals(ProviderTuning.MAX_TEMPERATURE, clamped.temperature)
        assertEquals(ProviderTuning.MIN_TOP_P, clamped.topP)

        // Clearing back to null removes persisted keys.
        ProviderTuningPreferencesCodec.write(
            provider = Provider.OPENAI,
            tuning = ProviderTuning(temperature = null, topP = null),
            putInt = { k, v -> intPrefs[k] = v },
            putLong = { k, v -> longPrefs[k] = v },
            putString = { k, v -> stringPrefs[k] = v },
            remove = { k -> stringPrefs.remove(k) },
        )
        assertFalse(stringPrefs.containsKey(ProviderTuningPreferencesCodec.temperatureKey(Provider.OPENAI)))
        assertFalse(stringPrefs.containsKey(ProviderTuningPreferencesCodec.topPKey(Provider.OPENAI)))

        // Reset removes Anthropic sampling keys as well.
        ProviderTuningPreferencesCodec.reset(
            provider = Provider.ANTHROPIC,
            remove = { k ->
                intPrefs.remove(k)
                longPrefs.remove(k)
                stringPrefs.remove(k)
            },
        )
        assertFalse(stringPrefs.containsKey(ProviderTuningPreferencesCodec.temperatureKey(Provider.ANTHROPIC)))
        assertFalse(stringPrefs.containsKey(ProviderTuningPreferencesCodec.topPKey(Provider.ANTHROPIC)))
    }
}
