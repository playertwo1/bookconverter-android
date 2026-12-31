package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.ChunkStatus
import io.github.playertwo1.bookconverter.core.translate.Estimate
import io.github.playertwo1.bookconverter.core.translate.JobOutcome
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.JobStatus
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.core.translate.MonetaryBudget
import io.github.playertwo1.bookconverter.core.translate.PreviewResult
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import io.github.playertwo1.bookconverter.core.translate.formatMoney
import io.github.playertwo1.bookconverter.core.translate.normalizeCurrencyCode
import io.github.playertwo1.bookconverter.core.translate.parseNonNegativeRate
import io.github.playertwo1.bookconverter.core.translate.parsePositiveMonetaryAmount
import io.github.playertwo1.bookconverter.core.translate.supportsPerModelPricing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PricingAndMonetaryBudgetTest {

    @Test
    fun modelPricingCalculatesExactCostPerMillionTokens() {
        val pricing = ModelPricing(inputPerMillion = 2.50, outputPerMillion = 10.00)
        // 100k input = 0.25, 50k output = 0.50 -> 0.75
        assertEquals(0.75, pricing.cost(100_000L, 50_000L), 1e-9)
        assertEquals(0.0, pricing.cost(0L, 0L), 1e-9)
        // Negative token counts clamp to 0
        assertEquals(0.0, pricing.cost(-100L, -200L), 1e-9)
    }

    @Test
    fun zeroRatePricingIsValidAndProducesZeroCost() {
        val freePricing = ModelPricing(inputPerMillion = 0.0, outputPerMillion = 0.0)
        assertEquals(0.0, freePricing.cost(1_000_000L, 1_000_000L), 1e-9)
        assertEquals(0.0, parseNonNegativeRate("0")!!, 1e-9)
        assertEquals(0.0, parseNonNegativeRate("0,00")!!, 1e-9)
        assertNull(parseNonNegativeRate("-0.5"))
        assertNull(parseNonNegativeRate("abc"))
        assertNull(parsePositiveMonetaryAmount("0"))
        assertEquals(2.5, parsePositiveMonetaryAmount("2,50")!!, 1e-9)
    }

    @Test
    fun currencyNormalizationAndFormatting() {
        assertEquals("USD", normalizeCurrencyCode(" usd "))
        assertEquals("BRL", normalizeCurrencyCode("brl"))
        assertEquals("EUR", normalizeCurrencyCode("EUR"))
        assertEquals("GBP", normalizeCurrencyCode("gbp"))
        assertNull(normalizeCurrencyCode(""))
        assertNull(normalizeCurrencyCode("US"))
        assertNull(normalizeCurrencyCode("US1"))
        assertNull(normalizeCurrencyCode("USDX"))

        assertTrue(formatMoney(1.25, "USD").startsWith("US$"))
        assertTrue(formatMoney(1.25, "BRL").startsWith("R$"))
        assertTrue(formatMoney(1.25, "EUR").startsWith("€"))
        assertTrue(formatMoney(1.25, "GBP").startsWith("£"))
        assertTrue(formatMoney(1.25, "JPY").startsWith("JPY"))
        // Sub-cent amounts keep extra precision instead of rounding to 0.00
        assertTrue(formatMoney(0.0012, "USD").contains("0012"))
    }

    @Test
    fun supportsPerModelPricingExcludesLocalAndChatGpt() {
        assertTrue(Provider.OPENAI.supportsPerModelPricing())
        assertTrue(Provider.ANTHROPIC.supportsPerModelPricing())
        assertTrue(Provider.GEMINI.supportsPerModelPricing())
        assertTrue(Provider.OPENROUTER.supportsPerModelPricing())
        assertFalse(Provider.LOCAL.supportsPerModelPricing())
        assertFalse(Provider.CHATGPT.supportsPerModelPricing())
    }

    @Test
    fun previewResultAndEstimateCalculateCostAndReturnNullWhenUnpriced() {
        val sample = Chunk(
            blocks = listOf(Block(spineIndex = 0, index = 0, html = "<p>Hello</p>", text = "Hello")),
        )
        val preview = PreviewResult(
            sample = sample,
            translated = listOf("<p>Olá</p>"),
            model = "gpt-4.1-mini",
            effortApplied = null,
            effortRejected = false,
            inputTokens = 1_000L,
            outputTokens = 500L,
        )
        val estimate = Estimate(calls = 10, inputTokens = 100_000L, outputTokens = 50_000L)
        val pricing = ModelPricing(inputPerMillion = 1.0, outputPerMillion = 4.0)

        assertNull(preview.sampleCost(null))
        assertNull(estimate.cost(null, "USD"))

        // 1_000 * 1.0 / 1e6 + 500 * 4.0 / 1e6 = 0.001 + 0.002 = 0.003
        assertEquals(0.003, preview.sampleCost(pricing)!!, 1e-9)

        val costEstimate = estimate.cost(pricing, "BRL")
        assertNotNull(costEstimate)
        assertEquals("BRL", costEstimate!!.currency)
        assertTrue(costEstimate.low <= costEstimate.point)
        assertTrue(costEstimate.point <= costEstimate.high)
        assertEquals(
            pricing.cost(estimate.inputTokens, estimate.outputTokens),
            costEstimate.point,
            1e-9,
        )

        val noTokensPreview = PreviewResult(
            sample = sample,
            translated = listOf("<p>Olá</p>"),
            model = "gpt-4.1-mini",
            effortApplied = null,
            effortRejected = false,
            inputTokens = null,
            outputTokens = null,
        )
        assertNull(noTokensPreview.sampleCost(pricing))
    }

    @Test
    fun enginePausesWithMonetaryBudgetWhenSpendReachesCap() = runBlocking {
        // Each chunk uses 500k input ($0.50) + 250k output ($0.50) = $1.00
        val pricing = ModelPricing(inputPerMillion = 1.0, outputPerMillion = 2.0)
        val store = InMemoryTranslationStore(chunkCount = 4)
        val client = FakeProviderClient(inputPerCall = 500_000L, outputPerCall = 250_000L)
        val engine = TranslationEngine()

        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            store = store,
            model = "test-model",
            effort = null,
            tokenBudget = null,
            maxConcurrency = 1,
            monetaryBudget = MonetaryBudget(maxCost = 1.50, pricing = pricing, currency = "USD"),
        )

        assertTrue("Expected PausedBudget, got $outcome", outcome is JobOutcome.PausedBudget)
        val paused = outcome as JobOutcome.PausedBudget
        assertEquals(2.0, paused.costUsed!!, 1e-6)
        assertEquals(1.50, paused.costBudget!!, 1e-6)
        assertEquals("USD", paused.currency)
        assertEquals(2, store.completedCount())
    }

    @Test
    fun engineCompletesWhenSpendStaysBelowMonetaryCap() = runBlocking {
        val pricing = ModelPricing(inputPerMillion = 1.0, outputPerMillion = 2.0)
        val store = InMemoryTranslationStore(chunkCount = 2)
        val client = FakeProviderClient(inputPerCall = 100_000L, outputPerCall = 50_000L)
        val engine = TranslationEngine()

        val outcome = engine.runJob(
            jobId = 1L,
            client = client,
            store = store,
            model = "test-model",
            effort = null,
            tokenBudget = null,
            maxConcurrency = 1,
            monetaryBudget = MonetaryBudget(maxCost = 5.00, pricing = pricing, currency = "BRL"),
        )

        assertTrue("Expected Completed, got $outcome", outcome is JobOutcome.Completed)
        assertEquals(2, store.completedCount())
    }

    private class FakeProviderClient(
        private val inputPerCall: Long,
        private val outputPerCall: Long,
    ) : ProviderClient {
        override fun listModels(): List<String> = emptyList()

        override fun translate(
            model: String,
            system: String,
            text: String,
            effort: String?,
            sampling: SamplingConfig,
        ): Translation = Translation(
            text = text,
            model = model,
            inputTokens = inputPerCall,
            outputTokens = outputPerCall,
        )
    }

    private class InMemoryTranslationStore(chunkCount: Int) : TranslationStore {
        private data class Record(
            val id: Long,
            val chunkIndex: Int,
            val sourceText: String,
            var status: ChunkStatus = ChunkStatus.PENDING,
            var attemptCount: Int = 0,
            var inputTokens: Long = 0L,
            var outputTokens: Long = 0L,
        )

        private val chunks = (0 until chunkCount).map { idx ->
            Record(
                id = idx.toLong() + 1L,
                chunkIndex = idx,
                sourceText = "⟦1⟧\nChunk $idx",
            )
        }

        fun completedCount(): Int = chunks.count { it.status == ChunkStatus.COMPLETED }

        override suspend fun reconcileInProgress(jobId: Long) {
            chunks.filter { it.status == ChunkStatus.IN_PROGRESS }.forEach { it.status = ChunkStatus.PENDING }
        }

        override suspend fun nextPendingChunk(jobId: Long): StoredChunk? {
            val next = chunks.firstOrNull { it.status == ChunkStatus.PENDING } ?: return null
            return StoredChunk(next.id, next.chunkIndex, 1, next.sourceText, next.attemptCount)
        }

        override suspend fun markChunkInProgress(chunkId: Long) {
            chunks.first { it.id == chunkId }.status = ChunkStatus.IN_PROGRESS
        }

        override suspend fun resetChunkToPending(chunkId: Long) {
            chunks.first { it.id == chunkId }.status = ChunkStatus.PENDING
        }

        override suspend fun markChunkCompleted(
            jobId: Long,
            chunkId: Long,
            translatedText: String,
            inputTokens: Long,
            outputTokens: Long,
        ) {
            val rec = chunks.first { it.id == chunkId }
            rec.status = ChunkStatus.COMPLETED
            rec.inputTokens = inputTokens
            rec.outputTokens = outputTokens
        }

        override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) {
            val rec = chunks.first { it.id == chunkId }
            rec.status = ChunkStatus.FAILED
            rec.attemptCount = attemptCount
        }

        override suspend fun stopSignal(jobId: Long): JobStatus? = null

        override suspend fun onEffortDowngraded(jobId: Long, newEffort: String?) = Unit

        override suspend fun currentProgress(jobId: Long): JobProgress {
            val done = chunks.count { it.status == ChunkStatus.COMPLETED }
            val inTok = chunks.sumOf { it.inputTokens }
            val outTok = chunks.sumOf { it.outputTokens }
            return JobProgress(
                done = done,
                total = chunks.size,
                tokensUsed = inTok + outTok,
                inputTokens = inTok,
                outputTokens = outTok,
            )
        }
    }
}
