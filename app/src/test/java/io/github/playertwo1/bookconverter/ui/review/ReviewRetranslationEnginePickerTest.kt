package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.LoadedTranslationJobContext
import io.github.playertwo1.bookconverter.data.TranslationCacheContext
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.ui.translate.Models
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewRetranslationEnginePickerTest {

    private fun sampleJob(
        provider: Provider = Provider.OPENAI,
        model: String = "gpt-4o",
        effort: String? = "medium",
    ) = TranslationJob(
        id = 7L,
        bookId = 1L,
        status = JobStatus.COMPLETED,
        provider = provider.name,
        modelId = model,
        effort = effort,
        blockTotal = 2,
        blockDone = 2,
        createdAt = 100L,
        updatedAt = 200L,
    )

    @Test
    fun resolveRetranslationTargetAppliesProviderModelAndEffortOverrides() {
        val target = resolveRetranslationTarget(
            jobProviderName = Provider.OPENAI.name,
            jobModelId = "gpt-4o",
            hasKey = { it == Provider.OPENAI || it == Provider.ANTHROPIC },
            lastProvider = Provider.OPENAI,
            lastModel = { if (it == Provider.ANTHROPIC) "claude-3-5-sonnet" else "gpt-4o-mini" },
            jobEffort = "medium",
            overrideProvider = Provider.ANTHROPIC,
            overrideModel = "claude-3-7-sonnet",
            overrideEffort = "high",
            hasOverrideEffort = true,
        )

        assertEquals(
            RetranslationTarget(
                provider = Provider.ANTHROPIC,
                model = "claude-3-7-sonnet",
                effort = "high",
            ),
            target,
        )
    }

    @Test
    fun resolveRetranslationTargetRespectsExplicitNullEffortOverride() {
        val target = resolveRetranslationTarget(
            jobProviderName = Provider.OPENAI.name,
            jobModelId = "gpt-4o",
            hasKey = { it == Provider.OPENAI },
            lastProvider = Provider.OPENAI,
            lastModel = { "gpt-4o" },
            jobEffort = "high",
            overrideProvider = null,
            overrideModel = null,
            overrideEffort = null,
            hasOverrideEffort = true,
        )

        assertEquals(
            RetranslationTarget(
                provider = Provider.OPENAI,
                model = "gpt-4o",
                effort = null,
            ),
            target,
        )
    }

    @Test
    fun resolveRetranslationTargetFallsBackToJobProviderWhenOverrideLosesKey() {
        val target = resolveRetranslationTarget(
            jobProviderName = Provider.OPENAI.name,
            jobModelId = "gpt-4o",
            hasKey = { it == Provider.OPENAI },
            lastProvider = Provider.OPENAI,
            lastModel = { "gpt-4o-mini" },
            jobEffort = "low",
            overrideProvider = Provider.ANTHROPIC,
            overrideModel = "claude-3-7-sonnet",
            overrideEffort = "high",
            hasOverrideEffort = true,
        )

        assertEquals(
            RetranslationTarget(
                provider = Provider.OPENAI,
                model = "gpt-4o",
                effort = "high",
            ),
            target,
        )
    }

    @Test
    fun resolveReviewRetranslationEngineStateTracksOverrideAndReset() {
        val job = sampleJob(provider = Provider.OPENAI, model = "gpt-4o", effort = "medium")
        val hasKey: (Provider) -> Boolean = { it == Provider.OPENAI || it == Provider.GEMINI }

        val defaultState = resolveReviewRetranslationEngineState(
            job = job,
            overrideState = RetranslationEngineOverrideState(
                availableProviders = listOf(Provider.OPENAI, Provider.GEMINI),
                modelsProvider = Provider.OPENAI,
                models = Models.Ready(listOf("gpt-4o", "gpt-4o-mini")),
            ),
            hasKey = hasKey,
            lastProvider = Provider.OPENAI,
            lastModel = { "gpt-4o" },
            rejectedEffortsFor = { _, _ -> emptySet() },
        )
        assertFalse(defaultState.isOverridden)
        assertEquals(Provider.OPENAI, defaultState.activeProvider)
        assertEquals("gpt-4o", defaultState.activeModel)
        assertEquals("medium", defaultState.activeEffort)
        assertEquals("OpenAI · gpt-4o · Médio", defaultState.compactLabel())

        val overriddenState = resolveReviewRetranslationEngineState(
            job = job,
            overrideState = RetranslationEngineOverrideState(
                availableProviders = listOf(Provider.OPENAI, Provider.GEMINI),
                overrideProvider = Provider.GEMINI,
                overrideModel = "gemini-2.5-pro",
                overrideEffort = "high",
                hasOverrideEffort = true,
                modelsProvider = Provider.GEMINI,
                models = Models.Ready(listOf("gemini-2.5-pro", "gemini-2.5-flash")),
            ),
            hasKey = hasKey,
            lastProvider = Provider.OPENAI,
            lastModel = { "gemini-2.5-flash" },
            rejectedEffortsFor = { _, _ -> setOf("low") },
        )
        assertTrue(overriddenState.isOverridden)
        assertEquals(Provider.GEMINI, overriddenState.activeProvider)
        assertEquals("gemini-2.5-pro", overriddenState.activeModel)
        assertEquals("high", overriddenState.activeEffort)
        assertEquals(setOf("low"), overriddenState.rejectedEfforts)
        assertEquals("Gemini · gemini-2.5-pro · Alto", overriddenState.compactLabel())
    }

    @Test
    fun executeSingleBlockRetranslationUsesOverrideEffortAndFallsBackOnEffortRejected() = runBlocking {
        val job = sampleJob(provider = Provider.OPENAI, model = "gpt-4o", effort = "low")
        val chunk = TranslationChunk(
            id = 50L,
            jobId = job.id,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 0,
            blockCount = 1,
            sourceText = "⟦1⟧\nHello world.",
            translatedText = "⟦1⟧\nOlá mundo.",
            status = ChunkStatus.COMPLETED,
            updatedAt = 100L,
        )
        val capturedEfforts = mutableListOf<String?>()
        val rejectedRecords = mutableListOf<Triple<Provider, String, String>>()
        val client = object : ProviderClient {
            override fun listModels(): List<String> = listOf("claude-3-7-sonnet")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                capturedEfforts += effort
                if (effort != null) {
                    throw ProviderError(400, "Effort not supported", ErrorKind.EFFORT_REJECTED)
                }
                return Translation("⟦1⟧\nOlá, mundo!", model, 12, 12)
            }
        }
        val jobContext = LoadedTranslationJobContext(
            job = job,
            book = null,
            series = null,
            bookContext = null,
            glossary = emptyList(),
            characters = emptyList(),
            examplePairs = emptyList(),
        )
        val resolved = ResolvedRetranslationContext(
            jobContext = jobContext,
            target = RetranslationTarget(
                provider = Provider.ANTHROPIC,
                model = "claude-3-7-sonnet",
                effort = "high",
            ),
            client = client,
            promptAssembler = jobContext.createPromptAssembler(),
            hasExplicitEffort = true,
        )

        var savedCacheContext: TranslationCacheContext? = null
        val ok = executeSingleBlockRetranslation(
            chunkId = chunk.id,
            blockInChunkIndex = 0,
            ctx = resolved,
            loadChunk = { chunk },
            rejectedEffortsFor = { _, _ -> emptySet() },
            onRejectEffort = { p, m, e -> rejectedRecords += Triple(p, m, e) },
            saveEditedChunk = { _, _, _, _, _, cacheContext ->
                savedCacheContext = cacheContext
            },
        )

        assertTrue(ok)
        assertEquals(listOf("high", null), capturedEfforts)
        assertTrue(rejectedRecords.contains(Triple(Provider.ANTHROPIC, "claude-3-7-sonnet", "high")))
        assertNotNull(savedCacheContext)
        assertEquals(Provider.ANTHROPIC.name, savedCacheContext!!.provider)
        assertEquals("claude-3-7-sonnet", savedCacheContext!!.modelId)
    }

    @Test
    fun executeSingleBlockRetranslationSendsNullEffortWhenExplicitlySetToDefault() = runBlocking {
        val job = sampleJob(provider = Provider.OPENAI, model = "gpt-4o", effort = "high")
        val chunk = TranslationChunk(
            id = 51L,
            jobId = job.id,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 0,
            blockCount = 1,
            sourceText = "⟦1⟧\nHello world.",
            translatedText = "⟦1⟧\nOlá mundo.",
            status = ChunkStatus.COMPLETED,
            updatedAt = 100L,
        )
        val capturedEfforts = mutableListOf<String?>()
        val client = object : ProviderClient {
            override fun listModels(): List<String> = emptyList()
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                capturedEfforts += effort
                return Translation("⟦1⟧\nOlá!", model, 8, 8)
            }
        }
        val jobContext = LoadedTranslationJobContext(
            job = job,
            book = null,
            series = null,
            bookContext = null,
            glossary = emptyList(),
            characters = emptyList(),
            examplePairs = emptyList(),
        )
        val resolved = ResolvedRetranslationContext(
            jobContext = jobContext,
            target = RetranslationTarget(
                provider = Provider.OPENAI,
                model = "gpt-4o",
                effort = null,
            ),
            client = client,
            promptAssembler = jobContext.createPromptAssembler(),
            hasExplicitEffort = true,
        )

        val ok = executeSingleBlockRetranslation(
            chunkId = chunk.id,
            blockInChunkIndex = 0,
            ctx = resolved,
            loadChunk = { chunk },
            rejectedEffortsFor = { _, _ -> emptySet() },
            onRejectEffort = { _, _, _ -> },
            saveEditedChunk = { _, _, _, _, _, _ -> },
        )

        assertTrue(ok)
        assertEquals(listOf<String?>(null), capturedEfforts)
    }

    @Test
    fun provenanceTrackerPreventsMixedModelCacheWritesUntilChunkIsUniform() {
        val job = sampleJob(provider = Provider.OPENAI, model = "gpt-4o", effort = "medium")
        val jobContext = LoadedTranslationJobContext(
            job = job,
            book = null,
            series = null,
            bookContext = null,
            glossary = emptyList(),
            characters = emptyList(),
            examplePairs = emptyList(),
        )
        val tracker = ChunkRetranslationProvenanceTracker()
        val overrideTarget = RetranslationTarget(Provider.ANTHROPIC, "claude-3-7-sonnet", "high")

        // First block of a 2-block chunk retranslated with override -> mixed provenance -> null cache context
        val firstCache = tracker.recordAndResolveCacheContext(
            jobContext = jobContext,
            chunkId = 99L,
            blockCount = 2,
            blockInChunkIndex = 0,
            target = overrideTarget,
        )
        assertNull(firstCache)

        // Second block retranslated with same provider/model (even different effort) -> uniform -> caches under override
        val secondCache = tracker.recordAndResolveCacheContext(
            jobContext = jobContext,
            chunkId = 99L,
            blockCount = 2,
            blockInChunkIndex = 1,
            target = overrideTarget.copy(effort = "low"),
        )
        assertNotNull(secondCache)
        assertEquals(Provider.ANTHROPIC.name, secondCache!!.provider)
        assertEquals("claude-3-7-sonnet", secondCache.modelId)
    }
}
