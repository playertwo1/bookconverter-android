package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.MAX_CHUNK_CHARS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random
import kotlin.system.measureNanoTime

class GlossaryIndexTest {

    @Test
    fun parityWithLegacyAcrossBoundariesUnicodeCompoundsOverlapsDuplicatesEmptyAndHashes() {
        val terms = listOf(
            GlossaryTerm("cat", "gato"),
            GlossaryTerm("dog", "cachorro"),
            GlossaryTerm("Wuthering Heights", "O Morro dos Ventos Uivantes"),
            GlossaryTerm("maçã", "apple"),
            GlossaryTerm("irmã", "sister"),
            GlossaryTerm("#Capítulo", "Chapter"),
            GlossaryTerm("C#", "C sharp"),
            GlossaryTerm("North", "Norte"),
            GlossaryTerm("North Gate", "Portão Norte"),
            GlossaryTerm("Gate", "Portão"),
            GlossaryTerm("he", "ele"),
            GlossaryTerm("she", "ela"),
            GlossaryTerm("hers", "dela"),
            GlossaryTerm("his", "dele"),
            GlossaryTerm("   ", "vazio"),
            GlossaryTerm("", "vazio2"),
            GlossaryTerm("  Shadow Blade  ", "Lâmina Sombria"),
            GlossaryTerm("CAT", "felino"),
            GlossaryTerm("cat", "gato-dup"),
            GlossaryTerm("a", "um"),
            GlossaryTerm("İSTANBUL", "Istambul"),
            GlossaryTerm("ΣΟΦΙΑ", "Sofia"),
            GlossaryTerm("Kelvin", "Kelvin"),
        )

        val index = Glossary.buildIndex(terms)

        val corpus = listOf(
            "",
            "The category was broad, scattering concatenation everywhere.",
            "The Cat jumped over a dog! A cat's tail is long.",
            "We visited Wuthering Heights in England.",
            "Ela comeu uma maçã vermelha com sua irmã.",
            "Comprei uma maçaneta para os irmãos.",
            "Leia #Capítulo agora e aprenda C# bem.",
            "They reached the North Gate at dawn, while the Gate stood wide open to the North.",
            "She said hers was better than his, and he agreed with a nod.",
            "The SHADOW BLADE gleamed at the edge of the abyss.",
            "cat",
            "#Capítulo",
            "A",
            "istanbul and ςοφια and σοφία and kelvin in one line.",
            "cat123 123cat _cat_ (cat) [dog] \"Wuthering Heights\" —maçã— #Capítulo!",
            "Unrelated prose with zero matching entries whatsoever.",
        )

        for (text in corpus) {
            val expected = Glossary.matchTerms(text, terms)
            val actual = index.matchTerms(text)
            assertEquals("Divergence for text: <$text>", expected, actual)
        }
    }

    @Test
    fun caseFoldingMatchesKotlinCharEqualsIgnoreCaseAcrossFullBmp() {
        // Spot-check tricky Unicode case-folding equivalence classes against legacy Glossary.matchTerms
        val pairs = listOf(
            "İ" to "i",
            "I" to "i",
            "Σ" to "σ",
            "Σ" to "ς",
            "σ" to "ς",
            "K" to "k",
            "K" to "K",
            "À" to "à",
            "Ç" to "ç",
            "Ñ" to "ñ",
            "Ü" to "ü",
            "Ω" to "ω",
        )
        for ((termSrc, textWord) in pairs) {
            val terms = listOf(GlossaryTerm(termSrc, "target"))
            val text = "prefix $textWord suffix"
            val expected = Glossary.matchTerms(text, terms)
            val actual = Glossary.buildIndex(terms).matchTerms(text)
            assertEquals("Case-folding mismatch for term='$termSrc' vs text='$textWord'", expected, actual)
        }
    }

    @Test
    fun emptyAndBlankOnlyGlossariesReturnEmptyList() {
        val emptyIndex = Glossary.buildIndex(emptyList())
        assertEquals(emptyList<GlossaryTerm>(), emptyIndex.matchTerms("any text here"))
        assertEquals(emptyList<GlossaryTerm>(), emptyIndex.matchTerms(""))

        val blankOnly = listOf(GlossaryTerm("", "a"), GlossaryTerm("   \t\n ", "b"))
        val blankIndex = Glossary.buildIndex(blankOnly)
        assertEquals(emptyList<GlossaryTerm>(), blankIndex.matchTerms("any text here"))
    }

    @Test
    fun indexIsImmutableAgainstCallerListMutation() {
        val mutableTerms = mutableListOf(
            GlossaryTerm("North Gate", "Portão Norte"),
            GlossaryTerm("maçã", "apple"),
        )
        val index = Glossary.buildIndex(mutableTerms)
        val expected = Glossary.matchTerms("At the North Gate she ate a maçã.", mutableTerms)

        mutableTerms.clear()
        mutableTerms.add(GlossaryTerm("mutated", "mutado"))

        assertEquals(expected, index.matchTerms("At the North Gate she ate a maçã."))
        assertEquals(emptyList<GlossaryTerm>(), index.matchTerms("mutated"))
    }

    @Test
    fun indexSupportsConcurrentMultiCoroutineReads(): Unit = runBlocking {
        val terms = listOf(
            GlossaryTerm("North Gate", "Portão Norte"),
            GlossaryTerm("Gate", "Portão"),
            GlossaryTerm("maçã", "apple"),
            GlossaryTerm("irmã", "sister"),
            GlossaryTerm("#Capítulo", "Chapter"),
            GlossaryTerm("Shadow Blade", "Lâmina Sombria"),
            GlossaryTerm("cat", "gato"),
            GlossaryTerm("dog", "cachorro"),
        )
        val index = Glossary.buildIndex(terms)
        val texts = listOf(
            "The North Gate opened before the cat and dog.",
            "Ela comeu uma maçã com sua irmã no #Capítulo 3.",
            "The category had no Shadow Blade inside.",
            "Only the Gate remained.",
            "",
        )
        val expected = texts.map { Glossary.matchTerms(it, terms) }

        val jobs = (0 until 64).map { iteration ->
            async(Dispatchers.Default) {
                val idx = iteration % texts.size
                assertEquals(expected[idx], index.matchTerms(texts[idx]))
            }
        }
        jobs.awaitAll()
        Unit
    }

    @Test
    fun benchmark1000ChunksOf3000CharsWith500Terms() {
        val rng = Random(42)
        val vocab = arrayOf(
            "the", "ancient", "kingdom", "stood", "beyond", "misty", "mountains", "where", "travelers",
            "carried", "lanterns", "through", "narrow", "stone", "corridors", "whispering", "stories",
            "about", "forgotten", "empires", "river", "valley", "forest", "silver", "tower", "harbor",
            "merchant", "captain", "library", "manuscript", "chronicle", "shadow", "flame", "winter",
            "summer", "autumn", "spring", "aurora", "citadel", "canyon", "meadow", "village", "bridge",
            "maçã", "irmã", "coração", "portão", "estrela", "ventania", "crônica",
        )

        val glossary = (0 until 500).map { i ->
            val source = when (i % 5) {
                0 -> "TermAlpha$i"
                1 -> "Lord Valen$i of North"
                2 -> "Shadow Relic $i"
                3 -> "Maçã Dourada $i"
                else -> "#Capítulo$i"
            }
            GlossaryTerm(source = source, target = "Tradução $i")
        }

        val chunks = List(1000) { chunkIdx ->
            val sb = StringBuilder(MAX_CHUNK_CHARS + 64)
            var injected = 0
            while (sb.length < MAX_CHUNK_CHARS - 40) {
                if (injected < 4 && sb.length > (injected + 1) * 600) {
                    val termIdx = (chunkIdx * 7 + injected * 31) % glossary.size
                    sb.append(glossary[termIdx].source).append(' ')
                    injected++
                } else {
                    sb.append(vocab[rng.nextInt(vocab.size)]).append(' ')
                }
            }
            sb.toString().take(MAX_CHUNK_CHARS)
        }

        // Warm up JIT on a small slice
        val warmupIndex = Glossary.buildIndex(glossary)
        for (i in 0 until 20) {
            Glossary.matchTerms(chunks[i], glossary)
            warmupIndex.matchTerms(chunks[i])
        }

        lateinit var legacyResults: List<List<GlossaryTerm>>
        val legacyNs = measureNanoTime {
            legacyResults = chunks.map { Glossary.matchTerms(it, glossary) }
        }

        lateinit var indexedResults: List<List<GlossaryTerm>>
        val indexedNs = measureNanoTime {
            val index = Glossary.buildIndex(glossary)
            indexedResults = chunks.map { index.matchTerms(it) }
        }

        // Verify 100% parity on all 1000 chunks
        for (i in chunks.indices) {
            assertEquals("Chunk $i mismatch", legacyResults[i], indexedResults[i])
        }

        val legacyMs = legacyNs / 1_000_000.0
        val indexedMs = indexedNs / 1_000_000.0
        val speedup = legacyMs / indexedMs.coerceAtLeast(0.001)
        println(
            "[GlossaryIndexBenchmark] 1000 chunks x $MAX_CHUNK_CHARS chars, 500 terms: " +
                "legacy=${"%.2f".format(legacyMs)}ms, indexed=${"%.2f".format(indexedMs)}ms, " +
                "speedup=${"%.1f".format(speedup)}x",
        )
        assertTrue(
            "Expected Aho-Corasick index (${"%.2f".format(indexedMs)}ms) to be significantly faster than legacy (${"%.2f".format(legacyMs)}ms)",
            speedup >= 5.0,
        )
    }
}
