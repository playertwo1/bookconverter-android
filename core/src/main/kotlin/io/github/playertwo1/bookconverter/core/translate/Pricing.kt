package io.github.playertwo1.bookconverter.core.translate

import io.github.playertwo1.bookconverter.core.provider.Provider
import java.text.NumberFormat
import java.util.Locale

const val DEFAULT_PRICING_CURRENCY = "USD"
val COMMON_PRICING_CURRENCIES: List<String> = listOf("USD", "BRL", "EUR")

private const val TOKENS_PER_MILLION = 1_000_000.0
private const val SMALL_MONEY_THRESHOLD = 0.01
private val ISO_CURRENCY_REGEX = Regex("^[A-Z]{3}$")

/**
 * Per-model token pricing expressed in currency units per 1,000,000 tokens.
 * Never hardcoded: users configure rates explicitly when they want monetary estimates or caps.
 */
data class ModelPricing(
    val inputPerMillion: Double,
    val outputPerMillion: Double,
) {
    init {
        require(isValidRate(inputPerMillion)) { "Input price per 1M tokens must be a non-negative finite number." }
        require(isValidRate(outputPerMillion)) { "Output price per 1M tokens must be a non-negative finite number." }
    }

    fun cost(inputTokens: Long, outputTokens: Long): Double {
        val safeIn = inputTokens.coerceAtLeast(0L)
        val safeOut = outputTokens.coerceAtLeast(0L)
        return (safeIn * inputPerMillion + safeOut * outputPerMillion) / TOKENS_PER_MILLION
    }

    companion object {
        fun isValidRate(value: Double): Boolean = value.isFinite() && value >= 0.0

        fun createOrNull(inputPerMillion: Double, outputPerMillion: Double): ModelPricing? = if (isValidRate(inputPerMillion) && isValidRate(outputPerMillion)) {
            ModelPricing(inputPerMillion, outputPerMillion)
        } else {
            null
        }
    }
}

/** Low, point, and high estimated monetary cost for a translation selection. */
data class CostEstimate(
    val currency: String,
    val low: Double,
    val point: Double,
    val high: Double,
)

/** Snapshot of monetary cap and model pricing enforced between chunks by [TranslationEngine]. */
data class MonetaryBudget(
    val maxCost: Double,
    val pricing: ModelPricing,
    val currency: String = DEFAULT_PRICING_CURRENCY,
) {
    init {
        require(maxCost.isFinite() && maxCost > 0.0) { "Monetary budget must be a positive finite number." }
        require(normalizeCurrencyCode(currency) != null) { "Currency must be a valid 3-letter ISO code." }
    }

    fun costOf(inputTokens: Long, outputTokens: Long): Double = pricing.cost(inputTokens, outputTokens)
}

/** Validates and normalizes a 3-letter ISO-4217 currency code (e.g. "usd" -> "USD"). Returns null if invalid. */
fun normalizeCurrencyCode(raw: String?): String? {
    val trimmed = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
    return trimmed.takeIf { ISO_CURRENCY_REGEX.matches(it) }
}

/**
 * Parses a user-typed non-negative decimal rate (accepting '.' or ',' as decimal separator).
 * Returns null if blank, malformed, NaN/Infinite, or negative.
 */
fun parseNonNegativeRate(raw: String?): Double? {
    val normalized = normalizeDecimalInput(raw) ?: return null
    val parsed = normalized.toDoubleOrNull() ?: return null
    return parsed.takeIf { ModelPricing.isValidRate(it) }
}

/**
 * Parses a user-typed strictly positive monetary amount (accepting '.' or ',' as decimal separator).
 * Returns null if blank, malformed, NaN/Infinite, or <= 0.
 */
fun parsePositiveMonetaryAmount(raw: String?): Double? {
    val normalized = normalizeDecimalInput(raw) ?: return null
    val parsed = normalized.toDoubleOrNull() ?: return null
    return parsed.takeIf { it.isFinite() && it > 0.0 }
}

private fun normalizeDecimalInput(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val replaced = trimmed.replace(',', '.')
    if (replaced.count { it == '.' } > 1) return null
    return replaced
}

/** Local / Ollama and subscription-backed ChatGPT OAuth do not bill per token. */
fun Provider.supportsPerModelPricing(): Boolean = this != Provider.LOCAL && this != Provider.CHATGPT

fun currencySymbolOrCode(currency: String): String = when (normalizeCurrencyCode(currency) ?: DEFAULT_PRICING_CURRENCY) {
    "USD" -> "US$"
    "BRL" -> "R$"
    "EUR" -> "€"
    "GBP" -> "£"
    else -> normalizeCurrencyCode(currency) ?: DEFAULT_PRICING_CURRENCY
}

/**
 * Formats a monetary value for display in the given [currency] and [locale].
 * Uses 4 fraction digits for tiny non-zero amounts (< 0.01) so sample costs stay visible.
 */
fun formatMoney(
    amount: Double,
    currency: String = DEFAULT_PRICING_CURRENCY,
    locale: Locale = Locale.forLanguageTag("pt-BR"),
): String {
    val safeAmount = if (amount.isFinite() && amount > 0.0) amount else 0.0
    val decimals = if (safeAmount > 0.0 && safeAmount < SMALL_MONEY_THRESHOLD) 4 else 2
    val nf = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = decimals
        maximumFractionDigits = decimals
    }
    val prefix = currencySymbolOrCode(currency)
    val formatted = nf.format(safeAmount)
    return if (prefix.length <= 2 || prefix.endsWith("$")) {
        "$prefix $formatted"
    } else {
        "$prefix $formatted"
    }
}

/** Formats a numeric rate for display/editing without trailing noise. */
fun formatRateInput(value: Double): String {
    if (!value.isFinite() || value < 0.0) return ""
    val formatted = String.format(Locale.US, "%.6f", value)
        .trimEnd('0')
        .trimEnd('.')
    return formatted.ifEmpty { "0" }
}
