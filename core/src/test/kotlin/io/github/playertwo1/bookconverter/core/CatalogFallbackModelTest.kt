package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.fallbackModel
import io.github.playertwo1.bookconverter.core.provider.resolveModel
import io.github.playertwo1.bookconverter.core.provider.resolveSavedOrFallbackModel
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CatalogFallbackModelTest {

    @Test fun fallbackModelCoversEveryProviderExhaustively() {
        val expected = mapOf(
            Provider.OPENAI to "gpt-4o-mini",
            Provider.CHATGPT to "gpt-4o",
            Provider.ANTHROPIC to "claude-3-5-haiku-20241022",
            Provider.GEMINI to "gemini-1.5-flash",
            Provider.OPENROUTER to "deepseek/deepseek-chat",
            Provider.LOCAL to "llama3.2",
        )
        assertEquals(Provider.entries.toSet(), expected.keys)
        for (provider in Provider.entries) {
            val actual = fallbackModel(provider)
            assertEquals("Unexpected fallback for $provider", expected.getValue(provider), actual)
            assertTrue("Fallback for $provider must not be blank", actual.isNotBlank())
        }
    }

    @Test fun resolveModelReusesNonBlankSavedModelWithoutFetchingOrPersisting() {
        var fetched = false
        val persisted = mutableListOf<String>()

        val resolved = resolveModel(
            provider = Provider.OPENROUTER,
            savedModel = "anthropic/claude-3.5-sonnet",
            fetchAvailableModels = {
                fetched = true
                listOf("other/model")
            },
            onResolved = { persisted += it },
        )

        assertEquals("anthropic/claude-3.5-sonnet", resolved)
        assertFalse(fetched)
        assertTrue(persisted.isEmpty())
    }

    @Test fun resolveModelTreatsNullEmptyAndWhitespaceSavedModelAsMissing() {
        for (missing in listOf(null, "", "   ", "\t\n")) {
            var fetchCalls = 0
            val persisted = mutableListOf<String>()

            val resolved = resolveModel(
                provider = Provider.OPENAI,
                savedModel = missing,
                fetchAvailableModels = {
                    fetchCalls++
                    listOf("text-embedding-3-large", "gpt-5.1", "gpt-4o")
                },
                onResolved = { persisted += it },
            )

            assertEquals("gpt-5.1", resolved)
            assertEquals(1, fetchCalls)
            assertEquals(listOf("gpt-5.1"), persisted)
        }
    }

    @Test fun resolveModelFallsBackOnEmptyOrNonTextOnlyListAndPersists() {
        for (provider in Provider.entries) {
            val persistedEmpty = mutableListOf<String>()
            val fromEmpty = resolveModel(
                provider = provider,
                savedModel = null,
                fetchAvailableModels = { emptyList() },
                onResolved = { persistedEmpty += it },
            )
            assertEquals(fallbackModel(provider), fromEmpty)
            assertEquals(listOf(fallbackModel(provider)), persistedEmpty)

            val persistedNonText = mutableListOf<String>()
            val fromNonText = resolveModel(
                provider = provider,
                savedModel = "  ",
                fetchAvailableModels = { listOf("whisper-1", "dall-e-3", "text-embedding-3-small") },
                onResolved = { persistedNonText += it },
            )
            assertEquals(fallbackModel(provider), fromNonText)
            assertEquals(listOf(fallbackModel(provider)), persistedNonText)
        }
    }

    @Test fun resolveModelFallsBackOnFetchExceptionAndPersists() {
        val persisted = mutableListOf<String>()

        val resolved = resolveModel(
            provider = Provider.OPENROUTER,
            savedModel = null,
            fetchAvailableModels = { throw IllegalStateException("network timeout") },
            onResolved = { persisted += it },
        )

        assertEquals("deepseek/deepseek-chat", resolved)
        assertEquals(listOf("deepseek/deepseek-chat"), persisted)
    }

    @Test fun resolveModelRethrowsCancellationException() {
        var persisted = false
        try {
            resolveModel(
                provider = Provider.GEMINI,
                savedModel = null,
                fetchAvailableModels = { throw CancellationException("cancelled") },
                onResolved = { persisted = true },
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            assertFalse(persisted)
        }
    }

    @Test fun resolveSavedOrFallbackModelRespectsPrecedenceAndIgnoresBlankValues() {
        assertEquals(
            "job-model",
            resolveSavedOrFallbackModel(
                provider = Provider.OPENROUTER,
                preferredModel = "job-model",
                savedModel = "saved-model",
            ),
        )

        assertEquals(
            "saved-model",
            resolveSavedOrFallbackModel(
                provider = Provider.OPENROUTER,
                preferredModel = "   ",
                savedModel = "saved-model",
            ),
        )

        assertEquals(
            "deepseek/deepseek-chat",
            resolveSavedOrFallbackModel(
                provider = Provider.OPENROUTER,
                preferredModel = "",
                savedModel = " \t ",
            ),
        )

        for (provider in Provider.entries) {
            assertEquals(
                fallbackModel(provider),
                resolveSavedOrFallbackModel(provider = provider, preferredModel = null, savedModel = null),
            )
        }
    }
}
