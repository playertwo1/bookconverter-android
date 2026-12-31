package io.github.playertwo1.bookconverter.ui.activity

import io.github.playertwo1.bookconverter.core.translate.DEFAULT_PRICING_CURRENCY
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.core.translate.formatMoney
import io.github.playertwo1.bookconverter.core.translate.parsePositiveMonetaryAmount
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.worker.TranslationWorker
import java.util.Locale
import kotlin.math.roundToLong

enum class FailedJobRecoveryKind {
    CREDENTIAL,
    UNSUPPORTED_BATCH,
    GENERAL,
}

data class FailedJobRecovery(
    val kind: FailedJobRecoveryKind,
    val guidance: String?,
)

fun classifyFailedJobRecovery(job: JobWithBook): FailedJobRecovery? = classifyFailedJobRecovery(
    status = job.status,
    executionMode = job.executionMode,
    provider = job.provider,
    failureReason = job.failureReason,
)

fun classifyFailedJobRecovery(
    status: String,
    executionMode: String,
    provider: String,
    failureReason: String?,
): FailedJobRecovery? {
    if (status != JobStatus.FAILED) return null

    val normalizedReason = failureReason.orEmpty().lowercase(Locale.ROOT)
    val normalizedProvider = provider.uppercase(Locale.ROOT)

    val isUnsupportedBatch = UNSUPPORTED_BATCH_MARKERS.any { it in normalizedReason } ||
        (executionMode == "BATCH" && normalizedProvider in BATCH_UNSUPPORTED_PROVIDERS)

    val isCredentialOrProviderIssue = !isUnsupportedBatch &&
        CREDENTIAL_OR_PROVIDER_MARKERS.any { it in normalizedReason }

    return when {
        isUnsupportedBatch -> FailedJobRecovery(
            kind = FailedJobRecoveryKind.UNSUPPORTED_BATCH,
            guidance = "Este provedor não suporta o modo Batch. Inicie uma nova tradução no modo normal ou com outro provedor.",
        )
        isCredentialOrProviderIssue -> FailedJobRecovery(
            kind = FailedJobRecoveryKind.CREDENTIAL,
            guidance = "Problema com a credencial ou configuração do provedor. Atualize em Provedores e depois toque em Retomar.",
        )
        else -> FailedJobRecovery(
            kind = FailedJobRecoveryKind.GENERAL,
            guidance = null,
        )
    }
}

fun isBatchBudgetBlocked(job: JobWithBook): Boolean = job.status == JobStatus.PAUSED_BUDGET &&
    job.executionMode == "BATCH" &&
    TranslationWorker.batchCeilingBlocks(job.job)

sealed interface BudgetValidationResult {
    data class Valid(val newBudget: Long) : BudgetValidationResult
    data class Invalid(val message: String) : BudgetValidationResult
}

data class BudgetIncrementPreset(
    val label: String,
    val targetBudget: Long,
)

fun budgetIncrementPresets(
    usedTokens: Long,
    currentBudget: Long?,
): List<BudgetIncrementPreset> {
    val base = maxOf(usedTokens.coerceAtLeast(0L), (currentBudget ?: 0L).coerceAtLeast(0L))
    return listOf(
        BudgetIncrementPreset("+50 mil", base + 50_000L),
        BudgetIncrementPreset("+100 mil", base + 100_000L),
        BudgetIncrementPreset("+250 mil", base + 250_000L),
    )
}

fun validateNewTokenBudget(rawInput: String, usedTokens: Long): BudgetValidationResult {
    val trimmed = rawInput.trim()
    val safeUsed = usedTokens.coerceAtLeast(0L)
    if (trimmed.isEmpty()) {
        return BudgetValidationResult.Invalid("Informe um novo teto de tokens.")
    }
    val parsed = trimmed.toLongOrNull()
        ?: return BudgetValidationResult.Invalid("Digite apenas números válidos para o teto de tokens.")
    return if (parsed <= safeUsed) {
        BudgetValidationResult.Invalid(
            "O novo teto deve ser maior que ${count(safeUsed)} tokens já usados.",
        )
    } else {
        BudgetValidationResult.Valid(parsed)
    }
}

sealed interface CostBudgetValidationResult {
    data class Valid(val newBudget: Double) : CostBudgetValidationResult
    data class Invalid(val message: String) : CostBudgetValidationResult
}

data class CostBudgetIncrementPreset(
    val label: String,
    val targetBudget: Double,
)

fun jobEstimatedSpend(job: JobWithBook): Double? {
    val inPrice = job.inputPricePerMillion ?: return null
    val outPrice = job.outputPricePerMillion ?: return null
    return ModelPricing(inPrice, outPrice).cost(job.inputTokens, job.outputTokens)
}

fun costBudgetIncrementPresets(
    usedCost: Double,
    currentBudget: Double?,
    currency: String = DEFAULT_PRICING_CURRENCY,
): List<CostBudgetIncrementPreset> {
    val base = maxOf(usedCost.coerceAtLeast(0.0), (currentBudget ?: 0.0).coerceAtLeast(0.0))
    val increments = listOf(1.0, 5.0, 10.0)
    return increments.map { delta ->
        val target = ((base + delta) * 100.0).roundToLong() / 100.0
        CostBudgetIncrementPreset(
            label = "+${formatMoney(delta, currency)}",
            targetBudget = target,
        )
    }
}

fun validateNewCostBudget(
    rawInput: String,
    usedCost: Double,
    currency: String = DEFAULT_PRICING_CURRENCY,
): CostBudgetValidationResult {
    val trimmed = rawInput.trim()
    val safeUsed = usedCost.coerceAtLeast(0.0)
    if (trimmed.isEmpty()) {
        return CostBudgetValidationResult.Invalid("Informe um novo teto de gasto.")
    }
    val parsed = parsePositiveMonetaryAmount(trimmed)
        ?: return CostBudgetValidationResult.Invalid("Digite um valor numérico positivo para o teto de gasto.")
    return if (parsed <= safeUsed) {
        CostBudgetValidationResult.Invalid(
            "O novo teto deve ser maior que ${formatMoney(safeUsed, currency)} já gastos.",
        )
    } else {
        CostBudgetValidationResult.Valid(parsed)
    }
}

private val BATCH_UNSUPPORTED_PROVIDERS = setOf("CHATGPT", "OPENROUTER", "LOCAL")

private val UNSUPPORTED_BATCH_MARKERS = listOf(
    "não suporta modo batch",
    "nao suporta modo batch",
    "modo batch não suportado",
    "modo batch nao suportado",
)

private val CREDENTIAL_OR_PROVIDER_MARKERS = listOf(
    "credencial",
    "chave de api",
    "chave inválida",
    "chave invalida",
    "provedor desconhecido",
    "sessão do chatgpt terminou",
    "sessao do chatgpt terminou",
    "login falhou",
    "api key",
    "api_key_invalid",
    "unauthorized",
)
