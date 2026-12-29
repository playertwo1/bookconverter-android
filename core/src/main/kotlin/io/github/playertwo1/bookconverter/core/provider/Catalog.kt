package io.github.playertwo1.bookconverter.core.provider

import kotlinx.coroutines.CancellationException

/** Effort values sent as-is to every API, fast → thorough. A model may still refuse one: preview() then drops it (AC06). */
val EFFORT_LEVELS = listOf("low", "medium", "high")

// The model lists from the APIs are the authority; this only hides families that cannot translate text.
private val NOT_FOR_TEXT = Regex(
    """embed|tts|whisper|transcri|dall-e|gpt-image|imagen|image-generation|diffusion|flux|midjourney|veo|sora|audio|realtime|moderation|search|aqa|computer-use|robotics|-live""",
    RegexOption.IGNORE_CASE,
)

fun translationModels(ids: List<String>): List<String> = ids.filterNot { NOT_FOR_TEXT.containsMatchIn(it) }

fun fetchModels(client: ProviderClient): List<String> = translationModels(client.listModels())

fun fetchModels(provider: Provider, apiKey: String, baseUrl: String? = null): List<String> = fetchModels(providerClient(provider, apiKey, baseUrl))

/** Default fallback model per provider when no saved or fetched model is available. */
fun fallbackModel(provider: Provider): String = when (provider) {
    Provider.OPENAI -> "gpt-4o-mini"
    Provider.CHATGPT -> "gpt-4o"
    Provider.ANTHROPIC -> "claude-3-5-haiku-20241022"
    Provider.GEMINI -> "gemini-1.5-flash"
    Provider.OPENROUTER -> "deepseek/deepseek-chat"
    Provider.LOCAL -> "llama3.2"
}

/**
 * Resolves a model for [provider] without issuing any network calls: prefers [preferredModel] if non-blank,
 * then [savedModel] if non-blank, and finally [fallbackModel].
 */
fun resolveSavedOrFallbackModel(
    provider: Provider,
    preferredModel: String? = null,
    savedModel: String? = null,
): String = preferredModel?.takeIf { it.isNotBlank() }
    ?: savedModel?.takeIf { it.isNotBlank() }
    ?: fallbackModel(provider)

/**
 * Resolves a translation model for [provider]: reuses [savedModel] when non-blank; otherwise fetches available
 * models via [fetchAvailableModels], filters them with [translationModels], falls back to [fallbackModel] on
 * empty list or failure, and persists the resolved model via [onResolved].
 */
fun resolveModel(
    provider: Provider,
    savedModel: String?,
    fetchAvailableModels: () -> List<String>,
    onResolved: (String) -> Unit = {},
): String {
    savedModel?.takeIf { it.isNotBlank() }?.let { return it }
    val availableModels = try {
        translationModels(fetchAvailableModels())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
    val resolved = availableModels.firstOrNull { it.isNotBlank() } ?: fallbackModel(provider)
    onResolved(resolved)
    return resolved
}
