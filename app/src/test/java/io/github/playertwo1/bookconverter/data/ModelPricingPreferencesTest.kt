package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.ModelPriceRate
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPricingPreferencesTest {

    @Test
    fun currencyValidationAndNormalizationHandlesIsoCodes() {
        assertTrue(ModelPricing.isValidCurrencyCode("USD"))
        assertTrue(ModelPricing.isValidCurrencyCode("brl"))
        assertTrue(ModelPricing.isValidCurrencyCode("  eur "))
        assertTrue(ModelPricing.isValidCurrencyCode("JPY"))
        assertFalse(ModelPricing.isValidCurrencyCode("US"))
        assertFalse(ModelPricing.isValidCurrencyCode("123"))
        assertFalse(ModelPricing.isValidCurrencyCode(""))

        assertEquals("BRL", ModelPricing.normalizeCurrencyCode("brl"))
        assertEquals("EUR", ModelPricing.normalizeCurrencyCode(" eur "))
        assertEquals("USD", ModelPricing.normalizeCurrencyCode("invalid"))
    }

    @Test
    fun formatMoneyFormatsKnownCurrenciesConsistently() {
        assertTrue(ModelPricing.formatMoney(1.5, "USD").contains("1"))
        assertTrue(ModelPricing.formatMoney(12.34, "BRL").contains("R$"))
        assertTrue(ModelPricing.formatMoney(0.005, "EUR").contains("€"))
    }

    @Test
    fun modelPriceRateCalculatesExactTokenCost() {
        val rate = ModelPriceRate(inputPerMillion = 2.5, outputPerMillion = 10.0)
        // 500k input = 1.25; 250k output = 2.50 -> total 3.75
        assertEquals(3.75, rate.costFor(500_000L, 250_000L), 1e-6)
        assertEquals(0.0, rate.costFor(0L, 0L), 1e-6)
    }

    @Test
    fun modelPricingPreferencesCodecRoundTripsAndIgnoresMalformedEntries() {
        val store = mutableMapOf<String, String>()
        val rate = ModelPriceRate(inputPerMillion = 2.5, outputPerMillion = 10.0)

        ModelPricingPreferencesCodec.writeRate(
            provider = Provider.OPENAI,
            modelId = "gpt-4o",
            rate = rate,
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )

        assertEquals(
            rate,
            ModelPricingPreferencesCodec.readRate(Provider.OPENAI, "gpt-4o") { store[it] },
        )
        assertNull(ModelPricingPreferencesCodec.readRate(Provider.ANTHROPIC, "gpt-4o") { store[it] })

        // Inject malformed entries for the same provider and ensure readAllForProvider skips them.
        store[ModelPricingPreferencesCodec.rateKey(Provider.OPENAI, "bad-format")] = "not-a-rate"
        store[ModelPricingPreferencesCodec.rateKey(Provider.OPENAI, "nan-rate")] = "NaN|2.0"
        store[ModelPricingPreferencesCodec.rateKey(Provider.OPENAI, "neg-rate")] = "-1.0|2.0"

        val all = ModelPricingPreferencesCodec.readAllForProvider(Provider.OPENAI, store)
        assertEquals(mapOf("gpt-4o" to rate), all)

        // Writing null removes the rate cleanly.
        ModelPricingPreferencesCodec.writeRate(
            provider = Provider.OPENAI,
            modelId = "gpt-4o",
            rate = null,
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )
        assertNull(ModelPricingPreferencesCodec.readRate(Provider.OPENAI, "gpt-4o") { store[it] })
    }
}
