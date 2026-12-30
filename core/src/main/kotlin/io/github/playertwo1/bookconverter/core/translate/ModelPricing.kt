package io.github.playertwo1.bookconverter.core.translate

import java.text.NumberFormat
import java.util.Locale

/**
 * User-configured pricing for a model in currency units per 1,000,000 tokens.
 * Following Decision D12, BookConverter never ships hardcoded vendor price tables;
 * users enter optional rates for the models they use.
 */
data class ModelPriceRate(
    val inputPerMillion: Double,
    val outputPerMillion: Double,
) {
    fun costFor(inputTokens: Long, outputTokens: Long): Double {
        val safeIn = inputTokens.coerceAtLeast(0L).toDouble()
        val safeOut = outputTokens.coerceAtLeast(0L).toDouble()
        return (safeIn / TOKENS_PER_MILLION) * inputPerMillion +
            (safeOut / TOKENS_PER_MILLION) * outputPerMillion
    }

    companion object {
        const val TOKENS_PER_MILLION = 1_000_000.0
    }
}

data class CostEstimate(
    val currency: String,
    val sampleCost: Double,
    val lowCost: Double,
    val pointCost: Double,
    val highCost: Double,
)

object ModelPricing {
    const val DEFAULT_CURRENCY = "USD"
    val SUPPORTED_CURRENCIES: List<String> = listOf("USD", "BRL", "EUR", "GBP")
    private val CURRENCY_CODE_REGEX = Regex("^[A-Z]{3}$")

    fun isValidCurrencyCode(code: String?): Boolean {
        val clean = code?.trim()?.uppercase(Locale.ROOT) ?: return false
        return CURRENCY_CODE_REGEX.matches(clean)
    }

    fun normalizeCurrencyCode(code: String?): String {
        val clean = code?.trim()?.uppercase(Locale.ROOT) ?: return DEFAULT_CURRENCY
        return if (CURRENCY_CODE_REGEX.matches(clean)) clean else DEFAULT_CURRENCY
    }

    fun isValidPrice(value: Double): Boolean = value.isFinite() && value >= 0.0

    fun validateRate(inputPerMillion: Double, outputPerMillion: Double): ModelPriceRate? {
        if (!isValidPrice(inputPerMillion) || !isValidPrice(outputPerMillion)) return null
        return ModelPriceRate(
            inputPerMillion = inputPerMillion,
            outputPerMillion = outputPerMillion,
        )
    }

    fun parsePositiveMoneyAmount(raw: String?): Double? {
        val normalized = raw?.trim()?.replace(',', '.') ?: return null
        val parsed = normalized.toDoubleOrNull() ?: return null
        return parsed.takeIf { it.isFinite() && it > 0.0 }
    }

    fun parseNonNegativePrice(raw: String?): Double? {
        val normalized = raw?.trim()?.replace(',', '.') ?: return null
        val parsed = normalized.toDoubleOrNull() ?: return null
        return parsed.takeIf { isValidPrice(it) }
    }

    fun currencySymbol(currency: String): String = when (normalizeCurrencyCode(currency)) {
        "USD" -> "US$"
        "BRL" -> "R$"
        "EUR" -> "€"
        "GBP" -> "£"
        else -> normalizeCurrencyCode(currency)
    }

    fun formatMoney(amount: Double, currency: String = DEFAULT_CURRENCY): String {
        val safeAmount = if (amount.isFinite() && amount >= 0.0) amount else 0.0
        val symbol = currencySymbol(currency)
        val nf = NumberFormat.getNumberInstance(Locale.forLanguageTag("pt-BR")).apply {
            isGroupingUsed = true
            val decimals = when {
                safeAmount == 0.0 -> 2
                safeAmount < 0.01 -> 4
                else -> 2
            }
            minimumFractionDigits = decimals
            maximumFractionDigits = decimals
        }
        return "$symbol ${nf.format(safeAmount)}"
    }
}
