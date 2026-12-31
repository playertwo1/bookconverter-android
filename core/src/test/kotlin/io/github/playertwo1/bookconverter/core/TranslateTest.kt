package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.BookContext
import io.github.playertwo1.bookconverter.core.translate.BookContextItem
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.MAX_CHUNK_CHARS
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.chunk
import io.github.playertwo1.bookconverter.core.translate.estimate
import io.github.playertwo1.bookconverter.core.translate.preview
import io.github.playertwo1.bookconverter.core.translate.sampleChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class TranslateTest {
    private val books = File(System.getProperty("books.dir")).listFiles { f -> f.extension == "epub" }!!.sortedBy { it.name }

    private fun block(spine: Int, i: Int, html: String) = Block(spine, i, html, html, Epub.sha256(html))

    @Test fun chunksKeepOrderStayInOneDocumentAndRespectTheLimit() {
        for (f in books) {
            val blocks = Epub.read(f.readBytes()).blocks()
            val chunks = chunk(blocks)
            assertEquals(f.name, blocks, chunks.flatMap { it.blocks })
            for (c in chunks) {
                assertEquals("${f.name} ${c.id}: cruza documentos", 1, c.blocks.map { it.spineIndex }.toSet().size)
                assertTrue("${f.name} ${c.id}: ${c.htmlChars}", c.htmlChars <= MAX_CHUNK_CHARS || c.blocks.size == 1)
            }
            assertEquals(f.name, chunks.map { it.id }, chunk(Epub.read(f.readBytes()).blocks()).map { it.id })
            println("CHUNKS ${f.name}: blocks=${blocks.size} chunks=${chunks.size} sample=${sampleChunk(chunks).id}")
        }
    }

    @Test fun oversizedBlockTravelsAlone() {
        val chunks = chunk(listOf(block(0, 0, "a".repeat(10)), block(0, 1, "b".repeat(50)), block(0, 2, "c".repeat(10))), maxChars = 30)
        assertEquals(listOf(1, 1, 1), chunks.map { it.blocks.size })
    }

    @Test fun promptRoundTripsMarkersAndIgnoresPreamble() {
        val c = Chunk(listOf(block(0, 0, "Hello <i>there</i>."), block(0, 1, "Bye.")))
        assertEquals("⟦1⟧\nHello <i>there</i>.\n\n⟦2⟧\nBye.", Prompt.encode(c))
        assertEquals(listOf("Olá <i>aí</i>.", "Tchau."), Prompt.decode("Aqui está:\n⟦1⟧\nOlá <i>aí</i>.\n\n⟦2⟧\nTchau.\n", 2))
    }

    @Test fun promptRejectsMissingOrReorderedSegments() {
        for (reply in listOf("⟦1⟧ a", "⟦2⟧ b ⟦1⟧ a", "⟦1⟧ a ⟦2⟧ b ⟦3⟧ c", "sem marcador")) {
            try {
                Prompt.decode(reply, 2)
                fail(reply)
            } catch (e: ProviderError) {
                assertEquals(reply, ErrorKind.BAD_OUTPUT, e.kind)
            }
        }
    }

    /** Echoes the request, uppercased, so decode() has real markers to find. */
    private class FakeClient(private val rejectEffort: Boolean) : ProviderClient {
        val efforts = mutableListOf<String?>()
        val systems = mutableListOf<String>()
        override fun listModels() = listOf("m")
        override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
            efforts += effort
            systems += system
            if (effort != null && rejectEffort) throw ProviderError(400, "Unsupported parameter: 'reasoning.effort' is not supported with this model.")
            return Translation(text.uppercase(), "$model-2026", 1000, 800)
        }
    }

    @Test fun previewDropsRefusedEffortInsteadOfForcingIt() {
        val sample = Chunk(listOf(block(0, 0, "one"), block(0, 1, "two")))
        val client = FakeClient(rejectEffort = true)
        val r = preview(client, "m", "high", sample)
        assertEquals(listOf("high", null), client.efforts)
        assertTrue(r.effortRejected)
        assertNull(r.effortApplied)
        assertEquals(listOf("ONE", "TWO"), r.translated)

        val ok = preview(FakeClient(rejectEffort = false), "m", "low", sample)
        assertFalse(ok.effortRejected)
        assertEquals("low", ok.effortApplied)
    }

    @Test fun previewDoesNotSwallowOtherErrors() {
        val client = object : ProviderClient {
            override fun listModels() = emptyList<String>()
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation = throw ProviderError(401, "bad key")
        }
        try {
            preview(client, "m", "high", Chunk(listOf(block(0, 0, "x"))))
            fail()
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.INVALID_KEY, e.kind)
        }
    }

    @Test fun estimateScalesWithBookSize() {
        val chunks = chunk(Epub.read(File(System.getProperty("books.dir"), "animal_farm.epub").readBytes()).blocks())
        val r = preview(FakeClient(false), "m", null, sampleChunk(chunks))
        val e = estimate(r, chunks)!!
        val ratio = chunks.sumOf { it.htmlChars }.toDouble() / r.sample.htmlChars
        assertEquals(chunks.size, e.calls)
        assertEquals((ratio * 800).toLong(), e.outputTokens)
        assertTrue("entrada ${e.inputTokens} deveria passar de ${(ratio * 1000).toLong()} pelo prompt fixo por chamada", e.inputTokens > (ratio * 1000).toLong())
        assertTrue(e.low.total < e.total && e.total < e.high.total)
        println("ESTIMATE animal_farm: $e ratio=$ratio")
    }

    @Test fun promptSystemPromptIncludesBookContextAndPreservesBaseWhenEmpty() {
        assertEquals(Prompt.SYSTEM, Prompt.systemPrompt(bookContext = null))
        assertEquals(Prompt.SYSTEM, Prompt.systemPrompt(bookContext = BookContext()))
        assertEquals(Prompt.SYSTEM, Prompt.systemPrompt(bookContext = BookContext(title = "   ", author = "")))

        val longSummary = "A".repeat(900)
        val manyCharacters = (1..25).map { BookContextItem("Char $it", if (it == 1) "Protagonista" else null) }
        val manyLocations = (1..25).map { BookContextItem("Place $it", if (it == 1) "Planeta desértico" else null) }
        val ctx = BookContext(
            title = "Dune",
            author = "Frank Herbert",
            seriesName = "Dune Chronicles",
            seriesPosition = "1",
            summary = longSummary,
            characters = manyCharacters,
            locations = manyLocations,
        )
        val prompt = Prompt.systemPrompt(bookContext = ctx)
        assertTrue(prompt.contains("Contexto do livro:"))
        assertTrue(prompt.contains("- Título: Dune"))
        assertTrue(prompt.contains("- Autor: Frank Herbert"))
        assertTrue(prompt.contains("- Série: Dune Chronicles (Volume 1)"))
        assertTrue(prompt.contains("- Sinopse: " + "A".repeat(797) + "..."))
        assertTrue(prompt.contains("- Personagens conhecidos:"))
        assertTrue(prompt.contains("• Char 1 (Protagonista)"))
        assertTrue(prompt.contains("• Char 20"))
        assertFalse(prompt.contains("• Char 21"))
        assertTrue(prompt.contains("- Locais conhecidos:"))
        assertTrue(prompt.contains("• Place 1 (Planeta desértico)"))
        assertTrue(prompt.contains("• Place 20"))
        assertFalse(prompt.contains("• Place 21"))
    }

    @Test fun previewForwardsGlossaryStyleNotesAndBookContextToSystemPrompt() {
        val sample = Chunk(listOf(block(0, 0, "Paul arrived on Arrakis.")))
        val client = FakeClient(rejectEffort = false)
        val ctx = BookContext(title = "Dune", author = "Frank Herbert")
        preview(
            client = client,
            model = "m",
            effort = null,
            sample = sample,
            glossary = listOf(GlossaryTerm("Spice", "Especiaria")),
            styleNotes = "Tom épico.",
            bookContext = ctx,
        )
        val sentSystem = client.systems.single()
        assertTrue(sentSystem.contains("Contexto do livro:"))
        assertTrue(sentSystem.contains("- Título: Dune"))
        assertTrue(sentSystem.contains("- Spice → Especiaria"))
        assertTrue(sentSystem.contains("Tom épico."))
    }

    @Test fun previewRanksExamplePairsWithSeriesRagAndCapsAtFive() {
        val sample = Chunk(listOf(block(0, 0, "The navigator adjusted the brass astrolabe and checked the starlight compass.")))
        val client = FakeClient(rejectEffort = false)
        val pairs = listOf(
            GlossaryTerm("bakery sourdough loaf", "pão de fermentação natural"),
            GlossaryTerm("velvet opera balcony", "camarote de veludo da ópera"),
            GlossaryTerm("copper distillery coil", "serpentina de cobre da destilaria"),
            GlossaryTerm("limestone quarry cart", "carroça da pedreira de calcário"),
            GlossaryTerm("orchard cider press", "prensa de cidra do pomar"),
            GlossaryTerm("brass astrolabe dial", "mostrador do astrolábio de latão"),
            GlossaryTerm("starlight compass needle", "agulha da bússola estelar"),
            GlossaryTerm("granite harbor breakwater", "quebra-mar de granito do porto"),
        )

        preview(
            client = client,
            model = "m",
            effort = null,
            sample = sample,
            examplePairs = pairs,
        )

        val sentSystem = client.systems.single()
        val pairLines = sentSystem.substringAfter("Exemplos de estilo EN↔PT:\n")
            .lines()
            .filter { it.startsWith("- \"") }
        assertEquals(5, pairLines.size)
        assertTrue(pairLines.take(2).any { it.contains("brass astrolabe dial") })
        assertTrue(pairLines.take(2).any { it.contains("starlight compass needle") })
        assertEquals(5, pairs.count { sentSystem.contains(it.source) })
    }

    @Test fun promptSystemPromptHandlesCustomInstructionsAloneCombinedAndBlank() {
        assertEquals(Prompt.SYSTEM, Prompt.systemPrompt(customInstructions = null))
        assertEquals(Prompt.SYSTEM, Prompt.systemPrompt(customInstructions = ""))
        assertEquals(Prompt.SYSTEM, Prompt.systemPrompt(customInstructions = "   \n\t  "))

        val alone = Prompt.systemPrompt(customInstructions = "  Use linguagem técnica clara e mantenha APIs em inglês.  ")
        assertTrue(alone.startsWith(Prompt.SYSTEM))
        assertTrue(alone.contains("Instruções personalizadas para esta tradução:\nUse linguagem técnica clara e mantenha APIs em inglês."))
        assertFalse(alone.contains("Notas de estilo da série:"))

        val combined = Prompt.systemPrompt(
            styleNotes = "Tom formal da série.",
            customInstructions = "Neste volume, preserve gírias urbanas.",
        )
        assertTrue(combined.startsWith(Prompt.SYSTEM))
        val seriesIndex = combined.indexOf("Notas de estilo da série:\nTom formal da série.")
        val customIndex = combined.indexOf("Instruções personalizadas para esta tradução:\nNeste volume, preserve gírias urbanas.")
        assertTrue("Notas da série devem aparecer no prompt", seriesIndex > 0)
        assertTrue("Instruções personalizadas devem aparecer após as notas da série", customIndex > seriesIndex)
    }

    @Test fun normalizeCustomInstructionsTrimsBlanksAndEnforcesMaxLength() {
        assertNull(Prompt.normalizeCustomInstructions(null))
        assertNull(Prompt.normalizeCustomInstructions(""))
        assertNull(Prompt.normalizeCustomInstructions("   \n  "))
        assertEquals("Tom objetivo.", Prompt.normalizeCustomInstructions("  Tom objetivo. \n"))

        val oversized = "x".repeat(Prompt.MAX_CUSTOM_INSTRUCTIONS_CHARS + 250)
        val normalized = Prompt.normalizeCustomInstructions(oversized)
        assertEquals(Prompt.MAX_CUSTOM_INSTRUCTIONS_CHARS, normalized?.length)
    }

    @Test fun previewForwardsCustomInstructionsAndEstimateAccountsForFixedPromptOverhead() {
        val sample = Chunk(listOf(block(0, 0, "The compiler optimizes tail recursion.")))
        val otherChunk = Chunk(listOf(block(0, 1, "Memory allocation stays predictable.")))
        val chunks = listOf(sample, otherChunk, otherChunk)
        val client = FakeClient(rejectEffort = false)
        val custom = "Mantenha termos de programação em inglês. " + "a".repeat(800)

        val result = preview(
            client = client,
            model = "m",
            effort = null,
            sample = sample,
            styleNotes = "Estilo didático.",
            customInstructions = custom,
        )
        val sentSystem = client.systems.single()
        assertTrue(sentSystem.contains("Notas de estilo da série:\nEstilo didático."))
        assertTrue(sentSystem.contains("Instruções personalizadas para esta tradução:\n$custom"))

        val withoutCustomEstimate = estimate(result, chunks, customInstructions = null)!!
        val withBlankEstimate = estimate(result, chunks, customInstructions = "   ")!!
        val withCustomEstimate = estimate(result, chunks, customInstructions = custom)!!

        assertEquals(withoutCustomEstimate, withBlankEstimate)
        assertTrue(
            "Estimativa com instruções personalizadas (${withCustomEstimate.inputTokens}) deve ser maior que sem instruções (${withoutCustomEstimate.inputTokens})",
            withCustomEstimate.inputTokens > withoutCustomEstimate.inputTokens,
        )
    }
}
