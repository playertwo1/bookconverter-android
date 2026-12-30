package io.github.playertwo1.bookconverter.ui.activity

import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.worker.TranslationWorker
import java.util.Locale
import kotlin.math.ceil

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

sealed interface MoneyBudgetValidationResult {
    data class Valid(val newBudget: Double) : MoneyBudgetValidationResult
    data class Invalid(val message: String) : MoneyBudgetValidationResult
}

data class MoneyBudgetIncrementPreset(
    val label: String,
    val targetBudget: Double,
)

fun moneyBudgetIncrementPresets(
    spentAmount: Double,
    currentBudget: Double?,
    currency: String,
): List<MoneyBudgetIncrementPreset> {
    val base = maxOf(spentAmount.coerceAtLeast(0.0), (currentBudget ?: 0.0).coerceAtLeast(0.0))
    val increments = listOf(1.0, 5.0, 10.0)
    return increments.map { delta ->
        val target = ceil((base + delta) * 100.0) / 100.0
        MoneyBudgetIncrementPreset(
            label = "+${ModelPricing.formatMoney(delta, currency)}",
            targetBudget = target,
        )
    }
}

fun validateNewMoneyBudget(
    rawInput: String,
    spentAmount: Double,
    currency: String,
): MoneyBudgetValidationResult {
    val trimmed = rawInput.trim().replace(',', '.')
    val safeSpent = spentAmount.coerceAtLeast(0.0)
    if (trimmed.isEmpty()) {
        return MoneyBudgetValidationResult.Invalid("Informe um novo teto de custo.")
    }
    val parsed = trimmed.toDoubleOrNull()
        ?: return MoneyBudgetValidationResult.Invalid("Digite um valor numérico válido.")
    if (!parsed.isFinite() || parsed <= 0.0) {
        return MoneyBudgetValidationResult.Invalid("O teto deve ser maior que zero.")
    }
    return if (parsed <= safeSpent) {
        MoneyBudgetValidationResult.Invalid(
            "O novo teto deve ser maior que ${ModelPricing.formatMoney(safeSpent, currency)} já gasto.",
        )
    } else {
        MoneyBudgetValidationResult.Valid(parsed)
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
