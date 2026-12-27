package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.content.SharedPreferences
import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleCss
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.core.epub.ContentFilterEvaluator
import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.provider.ChatGptAuth
import io.github.playertwo1.bookconverter.core.provider.ChatGptClient
import io.github.playertwo1.bookconverter.core.provider.ChatGptTokens
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.providerClient
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import java.lang.ref.WeakReference
import java.util.UUID
import io.github.playertwo1.bookconverter.core.provider.resolveModel as resolveProviderModel
import io.github.playertwo1.bookconverter.core.translate.MAX_CHUNK_CHARS as CORE_DEFAULT_MAX_CHUNK_CHARS

data class ProviderTuning(
    val maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    val requestIntervalMs: Long = DEFAULT_REQUEST_INTERVAL_MS,
    val maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS,
) {
    fun clamped(): ProviderTuning = ProviderTuning(
        maxConcurrency = maxConcurrency.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY),
        requestIntervalMs = requestIntervalMs.coerceIn(MIN_REQUEST_INTERVAL_MS, MAX_REQUEST_INTERVAL_MS),
        maxChunkChars = maxChunkChars.coerceIn(MIN_CHUNK_CHARS, MAX_CHUNK_CHARS),
    )

    val isDefault: Boolean
        get() = maxConcurrency == DEFAULT_MAX_CONCURRENCY &&
            requestIntervalMs == DEFAULT_REQUEST_INTERVAL_MS &&
            maxChunkChars == DEFAULT_MAX_CHUNK_CHARS

    companion object {
        const val DEFAULT_MAX_CONCURRENCY = TranslationEngine.DEFAULT_MAX_CONCURRENCY
        const val MIN_CONCURRENCY = 1
        const val MAX_CONCURRENCY = 16

        const val DEFAULT_REQUEST_INTERVAL_MS = 0L
        const val MIN_REQUEST_INTERVAL_MS = 0L
        const val MAX_REQUEST_INTERVAL_MS = 60_000L

        const val DEFAULT_MAX_CHUNK_CHARS = CORE_DEFAULT_MAX_CHUNK_CHARS
        const val MIN_CHUNK_CHARS = 500
        const val MAX_CHUNK_CHARS = 20_000
    }
}

/**
 * Per-provider settings. API keys are AES-GCM encrypted with a non-exportable Android Keystore key and kept
 * in private SharedPreferences, never in Room and never logged. Everything else here is not secret.
 */
class ProviderSettings internal constructor(
    internal val prefs: SharedPreferences,
    private val cipher: KeystorePrefsCipher,
    private val refreshTokens: (ChatGptTokens) -> ChatGptTokens = { ChatGptAuth().refresh(it) },
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences("providers", Context.MODE_PRIVATE),
    )

    private constructor(prefs: SharedPreferences) : this(
        prefs = prefs,
        cipher = KeystorePrefsCipher(prefs, ALIAS),
    )

    /** "Usable": an API key, or for CHATGPT a signed-in session. */
    fun hasKey(p: Provider) = prefs.contains(if (p == Provider.CHATGPT) OAUTH else "key.$p")

    /** Null when unset, or when the Keystore key is gone (e.g. data restored on another device): the user re-enters it. */
    fun key(p: Provider): String? = cipher.decrypt("key.$p")

    fun setKey(p: Provider, key: String?) {
        val k = key?.trim().orEmpty()
        if (k.isEmpty()) {
            prefs.edit().remove("key.$p").remove("ok.$p").apply()
        } else {
            prefs.edit().putString("key.$p", cipher.encrypt(k)).remove("ok.$p").apply()
        }
    }

    /** Optional personal Hardcover GraphQL API token, AES-GCM encrypted in Android Keystore. */
    fun hasHardcoverToken(): Boolean = prefs.contains(HARDCOVER_TOKEN)

    fun hardcoverToken(): String? = cipher.decrypt(HARDCOVER_TOKEN)

    fun setHardcoverToken(token: String?) {
        val clean = token?.trim().orEmpty()
        if (clean.isEmpty()) {
            prefs.edit().remove(HARDCOVER_TOKEN).apply()
        } else {
            prefs.edit().putString(HARDCOVER_TOKEN, cipher.encrypt(clean)).apply()
        }
    }

    fun chatGptTokens(): ChatGptTokens? {
        val raw = prefs.getString(OAUTH, null)
        if (raw == null) {
            clearCachedOAuthIfMatches(prefs)
            return null
        }
        val cached = cachedOAuth
        if (cached != null && cached.matches(prefs, raw)) {
            return cached.tokens
        }
        val decrypted = cipher.decrypt(OAUTH)
        val parsed = decrypted?.let { runCatching { ChatGptTokens.fromJson(it) }.getOrNull() }
        if (parsed == null) {
            if (decrypted == null) clearCachedOAuthIfMatches(prefs)
            return null
        }
        cachedOAuth = CachedOAuthTokens(WeakReference(prefs), raw, parsed)
        return parsed
    }

    fun setChatGptTokens(t: ChatGptTokens?) {
        // commit(): a rotated refresh token must reach disk before the old one is forgotten.
        if (t == null) {
            clearCachedOAuthIfMatches(prefs)
            prefs.edit().remove(OAUTH).remove("ok.${Provider.CHATGPT}").commit()
        } else {
            val encrypted = cipher.encrypt(t.toJson())
            prefs.edit().putString(OAUTH, encrypted).commit()
            cachedOAuth = CachedOAuthTokens(WeakReference(prefs), encrypted, t)
        }
    }

    /** Stable opaque id of this install for ext_agent_host_id (no user data in it). */
    val hostId: String
        get() = prefs.getString("chatgpt.host", null) ?: ("urn:uuid:" + UUID.randomUUID()).also { prefs.edit().putString("chatgpt.host", it).apply() }

    /** Issued client_id kept after sign-out, so the next sign-in reauthorizes instead of registering again. */
    var chatGptClientId: String?
        get() = prefs.getString("chatgpt.client", null)
        set(v) = prefs.edit().putString("chatgpt.client", v).apply()

    /** Access token for the next request, refreshed (and persisted) when about to expire. */
    fun chatGptAccessToken(): String {
        val cached = chatGptTokens()
        if (cached != null && !cached.expiresSoon()) {
            return cached.accessToken
        }
        return synchronized(REFRESH_LOCK) {
            val t = chatGptTokens() ?: throw ProviderError(401, "Sem sessão do ChatGPT", ErrorKind.SIGNED_OUT)
            if (!t.expiresSoon()) return@synchronized t.accessToken
            try {
                refreshTokens(t).also(::setChatGptTokens).accessToken
            } catch (e: ProviderError) {
                if (e.kind == ErrorKind.SIGNED_OUT) setChatGptTokens(null) // terminal refresh error: sign in again
                throw e
            }
        }
    }

    /** Gateway base URL (e.g. Cloudflare AI Gateway); null = the provider's own endpoint. */
    fun baseUrl(p: Provider): String? = prefs.getString("base.$p", null)

    /** Returns false (and keeps the old value) when [url] is not https. */
    fun setBaseUrl(p: Provider, url: String?): Boolean {
        val u = url?.trim()?.trimEnd('/').orEmpty()
        if (u.isEmpty()) {
            prefs.edit().remove("base.$p").remove("ok.$p").apply()
            return true
        }
        if (!u.startsWith("https://") || u.length <= "https://".length) return false
        prefs.edit().putString("base.$p", u).remove("ok.$p").apply()
        return true
    }

    /** Model count from the last successful "verificar conexão"; null when never verified since the key/URL changed. */
    fun verifiedModels(p: Provider): Int? = prefs.getInt("ok.$p", -1).takeIf { it >= 0 }
    fun setVerified(p: Provider, models: Int) = prefs.edit().putInt("ok.$p", models).apply()

    fun consented(p: Provider) = prefs.getBoolean("consent.$p", false)
    fun setConsented(p: Provider) = prefs.edit().putBoolean("consent.$p", true).apply()

    /** Effort levels this model refused (AC06), so the screen shows them as unavailable instead of sending them again. */
    fun rejectedEfforts(p: Provider, model: String): Set<String> = prefs.getStringSet("noeffort.$p.$model", null).orEmpty()
    fun rejectEffort(p: Provider, model: String, effort: String) = prefs.edit().putStringSet("noeffort.$p.$model", rejectedEfforts(p, model) + effort).apply()

    var lastProvider: Provider?
        get() = prefs.getString("last.provider", null)?.let { runCatching { Provider.valueOf(it) }.getOrNull() }
        set(v) = prefs.edit().putString("last.provider", v?.name).apply()

    fun lastModel(p: Provider): String? = prefs.getString("last.model.$p", null)?.takeIf { it.isNotBlank() }
    fun setLastModel(p: Provider, model: String) = prefs.edit().putString("last.model.$p", model).apply()

    var useTranslationCacheByDefault: Boolean
        get() = prefs.getBoolean("translation.cache.default_enabled", true)
        set(value) = prefs.edit().putBoolean("translation.cache.default_enabled", value).apply()

    var useSlidingWindowContextByDefault: Boolean
        get() = prefs.getBoolean(
            "translation.sliding_window.default_enabled",
            io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_ENABLED,
        )
        set(value) = prefs.edit().putBoolean("translation.sliding_window.default_enabled", value).apply()

    var slidingWindowParagraphLimit: Int
        get() = io.github.playertwo1.bookconverter.core.translate.clampSlidingWindowParagraphs(
            prefs.getInt(
                "translation.sliding_window.paragraph_limit",
                io.github.playertwo1.bookconverter.core.translate.DEFAULT_SLIDING_WINDOW_PARAGRAPHS,
            ),
        )
        set(value) = prefs.edit().putInt(
            "translation.sliding_window.paragraph_limit",
            io.github.playertwo1.bookconverter.core.translate.clampSlidingWindowParagraphs(value),
        ).apply()

    var bilingualStyleConfig: BilingualStyleConfig
        get() = BilingualStylePreferencesCodec.read { key -> prefs.getString(key, null) }
        set(value) {
            val editor = prefs.edit()
            BilingualStylePreferencesCodec.write(
                config = value,
                putString = { key, v -> editor.putString(key, v) },
                remove = { key -> editor.remove(key) },
            )
            editor.apply()
        }

    fun resetBilingualStyleConfig() {
        bilingualStyleConfig = BilingualStyleConfig()
    }

    var contentFilterRules: ContentFilterRules
        get() = ContentFilterPreferencesCodec.read { key -> prefs.getString(key, null) }
        set(value) {
            val editor = prefs.edit()
            ContentFilterPreferencesCodec.write(
                rules = value,
                putString = { key, v -> editor.putString(key, v) },
                remove = { key -> editor.remove(key) },
            )
            editor.apply()
        }

    fun resetContentFilterRules() {
        contentFilterRules = ContentFilterRules.DEFAULT
    }

    fun resolveModel(provider: Provider, client: ProviderClient): String = resolveProviderModel(
        provider = provider,
        savedModel = lastModel(provider),
        fetchAvailableModels = { client.listModels() },
        onResolved = { setLastModel(provider, it) },
    )

    fun client(p: Provider): ProviderClient? = when (p) {
        Provider.CHATGPT -> chatGptTokens()?.let { ChatGptClient(::chatGptAccessToken) }
        Provider.OPENAI,
        Provider.ANTHROPIC,
        Provider.GEMINI,
        Provider.OPENROUTER,
        -> key(p)?.let { providerClient(p, it, baseUrl(p)) }
    }

    private class CachedOAuthTokens(
        private val prefsRef: WeakReference<SharedPreferences>,
        val rawCiphertext: String,
        val tokens: ChatGptTokens,
    ) {
        fun matches(prefs: SharedPreferences, raw: String): Boolean = prefsRef.get() === prefs && rawCiphertext == raw

        fun belongsTo(prefs: SharedPreferences): Boolean = prefsRef.get() === prefs
    }

    private companion object {
        const val ALIAS = "provider-api-keys"
        const val OAUTH = "oauth.CHATGPT"
        const val HARDCOVER_TOKEN = "token.HARDCOVER"

        /** One refresh at a time: the refresh token rotates, a parallel refresh would burn it. */
        val REFRESH_LOCK = Any()

        @Volatile
        var cachedOAuth: CachedOAuthTokens? = null

        fun clearCachedOAuthIfMatches(prefs: SharedPreferences) {
            if (cachedOAuth?.belongsTo(prefs) == true) {
                cachedOAuth = null
            }
        }
    }
}

/** Shown in the UI and in the consent dialog. */
val Provider.label get() = when (this) {
    Provider.OPENAI -> "OpenAI (chave de API)"
    Provider.CHATGPT -> "ChatGPT (seu plano)"
    Provider.ANTHROPIC -> "Anthropic / Claude"
    Provider.GEMINI -> "Google Gemini"
    Provider.OPENROUTER -> "OpenRouter / Genérico"
}

val Provider.shortLabel get() = when (this) {
    Provider.OPENAI -> "OpenAI"
    Provider.CHATGPT -> "ChatGPT"
    Provider.ANTHROPIC -> "Claude"
    Provider.GEMINI -> "Gemini"
    Provider.OPENROUTER -> "OpenRouter"
}

/** Default endpoint, shown as the hint of the base-URL field. */
val Provider.defaultBase get() = when (this) {
    Provider.OPENAI, Provider.CHATGPT -> "https://api.openai.com/v1"
    Provider.ANTHROPIC -> "https://api.anthropic.com"
    Provider.GEMINI -> "https://generativelanguage.googleapis.com/v1beta"
    Provider.OPENROUTER -> "https://openrouter.ai/api/v1"
}

val Provider.privacyUrl get() = when (this) {
    Provider.OPENAI, Provider.CHATGPT -> "https://openai.com/policies/row-privacy-policy/"
    Provider.ANTHROPIC -> "https://www.anthropic.com/legal/privacy"
    Provider.GEMINI -> "https://ai.google.dev/gemini-api/terms"
    Provider.OPENROUTER -> "https://openrouter.ai/privacy"
}

internal object BilingualStylePreferencesCodec {
    const val KEY_PLACEMENT = "bilingual.placement"
    const val KEY_PRESET = "bilingual.preset"
    const val KEY_ORIGINAL_COLOR = "bilingual.original_color"
    const val KEY_TRANSLATED_COLOR = "bilingual.translated_color"
    const val KEY_CUSTOM_CSS = "bilingual.custom_css"

    fun read(getString: (String) -> String?): BilingualStyleConfig {
        val placement = getString(KEY_PLACEMENT)
            ?.let { raw -> runCatching { BilingualPlacement.valueOf(raw) }.getOrNull() }
            ?: BilingualPlacement.BELOW
        val preset = getString(KEY_PRESET)
            ?.let { raw -> runCatching { BilingualStylePreset.valueOf(raw) }.getOrNull() }
            ?: BilingualStylePreset.CLASSIC_BORDER
        val originalColor = BilingualStyleCss.sanitizeHexColor(getString(KEY_ORIGINAL_COLOR))
        val translatedColor = BilingualStyleCss.sanitizeHexColor(getString(KEY_TRANSLATED_COLOR))
        val customCss = getString(KEY_CUSTOM_CSS).orEmpty()
        return BilingualStyleConfig(
            placement = placement,
            preset = preset,
            originalColorHex = originalColor,
            translatedColorHex = translatedColor,
            customCss = customCss,
        )
    }

    fun write(
        config: BilingualStyleConfig,
        putString: (String, String) -> Unit,
        remove: (String) -> Unit,
    ) {
        putString(KEY_PLACEMENT, config.placement.name)
        putString(KEY_PRESET, config.preset.name)
        val orig = BilingualStyleCss.sanitizeHexColor(config.originalColorHex)
        if (orig != null) putString(KEY_ORIGINAL_COLOR, orig) else remove(KEY_ORIGINAL_COLOR)
        val trans = BilingualStyleCss.sanitizeHexColor(config.translatedColorHex)
        if (trans != null) putString(KEY_TRANSLATED_COLOR, trans) else remove(KEY_TRANSLATED_COLOR)
        if (config.customCss.isNotBlank()) putString(KEY_CUSTOM_CSS, config.customCss) else remove(KEY_CUSTOM_CSS)
    }
}

internal object ContentFilterPreferencesCodec {
    const val KEY_EXCLUDE_CODE_BLOCKS = "content_filter.exclude_code_blocks"
    const val KEY_EXCLUDE_FOOTNOTES = "content_filter.exclude_footnotes"
    const val KEY_EXCLUDE_TABLES = "content_filter.exclude_tables"
    const val KEY_CUSTOM_EXCLUDED_TAGS = "content_filter.custom_excluded_tags"
    const val KEY_CUSTOM_IGNORE_SELECTORS = "content_filter.custom_ignore_selectors"
    const val KEY_CUSTOM_REGEX_PATTERNS = "content_filter.custom_regex_patterns"

    fun read(getString: (String) -> String?): ContentFilterRules {
        val excludeCodeBlocks = getString(KEY_EXCLUDE_CODE_BLOCKS)?.toBooleanStrictOrNull() ?: true
        val excludeFootnotes = getString(KEY_EXCLUDE_FOOTNOTES)?.toBooleanStrictOrNull() ?: false
        val excludeTables = getString(KEY_EXCLUDE_TABLES)?.toBooleanStrictOrNull() ?: false
        val tags = ContentFilterRules.parseTagList(getString(KEY_CUSTOM_EXCLUDED_TAGS).orEmpty())
            .filter { ContentFilterEvaluator.validateTag(it) == null }
        val selectors = ContentFilterRules.parseLineList(getString(KEY_CUSTOM_IGNORE_SELECTORS).orEmpty())
            .filter { ContentFilterEvaluator.validateSelector(it) == null }
        val regexes = ContentFilterRules.parseLineList(getString(KEY_CUSTOM_REGEX_PATTERNS).orEmpty())
            .filter { ContentFilterEvaluator.validateRegex(it) == null }
        return ContentFilterRules(
            excludeCodeBlocks = excludeCodeBlocks,
            excludeFootnotes = excludeFootnotes,
            excludeTables = excludeTables,
            customExcludedTags = tags,
            customIgnoreSelectors = selectors,
            customRegexPatterns = regexes,
        )
    }

    fun write(
        rules: ContentFilterRules,
        putString: (String, String) -> Unit,
        remove: (String) -> Unit,
    ) {
        val normalized = rules.normalized()
        val validTags = normalized.customExcludedTags.filter { ContentFilterEvaluator.validateTag(it) == null }
        val validSelectors = normalized.customIgnoreSelectors.filter { ContentFilterEvaluator.validateSelector(it) == null }
        val validRegexes = normalized.customRegexPatterns.filter { ContentFilterEvaluator.validateRegex(it) == null }
        putString(KEY_EXCLUDE_CODE_BLOCKS, normalized.excludeCodeBlocks.toString())
        putString(KEY_EXCLUDE_FOOTNOTES, normalized.excludeFootnotes.toString())
        putString(KEY_EXCLUDE_TABLES, normalized.excludeTables.toString())
        writeList(KEY_CUSTOM_EXCLUDED_TAGS, validTags, putString, remove)
        writeList(KEY_CUSTOM_IGNORE_SELECTORS, validSelectors, putString, remove)
        writeList(KEY_CUSTOM_REGEX_PATTERNS, validRegexes, putString, remove)
    }

    private fun writeList(
        key: String,
        values: List<String>,
        putString: (String, String) -> Unit,
        remove: (String) -> Unit,
    ) {
        if (values.isNotEmpty()) {
            putString(key, values.joinToString("\n"))
        } else {
            remove(key)
        }
    }
}

fun ProviderSettings.tuning(p: Provider): ProviderTuning = ProviderTuningPreferencesCodec.read(
    provider = p,
    getInt = { key, default -> prefs.getInt(key, default) },
    getLong = { key, default -> prefs.getLong(key, default) },
)

fun ProviderSettings.setTuning(p: Provider, tuning: ProviderTuning) {
    val editor = prefs.edit()
    ProviderTuningPreferencesCodec.write(
        provider = p,
        tuning = tuning,
        putInt = { key, value -> editor.putInt(key, value) },
        putLong = { key, value -> editor.putLong(key, value) },
    )
    editor.apply()
}

fun ProviderSettings.resetTuning(p: Provider) {
    val editor = prefs.edit()
    ProviderTuningPreferencesCodec.reset(
        provider = p,
        remove = { key -> editor.remove(key) },
    )
    editor.apply()
}

fun ProviderSettings.maxConcurrency(p: Provider): Int = tuning(p).maxConcurrency

fun ProviderSettings.requestIntervalMs(p: Provider): Long = tuning(p).requestIntervalMs

fun ProviderSettings.maxChunkChars(p: Provider): Int = tuning(p).maxChunkChars

internal object ProviderTuningPreferencesCodec {
    fun concurrencyKey(provider: Provider): String = "tuning.concurrency.$provider"
    fun intervalMsKey(provider: Provider): String = "tuning.interval_ms.$provider"
    fun chunkCharsKey(provider: Provider): String = "tuning.chunk_chars.$provider"

    fun read(
        provider: Provider,
        getInt: (String, Int) -> Int,
        getLong: (String, Long) -> Long,
    ): ProviderTuning = ProviderTuning(
        maxConcurrency = getInt(concurrencyKey(provider), ProviderTuning.DEFAULT_MAX_CONCURRENCY),
        requestIntervalMs = getLong(intervalMsKey(provider), ProviderTuning.DEFAULT_REQUEST_INTERVAL_MS),
        maxChunkChars = getInt(chunkCharsKey(provider), ProviderTuning.DEFAULT_MAX_CHUNK_CHARS),
    ).clamped()

    fun write(
        provider: Provider,
        tuning: ProviderTuning,
        putInt: (String, Int) -> Unit,
        putLong: (String, Long) -> Unit,
    ) {
        val clamped = tuning.clamped()
        putInt(concurrencyKey(provider), clamped.maxConcurrency)
        putLong(intervalMsKey(provider), clamped.requestIntervalMs)
        putInt(chunkCharsKey(provider), clamped.maxChunkChars)
    }

    fun reset(
        provider: Provider,
        remove: (String) -> Unit,
    ) {
        remove(concurrencyKey(provider))
        remove(intervalMsKey(provider))
        remove(chunkCharsKey(provider))
    }
}
