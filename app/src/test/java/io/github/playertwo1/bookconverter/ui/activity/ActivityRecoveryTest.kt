package io.github.playertwo1.bookconverter.ui.activity

import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.data.TranslationJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityRecoveryTest {

    private fun jobWithBook(
        status: String = JobStatus.FAILED,
        executionMode: String = "SYNC",
        provider: String = "OPENAI",
        failureReason: String? = null,
        tokenBudget: Long? = null,
        remoteBatchId: String? = null,
    ) = JobWithBook(
        job = TranslationJob(
            id = 1L,
            bookId = 10L,
            status = status,
            provider = provider,
            modelId = "gpt-4.1-mini",
            blockTotal = 100,
            blockDone = 25,
            tokenBudget = tokenBudget,
            failureReason = failureReason,
            createdAt = 1_000L,
            updatedAt = 2_000L,
            executionMode = executionMode,
            remoteBatchId = remoteBatchId,
        ),
        bookTitle = "Dom Casmurro",
        bookAuthor = "Machado de Assis",
    )

    @Test
    fun classifiesMissingOrExpiredCredentialsAsCredentialRecovery() {
        val job = jobWithBook(
            failureReason = "Credencial ausente ou expirada para OPENAI. Configure em Ajustes.",
        )

        val recovery = classifyFailedJobRecovery(job)

        assertNotNull(recovery)
        assertEquals(FailedJobRecoveryKind.CREDENTIAL, recovery?.kind)
        assertNotNull(recovery?.guidance)
    }

    @Test
    fun classifiesInvalidApiKeyAndSignedOutAsCredentialRecovery() {
        val invalidKey = classifyFailedJobRecovery(
            jobWithBook(failureReason = "Chave de API inválida ou sem permissão. Confira a chave em Ajustes."),
        )
        val signedOut = classifyFailedJobRecovery(
            jobWithBook(
                provider = "CHATGPT",
                failureReason = "A sessão do ChatGPT terminou ou o login falhou. Entre de novo em Ajustes.",
            ),
        )
        val unknownProvider = classifyFailedJobRecovery(
            jobWithBook(
                provider = "LEGACY",
                failureReason = "Provedor desconhecido: LEGACY",
            ),
        )

        assertEquals(FailedJobRecoveryKind.CREDENTIAL, invalidKey?.kind)
        assertEquals(FailedJobRecoveryKind.CREDENTIAL, signedOut?.kind)
        assertEquals(FailedJobRecoveryKind.CREDENTIAL, unknownProvider?.kind)
    }

    @Test
    fun classifiesUnsupportedBatchModeBeforeCredentialMarkers() {
        // Contains "API Key" in the message, but must still classify as UNSUPPORTED_BATCH.
        val chatGptBatch = classifyFailedJobRecovery(
            jobWithBook(
                executionMode = "BATCH",
                provider = "CHATGPT",
                failureReason = "O plano ChatGPT não suporta modo Batch. Use OpenAI com API Key.",
            ),
        )
        val openRouterBatch = classifyFailedJobRecovery(
            jobWithBook(
                executionMode = "BATCH",
                provider = "OPENROUTER",
                failureReason = "OpenRouter / Genérico não suporta modo Batch.",
            ),
        )

        assertEquals(FailedJobRecoveryKind.UNSUPPORTED_BATCH, chatGptBatch?.kind)
        assertNotNull(chatGptBatch?.guidance)
        assertEquals(FailedJobRecoveryKind.UNSUPPORTED_BATCH, openRouterBatch?.kind)
        assertNotNull(openRouterBatch?.guidance)
    }

    @Test
    fun classifiesGeneralFailuresAndIgnoresNonFailedJobs() {
        val serverFailure = classifyFailedJobRecovery(
            jobWithBook(failureReason = "O provedor está instável agora (erro 503). Tente de novo em instantes."),
        )
        val blankFailure = classifyFailedJobRecovery(jobWithBook(failureReason = null))
        val cancelledJob = classifyFailedJobRecovery(jobWithBook(status = JobStatus.CANCELLED, failureReason = "Credencial ausente"))
        val runningJob = classifyFailedJobRecovery(jobWithBook(status = JobStatus.RUNNING))

        assertEquals(FailedJobRecoveryKind.GENERAL, serverFailure?.kind)
        assertNull(serverFailure?.guidance)
        assertEquals(FailedJobRecoveryKind.GENERAL, blankFailure?.kind)
        assertNull(cancelledJob)
        assertNull(runningJob)
    }

    @Test
    fun detectsBatchBudgetBlockedJobsUsingBatchCeilingBlocks() {
        val blockedBatch = jobWithBook(
            status = JobStatus.PAUSED_BUDGET,
            executionMode = "BATCH",
            tokenBudget = 50_000L,
            remoteBatchId = null,
        )
        val syncBudget = jobWithBook(
            status = JobStatus.PAUSED_BUDGET,
            executionMode = "SYNC",
            tokenBudget = 50_000L,
            remoteBatchId = null,
        )
        val submittedBatch = jobWithBook(
            status = JobStatus.PAUSED_BUDGET,
            executionMode = "BATCH",
            tokenBudget = 50_000L,
            remoteBatchId = "batch_123",
        )
        val batchWithoutBudget = jobWithBook(
            status = JobStatus.PAUSED_BUDGET,
            executionMode = "BATCH",
            tokenBudget = null,
            remoteBatchId = null,
        )

        assertTrue(isBatchBudgetBlocked(blockedBatch))
        assertFalse(isBatchBudgetBlocked(syncBudget))
        assertFalse(isBatchBudgetBlocked(submittedBatch))
        assertFalse(isBatchBudgetBlocked(batchWithoutBudget))
    }

    @Test
    fun budgetValidationRejectsBlankNonNumericAndValuesAtOrBelowUsedTokens() {
        assertTrue(validateNewTokenBudget("", usedTokens = 10_000L) is BudgetValidationResult.Invalid)
        assertTrue(validateNewTokenBudget("   ", usedTokens = 10_000L) is BudgetValidationResult.Invalid)
        assertTrue(validateNewTokenBudget("abc", usedTokens = 10_000L) is BudgetValidationResult.Invalid)
        assertTrue(validateNewTokenBudget("-500", usedTokens = 0L) is BudgetValidationResult.Invalid)
        assertTrue(validateNewTokenBudget("0", usedTokens = 0L) is BudgetValidationResult.Invalid)
        assertTrue(validateNewTokenBudget("9999", usedTokens = 10_000L) is BudgetValidationResult.Invalid)
        assertTrue(validateNewTokenBudget("10000", usedTokens = 10_000L) is BudgetValidationResult.Invalid)
        assertTrue(
            validateNewTokenBudget("99999999999999999999999999", usedTokens = 10_000L) is BudgetValidationResult.Invalid,
        )
    }

    @Test
    fun budgetValidationAcceptsValuesStrictlyAboveUsedTokens() {
        val exactPlusOne = validateNewTokenBudget("10001", usedTokens = 10_000L)
        val trimmedValid = validateNewTokenBudget("  150000 ", usedTokens = 10_000L)
        val zeroUsedValid = validateNewTokenBudget("1", usedTokens = 0L)

        assertEquals(BudgetValidationResult.Valid(10_001L), exactPlusOne)
        assertEquals(BudgetValidationResult.Valid(150_000L), trimmedValid)
        assertEquals(BudgetValidationResult.Valid(1L), zeroUsedValid)
    }

    @Test
    fun budgetPresetsAlwaysExceedUsedTokensAndCurrentBudget() {
        val presets = budgetIncrementPresets(usedTokens = 80_000L, currentBudget = 75_000L)

        assertEquals(3, presets.size)
        assertEquals(listOf(130_000L, 180_000L, 330_000L), presets.map { it.targetBudget })
        assertTrue(presets.all { it.targetBudget > 80_000L })

        val higherBudgetPresets = budgetIncrementPresets(usedTokens = 50_000L, currentBudget = 100_000L)
        assertEquals(listOf(150_000L, 200_000L, 350_000L), higherBudgetPresets.map { it.targetBudget })
    }

    @Test
    fun detectsBatchBudgetBlockedJobsWithCostBudget() {
        val blockedBatchCost = JobWithBook(
            job = TranslationJob(
                id = 2L,
                bookId = 10L,
                status = JobStatus.PAUSED_BUDGET,
                provider = "OPENAI",
                modelId = "gpt-4.1-mini",
                blockTotal = 100,
                blockDone = 0,
                costBudget = 2.0,
                pricingCurrency = "USD",
                inputPricePerMillion = 0.4,
                outputPricePerMillion = 1.6,
                createdAt = 1_000L,
                updatedAt = 2_000L,
                executionMode = "BATCH",
                remoteBatchId = null,
            ),
            bookTitle = "Dom Casmurro",
            bookAuthor = "Machado de Assis",
        )
        assertTrue(isBatchBudgetBlocked(blockedBatchCost))
    }

    @Test
    fun costBudgetValidationAndPresetsWorkForMonetaryCaps() {
        assertTrue(validateNewCostBudget("", usedCost = 1.50, currency = "USD") is CostBudgetValidationResult.Invalid)
        assertTrue(validateNewCostBudget("abc", usedCost = 1.50, currency = "USD") is CostBudgetValidationResult.Invalid)
        assertTrue(validateNewCostBudget("0", usedCost = 0.0, currency = "USD") is CostBudgetValidationResult.Invalid)
        assertTrue(validateNewCostBudget("1.50", usedCost = 1.50, currency = "USD") is CostBudgetValidationResult.Invalid)
        assertTrue(validateNewCostBudget("1.20", usedCost = 1.50, currency = "USD") is CostBudgetValidationResult.Invalid)

        val valid = validateNewCostBudget("2,75", usedCost = 1.50, currency = "BRL")
        assertTrue(valid is CostBudgetValidationResult.Valid)
        assertEquals(2.75, (valid as CostBudgetValidationResult.Valid).newBudget, 1e-9)

        val presets = costBudgetIncrementPresets(usedCost = 2.25, currentBudget = 2.00, currency = "USD")
        assertEquals(3, presets.size)
        assertEquals(listOf(3.25, 7.25, 12.25), presets.map { it.targetBudget })
        assertTrue(presets.all { it.targetBudget > 2.25 })
    }

    @Test
    fun jobEstimatedSpendReturnsNullWhenUnpricedAndComputesWhenPriced() {
        assertNull(jobEstimatedSpend(jobWithBook()))
        val priced = JobWithBook(
            job = TranslationJob(
                id = 3L,
                bookId = 10L,
                status = JobStatus.RUNNING,
                provider = "OPENAI",
                modelId = "gpt-4.1-mini",
                blockTotal = 10,
                blockDone = 5,
                inputTokens = 500_000L,
                outputTokens = 250_000L,
                pricingCurrency = "USD",
                inputPricePerMillion = 1.0,
                outputPricePerMillion = 4.0,
                createdAt = 0L,
                updatedAt = 0L,
            ),
            bookTitle = "Livro",
            bookAuthor = null,
        )
        assertEquals(1.5, jobEstimatedSpend(priced)!!, 1e-9)
    }
}
