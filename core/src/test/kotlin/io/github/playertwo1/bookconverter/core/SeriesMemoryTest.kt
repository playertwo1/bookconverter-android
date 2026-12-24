package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.ExtractionStatus
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.MemoryCategory
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.SeriesMemoryExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SeriesMemoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeProviderClient(
        val cannedResponse: (model: String, system: String, text: String, effort: String?) -> Translation,
    ) : ProviderClient {
        val calls = CopyOnWriteArrayList<String>()

        override fun listModels(): List<String> = listOf("fake-model")

        override fun translate(model: String, system: String, text: String, effort: String?): Translation {
            calls.add(text)
            return cannedResponse(model, system, text, effort)
        }
    }

    private fun createSyntheticEpub(
        title: String = "The Final Empire",
        chapters: List<String> = listOf("<p>Kelsier smiled as he used Allomancy to leap across the rooftops of Luthadel.</p>"),
        fileName: String = "test_book.epub",
    ): File {
        val file = tempFolder.newFile(fileName)
        val manifestItems = StringBuilder()
        val spineItems = StringBuilder()
        val chapterFiles = mutableListOf<Pair<String, String>>()

        chapters.forEachIndexed { i, content ->
            val path = "text/ch$i.xhtml"
            manifestItems.append("""<item id="c$i" href="$path" media-type="application/xhtml+xml"/>""")
            spineItems.append("""<itemref idref="c$i"/>""")
            chapterFiles.add(
                "OEBPS/$path" to """<html xmlns="http://www.w3.org/1999/xhtml"><body>$content</body></html>""",
            )
        }

        val opf = """
      <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
        <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
          <dc:title>$title</dc:title>
        </metadata>
        <manifest>
          $manifestItems
        </manifest>
        <spine>
          $spineItems
        </spine>
      </package>
        """.trimIndent()

        val zipBytes = zip(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""",
            "OEBPS/content.opf" to opf,
            *chapterFiles.toTypedArray(),
        )
        file.writeBytes(zipBytes)
        return file
    }

    private fun zip(vararg files: Pair<String, String>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((n, c) in files) {
                val entry = ZipEntry(n)
                if (n == "mimetype") {
                    entry.method = ZipEntry.STORED
                    entry.size = c.toByteArray().size.toLong()
                    entry.compressedSize = c.toByteArray().size.toLong()
                    val crc = java.util.zip.CRC32()
                    crc.update(c.toByteArray())
                    entry.crc = crc.value
                }
                z.putNextEntry(entry)
                z.write(c.toByteArray())
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    @Test
    fun extractsTermsCharactersAndPairsFromSyntheticEpub() = runBlocking {
        val epubFile = createSyntheticEpub(
            title = "Mistborn: The Final Empire",
            chapters = listOf(
                "<p>Kelsier whispered to Vin: There is always another secret.</p>",
                "<p>The Lord Ruler suppressed Allomancy among the Skaa rebellion.</p>",
            ),
        )

        val jsonOutput = """
      [
        {
          "category": "TERM",
          "source": "Allomancy",
          "target": "Alomancia",
          "notes": "Sistema de magia baseado em metais",
          "excerpt": "The Lord Ruler suppressed Allomancy"
        },
        {
          "category": "CHARACTER",
          "source": "Kelsier",
          "target": "Kelsier",
          "notes": "Líder da rebelião Skaa",
          "excerpt": "Kelsier whispered to Vin"
        },
        {
          "category": "PAIR",
          "source": "There is always another secret",
          "target": "Sempre há outro segredo",
          "notes": "Bordão icônico de Kelsier",
          "excerpt": "There is always another secret."
        }
      ]
        """.trimIndent()

        val client = FakeProviderClient { _, _, _, _ ->
            Translation(jsonOutput, "fake-model", inputTokens = 120L, outputTokens = 85L)
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = SeriesMemoryExtractor.extractFromEpub(
            epubFile = epubFile,
            sourceBookTitle = "Mistborn: The Final Empire",
            client = client,
            model = "fake-model",
            maxSamples = 2,
            onProgress = { cur, tot -> progressEvents.add(cur to tot) },
        )

        assertEquals(3, result.proposals.size)
        assertEquals(120L, result.inputTokens)
        assertEquals(85L, result.outputTokens)
        assertTrue("Deveria registrar progresso", progressEvents.isNotEmpty())

        val termProp = result.proposals.first { it.category == MemoryCategory.TERM }
        assertEquals("Allomancy", termProp.source)
        assertEquals("Alomancia", termProp.target)
        assertEquals("Sistema de magia baseado em metais", termProp.notes)
        assertEquals("Mistborn: The Final Empire", termProp.sourceBookTitle)
        assertNull(termProp.conflictWarning)

        val charProp = result.proposals.first { it.category == MemoryCategory.CHARACTER }
        assertEquals("Kelsier", charProp.source)
        assertEquals("Kelsier", charProp.target)
        assertEquals("Líder da rebelião Skaa", charProp.notes)
        assertNull(charProp.conflictWarning)

        val pairProp = result.proposals.first { it.category == MemoryCategory.PAIR }
        assertEquals("There is always another secret", pairProp.source)
        assertEquals("Sempre há outro segredo", pairProp.target)
        assertEquals("Bordão icônico de Kelsier", pairProp.notes)
        assertNull(pairProp.conflictWarning)
    }

    @Test
    fun toleratesCodeFencesAndSkipsMalformedItems() = runBlocking {
        val epubFile = createSyntheticEpub()

        val messyJson = """
      Aqui estão as propostas identificadas:
      ```json
      [
        {
          "category": "INVALID_CAT",
          "source": "Foo",
          "target": "Bar"
        },
        {
          "category": "TERM",
          "source": "",
          "target": "Vazio"
        },
        {
          "category": "TERM",
          "source": "Steel Inquisitor",
          "target": "Inquisidor de Aço",
          "notes": "Guerreiro com pregos nos olhos",
          "excerpt": "A Steel Inquisitor approached."
        },
        {
          "broken": true
        }
      ]
      ```
      Espero que ajude!
        """.trimIndent()

        val client = FakeProviderClient { _, _, _, _ ->
            Translation(messyJson, "fake-model", 50L, 30L)
        }

        val result = SeriesMemoryExtractor.extractFromEpub(
            epubFile = epubFile,
            sourceBookTitle = "The Final Empire",
            client = client,
            model = "fake-model",
        )

        assertEquals(1, result.proposals.size)
        val prop = result.proposals.first()
        assertEquals(MemoryCategory.TERM, prop.category)
        assertEquals("Steel Inquisitor", prop.source)
        assertEquals("Inquisidor de Aço", prop.target)
        assertEquals("Guerreiro com pregos nos olhos", prop.notes)
    }

    @Test
    fun detectsConflictAgainstExistingGlossary() = runBlocking {
        val epubFile = createSyntheticEpub()

        val existingGlossary = listOf(
            GlossaryTerm(source = "Allomancy", target = "Alomancia"),
            GlossaryTerm(source = "Luthadel", target = "Luthadel"),
        )

        // Proposed translation uses conflicting target for Allomancy, but identical for Luthadel
        val json = """
      [
        {
          "category": "TERM",
          "source": "Allomancy",
          "target": "Magia dos Metais",
          "excerpt": "He learned Allomancy."
        },
        {
          "category": "TERM",
          "source": "Luthadel",
          "target": "Luthadel",
          "excerpt": "Welcome to Luthadel."
        }
      ]
        """.trimIndent()

        val client = FakeProviderClient { _, _, _, _ ->
            Translation(json, "fake-model", 40L, 20L)
        }

        val result = SeriesMemoryExtractor.extractFromEpub(
            epubFile = epubFile,
            sourceBookTitle = "The Final Empire",
            client = client,
            model = "fake-model",
            existingTerms = existingGlossary,
        )

        assertEquals(2, result.proposals.size)

        val conflicting = result.proposals.first { it.source == "Allomancy" }
        assertNotNull(conflicting.conflictWarning)
        assertEquals("Conflito: já traduzido como 'Alomancia'", conflicting.conflictWarning)

        val matching = result.proposals.first { it.source == "Luthadel" }
        assertNull("Termo concordante com glossário não deve ter aviso de conflito", matching.conflictWarning)
    }

    @Test
    fun detectsConflictWithinSameExtraction() = runBlocking {
        val epubFile = createSyntheticEpub()

        // Same source "Skaa" proposed with different targets in the same extraction
        val json = """
      [
        {
          "category": "TERM",
          "source": "Skaa",
          "target": "Skaa",
          "notes": "Povo oprimido",
          "excerpt": "The Skaa worked the fields."
        },
        {
          "category": "TERM",
          "source": "Skaa",
          "target": "Escravos",
          "notes": "Classe servil",
          "excerpt": "The Skaa were treated as beasts."
        }
      ]
        """.trimIndent()

        val client = FakeProviderClient { _, _, _, _ ->
            Translation(json, "fake-model", 40L, 25L)
        }

        val result = SeriesMemoryExtractor.extractFromEpub(
            epubFile = epubFile,
            sourceBookTitle = "The Final Empire",
            client = client,
            model = "fake-model",
            existingTerms = emptyList(),
        )

        assertEquals(2, result.proposals.size)
        val first = result.proposals[0]
        val second = result.proposals[1]

        assertNull("Primeira ocorrência define o padrão inicial da extração", first.conflictWarning)
        assertNotNull("Segunda ocorrência divergente deve registrar conflito", second.conflictWarning)
        assertEquals("Conflito: já traduzido como 'Skaa'", second.conflictWarning)
    }

    @Test
    fun promptSystemPromptFormatsCharactersAndPairsCorrectly() {
        // 1. Backward compatibility: empty characters and examplePairs
        val base = Prompt.systemPrompt()
        assertEquals(Prompt.SYSTEM, base)

        val withGlossary = Prompt.systemPrompt(
            glossary = listOf(GlossaryTerm("Mistborn", "Nascido da Bruma")),
        )
        assertTrue(withGlossary.contains("Glossário obrigatório"))
        assertTrue(withGlossary.contains("- Mistborn → Nascido da Bruma"))

        // 2. Characters injection with and without notes
        val characters = listOf(
            GlossaryTerm(source = "Vin", target = "Vin", notes = "Protagonista alomântica"),
            GlossaryTerm(source = "Elend Venture", target = "Elend Venture", notes = null),
        )
        val promptWithChars = Prompt.systemPrompt(characters = characters)
        assertTrue(promptWithChars.contains("Personagens da série:\n- Vin → Vin (Protagonista alomântica)\n- Elend Venture → Elend Venture"))

        // 3. Style dialogue pairs injection
        val examplePairs = listOf(
            GlossaryTerm(source = "I am, unfortunately, the Hero of Ages.", target = "Sou, infelizmente, o Herói das Eras."),
        )
        val promptWithPairs = Prompt.systemPrompt(examplePairs = examplePairs)
        assertTrue(promptWithPairs.contains("Exemplos de estilo EN↔PT:\n- \"I am, unfortunately, the Hero of Ages.\" → \"Sou, infelizmente, o Herói das Eras.\""))

        // 4. Combined prompt with glossary, characters, examplePairs, and style notes
        val fullPrompt = Prompt.systemPrompt(
            glossary = listOf(GlossaryTerm("Allomancy", "Alomancia")),
            styleNotes = "Mantenha o tom sóbrio e épico.",
            characters = characters,
            examplePairs = examplePairs,
        )

        assertTrue(fullPrompt.contains("Glossário obrigatório (use exatamente estas traduções):"))
        assertTrue(fullPrompt.contains("- Allomancy → Alomancia"))
        assertTrue(fullPrompt.contains("Personagens da série:"))
        assertTrue(fullPrompt.contains("- Vin → Vin (Protagonista alomântica)"))
        assertTrue(fullPrompt.contains("Exemplos de estilo EN↔PT:"))
        assertTrue(fullPrompt.contains("- \"I am, unfortunately, the Hero of Ages.\" → \"Sou, infelizmente, o Herói das Eras.\""))
        assertTrue(fullPrompt.contains("Notas de estilo da série:\nMantenha o tom sóbrio e épico."))
    }

    // ---- Series-memory scan regressions (docs/bugs/series-memory-scan.md) ----

    private fun block(i: Int, text: String) = Block(0, i, "<p>$text</p>", text, "h$i")

    private val validJson = """[{"category":"TERM","source":"Allomancy","target":"Alomancia","excerpt":"Allomancy."}]"""

    private fun paragraphs(vararg sizes: Int): List<String> = sizes.mapIndexed { i, n -> "<p>" + ('a' + i % 20).toString().repeat(n) + "</p>" }

    @Test
    fun firstOversizedBlockIsTruncatedToLimit() {
        val samples = SeriesMemoryExtractor.sampleBlocks(listOf(block(0, "x".repeat(8000))), maxSamples = 4, maxCharsPerSample = 3000)
        assertEquals(1, samples.size)
        assertEquals(3000, samples[0].length)
    }

    @Test
    fun oversizedFirstBlockAmongManyIsTruncatedAndEverySampleRespectsLimit() {
        val blocks = listOf(block(0, "x".repeat(8000))) + (1..7).map { block(it, "y".repeat(900)) }
        val samples = SeriesMemoryExtractor.sampleBlocks(blocks, maxSamples = 4, maxCharsPerSample = 3000)
        assertEquals(4, samples.size)
        assertTrue(samples.all { it.length <= 3000 })
        assertEquals(3000, samples[0].length)
    }

    @Test
    fun separatorsCountTowardLimitOnShortPath() {
        // 1500 + 2 + 1500 = 3002 > 3000: must not be emitted as one sample.
        val samples = SeriesMemoryExtractor.sampleBlocks(listOf(block(0, "a".repeat(1500)), block(1, "b".repeat(1500))), 1, 3000)
        assertTrue(samples.isNotEmpty())
        assertTrue(samples.all { it.length <= 3000 })
    }

    @Test
    fun separatorsAtBoundaryExactlyFitAndOneOverSplits() {
        val fits = SeriesMemoryExtractor.sampleBlocks(listOf(block(0, "a".repeat(1499)), block(1, "b".repeat(1499))), 1, 3000)
        assertEquals(1, fits.size)
        assertEquals(3000, fits[0].length)
        val over = SeriesMemoryExtractor.sampleBlocks(listOf(block(0, "a".repeat(1500)), block(1, "b".repeat(1500))), 1, 3000)
        assertTrue(over.all { it.length <= 3000 })
    }

    @Test
    fun longPathSamplesNeverExceedLimitAndKeepUpToFourSamples() {
        val blocks = (0 until 40).map { block(it, "z".repeat(700)) }
        val samples = SeriesMemoryExtractor.sampleBlocks(blocks, 4, 3000)
        assertEquals(4, samples.size)
        assertTrue(samples.all { it.length <= 3000 })
    }

    @Test
    fun extractionOfEightThousandCharParagraphSendsBoundedChunk() = runBlocking {
        val epub = createSyntheticEpub(chapters = paragraphs(8000))
        val client = FakeProviderClient { _, _, _, _ -> Translation("[]", "fake-model", 1L, 1L) }
        SeriesMemoryExtractor.extractFromEpub(epub, "Livro", client, "fake-model")
        assertTrue(client.calls.isNotEmpty())
        // Prompt wrapper is small; the chunk itself must be capped at 3000.
        assertTrue(client.calls.all { it.length < 3000 + 300 })
    }

    @Test
    fun validEmptyArrayIsSuccessfulEmptyNotFailure() = runBlocking {
        val client = FakeProviderClient { _, _, _, _ -> Translation("[]", "fake-model", 5L, 2L) }
        val r = SeriesMemoryExtractor.extractFromEpub(createSyntheticEpub(), "Livro", client, "fake-model")
        assertEquals(ExtractionStatus.EMPTY, r.status)
        assertTrue(r.proposals.isEmpty())
        assertEquals(0, r.chunksFailed)
        assertEquals(1, r.chunksSucceeded)
    }

    @Test
    fun invalidResponseIsFailureNotEmptySuccess() = runBlocking {
        val client = FakeProviderClient { _, _, _, _ -> Translation("desculpe, não consegui", "fake-model", 5L, 2L) }
        val r = SeriesMemoryExtractor.extractFromEpub(createSyntheticEpub(), "Livro", client, "fake-model")
        assertEquals(ExtractionStatus.FAILED, r.status)
        assertEquals(0, r.chunksSucceeded)
        assertEquals(1, r.chunksFailed)
    }

    @Test
    fun allProviderCallsFailingIsFailed() = runBlocking {
        val client = FakeProviderClient { _, _, _, _ -> throw java.io.IOException("rede") }
        val r = SeriesMemoryExtractor.extractFromEpub(createSyntheticEpub(), "Livro", client, "fake-model")
        assertEquals(ExtractionStatus.FAILED, r.status)
        assertTrue(r.proposals.isEmpty())
        assertEquals(r.chunksTotal, r.chunksFailed)
    }

    @Test
    fun unreadableEpubIsDistinctFromEmpty() = runBlocking {
        val bad = tempFolder.newFile("bad.epub").also { it.writeText("não é um zip") }
        val client = FakeProviderClient { _, _, _, _ -> Translation("[]", "fake-model", 0L, 0L) }
        val r = SeriesMemoryExtractor.extractFromEpub(bad, "Livro", client, "fake-model")
        assertEquals(ExtractionStatus.UNREADABLE, r.status)
        assertTrue(client.calls.isEmpty())
    }

    @Test
    fun partialFailureKeepsValidProposals() = runBlocking {
        val epub = createSyntheticEpub(chapters = paragraphs(2000, 2000, 2000, 2000))
        val n = AtomicInteger(0)
        val client = FakeProviderClient { _, _, _, _ ->
            if (n.incrementAndGet() == 2) throw java.io.IOException("falha") else Translation(validJson, "fake-model", 1L, 1L)
        }
        val r = SeriesMemoryExtractor.extractFromEpub(epub, "Livro", client, "fake-model")
        assertEquals(ExtractionStatus.PARTIAL, r.status)
        assertEquals(1, r.chunksFailed)
        assertTrue(r.chunksSucceeded >= 1)
        assertTrue(r.proposals.isNotEmpty())
        assertEquals("Allomancy", r.proposals.first().source)
    }

    @Test
    fun cancellationDuringProviderCallPropagatesAndStopsFurtherCalls() = runBlocking {
        val epub = createSyntheticEpub(chapters = paragraphs(2000, 2000, 2000, 2000))
        val client = FakeProviderClient { _, _, _, _ -> throw CancellationException("cancelado") }
        var thrown: Throwable? = null
        try {
            SeriesMemoryExtractor.extractFromEpub(
                epubFile = epub,
                sourceBookTitle = "Livro",
                client = client,
                model = "fake-model",
                maxConcurrency = 1,
            )
        } catch (e: CancellationException) {
            thrown = e
        }
        assertNotNull("cancelamento deve propagar, não virar falha do provedor", thrown)
        assertEquals(1, client.calls.size)
    }

    @Test
    fun cancelingJobBetweenChunksStopsAnalysis() = runBlocking {
        val epub = createSyntheticEpub(chapters = paragraphs(2000, 2000, 2000, 2000))
        lateinit var job: Job
        val client = FakeProviderClient { _, _, _, _ ->
            job.cancel()
            Translation(validJson, "fake-model", 1L, 1L)
        }
        // LAZY: o corpo só começa depois de `job` estar atribuído; sem isso o cliente
        // falso podia chamar job.cancel() antes da atribuição (corrida no Dispatchers.Default).
        job = launch(kotlinx.coroutines.Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            SeriesMemoryExtractor.extractFromEpub(
                epubFile = epub,
                sourceBookTitle = "Livro",
                client = client,
                model = "fake-model",
                maxConcurrency = 1,
            )
        }
        job.start()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, client.calls.size)
    }

    @Test
    fun preservesDeterministicOrderAndConflictWarningsWhenLaterSampleFinishesFirst() = runBlocking {
        val epub = createSyntheticEpub(
            chapters = listOf(
                "<p>SAMPLE_ZERO_MARKER " + "a".repeat(2000) + "</p>",
                "<p>SAMPLE_ONE_MARKER " + "b".repeat(2000) + "</p>",
            ),
        )
        val sampleOneFinished = CountDownLatch(1)

        val client = FakeProviderClient { _, _, text, _ ->
            if (text.contains("SAMPLE_ZERO_MARKER")) {
                assertTrue("sample 1 should complete first", sampleOneFinished.await(5, TimeUnit.SECONDS))
                Translation(
                    """[{"category":"TERM","source":"Skaa","target":"Skaa","excerpt":"SAMPLE_ZERO_MARKER"}]""",
                    "fake-model",
                    inputTokens = 10L,
                    outputTokens = 5L,
                )
            } else {
                try {
                    Translation(
                        """[{"category":"TERM","source":"Skaa","target":"Escravos","excerpt":"SAMPLE_ONE_MARKER"}]""",
                        "fake-model",
                        inputTokens = 20L,
                        outputTokens = 7L,
                    )
                } finally {
                    sampleOneFinished.countDown()
                }
            }
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = SeriesMemoryExtractor.extractFromEpub(
            epubFile = epub,
            sourceBookTitle = "The Final Empire",
            client = client,
            model = "fake-model",
            maxSamples = 2,
            maxConcurrency = 2,
            onProgress = { cur, tot -> progressEvents.add(cur to tot) },
        )

        assertEquals(ExtractionStatus.SUCCESS, result.status)
        assertEquals(30L, result.inputTokens)
        assertEquals(12L, result.outputTokens)
        assertEquals(listOf(1 to 2, 2 to 2), progressEvents)
        assertEquals(2, result.proposals.size)

        val first = result.proposals[0]
        val second = result.proposals[1]
        assertEquals("Skaa", first.target)
        assertNull("First sample in book order must set the baseline target", first.conflictWarning)
        assertEquals("Escravos", second.target)
        assertEquals("Conflito: já traduzido como 'Skaa'", second.conflictWarning)
    }

    @Test
    fun runsSamplesConcurrentlyWithinBoundedConcurrencyAndAchievesSpeedup() = runBlocking {
        val epub = createSyntheticEpub(chapters = paragraphs(2000, 2000, 2000, 2000))
        val inFlight = AtomicInteger(0)
        val maxObservedInFlight = AtomicInteger(0)
        val delayMs = 200L

        val client = FakeProviderClient { _, _, _, _ ->
            val current = inFlight.incrementAndGet()
            maxObservedInFlight.accumulateAndGet(current, ::maxOf)
            try {
                Thread.sleep(delayMs)
            } finally {
                inFlight.decrementAndGet()
            }
            Translation(validJson, "fake-model", inputTokens = 10L, outputTokens = 5L)
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val startNanos = System.nanoTime()
        val result = SeriesMemoryExtractor.extractFromEpub(
            epubFile = epub,
            sourceBookTitle = "Livro",
            client = client,
            model = "fake-model",
            maxSamples = 4,
            maxConcurrency = 2,
            onProgress = { cur, tot -> progressEvents.add(cur to tot) },
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertEquals(ExtractionStatus.SUCCESS, result.status)
        assertEquals(4, result.chunksScanned)
        assertEquals(4, result.chunksTotal)
        assertEquals(4, result.chunksSucceeded)
        assertEquals(0, result.chunksFailed)
        assertEquals(40L, result.inputTokens)
        assertEquals(20L, result.outputTokens)
        assertEquals(listOf(1 to 4, 2 to 4, 3 to 4, 4 to 4), progressEvents)
        assertEquals("Concurrency must be bounded to maxConcurrency=2", 2, maxObservedInFlight.get())
        assertTrue(
            "Expected 4 x ${delayMs}ms samples with maxConcurrency=2 to finish faster than sequential (${4 * delayMs}ms), took ${elapsedMs}ms",
            elapsedMs < 4 * delayMs - 100L,
        )
    }

    @Test
    fun nonPositiveMaxConcurrencyCoercesToOne() = runBlocking {
        val epub = createSyntheticEpub(chapters = paragraphs(2000, 2000))
        val inFlight = AtomicInteger(0)
        val maxObservedInFlight = AtomicInteger(0)

        val client = FakeProviderClient { _, _, _, _ ->
            val current = inFlight.incrementAndGet()
            maxObservedInFlight.accumulateAndGet(current, ::maxOf)
            try {
                Thread.sleep(25L)
            } finally {
                inFlight.decrementAndGet()
            }
            Translation(validJson, "fake-model", inputTokens = 5L, outputTokens = 3L)
        }

        val result = SeriesMemoryExtractor.extractFromEpub(
            epubFile = epub,
            sourceBookTitle = "Livro",
            client = client,
            model = "fake-model",
            maxSamples = 2,
            maxConcurrency = 0,
        )

        assertEquals(ExtractionStatus.SUCCESS, result.status)
        assertEquals(2, result.chunksSucceeded)
        assertEquals(1, maxObservedInFlight.get())
    }

    @Test
    fun twentyChapterEpubParsesAtMostFourSpineDocuments() = runBlocking {
        val chapters = (0 until 20).map { i ->
            "<p>CH_${i}_START " + "w".repeat(1600) + "</p><p>CH_${i}_SECOND " + "z".repeat(1600) + "</p>"
        }
        val epub = createSyntheticEpub(chapters = chapters)
        val parsedPaths = CopyOnWriteArrayList<String>()
        val markerRegex = Regex("""CH_\d+_START""")
        val client = FakeProviderClient { _, _, text, _ ->
            val marker = markerRegex.find(text)?.value ?: "UNKNOWN"
            Translation(
                """[{"category":"TERM","source":"$marker","target":"$marker","excerpt":"$marker"}]""",
                "fake-model",
                10L,
                5L,
            )
        }

        Epub.spineParseHook = { path -> parsedPaths.add(path) }
        val result = try {
            SeriesMemoryExtractor.extractFromEpub(
                epubFile = epub,
                sourceBookTitle = "Livro Longo",
                client = client,
                model = "fake-model",
                maxSamples = 4,
                maxConcurrency = 1,
            )
        } finally {
            Epub.spineParseHook = null
        }

        assertEquals(ExtractionStatus.SUCCESS, result.status)
        assertEquals(4, result.chunksTotal)
        assertEquals(4, result.chunksSucceeded)
        assertEquals("Should parse only 1 spine entry per bucket", 4, parsedPaths.size)
        assertEquals(
            listOf("OEBPS/text/ch0.xhtml", "OEBPS/text/ch5.xhtml", "OEBPS/text/ch10.xhtml", "OEBPS/text/ch15.xhtml"),
            parsedPaths,
        )
        assertEquals(4, client.calls.size)
        assertEquals(
            listOf("CH_0_START", "CH_5_START", "CH_10_START", "CH_15_START"),
            result.proposals.map { it.source },
        )
        assertTrue("Each sample must stay bounded by MAX_CHARS_PER_SAMPLE", client.calls.all { it.length < SeriesMemoryExtractor.MAX_CHARS_PER_SAMPLE + 300 })
    }

    @Test
    fun bucketSkipsBlankCoverAndImageOnlySpineEntries() = runBlocking {
        val chapters = (0 until 20).map { i ->
            when (i) {
                0 -> """<div><img src="cover.jpg" alt="Cover"/></div>"""
                1 -> "<p>   </p>"
                5 -> "<p></p>"
                else -> "<p>BUCKET_TEXT_$i " + "a".repeat(200) + "</p>"
            }
        }
        val epub = createSyntheticEpub(chapters = chapters)
        val parsedPaths = CopyOnWriteArrayList<String>()
        val markerRegex = Regex("""BUCKET_TEXT_\d+""")
        val client = FakeProviderClient { _, _, text, _ ->
            val marker = markerRegex.find(text)?.value ?: "UNKNOWN"
            Translation(
                """[{"category":"TERM","source":"$marker","target":"$marker","excerpt":"$marker"}]""",
                "fake-model",
                10L,
                5L,
            )
        }

        Epub.spineParseHook = { path -> parsedPaths.add(path) }
        val result = try {
            SeriesMemoryExtractor.extractFromEpub(
                epubFile = epub,
                sourceBookTitle = "Livro com Capa",
                client = client,
                model = "fake-model",
                maxSamples = 4,
                maxConcurrency = 1,
            )
        } finally {
            Epub.spineParseHook = null
        }

        assertEquals(ExtractionStatus.SUCCESS, result.status)
        assertEquals(4, result.chunksTotal)
        assertEquals(
            listOf(
                "OEBPS/text/ch0.xhtml",
                "OEBPS/text/ch1.xhtml",
                "OEBPS/text/ch2.xhtml",
                "OEBPS/text/ch5.xhtml",
                "OEBPS/text/ch6.xhtml",
                "OEBPS/text/ch10.xhtml",
                "OEBPS/text/ch15.xhtml",
            ),
            parsedPaths,
        )
        assertEquals(4, client.calls.size)
        assertEquals(
            listOf("BUCKET_TEXT_2", "BUCKET_TEXT_6", "BUCKET_TEXT_10", "BUCKET_TEXT_15"),
            result.proposals.map { it.source },
        )
    }

    @Test
    fun shortBookAndSingleChapterPreserveSamplingLimits() = runBlocking {
        val singleChapterEpub = createSyntheticEpub(
            chapters = listOf(
                (0 until 12).joinToString("") { i -> "<p>PARA_$i " + "x".repeat(900) + "</p>" },
            ),
            fileName = "single_chapter.epub",
        )
        val samples = Epub.open(singleChapterEpub).use { epub ->
            SeriesMemoryExtractor.sampleEpub(epub, maxSamples = 4, maxCharsPerSample = 3000)
        }
        assertEquals(4, samples.size)
        assertTrue(samples.all { it.length <= 3000 })

        val shortTwoChapterEpub = createSyntheticEpub(
            chapters = listOf(
                "<p>" + "a".repeat(1499) + "</p>",
                "<p>" + "b".repeat(1499) + "</p>",
            ),
            fileName = "short_two_chapter.epub",
        )
        val shortSamples = Epub.open(shortTwoChapterEpub).use { epub ->
            SeriesMemoryExtractor.sampleEpub(epub, maxSamples = 4, maxCharsPerSample = 3000)
        }
        assertEquals(1, shortSamples.size)
        assertEquals(3000, shortSamples[0].length)
    }

    @Test
    fun zeroMaxSamplesStillReportsUnreadableForCorruptArchiveAndNoTextForValidEpub() = runBlocking {
        val bad = tempFolder.newFile("bad_zero.epub").also { it.writeText("not a zip") }
        val client = FakeProviderClient { _, _, _, _ -> Translation(validJson, "fake-model", 1L, 1L) }

        val badResult = SeriesMemoryExtractor.extractFromEpub(
            epubFile = bad,
            sourceBookTitle = "Corrupto",
            client = client,
            model = "fake-model",
            maxSamples = 0,
        )
        assertEquals(ExtractionStatus.UNREADABLE, badResult.status)

        val valid = createSyntheticEpub(chapters = (0 until 10).map { "<p>Chapter $it</p>" })
        val parsedPaths = CopyOnWriteArrayList<String>()
        Epub.spineParseHook = { path -> parsedPaths.add(path) }
        val validResult = try {
            SeriesMemoryExtractor.extractFromEpub(
                epubFile = valid,
                sourceBookTitle = "Válido",
                client = client,
                model = "fake-model",
                maxSamples = 0,
            )
        } finally {
            Epub.spineParseHook = null
        }

        assertEquals(ExtractionStatus.NO_TEXT, validResult.status)
        assertTrue("maxSamples=0 should not parse any spine entries", parsedPaths.isEmpty())
        assertTrue(client.calls.isEmpty())
    }
}
