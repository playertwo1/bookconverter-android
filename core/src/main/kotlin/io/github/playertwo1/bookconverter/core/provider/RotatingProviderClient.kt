package io.github.playertwo1.bookconverter.core.provider

/**
 * Thread-safe [ProviderClient] wrapper that fails over across a pool of single-key delegate clients.
 *
 * Pool state ([activeIndex], [invalidIndices], [cooldownUntilMs]) is guarded by [lock], which is
 * never held across delegate network I/O so concurrent workers can translate in parallel.
 */
class RotatingProviderClient(
    private val delegates: List<ProviderClient>,
    private val rateLimitCooldownMs: Long = DEFAULT_RATE_LIMIT_COOLDOWN_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ProviderClient {
    init {
        require(delegates.isNotEmpty()) { "RotatingProviderClient requires at least one delegate" }
        require(rateLimitCooldownMs >= 0L) { "rateLimitCooldownMs must be non-negative" }
    }

    private val lock = Any()
    private var activeIndex = 0
    private val invalidIndices = BooleanArray(delegates.size)
    private val cooldownUntilMs = LongArray(delegates.size)
    private var lastInvalidKeyError: ProviderError? = null
    private var lastRateLimitError: ProviderError? = null

    val poolSize: Int
        get() = delegates.size

    override fun listModels(): List<String> = executeWithFailover { it.listModels() }

    override fun translate(
        model: String,
        system: String,
        text: String,
        effort: String?,
        sampling: SamplingConfig,
    ): Translation = executeWithFailover {
        it.translate(model, system, text, effort, sampling)
    }

    private fun <T> executeWithFailover(call: (ProviderClient) -> T): T {
        val tried = BooleanArray(delegates.size)
        var lastError: ProviderError? = null

        while (true) {
            val candidateIndex = selectCandidateIndex(tried)
            if (candidateIndex < 0) {
                throw exhaustionError(lastError)
            }
            tried[candidateIndex] = true
            try {
                return call(delegates[candidateIndex])
            } catch (e: ProviderError) {
                when (e.kind) {
                    ErrorKind.INVALID_KEY -> {
                        markInvalid(candidateIndex, e)
                        lastError = e
                    }
                    ErrorKind.RATE_LIMIT -> {
                        markRateLimited(candidateIndex, e)
                        lastError = e
                    }
                    else -> throw e
                }
            }
        }
    }

    private fun selectCandidateIndex(tried: BooleanArray): Int = synchronized(lock) {
        val now = nowMs()
        for (offset in delegates.indices) {
            val idx = (activeIndex + offset) % delegates.size
            if (!tried[idx] && !invalidIndices[idx] && cooldownUntilMs[idx] <= now) {
                return@synchronized idx
            }
        }
        -1
    }

    private fun markInvalid(index: Int, error: ProviderError) {
        synchronized(lock) {
            invalidIndices[index] = true
            lastInvalidKeyError = error
            if (activeIndex == index) {
                activeIndex = findNextPreferredIndex(after = index, now = nowMs())
            }
        }
    }

    private fun markRateLimited(index: Int, error: ProviderError) {
        synchronized(lock) {
            val now = nowMs()
            cooldownUntilMs[index] = now + rateLimitCooldownMs
            lastRateLimitError = error
            if (activeIndex == index) {
                activeIndex = findNextPreferredIndex(after = index, now = now)
            }
        }
    }

    private fun findNextPreferredIndex(after: Int, now: Long): Int {
        for (offset in 1 until delegates.size) {
            val idx = (after + offset) % delegates.size
            if (!invalidIndices[idx] && cooldownUntilMs[idx] <= now) {
                return idx
            }
        }
        for (offset in 1 until delegates.size) {
            val idx = (after + offset) % delegates.size
            if (!invalidIndices[idx]) {
                return idx
            }
        }
        return (after + 1) % delegates.size
    }

    private fun exhaustionError(lastError: ProviderError?): ProviderError {
        if (lastError != null) return lastError
        return synchronized(lock) {
            val allInvalid = invalidIndices.all { it }
            if (allInvalid) {
                lastInvalidKeyError ?: ProviderError(
                    401,
                    "Todas as chaves de API configuradas são inválidas.",
                    ErrorKind.INVALID_KEY,
                )
            } else {
                lastRateLimitError ?: ProviderError(
                    429,
                    "Todas as chaves de API configuradas atingiram o limite de taxa.",
                    ErrorKind.RATE_LIMIT,
                )
            }
        }
    }

    companion object {
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MS: Long = 60_000L
    }
}
