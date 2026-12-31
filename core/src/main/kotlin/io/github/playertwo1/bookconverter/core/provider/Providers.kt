package io.github.playertwo1.bookconverter.core.provider

import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** CHATGPT = OpenAI's Responses API paid by the user's ChatGPT plan through "Sign in with ChatGPT" (no API key). */
enum class Provider(val label: String, val defaultBaseUrl: String) {
    OPENAI("OpenAI (chave de API)", "https://api.openai.com/v1"),
    CHATGPT("ChatGPT (seu plano)", "https://chatgpt.com/backend-api"),
    ANTHROPIC("Anthropic / Claude", "https://api.anthropic.com"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta"),
    OPENROUTER("OpenRouter / Genérico", "https://openrouter.ai/api"),
    LOCAL("Local / Ollama", "http://localhost:11434/v1"),
}

data class Translation(val text: String, val model: String, val inputTokens: Long?, val outputTokens: Long?)

/** Optional sampling overrides. Null fields leave the provider's own default untouched. */
data class SamplingConfig(
    val temperature: Double? = null,
    val topP: Double? = null,
) {
    val isEmpty: Boolean
        get() = temperature == null && topP == null
}

enum class ErrorKind {
    INVALID_KEY,
    SIGNED_OUT,
    PLAN_UNAVAILABLE,
    MODEL_UNAVAILABLE,
    EFFORT_REJECTED,
    SAMPLING_REJECTED,
    RATE_LIMIT,
    SERVER,
    NETWORK,
    REFUSED,
    BAD_OUTPUT,
    OTHER,
}

/** [status] is the HTTP status when the provider answered; null for network failures. [message] is the provider's own text. */
class ProviderError(val status: Int?, message: String, val kind: ErrorKind = classify(status, message)) : Exception(message) {
    /** pt-BR, for the screen. Never contains the key: providers do not echo it back. */
    val userMessage: String
        get() = when (kind) {
            ErrorKind.INVALID_KEY -> "Chave de API inválida ou sem permissão. Confira a chave em Ajustes."
            ErrorKind.SIGNED_OUT -> "A sessão do ChatGPT terminou ou o login falhou. Entre de novo em Ajustes. (${message?.take(120)})"
            ErrorKind.PLAN_UNAVAILABLE -> "O seu plano do ChatGPT não permite uso neste app (ou a região/workspace bloqueia)."
            ErrorKind.MODEL_UNAVAILABLE -> "Este modelo não está disponível para a sua chave. Escolha outro."
            ErrorKind.EFFORT_REJECTED -> "Este modelo não aceita esse nível de esforço."
            ErrorKind.SAMPLING_REJECTED -> "Este modelo não aceita ajustes de temperatura ou top-p."
            ErrorKind.RATE_LIMIT -> "Limite de uso ou cota do provedor atingido. Tente mais tarde ou confira o saldo."
            ErrorKind.SERVER -> "O provedor está instável agora (erro ${status ?: "?"}). Tente de novo em instantes."
            ErrorKind.NETWORK -> "Sem conexão com o provedor. Confira a internet e a URL base. (${message?.take(120)})"
            ErrorKind.REFUSED -> "O modelo se recusou a traduzir este trecho."
            ErrorKind.BAD_OUTPUT -> "A resposta da IA veio fora do formato esperado: ${message?.take(160)}"
            ErrorKind.OTHER -> "Erro do provedor (${status ?: "?"}): ${message?.take(160)}"
        }
}

// Both a field the effort control writes and rejection wording must appear: a 400 that merely mentions
// "thinking" (e.g. a max_tokens complaint) is not an answer about effort. Same rule as the desktop's rejected_parameter.
private val EFFORT_FIELD = Regex("""reasoning(\.effort)?|reasoning_effort|thinking[ _]?level|thinkingLevel|thinkingConfig|output_config(\.effort)?|\beffort\b""", RegexOption.IGNORE_CASE)
private val SAMPLING_FIELD = Regex("""\btemperature\b|\btop_p\b|\btopP\b|\btop[ _]p\b""", RegexOption.IGNORE_CASE)
private val REJECTION = Regex("""unsupported|not supported|unknown|unrecognized|invalid|not allowed|does not support|isn't supported|cannot both be specified|only the default""", RegexOption.IGNORE_CASE)
private val MODEL_MISSING = Regex("""model.{0,80}(not found|does not exist|not supported|is not available|no access|not have access)|model_not_found|not_found_error""", RegexOption.IGNORE_CASE)

internal fun classify(status: Int?, body: String?): ErrorKind {
    val text = body.orEmpty()
    return when {
        status == null -> ErrorKind.NETWORK
        // ChatGPT plan route (developers.openai.com/siwc errors-and-recovery).
        text.contains("subscription_sharing_user_not_eligible") || text.contains("chatpass_v2_") -> ErrorKind.PLAN_UNAVAILABLE
        text.contains("subscription_sharing_invalid_user") -> ErrorKind.SIGNED_OUT
        text.contains("subscription_sharing_usage_limit_exceeded") -> ErrorKind.RATE_LIMIT
        status == 401 || status == 403 -> ErrorKind.INVALID_KEY
        status == 429 -> ErrorKind.RATE_LIMIT
        status >= 500 -> ErrorKind.SERVER
        status == 404 -> ErrorKind.MODEL_UNAVAILABLE
        status == 400 && Regex("API key not valid|API_KEY_INVALID", RegexOption.IGNORE_CASE).containsMatchIn(text) -> ErrorKind.INVALID_KEY
        (status == 400 || status == 422) && EFFORT_FIELD.containsMatchIn(text) && REJECTION.containsMatchIn(text) -> ErrorKind.EFFORT_REJECTED
        (status == 400 || status == 422) && SAMPLING_FIELD.containsMatchIn(text) && REJECTION.containsMatchIn(text) -> ErrorKind.SAMPLING_REJECTED
        (status == 400 || status == 422) && MODEL_MISSING.containsMatchIn(text) -> ErrorKind.MODEL_UNAVAILABLE
        else -> ErrorKind.OTHER
    }
}

/**
 * Anthropic rejects requests that combine sampling with extended thinking or send both `temperature` and `top_p`.
 * Omit sampling when [effort] is active, clamp `temperature` to `0.0..1.0`, and prefer `temperature` over `top_p`.
 */
internal fun resolveAnthropicSampling(effort: String?, sampling: SamplingConfig): SamplingConfig {
    if (effort != null) return SamplingConfig()
    val temperature = sampling.temperature?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
    if (temperature != null) return SamplingConfig(temperature = temperature, topP = null)
    val topP = sampling.topP?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
    return SamplingConfig(temperature = null, topP = topP)
}

interface ProviderClient {
    fun listModels(): List<String>

    /** [effort] is passed through as-is ("low", "medium", "high"...); null leaves the provider default. */
    fun translate(
        model: String,
        system: String,
        text: String,
        effort: String?,
        sampling: SamplingConfig = SamplingConfig(),
    ): Translation
}

/**
 * Base URLs are optional, for gateways such as Cloudflare AI Gateway.
 * OpenAI and Gemini bases include the API version (".../v1", ".../v1beta");
 * the Anthropic base does not, because [AnthropicClient] appends "/v1/..." directly.
 */
fun providerClient(provider: Provider, apiKey: String, baseUrl: String? = null): ProviderClient = when (provider) {
    Provider.OPENAI -> OpenAiClient(apiKey, baseUrl ?: "https://api.openai.com/v1")
    // apiKey is the OAuth access token here; long runs should pass a refreshing supplier to ChatGptClient instead.
    Provider.CHATGPT -> ChatGptClient({ apiKey }, baseUrl ?: ChatGptAuth.RESOURCE)
    Provider.GEMINI -> GeminiClient(apiKey, baseUrl ?: "https://generativelanguage.googleapis.com/v1beta")
    Provider.ANTHROPIC -> AnthropicClient(apiKey, baseUrl)
    Provider.OPENROUTER -> OpenRouterClient(apiKey, baseUrl)
    Provider.LOCAL -> LocalLlmClient(apiKey, baseUrl)
}

/**
 * Responses API paid by the ChatGPT plan. Plan route rules (siwc preview limitations): store=false, stream=true,
 * no system items (instructions is fine), no max_output_tokens/temperature. [token] is called per request so a
 * refreshing supplier keeps long runs alive.
 */
class ChatGptClient(private val token: () -> String, private val base: String = ChatGptAuth.RESOURCE, private val clientHttp: OkHttpClient = http) : ProviderClient {
    private fun req(path: String) = Request.Builder().url("$base$path").header("Authorization", "Bearer ${token()}")

    /** No API key on this route: a rejected credential means the ChatGPT session is gone. */
    private fun <T> signedIn(block: () -> T): T = try {
        block()
    } catch (e: ProviderError) {
        if (e.kind == ErrorKind.INVALID_KEY) throw ProviderError(e.status, e.message ?: "", ErrorKind.SIGNED_OUT) else throw e
    }

    override fun listModels(): List<String> = signedIn { models() }

    override fun translate(
        model: String,
        system: String,
        text: String,
        effort: String?,
        sampling: SamplingConfig,
    ): Translation = signedIn { stream(model, system, text, effort) }

    fun transcribeImage(model: String, system: String, prompt: String, imageBase64Jpeg: String, effort: String? = null): Translation = signedIn {
        val body = responsesBody(model, system, effort) {
            addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    addJsonObject {
                        put("type", "input_text")
                        put("text", prompt)
                    }
                    addJsonObject {
                        put("type", "input_image")
                        put("image_url", "data:image/jpeg;base64,$imageBase64Jpeg")
                    }
                }
            }
        }
        streamResponses(body, model)
    }

    private fun models(): List<String> {
        val r = executeJson(clientHttp, req("/models").get().build(), allowBlank = false)
        // The plan route answers {"models":[{slug, visibility}]}; fall back to the public {"data":[{id}]} shape.
        r.arrayOrNull("models")?.let { models ->
            return models.mapNotNull { it.asJsonObjectOrNull() }
                .filter { it.stringOrNull("visibility") == "list" }
                .mapNotNull { it.stringOrNull("slug") }
        }
        val data = r.arrayOrNull("data")
            ?: throw ProviderError(200, "Resposta de modelos sem lista 'data'", ErrorKind.BAD_OUTPUT)
        return data.mapNotNull { it.asJsonObjectOrNull()?.stringOrNull("id") }.sorted()
    }

    private fun responsesBody(model: String, system: String, effort: String?, inputContent: JsonArrayBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("model", model)
        put("instructions", system)
        putJsonArray("input", inputContent)
        put("store", false)
        put("stream", true)
        if (effort != null) putJsonObject("reasoning") { put("effort", effort) }
    }

    private fun stream(model: String, system: String, text: String, effort: String?): Translation {
        val body = responsesBody(model, system, effort) {
            addJsonObject {
                put("role", "user")
                put("content", text)
            }
        }
        return streamResponses(body, model)
    }

    private fun streamResponses(body: JsonObject, model: String): Translation {
        val request = req("/responses").header("Accept", "text/event-stream").post(body.toString().toRequestBody(JSON_TYPE)).build()
        executeRaw(clientHttp, request).use { response ->
            val out = StringBuilder()
            val source = response.body?.source()
                ?: throw ProviderError(response.code, "Resposta de stream vazia", ErrorKind.BAD_OUTPUT)
            while (true) {
                val line = try {
                    source.readUtf8Line()
                } catch (e: java.io.IOException) {
                    throw ProviderError(null, "Conexão caiu no meio da resposta: ${e.message}")
                } ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty() || data == "[DONE]") continue
                val ev = parseJsonObject(data, status = response.code)
                when (ev.stringOrNull("type")) {
                    "response.output_text.delta" -> out.append(ev.stringOrNull("delta").orEmpty())
                    "response.completed" -> {
                        val r = ev.objectOrNull("response")
                        val usage = r?.objectOrNull("usage")
                        return Translation(
                            out.toString(),
                            r?.stringOrNull("model") ?: model,
                            usage?.longOrNull("input_tokens"),
                            usage?.longOrNull("output_tokens"),
                        )
                    }
                    "response.failed", "error" -> {
                        val err = ev.objectOrNull("response")?.get("error") ?: ev["error"] ?: ev
                        val code = err.asJsonObjectOrNull()?.stringOrNull("code")
                        throw ProviderError(statusFor(code), err.toString().take(500))
                    }
                    "response.incomplete" -> throw ProviderError(200, "Resposta incompleta: ${ev.objectOrNull("response")?.get("incomplete_details")}", ErrorKind.BAD_OUTPUT)
                }
            }
            throw ProviderError(null, "O stream terminou sem response.completed")
        }
    }

    /** Errors inside the stream carry a code but no HTTP status; use the status the docs give for each code. */
    private fun statusFor(code: String?) = when (code) {
        "subscription_sharing_usage_limit_exceeded" -> 429
        "subscription_sharing_user_not_eligible", "subscription_sharing_route_not_supported" -> 403
        "subscription_sharing_invalid_user" -> 401
        "subscription_sharing_unsupported_capability" -> 400
        "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" -> 503
        else -> 500
    }
}

private class OpenAiClient(private val key: String, private val base: String) : ProviderClient {
    private fun req(path: String) = Request.Builder().url("$base$path").header("Authorization", "Bearer $key")

    override fun listModels(): List<String> {
        val r = executeJson(http, req("/models").get().build(), allowBlank = false)
        val data = r.arrayOrNull("data")
            ?: throw ProviderError(200, "Resposta de modelos sem lista 'data'", ErrorKind.BAD_OUTPUT)
        return data.mapNotNull { it.asJsonObjectOrNull()?.stringOrNull("id") }.sorted()
    }

    override fun translate(
        model: String,
        system: String,
        text: String,
        effort: String?,
        sampling: SamplingConfig,
    ): Translation {
        val body = buildJsonObject {
            put("model", model)
            put("instructions", system)
            put("input", text)
            if (effort != null) putJsonObject("reasoning") { put("effort", effort) }
            sampling.temperature?.takeIf { it.isFinite() }?.let { put("temperature", it) }
            sampling.topP?.takeIf { it.isFinite() }?.let { put("top_p", it) }
        }
        val r = executeJson(http, req("/responses").post(body.toString().toRequestBody(JSON_TYPE)).build(), allowBlank = false)
        val messageContent = r.arrayOrNull("output").orEmpty()
            .mapNotNull { it.asJsonObjectOrNull() }
            .filter { it.stringOrNull("type") == "message" }
            .flatMap { it.arrayOrNull("content").orEmpty().mapNotNull { c -> c.asJsonObjectOrNull() } }
        val refusal = messageContent
            .firstOrNull { it.stringOrNull("type") == "refusal" }
            ?.let { it.stringOrNull("refusal") ?: it.stringOrNull("text") ?: "recusa do modelo" }
        if (refusal != null) {
            throw ProviderError(200, "Modelo recusou o trecho: $refusal", ErrorKind.REFUSED)
        }
        val out = messageContent
            .filter { it.stringOrNull("type") == "output_text" }
            .joinToString("") { it.stringOrNull("text").orEmpty() }
        if (out.isBlank()) {
            val status = r.stringOrNull("status")
            throw ProviderError(200, "Resposta sem texto gerado (${status ?: "sem conteúdo"})", ErrorKind.BAD_OUTPUT)
        }
        val usage = r.objectOrNull("usage")
        return Translation(
            out,
            r.stringOrNull("model") ?: model,
            usage?.longOrNull("input_tokens"),
            usage?.longOrNull("output_tokens"),
        )
    }
}

private class GeminiClient(private val key: String, private val base: String) : ProviderClient {
    private fun req(path: String) = Request.Builder().url("$base$path").header("x-goog-api-key", key)

    override fun listModels(): List<String> {
        val models = ArrayList<String>()
        var page: String? = null
        do {
            val r = executeJson(http, req("/models?pageSize=1000" + (page?.let { "&pageToken=$it" } ?: "")).get().build(), allowBlank = false)
            r.arrayOrNull("models").orEmpty()
                .mapNotNull { it.asJsonObjectOrNull() }
                .filter { m -> m.arrayOrNull("supportedGenerationMethods")?.any { it.asStringOrNull() == "generateContent" } == true }
                .mapNotNull { it.stringOrNull("name")?.removePrefix("models/")?.takeIf(String::isNotBlank) }
                .forEach { models += it }
            page = r.stringOrNull("nextPageToken")?.takeIf { it.isNotBlank() }
        } while (page != null)
        return models.sorted()
    }

    override fun translate(
        model: String,
        system: String,
        text: String,
        effort: String?,
        sampling: SamplingConfig,
    ): Translation {
        val temperature = sampling.temperature?.takeIf { it.isFinite() }
        val topP = sampling.topP?.takeIf { it.isFinite() }
        val body = buildJsonObject {
            putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", system) } } }
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { addJsonObject { put("text", text) } }
                }
            }
            if (effort != null || temperature != null || topP != null) {
                putJsonObject("generationConfig") {
                    if (effort != null) putJsonObject("thinkingConfig") { put("thinkingLevel", effort) }
                    temperature?.let { put("temperature", it) }
                    topP?.let { put("topP", it) }
                }
            }
        }
        val r = executeJson(http, req("/models/$model:generateContent").post(body.toString().toRequestBody(JSON_TYPE)).build(), allowBlank = false)
        val firstCandidate = r.arrayOrNull("candidates")?.firstOrNull().asJsonObjectOrNull()
        val parts = firstCandidate?.objectOrNull("content")?.arrayOrNull("parts").orEmpty()
        val out = parts.mapNotNull { it.asJsonObjectOrNull() }
            .filter { it.booleanOrNull("thought") != true }
            .joinToString("") { it.stringOrNull("text").orEmpty() }
        if (out.isEmpty()) {
            val reason = firstCandidate?.stringOrNull("finishReason")
                ?: r.objectOrNull("promptFeedback")?.stringOrNull("blockReason")
            throw ProviderError(200, "Resposta sem texto (${reason ?: "sem motivo"})", if (reason in setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "RECITATION", "OTHER")) ErrorKind.REFUSED else ErrorKind.BAD_OUTPUT)
        }
        val usage = r.objectOrNull("usageMetadata")
        fun count(name: String) = usage?.longOrNull(name)
        // Thinking tokens are billed as output but reported apart from the answer.
        val output = count("candidatesTokenCount")?.let { it + (count("thoughtsTokenCount") ?: 0) }
        return Translation(out, r.stringOrNull("modelVersion") ?: model, count("promptTokenCount"), output)
    }
}

class AnthropicClient(
    private val apiKey: String,
    baseUrl: String? = null,
    private val clientHttp: OkHttpClient = http,
) : ProviderClient {
    private val base = (baseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: Provider.ANTHROPIC.defaultBaseUrl)
        .trimEnd('/')
        .removeSuffix("/v1")
        .trimEnd('/')

    private fun req(url: okhttp3.HttpUrl) = Request.Builder()
        .url(url)
        .header("x-api-key", apiKey)
        .header("anthropic-version", ANTHROPIC_VERSION)

    private fun req(path: String) = Request.Builder()
        .url("$base$path")
        .header("x-api-key", apiKey)
        .header("anthropic-version", ANTHROPIC_VERSION)

    override fun listModels(): List<String> {
        val models = ArrayList<String>()
        val seenCursors = HashSet<String>()
        var afterId: String? = null
        while (true) {
            val url = "$base/v1/models".toHttpUrl().newBuilder().apply {
                if (afterId != null) addQueryParameter("after_id", afterId)
            }.build()
            val r = executeJson(clientHttp, req(url).get().build())
            val pageIds = r.arrayOrNull("data").orEmpty().mapNotNull { it.asJsonObjectOrNull()?.stringOrNull("id") }
            models += pageIds
            val hasMore = r.booleanOrNull("has_more") == true
            val lastId = r.stringOrNull("last_id")?.takeIf { it.isNotEmpty() }
                ?: pageIds.lastOrNull()
            if (!hasMore || lastId.isNullOrBlank() || !seenCursors.add(lastId)) break
            afterId = lastId
        }
        return models.sorted()
    }

    override fun translate(
        model: String,
        system: String,
        text: String,
        effort: String?,
        sampling: SamplingConfig,
    ): Translation {
        val effectiveSampling = resolveAnthropicSampling(effort, sampling)
        val body = buildJsonObject {
            put("model", model)
            put("max_tokens", 16000L)
            put("system", system)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    put("content", text)
                }
            }
            if (effort != null) {
                putJsonObject("output_config") {
                    put("effort", effort)
                }
            }
            effectiveSampling.temperature?.let { put("temperature", it) }
            effectiveSampling.topP?.let { put("top_p", it) }
        }
        val r = executeJson(clientHttp, req("/v1/messages").post(body.toString().toRequestBody(JSON_TYPE)).build(), allowBlank = false)
        if (r.stringOrNull("stop_reason") == "refusal") {
            throw ProviderError(200, "Modelo recusou o trecho (refusal)", ErrorKind.REFUSED)
        }
        val out = r.arrayOrNull("content").orEmpty()
            .mapNotNull { it.asJsonObjectOrNull() }
            .filter { it.stringOrNull("type") == "text" }
            .joinToString("") { it.stringOrNull("text").orEmpty() }
        val usage = r.objectOrNull("usage")
        return Translation(
            text = out,
            model = r.stringOrNull("model") ?: model,
            inputTokens = usage?.longOrNull("input_tokens"),
            outputTokens = usage?.longOrNull("output_tokens"),
        )
    }

    private companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"
    }
}

/**
 * Shared OpenAI Chat Completions-compatible client used by [OpenRouterClient] and [LocalLlmClient].
 * Omits the `Authorization` header when [apiKey] is blank so keyless local servers work without credentials.
 */
open class OpenAiCompatibleClient(
    private val apiKey: String,
    baseUrl: String? = null,
    defaultBaseUrl: String,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val clientHttp: OkHttpClient = http,
) : ProviderClient {
    private val base = (baseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: defaultBaseUrl).trimEnd('/')

    private val chatUrl: String
        get() = when {
            base.endsWith("/chat/completions") -> base
            base.endsWith("/v1") -> "$base/chat/completions"
            else -> "$base/v1/chat/completions"
        }

    private val modelsUrl: String
        get() = when {
            base.endsWith("/models") -> base
            base.endsWith("/v1") -> "$base/models"
            else -> "$base/v1/models"
        }

    private fun req(url: String): Request.Builder = Request.Builder()
        .url(url)
        .apply {
            val trimmedKey = apiKey.trim()
            if (trimmedKey.isNotEmpty()) {
                header("Authorization", "Bearer $trimmedKey")
            }
            extraHeaders.forEach { (name, value) -> header(name, value) }
        }

    fun fetchModels(): List<String> {
        val request = req(modelsUrl).get().build()
        val r = executeJson(clientHttp, request)
        val data = r.arrayOrNull("data") ?: return emptyList()
        return data.mapNotNull { it.asJsonObjectOrNull()?.stringOrNull("id") }.sorted()
    }

    override fun listModels(): List<String> = fetchModels()

    override fun translate(
        model: String,
        system: String,
        text: String,
        effort: String?,
        sampling: SamplingConfig,
    ): Translation {
        val body = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", system)
                }
                addJsonObject {
                    put("role", "user")
                    put("content", text)
                }
            }
            if (effort != null) {
                put("reasoning_effort", effort)
            }
            sampling.temperature?.takeIf { it.isFinite() }?.let { put("temperature", it) }
            sampling.topP?.takeIf { it.isFinite() }?.let { put("top_p", it) }
        }

        val request = req(chatUrl).post(body.toString().toRequestBody(JSON_TYPE)).build()
        val r = executeJson(clientHttp, request, allowBlank = false)

        val choices = r.arrayOrNull("choices")
        val firstChoice = choices?.firstOrNull().asJsonObjectOrNull()
        val message = firstChoice?.objectOrNull("message")

        val refusal = message?.stringOrNull("refusal")
        if (!refusal.isNullOrBlank()) {
            throw ProviderError(200, "Modelo recusou o trecho: $refusal", ErrorKind.REFUSED)
        }

        val finishReason = firstChoice?.stringOrNull("finish_reason")
        if (finishReason in setOf("content_filter", "safety")) {
            throw ProviderError(200, "Modelo recusou o trecho (filtro de conteúdo: $finishReason)", ErrorKind.REFUSED)
        }

        val out = message?.stringOrNull("content").orEmpty()
        if (out.isBlank()) {
            throw ProviderError(200, "Resposta sem texto gerado (finish_reason: ${finishReason ?: "nenhum"})", ErrorKind.BAD_OUTPUT)
        }

        val usage = r.objectOrNull("usage")
        val inTokens = usage?.longOrNull("prompt_tokens")
        val outTokens = usage?.longOrNull("completion_tokens")
        val returnedModel = r.stringOrNull("model") ?: model

        return Translation(
            text = out,
            model = returnedModel,
            inputTokens = inTokens,
            outputTokens = outTokens,
        )
    }
}

class OpenRouterClient(
    apiKey: String,
    baseUrl: String? = null,
    clientHttp: OkHttpClient = http,
) : OpenAiCompatibleClient(
    apiKey = apiKey,
    baseUrl = baseUrl,
    defaultBaseUrl = Provider.OPENROUTER.defaultBaseUrl,
    extraHeaders = OPENROUTER_HEADERS,
    clientHttp = clientHttp,
) {
    private companion object {
        val OPENROUTER_HEADERS = mapOf(
            "HTTP-Referer" to "https://github.com/playertwo1/bookconverter-android",
            "X-Title" to "BookConverter",
        )
    }
}

class LocalLlmClient(
    apiKey: String = "",
    baseUrl: String? = null,
    clientHttp: OkHttpClient = http,
) : OpenAiCompatibleClient(
    apiKey = apiKey,
    baseUrl = baseUrl,
    defaultBaseUrl = Provider.LOCAL.defaultBaseUrl,
    extraHeaders = emptyMap(),
    clientHttp = clientHttp,
)
