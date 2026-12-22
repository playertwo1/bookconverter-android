package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.fallbackModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewRetranslationTargetTest {

    @Test
    fun keepsJobModelWhenOriginalProviderHasKey() {
        val target = resolveRetranslationTarget(
            jobProviderName = Provider.OPENAI.name,
            jobModelId = "gpt-4o",
            hasKey = { it == Provider.OPENAI || it == Provider.ANTHROPIC },
            lastProvider = Provider.ANTHROPIC,
            lastModel = { provider ->
                when (provider) {
                    Provider.OPENAI -> "gpt-4o-mini"
                    Provider.ANTHROPIC -> "claude-3-5-sonnet-20241022"
                    else -> null
                }
            },
        )

        assertEquals(RetranslationTarget(Provider.OPENAI, "gpt-4o"), target)
    }

    @Test
    fun discardsJobModelAndUsesSavedModelOnProviderFallback() {
        val target = resolveRetranslationTarget(
            jobProviderName = Provider.OPENAI.name,
            jobModelId = "gpt-4o",
            hasKey = { it == Provider.ANTHROPIC },
            lastProvider = Provider.ANTHROPIC,
            lastModel = { provider ->
                if (provider == Provider.ANTHROPIC) "claude-3-5-sonnet-20241022" else null
            },
        )

        assertEquals(RetranslationTarget(Provider.ANTHROPIC, "claude-3-5-sonnet-20241022"), target)
    }

    @Test
    fun discardsJobModelAndUsesFallbackModelWhenFallbackProviderHasNoSavedModel() {
        val target = resolveRetranslationTarget(
            jobProviderName = Provider.OPENAI.name,
            jobModelId = "gpt-4o",
            hasKey = { it == Provider.GEMINI },
            lastProvider = Provider.OPENAI,
            lastModel = { null },
        )

        assertEquals(RetranslationTarget(Provider.GEMINI, fallbackModel(Provider.GEMINI)), target)
    }

    @Test
    fun unparseableJobProviderDoesNotReuseJobModel() {
        val targetWithSaved = resolveRetranslationTarget(
            jobProviderName = "LEGACY_REMOVED_PROVIDER",
            jobModelId = "legacy-model-1",
            hasKey = { it == Provider.ANTHROPIC },
            lastProvider = Provider.ANTHROPIC,
            lastModel = { "claude-3-5-sonnet-20241022" },
        )
        assertEquals(RetranslationTarget(Provider.ANTHROPIC, "claude-3-5-sonnet-20241022"), targetWithSaved)

        val targetWithoutSaved = resolveRetranslationTarget(
            jobProviderName = "LEGACY_REMOVED_PROVIDER",
            jobModelId = "legacy-model-1",
            hasKey = { it == Provider.OPENAI },
            lastProvider = null,
            lastModel = { "   " },
        )
        assertEquals(RetranslationTarget(Provider.OPENAI, fallbackModel(Provider.OPENAI)), targetWithoutSaved)
    }

    @Test
    fun returnsNullWhenNoProviderHasKey() {
        val target = resolveRetranslationTarget(
            jobProviderName = Provider.OPENAI.name,
            jobModelId = "gpt-4o",
            hasKey = { false },
            lastProvider = Provider.OPENAI,
            lastModel = { "gpt-4o-mini" },
        )

        assertNull(target)
    }
}
