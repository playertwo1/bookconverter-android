package io.github.playertwo1.bookconverter.ui.settings

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.withStateAtLeast
import io.github.playertwo1.bookconverter.core.http.ProviderUrlPolicy
import io.github.playertwo1.bookconverter.core.provider.ChatGptAuth
import io.github.playertwo1.bookconverter.core.provider.ChatGptTokens
import io.github.playertwo1.bookconverter.core.provider.PendingSignIn
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_PRICING_CURRENCY
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.core.translate.normalizeCurrencyCode
import io.github.playertwo1.bookconverter.core.translate.parseNonNegativeRate
import io.github.playertwo1.bookconverter.data.ProviderSettings
import io.github.playertwo1.bookconverter.data.ProviderTuning
import io.github.playertwo1.bookconverter.data.allModelPricings
import io.github.playertwo1.bookconverter.data.keyCount
import io.github.playertwo1.bookconverter.data.parseApiKeys
import io.github.playertwo1.bookconverter.data.pricingCurrency
import io.github.playertwo1.bookconverter.data.resetTuning
import io.github.playertwo1.bookconverter.data.setModelPricing
import io.github.playertwo1.bookconverter.data.setPricingCurrency
import io.github.playertwo1.bookconverter.data.setTuning
import io.github.playertwo1.bookconverter.data.tuning
import io.github.playertwo1.bookconverter.ui.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException

sealed interface Check {
    data object Idle : Check
    data object Running : Check
    data class Ok(val models: Int) : Check
    data class Failed(val message: String) : Check
}

/** What the screen may show about one provider. Keys and tokens never leave [ProviderSettings]. */
data class ProviderRow(
    val provider: Provider,
    val hasKey: Boolean,
    val keyCount: Int = 0,
    val baseUrl: String?,
    val check: Check,
    /** CHATGPT only: the signed-in account's email. */
    val account: String? = null,
    /** CHATGPT only: waiting for the browser to come back to the loopback. */
    val signingIn: Boolean = false,
    val maxConcurrency: Int = ProviderTuning.DEFAULT_MAX_CONCURRENCY,
    val requestIntervalMs: Long = ProviderTuning.DEFAULT_REQUEST_INTERVAL_MS,
    val maxChunkChars: Int = ProviderTuning.DEFAULT_MAX_CHUNK_CHARS,
    val temperature: Double? = null,
    val topP: Double? = null,
    val loaded: Boolean = false,
    /** True when an encrypted API key is explicitly stored (distinguishes optional key on LOCAL from base URL config). */
    val hasStoredKey: Boolean = hasKey,
    val modelPricings: Map<String, ModelPricing> = emptyMap(),
) {
    val tuning: ProviderTuning
        get() = ProviderTuning(
            maxConcurrency = maxConcurrency,
            requestIntervalMs = requestIntervalMs,
            maxChunkChars = maxChunkChars,
            temperature = temperature,
            topP = topP,
        )
}

enum class ProviderFieldErrorTarget {
    API_KEY,
    BASE_URL,
    CONCURRENCY,
    INTERVAL_MS,
    CHUNK_CHARS,
    TEMPERATURE,
    TOP_P,
}

data class ProviderValidationError(
    val target: ProviderFieldErrorTarget,
    val message: String,
) {
    val isTuningError: Boolean
        get() = target == ProviderFieldErrorTarget.CONCURRENCY ||
            target == ProviderFieldErrorTarget.INTERVAL_MS ||
            target == ProviderFieldErrorTarget.CHUNK_CHARS ||
            target == ProviderFieldErrorTarget.TEMPERATURE ||
            target == ProviderFieldErrorTarget.TOP_P
}

data class ProviderSaveConfirmation(
    val provider: Provider,
    val message: String,
    val sequence: Long,
)

internal fun isValidProviderBaseUrl(
    url: String?,
    provider: Provider = Provider.OPENAI,
): Boolean = ProviderUrlPolicy.isValidProviderBaseUrl(
    provider = provider,
    url = url,
    allowBlank = provider != Provider.LOCAL,
)

internal sealed interface ProviderTuningValidation {
    data class Valid(val tuning: ProviderTuning) : ProviderTuningValidation
    data class Invalid(
        val message: String,
        val target: ProviderFieldErrorTarget = ProviderFieldErrorTarget.CONCURRENCY,
    ) : ProviderTuningValidation
}

private sealed interface OptionalDecimalParse {
    data class Valid(val value: Double?) : OptionalDecimalParse
    data class Invalid(val error: ProviderTuningValidation.Invalid) : OptionalDecimalParse
}

private fun parseOptionalSamplingInput(
    raw: String,
    min: Double,
    max: Double,
    target: ProviderFieldErrorTarget,
    errorMessage: String,
): OptionalDecimalParse {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return OptionalDecimalParse.Valid(null)
    val parsed = trimmed.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    return if (parsed == null || parsed !in min..max) {
        OptionalDecimalParse.Invalid(ProviderTuningValidation.Invalid(message = errorMessage, target = target))
    } else {
        OptionalDecimalParse.Valid(parsed)
    }
}

internal fun validateProviderTuning(
    concurrencyInput: String,
    intervalMsInput: String,
    chunkCharsInput: String,
    temperatureInput: String = "",
    topPInput: String = "",
): ProviderTuningValidation {
    val concurrency = concurrencyInput.trim().toIntOrNull()
    val intervalMs = intervalMsInput.trim().toLongOrNull()
    val chunkChars = chunkCharsInput.trim().toIntOrNull()
    val temperatureResult = parseOptionalSamplingInput(
        raw = temperatureInput,
        min = ProviderTuning.MIN_TEMPERATURE,
        max = ProviderTuning.MAX_TEMPERATURE,
        target = ProviderFieldErrorTarget.TEMPERATURE,
        errorMessage = "A temperatura deve ficar entre 0 e 2 (ou em branco para padrão).",
    )
    val topPResult = parseOptionalSamplingInput(
        raw = topPInput,
        min = ProviderTuning.MIN_TOP_P,
        max = ProviderTuning.MAX_TOP_P,
        target = ProviderFieldErrorTarget.TOP_P,
        errorMessage = "O top-p deve ficar entre 0 e 1 (ou em branco para padrão).",
    )
    return when {
        concurrency == null || concurrency !in ProviderTuning.MIN_CONCURRENCY..ProviderTuning.MAX_CONCURRENCY ->
            ProviderTuningValidation.Invalid(
                message = "A concorrência deve ficar entre ${ProviderTuning.MIN_CONCURRENCY} e ${ProviderTuning.MAX_CONCURRENCY}.",
                target = ProviderFieldErrorTarget.CONCURRENCY,
            )
        intervalMs == null || intervalMs !in ProviderTuning.MIN_REQUEST_INTERVAL_MS..ProviderTuning.MAX_REQUEST_INTERVAL_MS ->
            ProviderTuningValidation.Invalid(
                message = "O intervalo entre requisições deve ficar entre ${ProviderTuning.MIN_REQUEST_INTERVAL_MS} e ${ProviderTuning.MAX_REQUEST_INTERVAL_MS} ms.",
                target = ProviderFieldErrorTarget.INTERVAL_MS,
            )
        chunkChars == null || chunkChars !in ProviderTuning.MIN_CHUNK_CHARS..ProviderTuning.MAX_CHUNK_CHARS ->
            ProviderTuningValidation.Invalid(
                message = "O tamanho do bloco deve ficar entre ${ProviderTuning.MIN_CHUNK_CHARS} e ${ProviderTuning.MAX_CHUNK_CHARS} caracteres.",
                target = ProviderFieldErrorTarget.CHUNK_CHARS,
            )
        temperatureResult is OptionalDecimalParse.Invalid -> temperatureResult.error
        topPResult is OptionalDecimalParse.Invalid -> topPResult.error
        else -> ProviderTuningValidation.Valid(
            ProviderTuning(
                maxConcurrency = concurrency,
                requestIntervalMs = intervalMs,
                maxChunkChars = chunkChars,
                temperature = (temperatureResult as OptionalDecimalParse.Valid).value,
                topP = (topPResult as OptionalDecimalParse.Valid).value,
            ).clamped(),
        )
    }
}

internal interface ProvidersSettingsGateway {
    fun hasKey(p: Provider): Boolean
    fun hasStoredApiKey(p: Provider): Boolean = hasKey(p)
    fun keyCount(p: Provider): Int = if (hasKey(p)) 1 else 0
    fun baseUrl(p: Provider): String?
    fun setBaseUrl(p: Provider, url: String?): Boolean
    fun setKey(p: Provider, key: String?)
    fun verifiedModels(p: Provider): Int?
    fun setVerified(p: Provider, models: Int)
    fun chatGptTokens(): ChatGptTokens?
    fun setChatGptTokens(tokens: ChatGptTokens?)
    val hostId: String
    var chatGptClientId: String?
    fun client(p: Provider): ProviderClient?
    fun tuning(p: Provider): ProviderTuning = ProviderTuning()
    fun setTuning(p: Provider, tuning: ProviderTuning) = Unit
    fun resetTuning(p: Provider) = Unit
}

internal interface ProvidersPricingGateway {
    fun pricingCurrency(): String = DEFAULT_PRICING_CURRENCY
    fun setPricingCurrency(code: String): Boolean = false
    fun allModelPricings(p: Provider): Map<String, ModelPricing> = emptyMap()
    fun setModelPricing(p: Provider, modelId: String, pricing: ModelPricing?): Boolean = false
}

private object NoOpProvidersPricingGateway : ProvidersPricingGateway

internal interface ChatGptOAuthGateway {
    fun listen(): ServerSocket
    fun start(
        port: Int,
        hostId: String,
        hostName: String,
        clientId: String?,
        idTokenHint: String?,
        loginHint: String?,
    ): PendingSignIn
    fun openBrowser(url: String)
    fun awaitCallback(server: ServerSocket): Map<String, String>
    suspend fun awaitForeground()
    fun finish(pending: PendingSignIn, callback: Map<String, String>): ChatGptTokens
    fun revoke(tokens: ChatGptTokens)
}

internal class ProvidersController(
    private val scope: CoroutineScope,
    private val settings: ProvidersSettingsGateway,
    private val chatGptOAuth: ChatGptOAuthGateway,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val pricing: ProvidersPricingGateway = NoOpProvidersPricingGateway,
) {
    private val _rows = MutableStateFlow(
        Provider.entries.map { ProviderRow(it, hasKey = false, baseUrl = null, check = Check.Idle) },
    )
    val rows: StateFlow<List<ProviderRow>> = _rows.asStateFlow()

    private val _validationErrors = MutableStateFlow<Map<Provider, ProviderValidationError>>(emptyMap())
    val validationErrors: StateFlow<Map<Provider, ProviderValidationError>> = _validationErrors.asStateFlow()

    private val _saveConfirmations = MutableStateFlow<Map<Provider, ProviderSaveConfirmation>>(emptyMap())
    val saveConfirmations: StateFlow<Map<Provider, ProviderSaveConfirmation>> = _saveConfirmations.asStateFlow()

    private val _pricingCurrency = MutableStateFlow(DEFAULT_PRICING_CURRENCY)
    val pricingCurrency: StateFlow<String> = _pricingCurrency.asStateFlow()

    private val _currencyError = MutableStateFlow<String?>(null)
    val currencyError: StateFlow<String?> = _currencyError.asStateFlow()

    private val dirtyProviders = mutableSetOf<Provider>()
    private var confirmationSequence = 0L
    private var signIn: Job? = null
    private var signOut: Job? = null

    @Volatile
    private var listener: ServerSocket? = null

    init {
        scope.launch {
            val (loaded, currency) = withContext(ioDispatcher) {
                Provider.entries.map { readRow(it) } to pricing.pricingCurrency()
            }
            _pricingCurrency.value = currency
            _rows.update { current ->
                val currentByProvider = current.associateBy { it.provider }
                loaded.map { row ->
                    val existing = currentByProvider[row.provider]
                    if (row.provider in dirtyProviders && existing != null) {
                        existing
                    } else if (existing != null && (existing.signingIn || existing.check is Check.Running)) {
                        row.copy(check = existing.check, signingIn = existing.signingIn)
                    } else {
                        row
                    }
                }
            }
        }
    }

    private fun readRow(p: Provider, check: Check? = null, signingIn: Boolean = false): ProviderRow {
        val tuning = settings.tuning(p).clamped()
        val hasKey = settings.hasKey(p)
        return ProviderRow(
            provider = p,
            hasKey = hasKey,
            keyCount = if (hasKey) settings.keyCount(p) else 0,
            baseUrl = settings.baseUrl(p),
            check = check ?: settings.verifiedModels(p)?.let { Check.Ok(it) } ?: Check.Idle,
            account = if (p == Provider.CHATGPT) settings.chatGptTokens()?.let { it.email ?: "conta conectada" } else null,
            signingIn = signingIn,
            maxConcurrency = tuning.maxConcurrency,
            requestIntervalMs = tuning.requestIntervalMs,
            maxChunkChars = tuning.maxChunkChars,
            temperature = if (p == Provider.CHATGPT) null else tuning.temperature,
            topP = if (p == Provider.CHATGPT) null else tuning.topP,
            loaded = true,
            hasStoredKey = settings.hasStoredApiKey(p),
            modelPricings = pricing.allModelPricings(p),
        )
    }

    fun setPricingCurrency(rawCode: String): String? {
        val normalized = normalizeCurrencyCode(rawCode)
            ?: return "Informe um código de moeda válido de 3 letras (ex.: USD, BRL, EUR).".also {
                _currencyError.value = it
            }
        _currencyError.value = null
        _pricingCurrency.value = normalized
        scope.launch {
            withContext(ioDispatcher) {
                pricing.setPricingCurrency(normalized)
            }
        }
        return null
    }

    fun clearCurrencyError() {
        _currencyError.value = null
    }

    fun saveModelPricing(
        p: Provider,
        modelId: String,
        inputRateRaw: String,
        outputRateRaw: String,
    ): String? {
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) {
            return "Informe o identificador do modelo (ex.: gpt-4.1-mini)."
        }
        val inputRate = parseNonNegativeRate(inputRateRaw)
            ?: return "Informe um preço de entrada válido (>= 0 por 1M tokens)."
        val outputRate = parseNonNegativeRate(outputRateRaw)
            ?: return "Informe um preço de saída válido (>= 0 por 1M tokens)."
        val pricingModel = ModelPricing(inputRate, outputRate)
        dirtyProviders += p
        updateRowInPlace(p) { row ->
            row.copy(modelPricings = (row.modelPricings + (cleanModel to pricingModel)).toSortedMap())
        }
        scope.launch {
            val updated = withContext(ioDispatcher) {
                pricing.setModelPricing(p, cleanModel, pricingModel)
                readRow(p)
            }
            updateRow(updated)
        }
        return null
    }

    fun removeModelPricing(p: Provider, modelId: String) {
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) return
        dirtyProviders += p
        updateRowInPlace(p) { row ->
            row.copy(modelPricings = row.modelPricings - cleanModel)
        }
        scope.launch {
            val updated = withContext(ioDispatcher) {
                pricing.setModelPricing(p, cleanModel, null)
                readRow(p)
            }
            updateRow(updated)
        }
    }

    private fun updateRow(updated: ProviderRow) {
        _rows.update { rows -> rows.map { if (it.provider == updated.provider) updated else it } }
    }

    private fun updateRowInPlace(p: Provider, transform: (ProviderRow) -> ProviderRow) {
        _rows.update { rows -> rows.map { if (it.provider == p) transform(it) else it } }
    }

    private fun recordValidationError(p: Provider, target: ProviderFieldErrorTarget, message: String): String {
        _saveConfirmations.update { it - p }
        _validationErrors.update { it + (p to ProviderValidationError(target = target, message = message)) }
        return message
    }

    private fun emitSaveConfirmation(p: Provider, message: String) {
        confirmationSequence += 1L
        val confirmation = ProviderSaveConfirmation(
            provider = p,
            message = message,
            sequence = confirmationSequence,
        )
        _saveConfirmations.update { it + (p to confirmation) }
    }

    fun clearValidationError(p: Provider) {
        _validationErrors.update { if (p in it) it - p else it }
    }

    fun clearSaveConfirmation(p: Provider) {
        _saveConfirmations.update { if (p in it) it - p else it }
    }

    private fun validateApiKeyInput(
        p: Provider,
        key: String,
        parsedKeys: List<String>,
        currentRow: ProviderRow?,
    ): String? = when {
        key.isNotBlank() && parsedKeys.isEmpty() -> recordValidationError(
            p = p,
            target = ProviderFieldErrorTarget.API_KEY,
            message = "Informe ao menos uma chave de API válida.",
        )
        p != Provider.LOCAL && currentRow != null && !currentRow.hasKey && parsedKeys.isEmpty() -> recordValidationError(
            p = p,
            target = ProviderFieldErrorTarget.API_KEY,
            message = "Informe uma chave de API para salvar.",
        )
        else -> null
    }

    /**
     * Blank [key] keeps the saved key when the provider already has one (so the user can change only the URL or tuning),
     * and returns a validation error when no key is saved yet.
     */
    fun save(
        p: Provider,
        key: String,
        baseUrl: String,
        concurrencyInput: String? = null,
        intervalMsInput: String? = null,
        chunkCharsInput: String? = null,
        updateBaseUrl: Boolean = true,
        temperatureInput: String? = null,
        topPInput: String? = null,
    ): String? {
        val currentRow = _rows.value.firstOrNull { it.provider == p }
        val parsedKeys = parseApiKeys(key)
        validateApiKeyInput(p, key, parsedKeys, currentRow)?.let { return it }
        val baseUrlValidationError = validateBaseUrlForSave(p, baseUrl, updateBaseUrl)
        if (baseUrlValidationError != null) {
            return recordValidationError(
                p = p,
                target = ProviderFieldErrorTarget.BASE_URL,
                message = baseUrlValidationError,
            )
        }
        val validatedTuning = if (concurrencyInput != null && intervalMsInput != null && chunkCharsInput != null) {
            val effectiveTemp = if (p == Provider.CHATGPT) "" else temperatureInput.orEmpty()
            val effectiveTopP = if (p == Provider.CHATGPT) "" else topPInput.orEmpty()
            when (val validation = validateProviderTuning(concurrencyInput, intervalMsInput, chunkCharsInput, effectiveTemp, effectiveTopP)) {
                is ProviderTuningValidation.Invalid -> {
                    return recordValidationError(p = p, target = validation.target, message = validation.message)
                }
                is ProviderTuningValidation.Valid -> validation.tuning
            }
        } else {
            null
        }
        clearValidationError(p)
        clearSaveConfirmation(p)
        dirtyProviders += p
        scope.launch {
            val updated = withContext(ioDispatcher) {
                if (updateBaseUrl) settings.setBaseUrl(p, baseUrl)
                if (parsedKeys.isNotEmpty()) settings.setKey(p, key)
                if (validatedTuning != null) settings.setTuning(p, validatedTuning)
                readRow(p)
            }
            updateRow(updated)
            emitSaveConfirmation(p, "Configurações salvas")
        }
        return null
    }

    fun saveTuning(
        p: Provider,
        concurrencyInput: String,
        intervalMsInput: String,
        chunkCharsInput: String,
        temperatureInput: String = "",
        topPInput: String = "",
    ): String? {
        val effectiveTemp = if (p == Provider.CHATGPT) "" else temperatureInput
        val effectiveTopP = if (p == Provider.CHATGPT) "" else topPInput
        val validatedTuning = when (val validation = validateProviderTuning(concurrencyInput, intervalMsInput, chunkCharsInput, effectiveTemp, effectiveTopP)) {
            is ProviderTuningValidation.Invalid -> {
                return recordValidationError(p = p, target = validation.target, message = validation.message)
            }
            is ProviderTuningValidation.Valid -> validation.tuning
        }
        clearValidationError(p)
        clearSaveConfirmation(p)
        dirtyProviders += p
        scope.launch {
            val updated = withContext(ioDispatcher) {
                settings.setTuning(p, validatedTuning)
                readRow(p)
            }
            updateRow(updated)
            emitSaveConfirmation(p, "Ajustes salvos")
        }
        return null
    }

    fun resetTuning(p: Provider) {
        clearValidationError(p)
        clearSaveConfirmation(p)
        dirtyProviders += p
        scope.launch {
            val updated = withContext(ioDispatcher) {
                settings.resetTuning(p)
                readRow(p)
            }
            updateRow(updated)
        }
    }

    private fun validateBaseUrlForSave(
        p: Provider,
        baseUrl: String,
        updateBaseUrl: Boolean,
    ): String? {
        if (!updateBaseUrl) return null
        if (p == Provider.LOCAL && baseUrl.isBlank()) {
            return "Informe a URL base do servidor local (ex.: http://localhost:11434/v1)."
        }
        if (isValidProviderBaseUrl(baseUrl, p)) return null
        return if (p == Provider.LOCAL) {
            "Use http:// apenas para localhost ou rede local (LAN); endereços públicos exigem https://."
        } else {
            "A URL base precisa começar com https://"
        }
    }

    fun removeKey(p: Provider) {
        clearValidationError(p)
        clearSaveConfirmation(p)
        dirtyProviders += p
        scope.launch {
            val updated = withContext(ioDispatcher) {
                settings.setKey(p, null)
                readRow(p)
            }
            updateRow(updated)
        }
    }

    fun removeLocalConfig() {
        val p = Provider.LOCAL
        clearValidationError(p)
        clearSaveConfirmation(p)
        dirtyProviders += p
        scope.launch {
            val updated = withContext(ioDispatcher) {
                settings.setBaseUrl(p, null)
                settings.setKey(p, null)
                readRow(p)
            }
            updateRow(updated)
        }
    }

    /** "Verificar conexão": lists models; a cheap call that sends no book text. */
    fun verify(p: Provider) {
        clearSaveConfirmation(p)
        dirtyProviders += p
        updateRowInPlace(p) { it.copy(check = Check.Running) }
        scope.launch {
            val updated = withContext(ioDispatcher) {
                val result = runSuspendCatching {
                    val client = settings.client(p)
                    if (client == null) {
                        Check.Failed("Nada salvo para este provedor.")
                    } else {
                        Check.Ok(client.listModels().size).also { settings.setVerified(p, it.models) }
                    }
                }.getOrElse { e ->
                    when (e) {
                        is ProviderError -> Check.Failed(e.userMessage)
                        else -> Check.Failed("Falha: " + (e.message ?: e.javaClass.simpleName))
                    }
                }
                readRow(p, result)
            }
            updateRow(updated)
        }
    }

    /**
     * "Sign in with ChatGPT": loopback listener first, then the browser. If Android kills the app while the
     * browser is open the listener dies with it; the user just taps "Entrar" again.
     */
    fun signInChatGpt() {
        if (signIn?.isActive == true) return
        val p = Provider.CHATGPT
        dirtyProviders += p
        updateRowInPlace(p) { it.copy(signingIn = true) }
        signIn = scope.launch {
            val updated = withContext(ioDispatcher) {
                val result = run {
                    val server = runSuspendCatching {
                        chatGptOAuth.listen()
                    }.getOrElse { e ->
                        return@run Check.Failed("Não foi possível abrir a porta local do login: ${e.message}")
                    }
                    listener = server
                    try {
                        val old = settings.chatGptTokens()
                        val pending = chatGptOAuth.start(
                            server.localPort,
                            settings.hostId,
                            "Bookconverter",
                            settings.chatGptClientId,
                            old?.idToken,
                            old?.email,
                        )
                        chatGptOAuth.openBrowser(pending.url)
                        val callback = server.use {
                            try {
                                chatGptOAuth.awaitCallback(it)
                            } catch (e: SocketException) {
                                if (it.isClosed) return@run Check.Idle // cancelled: the listener was closed
                                throw e
                            }
                        }
                        // The callback lands while the browser is in front, and Android 15+ blocks network for
                        // background apps: hold the code until the user is back in the app, then exchange it.
                        withContext(mainDispatcher) {
                            chatGptOAuth.awaitForeground()
                        }
                        val tokens = chatGptOAuth.finish(pending, callback)
                        settings.setChatGptTokens(tokens)
                        settings.chatGptClientId = tokens.clientId
                        // Prove the plan route works right away (lists models, sends no book text).
                        val models = settings.client(p)!!.listModels().size
                        settings.setVerified(p, models)
                        Check.Ok(models)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: SocketTimeoutException) {
                        Check.Failed("O login não voltou a tempo. Tente de novo.")
                    } catch (e: ProviderError) {
                        Check.Failed(e.userMessage)
                    } catch (e: Exception) {
                        Check.Failed("Falha no login: " + (e.message ?: e.javaClass.simpleName))
                    } finally {
                        runCatching { server.close() }
                        if (listener === server) {
                            listener = null
                        }
                    }
                }
                readRow(p, result)
            }
            updateRow(updated)
        }
    }

    fun cancelSignIn() {
        runCatching { listener?.close() }
        listener = null
        signIn?.cancel()
        signIn = null
        val p = Provider.CHATGPT
        dirtyProviders += p
        updateRowInPlace(p) { it.copy(signingIn = false) }
        scope.launch {
            val updated = withContext(ioDispatcher) { readRow(p) }
            updateRow(updated)
        }
    }

    /** Revokes the session at OpenAI (best effort) and forgets the tokens. */
    fun signOutChatGpt() {
        if (signOut?.isActive == true) return
        val p = Provider.CHATGPT
        dirtyProviders += p
        signOut = scope.launch {
            try {
                val (tokens, updated) = withContext(ioDispatcher) {
                    val currentTokens = settings.chatGptTokens()
                    settings.setChatGptTokens(null)
                    currentTokens to readRow(p)
                }
                updateRow(updated)
                if (tokens != null) {
                    withContext(ioDispatcher) {
                        runCatching { chatGptOAuth.revoke(tokens) }
                    }
                }
            } finally {
                signOut = null
            }
        }
    }

    fun clear() {
        runCatching { listener?.close() }
        listener = null
        signIn?.cancel()
        signIn = null
        signOut?.cancel()
        signOut = null
    }
}

class ProvidersViewModel(private val app: Application) : AndroidViewModel(app) {
    private val settings = ProviderSettings(app)
    private val controller = ProvidersController(
        scope = viewModelScope,
        settings = object : ProvidersSettingsGateway {
            override fun hasKey(p: Provider): Boolean = settings.hasKey(p)
            override fun hasStoredApiKey(p: Provider): Boolean = settings.hasStoredApiKey(p)
            override fun keyCount(p: Provider): Int = settings.keyCount(p)
            override fun baseUrl(p: Provider): String? = settings.baseUrl(p)
            override fun setBaseUrl(p: Provider, url: String?): Boolean = settings.setBaseUrl(p, url)
            override fun setKey(p: Provider, key: String?) = settings.setKey(p, key)
            override fun verifiedModels(p: Provider): Int? = settings.verifiedModels(p)
            override fun setVerified(p: Provider, models: Int) = settings.setVerified(p, models)
            override fun chatGptTokens(): ChatGptTokens? = settings.chatGptTokens()
            override fun setChatGptTokens(tokens: ChatGptTokens?) = settings.setChatGptTokens(tokens)
            override val hostId: String get() = settings.hostId
            override var chatGptClientId: String?
                get() = settings.chatGptClientId
                set(value) {
                    settings.chatGptClientId = value
                }
            override fun client(p: Provider): ProviderClient? = settings.client(p)
            override fun tuning(p: Provider): ProviderTuning = settings.tuning(p)
            override fun setTuning(p: Provider, tuning: ProviderTuning) = settings.setTuning(p, tuning)
            override fun resetTuning(p: Provider) = settings.resetTuning(p)
        },
        pricing = object : ProvidersPricingGateway {
            override fun pricingCurrency(): String = settings.pricingCurrency
            override fun setPricingCurrency(code: String): Boolean = settings.setPricingCurrency(code)
            override fun allModelPricings(p: Provider): Map<String, ModelPricing> = settings.allModelPricings(p)
            override fun setModelPricing(p: Provider, modelId: String, pricing: ModelPricing?): Boolean = settings.setModelPricing(p, modelId, pricing)
        },
        chatGptOAuth = object : ChatGptOAuthGateway {
            private val auth = ChatGptAuth()
            override fun listen(): ServerSocket = ChatGptAuth.listen()
            override fun start(
                port: Int,
                hostId: String,
                hostName: String,
                clientId: String?,
                idTokenHint: String?,
                loginHint: String?,
            ): PendingSignIn = auth.start(port, hostId, hostName, clientId, idTokenHint, loginHint)
            override fun openBrowser(url: String) {
                app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            override fun awaitCallback(server: ServerSocket): Map<String, String> = ChatGptAuth.awaitCallback(server)
            override suspend fun awaitForeground() {
                ProcessLifecycleOwner.get().lifecycle.withStateAtLeast(Lifecycle.State.STARTED) {}
            }
            override fun finish(pending: PendingSignIn, callback: Map<String, String>): ChatGptTokens = auth.finish(pending, callback)
            override fun revoke(tokens: ChatGptTokens) = auth.revoke(tokens)
        },
    )

    val rows: StateFlow<List<ProviderRow>> = controller.rows
    val validationErrors: StateFlow<Map<Provider, ProviderValidationError>> = controller.validationErrors
    val saveConfirmations: StateFlow<Map<Provider, ProviderSaveConfirmation>> = controller.saveConfirmations
    val pricingCurrency: StateFlow<String> = controller.pricingCurrency
    val currencyError: StateFlow<String?> = controller.currencyError

    fun setPricingCurrency(code: String): String? = controller.setPricingCurrency(code)
    fun clearCurrencyError() = controller.clearCurrencyError()
    fun saveModelPricing(
        p: Provider,
        modelId: String,
        inputRateRaw: String,
        outputRateRaw: String,
    ): String? = controller.saveModelPricing(p, modelId, inputRateRaw, outputRateRaw)
    fun removeModelPricing(p: Provider, modelId: String) = controller.removeModelPricing(p, modelId)

    fun save(
        p: Provider,
        key: String,
        baseUrl: String,
        concurrencyInput: String? = null,
        intervalMsInput: String? = null,
        chunkCharsInput: String? = null,
        updateBaseUrl: Boolean = true,
        temperatureInput: String? = null,
        topPInput: String? = null,
    ): String? = controller.save(p, key, baseUrl, concurrencyInput, intervalMsInput, chunkCharsInput, updateBaseUrl, temperatureInput, topPInput)
    fun saveTuning(
        p: Provider,
        concurrencyInput: String,
        intervalMsInput: String,
        chunkCharsInput: String,
        temperatureInput: String = "",
        topPInput: String = "",
    ): String? = controller.saveTuning(p, concurrencyInput, intervalMsInput, chunkCharsInput, temperatureInput, topPInput)
    fun clearValidationError(p: Provider) = controller.clearValidationError(p)
    fun clearSaveConfirmation(p: Provider) = controller.clearSaveConfirmation(p)
    fun resetTuning(p: Provider) = controller.resetTuning(p)
    fun removeKey(p: Provider) = controller.removeKey(p)
    fun removeLocalConfig() = controller.removeLocalConfig()
    fun verify(p: Provider) = controller.verify(p)
    fun signInChatGpt() = controller.signInChatGpt()
    fun cancelSignIn() = controller.cancelSignIn()
    fun signOutChatGpt() = controller.signOutChatGpt()

    override fun onCleared() {
        controller.clear()
    }
}
