package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.OpenRouterClient
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.provider.fetchModels
import io.github.playertwo1.bookconverter.core.provider.providerClient
import io.github.playertwo1.bookconverter.core.translate.Effort
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.JobOutcome
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.JobStatus
import io.github.playertwo1.bookconverter.core.translate.SeriesRag
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

class D5OpenRouterAndRagTest {

    private val server = MockWebServer().apply { start() }
    private val base = server.url("/").toString().removeSuffix("/")
    private val testHttp = OkHttpClient.Builder()
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun reply(status: Int, body: String) {
        server.enqueue(
            MockResponse()
                .setResponseCode(status)
                .setHeader("Content-Type", "application/json")
                .setBody(body),
        )
    }

    private fun kindOf(block: () -> Unit): ErrorKind = try {
        block()
        fail("Esperava ProviderError")
        error("unreachable")
    } catch (e: ProviderError) {
        e.kind
    }

    @Test
    fun openRouterTranslateSuccessWithCompletionsPath() {
        reply(
            200,
            """
      {
        "id": "gen-123",
        "model": "deepseek/deepseek-chat",
        "choices": [
          {
            "message": {
              "role": "assistant",
              "content": "⟦1⟧\nO mago ergueu sua varinha."
            },
            "finish_reason": "stop"
          }
        ],
        "usage": {
          "prompt_tokens": 150,
          "completion_tokens": 35,
          "total_tokens": 185
        }
      }
            """.trimIndent(),
        )

        val client = OpenRouterClient(apiKey = "sk-or-test", baseUrl = base, clientHttp = testHttp)
        val translation = client.translate(
            model = "deepseek/deepseek-chat",
            system = "Você é um tradutor literário.",
            text = "⟦1⟧\nThe wizard raised his wand.",
            effort = "high",
        )

        assertEquals("⟦1⟧\nO mago ergueu sua varinha.", translation.text)
        assertEquals("deepseek/deepseek-chat", translation.model)
        assertEquals(150L, translation.inputTokens)
        assertEquals(35L, translation.outputTokens)

        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("POST", request.method)
        assertEquals("Bearer sk-or-test", request.getHeader("Authorization"))
        assertEquals("https://github.com/playertwo1/bookconverter-android", request.getHeader("HTTP-Referer"))

        val requestBody = request.body.readUtf8()
        assertTrue(requestBody.contains(""""model":"deepseek/deepseek-chat""""))
        assertTrue(requestBody.contains(""""reasoning_effort":"high""""))
        assertTrue(requestBody.contains(""""role":"system""""))
        assertTrue(requestBody.contains(""""role":"user""""))
    }

    @Test
    fun openRouterFetchModelsDynamically() {
        reply(
            200,
            """
      {
        "data": [
          {"id": "deepseek/deepseek-chat"},
          {"id": "meta-llama/llama-3.3-70b-instruct"},
          {"id": "openai/whisper-large-v3"},
          {"id": "google/gemini-2.0-flash-001"}
        ]
      }
            """.trimIndent(),
        )

        val client = OpenRouterClient(apiKey = "sk-test", baseUrl = base, clientHttp = testHttp)
        val models = client.fetchModels()

        assertEquals(listOf("deepseek/deepseek-chat", "google/gemini-2.0-flash-001", "meta-llama/llama-3.3-70b-instruct", "openai/whisper-large-v3"), models)

        val request = server.takeRequest()
        assertEquals("/v1/models", request.path)
        assertEquals("GET", request.method)
    }

    @Test
    fun catalogFetchModelsConnectsOpenRouterAndFiltersNonText() {
        reply(
            200,
            """
      {
        "data": [
          {"id": "qwen/qwen-2.5-72b-instruct"},
          {"id": "openai/whisper-large"},
          {"id": "stability/stable-diffusion-xl"},
          {"id": "anthropic/claude-3.5-sonnet"}
        ]
      }
            """.trimIndent(),
        )

        val filtered = fetchModels(Provider.OPENROUTER, apiKey = "test-key", baseUrl = base)
        assertEquals(listOf("anthropic/claude-3.5-sonnet", "qwen/qwen-2.5-72b-instruct"), filtered)
    }

    @Test
    fun openRouterCustomBaseUrlWithV1Suffix() {
        reply(
            200,
            """
      {
        "choices": [
          {"message": {"content": "⟦1⟧\nTexto traduzido"}}
        ],
        "usage": {"prompt_tokens": 10, "completion_tokens": 5}
      }
            """.trimIndent(),
        )

        // When base URL already includes "/v1", client appends "/chat/completions" without duplicating "/v1"
        val customV1Base = "$base/v1"
        val client = OpenRouterClient(apiKey = "key-v1", baseUrl = customV1Base, clientHttp = testHttp)
        val translation = client.translate("m", "s", "⟦1⟧\nt", null)

        assertEquals("⟦1⟧\nTexto traduzido", translation.text)
        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
    }

    @Test
    fun openRouterErrorClassification401And429And500() {
        val client = OpenRouterClient(apiKey = "bad-key", baseUrl = base, clientHttp = testHttp)

        // 401 Unauthorized -> INVALID_KEY
        reply(401, """{"error": {"message": "Invalid API key provided", "code": 401}}""")
        assertEquals(ErrorKind.INVALID_KEY, kindOf { client.translate("m", "s", "t", null) })

        // 429 Rate limit / Insufficient credits -> RATE_LIMIT
        reply(429, """{"error": {"message": "Credits exceeded or rate limited", "code": 429}}""")
        assertEquals(ErrorKind.RATE_LIMIT, kindOf { client.translate("m", "s", "t", null) })

        // 502 Bad Gateway -> SERVER
        reply(502, """{"error": {"message": "Provider upstream gateway error", "code": 502}}""")
        assertEquals(ErrorKind.SERVER, kindOf { client.translate("m", "s", "t", null) })
    }

    @Test
    fun openRouterRefusalOrEmptyOutputHandled() {
        val client = OpenRouterClient(apiKey = "key", baseUrl = base, clientHttp = testHttp)

        // Content filter refusal
        reply(
            200,
            """
      {
        "choices": [
          {
            "message": {"role": "assistant", "content": ""},
            "finish_reason": "content_filter"
          }
        ]
      }
            """.trimIndent(),
        )
        assertEquals(ErrorKind.REFUSED, kindOf { client.translate("m", "s", "t", null) })

        // Empty message content
        reply(
            200,
            """
      {
        "choices": [
          {
            "message": {"role": "assistant", "content": "   "},
            "finish_reason": "stop"
          }
        ]
      }
            """.trimIndent(),
        )
        assertEquals(ErrorKind.BAD_OUTPUT, kindOf { client.translate("m", "s", "t", null) })

        // Explicit non-blank refusal string still throws REFUSED
        reply(
            200,
            """
      {
        "choices": [
          {
            "message": {
              "role": "assistant",
              "content": null,
              "refusal": "I cannot assist with this request."
            },
            "finish_reason": "stop"
          }
        ]
      }
            """.trimIndent(),
        )
        assertEquals(ErrorKind.REFUSED, kindOf { client.translate("m", "s", "t", null) })
    }

    @Test
    fun openRouterTranslateHandlesExplicitJsonNullFieldsWithoutFalseRefusal() {
        reply(
            200,
            """
      {
        "id": "gen-null-1",
        "model": null,
        "choices": [
          {
            "message": {
              "role": "assistant",
              "content": "⟦1⟧\nTradução válida com campos nulos.",
              "refusal": null
            },
            "finish_reason": null
          }
        ],
        "usage": null
      }
            """.trimIndent(),
        )

        val client = OpenRouterClient(apiKey = "sk-or-test", baseUrl = base, clientHttp = testHttp)
        val translation = client.translate(
            model = "deepseek/deepseek-chat",
            system = "Você é um tradutor literário.",
            text = "⟦1⟧\nValid translation with null fields.",
            effort = null,
        )

        assertEquals("⟦1⟧\nTradução válida com campos nulos.", translation.text)
        assertEquals("deepseek/deepseek-chat", translation.model)
        assertEquals(null, translation.inputTokens)
        assertEquals(null, translation.outputTokens)
    }

    @Test
    fun openRouterHandlesJsonNullFieldsSafely() {
        val client = OpenRouterClient(apiKey = "key", baseUrl = base, clientHttp = testHttp)

        // refusal: null, finish_reason: null, model: null with valid content should succeed
        reply(
            200,
            """
      {
        "model": null,
        "choices": [
          {
            "message": {
              "role": "assistant",
              "content": "⟦1⟧\nTexto traduzido com refusal null.",
              "refusal": null
            },
            "finish_reason": null
          }
        ],
        "usage": {
          "prompt_tokens": null,
          "completion_tokens": null
        }
      }
            """.trimIndent(),
        )
        val translation = client.translate("fallback-model", "s", "t", null)
        assertEquals("⟦1⟧\nTexto traduzido com refusal null.", translation.text)
        assertEquals("fallback-model", translation.model)
        assertEquals(null, translation.inputTokens)
        assertEquals(null, translation.outputTokens)

        // content: null with refusal: null must fail with BAD_OUTPUT instead of returning "null"
        reply(
            200,
            """
      {
        "model": "deepseek/deepseek-chat",
        "choices": [
          {
            "message": {
              "role": "assistant",
              "content": null,
              "refusal": null
            },
            "finish_reason": null
          }
        ]
      }
            """.trimIndent(),
        )
        assertEquals(ErrorKind.BAD_OUTPUT, kindOf { client.translate("m", "s", "t", null) })

        // fetchModels ignores null ids and non-object entries, and handles null data
        reply(
            200,
            """
      {
        "data": [
          {"id": "deepseek/deepseek-chat"},
          {"id": null},
          "unexpected-string",
          {"id": ["not-primitive"]},
          {"id": "anthropic/claude-3.5-sonnet"}
        ]
      }
            """.trimIndent(),
        )
        assertEquals(listOf("anthropic/claude-3.5-sonnet", "deepseek/deepseek-chat"), client.fetchModels())

        reply(200, """{"data": null}""")
        assertEquals(emptyList<String>(), client.fetchModels())
    }

    @Test
    fun providerClientFactoryReturnsOpenRouter() {
        val client = providerClient(Provider.OPENROUTER, "my-key", "https://openrouter.ai/api")
        assertTrue(client is OpenRouterClient)
    }

    @Test
    fun seriesRagSelectsSemanticallyClosestPairsOverFirstInList() {
        val candidates = listOf(
            GlossaryTerm(source = "spaceship hyperdrive engine", target = "motor de dobra hiperespacial", notes = "sci-fi tech"),
            GlossaryTerm(source = "healing potion herb brew", target = "poção de ervas curativas", notes = "consumable medicine"),
            GlossaryTerm(source = "cyberpunk neon alleyway", target = "beco escuro neon", notes = "city setting"),
            GlossaryTerm(source = "ancient wizard wand spell", target = "feitiço de varinha do mago ancestral", notes = "high fantasy arcana"),
            GlossaryTerm(source = "plasma assault rifle magazine", target = "pente de rifle de plasma", notes = "military weapon"),
            GlossaryTerm(source = "enchanted magical talisman", target = "talismã mágico encantado", notes = "arcane jewelry"),
            GlossaryTerm(source = "sub-orbital shuttle cockpit", target = "cabine da nave suborbital", notes = "cockpit control"),
        )

        val fantasyChapter = """
      The old wizard walked through the ruins. In his trembling hands, he raised the
      ancient wand to cast a powerful spell against the shadows. An enchanted magical talisman
      hung around his neck, glowing with azure light.
        """.trimIndent()

        val ranked = SeriesRag.rankRelevantPairs(
            queryText = fantasyChapter,
            candidates = candidates,
            topK = 3,
        )

        assertEquals(3, ranked.size)
        // The top two MUST be the fantasy magic items, not the sci-fi spaceship or healing potion from the top of the list!
        val topSources = ranked.map { it.source }
        assertTrue(topSources.contains("ancient wizard wand spell"))
        assertTrue(topSources.contains("enchanted magical talisman"))
        assertTrue(topSources.take(2).containsAll(listOf("ancient wizard wand spell", "enchanted magical talisman")))
    }

    @Test
    fun seriesRagMorphologicalTrigramMatchHandlesWordVariations() {
        val candidates = listOf(
            GlossaryTerm(source = "wandering traveler", target = "viajante errante"),
            GlossaryTerm(source = "gripped swords", target = "empunhou espadas"),
            GlossaryTerm(source = "brewing potion", target = "preparando poção"),
        )

        // Morphological variation: "gripping" vs "gripped", "sword" vs "swords"
        val query = "He stood in silence, firmly gripping his ancient sword."

        val ranked = SeriesRag.rankRelevantPairs(queryText = query, candidates = candidates, topK = 1)
        assertEquals(1, ranked.size)
        assertEquals("gripped swords", ranked.first().source)
    }

    @Test
    fun seriesRagTieBreakerPreservesOriginalOrder() {
        val candidates = listOf(
            GlossaryTerm(source = "Alpha", target = "Alfa"),
            GlossaryTerm(source = "Beta", target = "Beta"),
            GlossaryTerm(source = "Gamma", target = "Gama"),
        )

        // Query text has nothing to do with any candidate -> all score 0.0
        val query = "Completely unrelated text with zero overlap."

        val ranked = SeriesRag.rankRelevantPairs(queryText = query, candidates = candidates, topK = 2)
        assertEquals(listOf("Alpha", "Beta"), ranked.map { it.source })
    }

    @Test
    fun seriesRagHandlesEmptyAndBlankInputs() {
        val candidates = listOf(
            GlossaryTerm(source = "term1", target = "trad1"),
            GlossaryTerm(source = "term2", target = "trad2"),
        )

        assertEquals(emptyList<GlossaryTerm>(), SeriesRag.rankRelevantPairs("", emptyList(), topK = 5))
        assertEquals(listOf(candidates[0]), SeriesRag.rankRelevantPairs("", candidates, topK = 1))
        assertEquals(candidates, SeriesRag.rankRelevantPairs("   ", candidates, topK = 5))
        assertEquals(emptyList<GlossaryTerm>(), SeriesRag.rankRelevantPairs("text", candidates, topK = 0))
    }

    @Test
    fun seriesRagIndexMatchesRankRelevantPairsParity() {
        val candidates = listOf(
            GlossaryTerm(source = "fire fire dragon breath", target = "sopro de fogo do dragão", notes = "fire magic"),
            GlossaryTerm(source = "ancient wizard wand spell", target = "feitiço de varinha do mago ancestral", notes = "high fantasy arcana"),
            GlossaryTerm(source = "gripped swords", target = "empunhou espadas"),
            GlossaryTerm(source = "enchanted magical talisman", target = "talismã mágico encantado", notes = "   "),
            GlossaryTerm(source = "Alpha", target = "Alfa"),
            GlossaryTerm(source = "Beta", target = "Beta"),
            GlossaryTerm(source = "!!!", target = "exclamação"),
            GlossaryTerm(source = "spaceship hyperdrive engine", target = "motor de dobra hiperespacial", notes = "sci-fi tech"),
        )
        val index = SeriesRag.buildIndex(candidates)

        val queries = listOf(
            "The wizard raised his ancient wand while dragon fire burned bright.",
            "He stood in silence, firmly gripping his ancient sword.",
            "Completely unrelated text with zero overlap.",
            "hyperdrive engine failure in the sci-fi spaceship",
            "fire",
            "   ",
            "",
        )

        for (query in queries) {
            for (topK in listOf(-1, 0, 1, 3, 5, 10)) {
                assertEquals(
                    "Mismatch for query='$query' topK=$topK",
                    SeriesRag.rankRelevantPairs(query, candidates, topK),
                    index.rankRelevantPairs(query, topK),
                )
            }
        }
    }

    @Test
    fun seriesRagIndexDefensivelyCopiesCandidateList() {
        val mutableCandidates = mutableListOf(
            GlossaryTerm(source = "ancient wizard wand spell", target = "feitiço de varinha"),
            GlossaryTerm(source = "spaceship hyperdrive engine", target = "motor hiperespacial"),
        )

        val index = SeriesRag.buildIndex(mutableCandidates)
        val expectedBefore = index.rankRelevantPairs("ancient wizard spell", topK = 2)
        val expectedBlankBefore = index.rankRelevantPairs("   ", topK = 2)

        mutableCandidates.clear()
        mutableCandidates.add(GlossaryTerm(source = "mutated entry", target = "entrada mutada"))

        assertEquals(expectedBefore, index.rankRelevantPairs("ancient wizard spell", topK = 2))
        assertEquals(expectedBlankBefore, index.rankRelevantPairs("   ", topK = 2))
    }

    @Test
    fun seriesRagIndexHandlesEmptyAndBlankInputs() {
        val emptyIndex = SeriesRag.buildIndex(emptyList())
        assertEquals(emptyList<GlossaryTerm>(), emptyIndex.rankRelevantPairs("any query", topK = 5))
        assertEquals(emptyList<GlossaryTerm>(), emptyIndex.rankRelevantPairs("", topK = 5))

        val candidates = listOf(
            GlossaryTerm(source = "term1", target = "trad1"),
            GlossaryTerm(source = "term2", target = "trad2"),
        )
        val index = SeriesRag.buildIndex(candidates)
        assertEquals(listOf(candidates[0]), index.rankRelevantPairs("", topK = 1))
        assertEquals(candidates, index.rankRelevantPairs("   ", topK = 5))
        assertEquals(emptyList<GlossaryTerm>(), index.rankRelevantPairs("term1", topK = 0))
        assertEquals(emptyList<GlossaryTerm>(), index.rankRelevantPairs("term1", topK = -3))
    }

    @Test
    fun seriesRagIndexSupportsConcurrentMultiQueryReads(): Unit = runBlocking {
        val candidates = listOf(
            GlossaryTerm(source = "spaceship hyperdrive engine", target = "motor de dobra hiperespacial", notes = "sci-fi tech"),
            GlossaryTerm(source = "healing potion herb brew", target = "poção de ervas curativas", notes = "consumable medicine"),
            GlossaryTerm(source = "ancient wizard wand spell", target = "feitiço de varinha do mago ancestral", notes = "high fantasy arcana"),
            GlossaryTerm(source = "gripped swords", target = "empunhou espadas"),
            GlossaryTerm(source = "enchanted magical talisman", target = "talismã mágico encantado", notes = "arcane jewelry"),
            GlossaryTerm(source = "dragon fire breath", target = "sopro de fogo do dragão"),
        )
        val index = SeriesRag.buildIndex(candidates)
        val queries = listOf(
            "The wizard cast a spell with his enchanted talisman.",
            "The spaceship hyperdrive engine overheated.",
            "He drank a healing herb potion before gripping his sword.",
            "The dragon unleashed a torrent of fire breath.",
            "   ",
            "unrelated sentence",
        )
        val expected = queries.map { q -> SeriesRag.rankRelevantPairs(q, candidates, topK = 3) }

        val tasks = (0 until 64).map { iteration ->
            async(Dispatchers.Default) {
                val queryIdx = iteration % queries.size
                val actual = index.rankRelevantPairs(queries[queryIdx], topK = 3)
                assertEquals(expected[queryIdx], actual)
            }
        }
        tasks.awaitAll()
        Unit
    }

    @Test
    fun translationEngineUsesSeriesRagForExamplePairs() = runBlocking {
        val allExamplePairs = listOf(
            GlossaryTerm(source = "quantum flux capacitor", target = "capacitor de fluxo quântico"),
            GlossaryTerm(source = "cyber deck interface", target = "interface de deck cibernético"),
            GlossaryTerm(source = "ancient glowing staff", target = "cajado brilhante ancestral", notes = "magic weapon"),
            GlossaryTerm(source = "dragon fire breath", target = "sopro de fogo do dragão"),
        )

        var capturedSystemPrompt: String? = null

        val fakeClient = object : io.github.playertwo1.bookconverter.core.provider.ProviderClient {
            override fun listModels(): List<String> = listOf("test-model")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                capturedSystemPrompt = system
                return Translation("⟦1⟧\nTradução teste", model, 10L, 10L)
            }
        }

        val store = object : TranslationStore {
            var completed = false
            override suspend fun reconcileInProgress(jobId: Long) {}
            override suspend fun nextPendingChunk(jobId: Long): StoredChunk? {
                if (completed) return null
                return StoredChunk(
                    id = 1L,
                    chunkIndex = 0,
                    blockCount = 1,
                    sourceText = "The dragon breathed ancient glowing fire across the battlefield.",
                    attemptCount = 0,
                )
            }
            override suspend fun markChunkInProgress(chunkId: Long) {}
            override suspend fun resetChunkToPending(chunkId: Long) {}
            override suspend fun markChunkCompleted(jobId: Long, chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long) {
                completed = true
            }
            override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) {}
            override suspend fun currentProgress(jobId: Long): JobProgress = JobProgress(if (completed) 1 else 0, 1, 0L)
            override suspend fun stopSignal(jobId: Long): JobStatus? = null
            override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) {}
        }

        val engine = TranslationEngine()
        val outcome = engine.runJob(
            jobId = 100L,
            client = fakeClient,
            model = "test-model",
            store = store,
            examplePairs = allExamplePairs,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertTrue("O prompt deve conter os pares RAG mais relevantes", capturedSystemPrompt != null)
        // "dragon fire breath" and "ancient glowing staff" should be prioritized over "quantum flux capacitor"
        val prompt = capturedSystemPrompt!!
        assertTrue(prompt.contains("dragon fire breath"))
        assertTrue(prompt.contains("ancient glowing staff"))
    }

    @Test
    fun translationEngineRanksBeyondFivePairsAndCapsPromptAtFive() = runBlocking {
        val allExamplePairs = listOf(
            GlossaryTerm(source = "orbital plasma thruster", target = "propulsor orbital de plasma"),
            GlossaryTerm(source = "neon cyberdeck terminal", target = "terminal cyberdeck neon"),
            GlossaryTerm(source = "submerged ballast valve", target = "válvula de lastro submersa"),
            GlossaryTerm(source = "quartz chronometer bezel", target = "bisel do cronômetro de quartzo"),
            GlossaryTerm(source = "titanium bulkhead rivet", target = "rebite da antepara de titânio"),
            GlossaryTerm(source = "crimson phoenix feather", target = "pena da fênix carmesim", notes = "sacred relic"),
            GlossaryTerm(source = "obsidian ritual dagger", target = "adaga ritual de obsidiana", notes = "ancient altar"),
            GlossaryTerm(source = "velvet parlor curtain", target = "cortina de veludo da sala"),
        )

        var capturedSystemPrompt: String? = null

        val fakeClient = object : io.github.playertwo1.bookconverter.core.provider.ProviderClient {
            override fun listModels(): List<String> = listOf("test-model")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                capturedSystemPrompt = system
                return Translation("⟦1⟧\nTradução teste", model, 10L, 10L)
            }
        }

        val store = object : TranslationStore {
            var completed = false
            override suspend fun reconcileInProgress(jobId: Long) {}
            override suspend fun nextPendingChunk(jobId: Long): StoredChunk? {
                if (completed) return null
                return StoredChunk(
                    id = 1L,
                    chunkIndex = 0,
                    blockCount = 1,
                    sourceText = "She held the crimson phoenix feather beside the obsidian ritual dagger on the altar.",
                    attemptCount = 0,
                )
            }
            override suspend fun markChunkInProgress(chunkId: Long) {}
            override suspend fun resetChunkToPending(chunkId: Long) {}
            override suspend fun markChunkCompleted(jobId: Long, chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long) {
                completed = true
            }
            override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) {}
            override suspend fun currentProgress(jobId: Long): JobProgress = JobProgress(if (completed) 1 else 0, 1, 0L)
            override suspend fun stopSignal(jobId: Long): JobStatus? = null
            override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) {}
        }

        val engine = TranslationEngine()
        val outcome = engine.runJob(
            jobId = 101L,
            client = fakeClient,
            model = "test-model",
            store = store,
            examplePairs = allExamplePairs,
        )

        assertEquals(JobOutcome.Completed, outcome)
        val prompt = capturedSystemPrompt!!
        val pairLines = prompt.substringAfter("Exemplos de estilo EN↔PT:\n")
            .lines()
            .filter { it.startsWith("- \"") }
        assertEquals(5, pairLines.size)
        assertTrue(pairLines.take(2).any { it.contains("crimson phoenix feather") })
        assertTrue(pairLines.take(2).any { it.contains("obsidian ritual dagger") })
        assertEquals(5, allExamplePairs.count { prompt.contains(it.source) })
    }
}
