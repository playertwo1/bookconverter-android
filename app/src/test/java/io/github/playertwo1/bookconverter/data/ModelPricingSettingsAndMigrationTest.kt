package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.ui.translate.PreparedTranslationJobConfig
import io.github.playertwo1.bookconverter.worker.TranslationWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPricingSettingsAndMigrationTest {

    @Test
    fun codecRoundTripsAndFiltersInvalidEntries() {
        val initial = mapOf(
            "gpt-4.1-mini" to ModelPricing(0.40, 1.60),
            "gpt-4.1" to ModelPricing(2.00, 8.00),
            "free-tier" to ModelPricing(0.0, 0.0),
        )
        val encoded = ModelPricingPreferencesCodec.encode(initial)
        val decoded = ModelPricingPreferencesCodec.decode(encoded)

        assertEquals(initial, decoded)
        assertTrue(ModelPricingPreferencesCodec.decode(null).isEmpty())
        assertTrue(ModelPricingPreferencesCodec.decode("not json").isEmpty())
        assertTrue(ModelPricingPreferencesCodec.decode("{}").isEmpty())

        val rawWithInvalid = """{"good":{"input":1.5,"output":6.0},"bad":{"input":-1.0,"output":2.0},"ok":{"input":0.0,"output":0.0}}"""
        val filtered = ModelPricingPreferencesCodec.decode(rawWithInvalid)
        assertEquals(2, filtered.size)
        assertEquals(ModelPricing(1.5, 6.0), filtered["good"])
        assertEquals(ModelPricing(0.0, 0.0), filtered["ok"])
        assertNull(filtered["bad"])
    }

    @Test
    fun preparedConfigCarriesMonetarySnapshotFields() {
        val pricing = ModelPricing(inputPerMillion = 0.40, outputPerMillion = 1.60)
        val config = PreparedTranslationJobConfig(
            provider = Provider.OPENAI,
            modelId = "gpt-4.1-mini",
            effort = null,
            tokenBudget = null,
            seriesId = null,
            customInstructions = null,
            useBatchMode = false,
            useTranslationCache = true,
            costBudget = 2.50,
            pricingCurrency = "BRL",
            modelPricing = pricing,
        )

        assertNull(config.tokenBudget)
        assertEquals(2.50, config.costBudget!!, 1e-9)
        assertEquals("BRL", config.pricingCurrency)
        assertEquals(pricing, config.modelPricing)
    }

    @Test
    fun workerResolvesMonetaryBudgetOnlyWhenCapAndSnapshottedPricesExist() {
        val baseJob = TranslationJob(
            bookId = 1L,
            status = JobStatus.QUEUED,
            provider = "OPENAI",
            modelId = "gpt-4.1-mini",
            blockTotal = 5,
            createdAt = 0L,
            updatedAt = 0L,
        )
        assertNull(TranslationWorker.resolveMonetaryBudget(baseJob))
        assertNull(TranslationWorker.resolveMonetaryBudget(baseJob.copy(costBudget = 3.0)))
        assertNull(
            TranslationWorker.resolveMonetaryBudget(
                baseJob.copy(costBudget = 0.0, inputPricePerMillion = 1.0, outputPricePerMillion = 2.0),
            ),
        )

        val pricedJob = baseJob.copy(
            costBudget = 3.50,
            pricingCurrency = "EUR",
            inputPricePerMillion = 1.0,
            outputPricePerMillion = 3.0,
        )
        val resolved = TranslationWorker.resolveMonetaryBudget(pricedJob)
        assertNotNull(resolved)
        assertEquals(3.50, resolved!!.maxCost, 1e-9)
        assertEquals("EUR", resolved.currency)
        assertEquals(1.0, resolved.pricing.inputPerMillion, 1e-9)
        assertEquals(3.0, resolved.pricing.outputPerMillion, 1e-9)
    }

    @Test
    fun migration14To15HasExpectedVersions() {
        assertEquals(14, AppDatabase.MIGRATION_14_15.startVersion)
        assertEquals(15, AppDatabase.MIGRATION_14_15.endVersion)
    }
}
