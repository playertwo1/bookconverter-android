package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.BookContext
import io.github.playertwo1.bookconverter.core.translate.BookContextItem
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.Effort
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.JobStatus
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.SeriesRag
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationPromptAssembler
import io.github.playertwo1.bookconverter.core.translate.TranslationPromptContext
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import io.github.playertwo1.bookconverter.core.translate.preview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationPromptAssemblerTest {

    private val sampleBookContext = BookContext(
        title = "Dune",
        author = "Frank Herbert",
        seriesName = "Dune Chronicles",
        seriesPosition = "1",
        summary = "A desert planet holds the universe's most valuable spice.",
        characters = listOf(BookContextItem("Paul Atreides", "Protagonist")),
        locations = listOf(BookContextItem("Arrakis", "Desert planet")),
    )

    private val sampleGlossary = listOf(
        GlossaryTerm("Spice", "Especiaria"),
        GlossaryTerm("Ornithopter", "Ornitóptero"),
    )

    private val sampleCharacters = listOf(
        GlossaryTerm("Paul Atreides", "Paul Atreides", "Duque jovem"),
        GlossaryTerm("Duncan Idaho", "Duncan Idaho", "Mestre de armas"),
    )

    private val samplePairs = listOf(
        GlossaryTerm("bakery sourdough loaf", "pão de fermentação natural"),
        GlossaryTerm("velvet opera balcony", "camarote de veludo da ópera"),
        GlossaryTerm("copper distillery coil", "serpentina de cobre da destilaria"),
        GlossaryTerm("limestone quarry cart", "carroça da pedreira de calcário"),
        GlossaryTerm("orchard cider press", "prensa de cidra do pomar"),
        GlossaryTerm("desert spice harvester", "colheitadeira de especiaria do deserto"),
        GlossaryTerm("brass astrolabe dial", "mostrador do astrolábio de latão"),
    )

    @Test
    fun buildsFullSystemPromptAndReusesPrebuiltIndexesAcrossCalls() {
        var glossaryBuildCount = 0
        var characterBuildCount = 0
        var pairBuildCount = 0

        val assembler = TranslationPromptAssembler(
            context = TranslationPromptContext(
                glossary = sampleGlossary,
                characters = sampleCharacters,
                examplePairs = samplePairs,
                styleNotes = "Tom solene e literário.",
                bookContext = sampleBookContext,
                customInstructions = "Preservar termos em itálico.",
            ),
            examplePairTopK = TranslationPromptAssembler.DEFAULT_EXAMPLE_PAIR_TOP_K,
            buildGlossaryIndex = { terms ->
                glossaryBuildCount++
                Glossary.buildIndex(terms)
            },
            buildCharacterIndex = { terms ->
                characterBuildCount++
                Glossary.buildIndex(terms)
            },
            buildExamplePairIndex = { terms ->
                pairBuildCount++
                SeriesRag.buildIndex(terms)
            },
        )

        // Lazy: no indexes built before first prompt assembly
        assertEquals(0, glossaryBuildCount)
        assertEquals(0, characterBuildCount)
        assertEquals(0, pairBuildCount)

        val prompt1 = assembler.systemPromptFor("⟦1⟧\nPaul Atreides watched the desert spice harvester.")
        val prompt2 = assembler.systemPromptFor("⟦1⟧\nDuncan Idaho boarded the ornithopter.")
        val prompt3 = assembler.systemPromptFor("⟦1⟧\nThe wind swept across the dunes.")

        // Each index is built exactly once and reused across all calls
        assertEquals(1, glossaryBuildCount)
        assertEquals(1, characterBuildCount)
        assertEquals(1, pairBuildCount)
        assertSame(assembler.glossaryIndex, assembler.glossaryIndex)
        assertSame(assembler.characterIndex, assembler.characterIndex)
        assertSame(assembler.examplePairIndex, assembler.examplePairIndex)

        // Prompt 1 includes bookContext, matched glossary/character, top-5 pairs, styleNotes, customInstructions
        assertTrue(prompt1.contains("Contexto do livro:"))
        assertTrue(prompt1.contains("- Título: Dune"))
        assertTrue(prompt1.contains("- Spice → Especiaria"))
        assertFalse(prompt1.contains("- Ornithopter → Ornitóptero"))
        assertTrue(prompt1.contains("- Paul Atreides → Paul Atreides (Duque jovem)"))
        assertFalse(prompt1.contains("Duncan Idaho → Duncan Idaho"))
        assertTrue(prompt1.contains("Exemplos de estilo EN↔PT:"))
        val pairLines = prompt1.substringAfter("Exemplos de estilo EN↔PT:\n")
            .substringBefore("\n\nNotas de estilo")
            .lines()
            .filter { it.startsWith("- \"") }
        assertEquals(5, pairLines.size)
        assertTrue(pairLines.first().contains("desert spice harvester"))
        assertTrue(prompt1.contains("Tom solene e literário."))
        assertTrue(prompt1.contains("Preservar termos em itálico."))

        // Prompt 2 matches different glossary and character terms using the same prebuilt indexes
        assertTrue(prompt2.contains("- Ornithopter → Ornitóptero"))
        assertFalse(prompt2.contains("- Spice → Especiaria"))
        assertTrue(prompt2.contains("- Duncan Idaho → Duncan Idaho (Mestre de armas)"))
        assertFalse(prompt2.contains("- Paul Atreides → Paul Atreides"))

        // Prompt 3 matches neither glossary nor characters, but still keeps bookContext, pairs, styleNotes, customInstructions
        assertFalse(prompt3.contains("Glossário obrigatório"))
        assertFalse(prompt3.contains("Personagens da série:"))
        assertTrue(prompt3.contains("Contexto do livro:"))
        assertTrue(prompt3.contains("Exemplos de estilo EN↔PT:"))
    }

    @Test
    fun translationEngineAndSharedAssemblerProduceIdenticalSystemPrompts() = runBlocking {
        val sourceText = "⟦1⟧\nPaul Atreides watched the desert spice harvester."
        val capturedSystems = mutableListOf<String>()
        val client = object : ProviderClient {
            override fun listModels(): List<String> = emptyList()
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                capturedSystems += system
                return Translation("⟦1⟧\nPaul Atreides observou a colheitadeira de especiaria do deserto.", model, 10, 10)
            }
        }

        var pending: StoredChunk? = StoredChunk(
            id = 1L,
            chunkIndex = 0,
            blockCount = 1,
            sourceText = sourceText,
            attemptCount = 0,
        )
        val store = object : TranslationStore {
            override suspend fun reconcileInProgress(jobId: Long) = Unit
            override suspend fun nextPendingChunk(jobId: Long): StoredChunk? = pending.also { pending = null }
            override suspend fun markChunkInProgress(chunkId: Long) = Unit
            override suspend fun resetChunkToPending(chunkId: Long) = Unit
            override suspend fun markChunkCompleted(jobId: Long, chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long) = Unit
            override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) = Unit
            override suspend fun currentProgress(jobId: Long) = JobProgress(1, 1, 20)
            override suspend fun stopSignal(jobId: Long): JobStatus? = null
            override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) = Unit
        }

        val engine = TranslationEngine(delayFn = {})
        engine.runJob(
            jobId = 1L,
            client = client,
            model = "gpt-4o",
            store = store,
            glossary = sampleGlossary,
            styleNotes = "Tom solene e literário.",
            characters = sampleCharacters,
            examplePairs = samplePairs,
            bookContext = sampleBookContext,
            customInstructions = "Preservar termos em itálico.",
        )

        val expected = TranslationPromptAssembler(
            glossary = sampleGlossary,
            characters = sampleCharacters,
            examplePairs = samplePairs,
            styleNotes = "Tom solene e literário.",
            bookContext = sampleBookContext,
            customInstructions = "Preservar termos em itálico.",
        ).systemPromptFor(sourceText)

        assertEquals(listOf(expected), capturedSystems)
    }

    @Test
    fun previewAlignsWithSharedAssemblerContract() {
        val sample = Chunk(listOf(Block(0, 0, "Paul Atreides watched the desert spice harvester.", "Paul Atreides watched the desert spice harvester.")))
        val capturedSystems = mutableListOf<String>()
        val client = object : ProviderClient {
            override fun listModels(): List<String> = emptyList()
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                capturedSystems += system
                return Translation("⟦1⟧\nTraduzido", model, 10, 10)
            }
        }

        preview(
            client = client,
            model = "gpt-4o",
            effort = null,
            sample = sample,
            glossary = sampleGlossary,
            styleNotes = "Tom solene e literário.",
            characters = sampleCharacters,
            examplePairs = samplePairs,
            bookContext = sampleBookContext,
            customInstructions = "Preservar termos em itálico.",
        )

        val expected = TranslationPromptAssembler(
            glossary = sampleGlossary,
            characters = sampleCharacters,
            examplePairs = samplePairs,
            styleNotes = "Tom solene e literário.",
            bookContext = sampleBookContext,
            customInstructions = "Preservar termos em itálico.",
        ).systemPromptFor(Prompt.encode(sample), filterTermsToSource = false)

        assertEquals(listOf(expected), capturedSystems)
    }
}
