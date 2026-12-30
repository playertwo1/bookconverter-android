package io.github.playertwo1.bookconverter.core.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.Translation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPricingTest {

    @Test
    fun validatesRatesAndCurrencyCodes() {
        assertNotNull(ModelPricing.validateRate(0.0, 0.0))
        assertNotNull(ModelPricing.validateRate(2.5, 10.0))
        assertNull(ModelPricing.validateRate(-0.1, 1.0))
        assertNull(ModelPricing.validateRate(1.0, Double.NaN))
        assertNull(ModelPricing.validateRate(Double.POSITIVE_INFINITY, 1.0))

        assertTrue(ModelPricing.isValidCurrencyCode("USD"))
        assertTrue(ModelPricing.isValidCurrencyCode("brl"))
        assertFalse(ModelPricing.isValidCurrencyCode("US"))
        assertFalse(ModelPricing.isValidCurrencyCode("123"))
        assertEquals("USD", ModelPricing.normalizeCurrencyCode("bad1"))
        assertEquals("BRL", ModelPricing.normalizeCurrencyCode(" brl "))
    }

    @Test
    fun estimateCostComputesSampleAndRangeOrReturnsNullWhenUnpriced() {
        val sample = chunk(
            listOf(Block(spineIndex = 0, index = 0, html = "Hello world", text = "Hello world")),
        ).first()
        val previewResult = PreviewResult(
            sample = sample,
            translated = listOf("Olá mundo"),
            model = "gpt-5",
            effortApplied = null,
            effortRejected = false,
            inputTokens = 1_000L,
            outputTokens = 500L,
        )
        val estimate = Estimate(calls = 10, inputTokens = 100_000L, outputTokens = 50_000L)
        val rate = ModelPriceRate(inputPerMillion = 2.0, outputPerMillion = 8.0)

        assertNull(estimateCost(previewResult, estimate, rate = null, currency = "USD"))

        val cost = estimateCost(previewResult, estimate, rate = rate, currency = "USD")
        assertNotNull(cost)
        cost!!
        // sample: (1000/1e6)*2 + (500/1e6)*8 = 0.002 + 0.004 = 0.006
        assertEquals(0.006, cost.sampleCost, 1e-9)
        // point: (100000/1e6)*2 + (50000/1e6)*8 = 0.2 + 0.4 = 0.6
        assertEquals(0.6, cost.pointCost, 1e-9)
        // low: 0.7 * 0.6 = 0.42; high: 1.3 * 0.6 = 0.78
        assertEquals(0.42, cost.lowCost, 1e-9)
        assertEquals(0.78, cost.highCost, 1e-9)
    }

    @Test
    fun translationEnginePausesWhenMonetaryBudgetIsReached() = runBlocking {
        val chunks = mutableListOf(
            StoredChunk(id = 1L, chunkIndex = 0, blockCount = 1, sourceText = "⟦1⟧\nOne", attemptCount = 0),
            StoredChunk(id = 2L, chunkIndex = 1, blockCount = 1, sourceText = "⟦1⟧\nTwo", attemptCount = 0),
        )
        var completed = 0
        var totalIn = 0L
        var totalOut = 0L
        val store = object : TranslationStore {
            override suspend fun reconcileInProgress(jobId: Long) = Unit
            override suspend fun nextPendingChunk(jobId: Long): StoredChunk? = chunks.firstOrNull()
            override suspend fun markChunkInProgress(chunkId: Long) = Unit
            override suspend fun resetChunkToPending(chunkId: Long) = Unit
            override suspend fun markChunkCompleted(
                jobId: Long,
                chunkId: Long,
                translatedText: String,
                inputTokens: Long,
                outputTokens: Long,
            ) {
                chunks.removeIf { it.id == chunkId }
                completed++
                totalIn += inputTokens
                totalOut += outputTokens
            }

            override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) = Unit
            override suspend fun currentProgress(jobId: Long): JobProgress = JobProgress(
                done = completed,
                total = 2,
                tokensUsed = totalIn + totalOut,
                inputTokens = totalIn,
                outputTokens = totalOut,
            )

            override suspend fun stopSignal(jobId: Long): JobStatus? = null
            override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) = Unit
        }
        val fakeClient = object : ProviderClient {
            override fun listModels(): List<String> = listOf("gpt-5")
            override fun translate(model: String, system: String, user: String, effort: String?): Translation = Translation(
                text = "⟦1⟧\nTraduzido",
                model = model,
                inputTokens = 500_000L,
                outputTokens = 250_000L,
            )
        }
        // Rate: $2/1M in, $8/1M out => chunk 1 costs 0.5*2 + 0.25*8 = $3.00 >= $2.50 cap
        val engine = TranslationEngine()
        val outcome = engine.runJob(
            jobId = 42L,
            client = fakeClient,
            model = "gpt-5",
            store = store,
            moneyBudget = 2.50,
            pricingRate = ModelPriceRate(inputPerMillion = 2.0, outputPerMillion = 8.0),
        )

        assertTrue("Expected PausedBudget, got $outcome", outcome is JobOutcome.PausedBudget)
        val paused = outcome as JobOutcome.PausedBudget
        assertEquals(3.0, paused.spentAmount ?: 0.0, 1e-6)
        assertEquals(2.5, paused.moneyBudget ?: 0.0, 1e-6)
        assertEquals(1, completed)
        assertEquals(1, chunks.size)
    }
}
