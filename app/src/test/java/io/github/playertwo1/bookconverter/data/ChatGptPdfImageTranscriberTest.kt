package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

class ChatGptPdfImageTranscriberTest {

    @Test
    fun parsesFencedJsonPreservesOrderAndInvokesResumeHookPerPage() = runBlocking {
        val persisted = mutableListOf<Int>()
        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, base64 ->
                assertTrue(base64.isNotBlank())
                if (prompt.contains("página 1")) {
                    """
                    ```json
                    {
                      "blocks": [
                        {"order": 2, "text": "Segundo parágrafo."},
                        {"order": 1, "text": "A reunião começa às 9h."}
                      ],
                      "unreadableMarker": null
                    }
                    ```
                    """.trimIndent()
                } else {
                    """{"blocks":[],"unreadableMarker":"Folha borrada"}"""
                }
            },
            onPageTranscribed = { persisted += it.pageNumber },
        )

        val pages = listOf(
            PdfImagePage("p1", 1, byteArrayOf(1, 2, 3)),
            PdfImagePage("p2", 2, byteArrayOf(4, 5, 6)),
        )
        val result = transcriber.transcribePages(pages)

        assertEquals(listOf(1, 2), persisted)
        assertEquals("A reunião começa às 9h.", result[0].blocks[0].text)
        assertEquals("Segundo parágrafo.", result[0].blocks[1].text)
        assertNull(result[0].unreadableMarker)
        assertTrue(result[1].blocks.isEmpty())
        assertEquals("Folha borrada", result[1].unreadableMarker)
    }

    @Test
    fun malformedJsonIsRejected() = runBlocking {
        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, _, _ -> "Aqui está o texto sem JSON" },
        )
        try {
            transcriber.transcribePages(listOf(PdfImagePage("p1", 1, byteArrayOf(1))))
            org.junit.Assert.fail("JSON inválido deve falhar")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("JSON válido"))
        }
    }

    @Test
    fun emptyResponseWithoutMarkerIsRejected() = runBlocking {
        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, _, _ -> """{"blocks":[{"order":0,"text":"   "}],"unreadableMarker":null}""" },
        )
        try {
            transcriber.transcribePages(listOf(PdfImagePage("p1", 1, byteArrayOf(1))))
            org.junit.Assert.fail("Página vazia sem marcador deve falhar")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("sem texto"))
        }
    }

    @Test
    fun unavailableWhenDisconnected() {
        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { false },
            resolveModel = { "gpt-5" },
            callModel = { _, _, _, _ -> error("não deve chamar") },
        )
        assertFalse(transcriber.isAvailable())
    }

    @Test
    fun disconnectedSessionThrowsSignedOutWithoutCallingModel() = runBlocking {
        var calls = 0
        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { false },
            resolveModel = { "gpt-5" },
            callModel = { _, _, _, _ ->
                calls++
                """{"blocks":[{"order":0,"text":"x"}]}"""
            },
        )
        try {
            transcriber.transcribePages(listOf(PdfImagePage("p1", 1, byteArrayOf(1))))
            org.junit.Assert.fail("Sessão desconectada deve falhar com SIGNED_OUT")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.SIGNED_OUT, e.kind)
            assertEquals(0, calls)
        }
    }

    @Test
    fun cancellationStopsBeforeRemainingPagesWhilePreservingCompletedPages() = runBlocking {
        val persisted = mutableListOf<Int>()
        val called = mutableListOf<Int>()
        try {
            coroutineScope {
                val transcriber = ChatGptPdfImageTranscriber(
                    isConnected = { true },
                    resolveModel = { "gpt-5" },
                    callModel = { _, _, prompt, _ ->
                        val pageNum = if (prompt.contains("página 1")) 1 else 2
                        called += pageNum
                        """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                    },
                    onPageTranscribed = { transcript ->
                        persisted += transcript.pageNumber
                        if (transcript.pageNumber == 1) cancel("cancelado pelo usuário")
                    },
                )
                transcriber.transcribePages(
                    listOf(
                        PdfImagePage("p1", 1, byteArrayOf(1)),
                        PdfImagePage("p2", 2, byteArrayOf(2)),
                    ),
                )
            }
            org.junit.Assert.fail("Cancelamento deve interromper o lote")
        } catch (_: CancellationException) {
            assertEquals(listOf(1), called)
            assertEquals(listOf(1), persisted)
        }
    }

    @Test
    fun runsPagesConcurrentlyUpToDefaultMaxConcurrencyAndNeverExceedsLimit() = runBlocking {
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val reachedFullConcurrency = CompletableDeferred<Unit>()
        val pages = (1..8).map { n -> PdfImagePage("p$n", n, byteArrayOf(n.toByte())) }

        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                withContext(Dispatchers.Default) {
                    val current = inFlight.incrementAndGet()
                    maxInFlight.updateAndGet { prev -> maxOf(prev, current) }
                    if (current == ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY) {
                        reachedFullConcurrency.complete(Unit)
                    }
                    try {
                        withTimeout(5_000L) { reachedFullConcurrency.await() }
                        delay(20L)
                        val pageNum = extractPageNumber(prompt)
                        """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                    } finally {
                        inFlight.decrementAndGet()
                    }
                }
            },
        )

        val result = transcriber.transcribePages(pages)

        assertEquals(ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY, maxInFlight.get())
        assertEquals(pages.map { it.stableId }, result.map { it.pageId })
    }

    @Test
    fun respectsCustomMaxConcurrencyAndCoercesNonPositiveValuesToOne() = runBlocking {
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val reachedTwo = CompletableDeferred<Unit>()
        val pages = (1..6).map { n -> PdfImagePage("p$n", n, byteArrayOf(n.toByte())) }

        val customTranscriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                withContext(Dispatchers.Default) {
                    val current = inFlight.incrementAndGet()
                    maxInFlight.updateAndGet { prev -> maxOf(prev, current) }
                    if (current == 2) reachedTwo.complete(Unit)
                    try {
                        withTimeout(5_000L) { reachedTwo.await() }
                        delay(15L)
                        val pageNum = extractPageNumber(prompt)
                        """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                    } finally {
                        inFlight.decrementAndGet()
                    }
                }
            },
            maxConcurrency = 2,
        )

        val customResult = customTranscriber.transcribePages(pages)
        assertEquals(2, maxInFlight.get())
        assertEquals(pages.map { it.stableId }, customResult.map { it.pageId })

        for (invalidLimit in listOf(0, -3)) {
            val coercedInFlight = AtomicInteger(0)
            val coercedMax = AtomicInteger(0)
            val coercedTranscriber = ChatGptPdfImageTranscriber(
                isConnected = { true },
                resolveModel = { "gpt-5" },
                callModel = { _, _, prompt, _ ->
                    withContext(Dispatchers.Default) {
                        val current = coercedInFlight.incrementAndGet()
                        coercedMax.updateAndGet { prev -> maxOf(prev, current) }
                        try {
                            delay(10L)
                            val pageNum = extractPageNumber(prompt)
                            """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                        } finally {
                            coercedInFlight.decrementAndGet()
                        }
                    }
                },
                maxConcurrency = invalidLimit,
            )
            val subset = pages.take(3)
            val result = coercedTranscriber.transcribePages(subset)
            assertEquals(1, coercedMax.get())
            assertEquals(subset.map { it.stableId }, result.map { it.pageId })
        }
    }

    @Test
    fun outOfOrderResponsesPreserveExactInputPageIdOrderInWorkflow() = runBlocking {
        val pages = (1..8).map { n -> PdfImagePage("p$n", n, byteArrayOf(n.toByte())) }
        val completionOrder = Collections.synchronizedList(mutableListOf<Int>())

        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                withContext(Dispatchers.Default) {
                    val pageNum = extractPageNumber(prompt)
                    // Earlier pages sleep longer so later pages finish first
                    delay((9 - pageNum) * 25L)
                    completionOrder += pageNum
                    """{"blocks":[{"order":0,"text":"Texto página $pageNum"}]}"""
                }
            },
        )

        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(transcriber)))
        val selectedIds = pages.map { it.stableId }.toSet()
        val consent = PdfAgentConsent(
            agentId = PdfAgentId.CODEX,
            selectedPageIds = selectedIds,
            externalProcessingConfirmed = true,
            quotaUseConfirmed = true,
        )

        val transcripts = workflow.transcribe(pages, selectedIds, consent)

        assertFalse(
            "Expected out-of-order network completions, got $completionOrder",
            completionOrder == (1..8).toList(),
        )
        assertEquals(pages.map { it.stableId }, transcripts.map { it.pageId })
        assertEquals((1..8).toList(), transcripts.map { it.pageNumber })
        for (i in 0 until 8) {
            assertEquals("Texto página ${i + 1}", transcripts[i].blocks.single().text)
        }
    }

    @Test
    fun onPageTranscribedCallbacksAreSerializedUnderConcurrency() = runBlocking {
        val pages = (1..8).map { n -> PdfImagePage("p$n", n, byteArrayOf(n.toByte())) }
        val callbackInFlight = AtomicInteger(0)
        val maxCallbackInFlight = AtomicInteger(0)
        val delivered = Collections.synchronizedList(mutableListOf<Int>())

        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                withContext(Dispatchers.Default) {
                    delay(10L)
                    val pageNum = extractPageNumber(prompt)
                    """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                }
            },
            onPageTranscribed = { transcript ->
                val current = callbackInFlight.incrementAndGet()
                maxCallbackInFlight.updateAndGet { prev -> maxOf(prev, current) }
                try {
                    delay(15L)
                    delivered += transcript.pageNumber
                } finally {
                    callbackInFlight.decrementAndGet()
                }
            },
        )

        transcriber.transcribePages(pages)

        assertEquals(1, maxCallbackInFlight.get())
        assertEquals((1..8).toSet(), delivered.toSet())
        assertEquals(8, delivered.size)
    }

    @Test
    fun concurrentCancellationStopsUndispatchedPagesAndPreservesPersistedPages() = runBlocking {
        val pages = (1..8).map { n -> PdfImagePage("p$n", n, byteArrayOf(n.toByte())) }
        val called = Collections.synchronizedList(mutableListOf<Int>())
        val persisted = Collections.synchronizedList(mutableListOf<Int>())
        val page2Started = CompletableDeferred<Unit>()
        val blockPage2 = CompletableDeferred<Unit>()

        try {
            coroutineScope {
                val transcriber = ChatGptPdfImageTranscriber(
                    isConnected = { true },
                    resolveModel = { "gpt-5" },
                    callModel = { _, _, prompt, _ ->
                        withContext(Dispatchers.Default) {
                            val pageNum = extractPageNumber(prompt)
                            called += pageNum
                            when (pageNum) {
                                1 -> {
                                    withTimeout(5_000L) { page2Started.await() }
                                    """{"blocks":[{"order":0,"text":"Página 1"}]}"""
                                }
                                2 -> {
                                    page2Started.complete(Unit)
                                    blockPage2.await()
                                    """{"blocks":[{"order":0,"text":"Página 2"}]}"""
                                }
                                else -> """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                            }
                        }
                    },
                    onPageTranscribed = { transcript ->
                        persisted += transcript.pageNumber
                        if (transcript.pageNumber == 1) {
                            cancel("cancelado pelo usuário")
                        }
                    },
                    maxConcurrency = 2,
                )
                transcriber.transcribePages(pages)
            }
            org.junit.Assert.fail("Cancelamento concorrente deve interromper o lote")
        } catch (_: CancellationException) {
            assertTrue("Página 1 já concluída deve permanecer persistida", 1 in persisted)
            assertTrue(
                "Páginas não despachadas não devem ser enviadas após cancelamento: $called",
                called.all { it <= 2 },
            )
        }
    }

    @Test
    fun providerErrorFailsFastAndPreservesAlreadyPersistedPages() = runBlocking {
        val pages = (1..6).map { n -> PdfImagePage("p$n", n, byteArrayOf(n.toByte())) }
        val called = Collections.synchronizedList(mutableListOf<Int>())
        val persisted = Collections.synchronizedList(mutableListOf<Int>())
        val page1Persisted = CompletableDeferred<Unit>()

        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                withContext(Dispatchers.Default) {
                    val pageNum = extractPageNumber(prompt)
                    called += pageNum
                    when (pageNum) {
                        1 -> """{"blocks":[{"order":0,"text":"Página 1"}]}"""
                        2 -> {
                            withTimeout(5_000L) { page1Persisted.await() }
                            throw ProviderError(429, "Limite de taxa atingido", ErrorKind.RATE_LIMIT)
                        }
                        else -> {
                            delay(500L)
                            """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                        }
                    }
                }
            },
            onPageTranscribed = { transcript ->
                persisted += transcript.pageNumber
                if (transcript.pageNumber == 1) {
                    page1Persisted.complete(Unit)
                }
            },
            maxConcurrency = 2,
        )

        try {
            transcriber.transcribePages(pages)
            org.junit.Assert.fail("ProviderError deve falhar rapidamente")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.RATE_LIMIT, e.kind)
            assertEquals(listOf(1), persisted)
            assertTrue("Páginas excedentes não devem ser despachadas: $called", called.size <= 3)
        }
    }

    @Test
    fun eightPageSimulatedBatchRunsAtLeastThreeTimesFasterAtConcurrencyFour() = runBlocking {
        val pages = (1..8).map { n -> PdfImagePage("p$n", n, byteArrayOf(n.toByte())) }
        val perPageLatencyMs = 120L

        fun buildTranscriber(concurrency: Int) = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                withContext(Dispatchers.Default) {
                    delay(perPageLatencyMs)
                    val pageNum = extractPageNumber(prompt)
                    """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                }
            },
            maxConcurrency = concurrency,
        )

        val sequentialMs = measureTimeMillis {
            val result = buildTranscriber(concurrency = 1).transcribePages(pages)
            assertEquals(pages.map { it.stableId }, result.map { it.pageId })
        }
        val concurrentMs = measureTimeMillis {
            val result = buildTranscriber(concurrency = ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY)
                .transcribePages(pages)
            assertEquals(pages.map { it.stableId }, result.map { it.pageId })
        }

        val speedup = sequentialMs.toDouble() / concurrentMs.coerceAtLeast(1L).toDouble()
        println("8-page simulated benchmark: sequential=${sequentialMs}ms, concurrent(4)=${concurrentMs}ms, speedup=${"%.2f".format(speedup)}x")
        assertTrue(
            "Expected at least 3.0x speedup for 8 pages at concurrency 4 (sequential=${sequentialMs}ms, concurrent=${concurrentMs}ms, speedup=${"%.2f".format(speedup)}x)",
            speedup >= 3.0,
        )
    }

    private fun extractPageNumber(prompt: String): Int =
        Regex("página (\\d+)").find(prompt)?.groupValues?.get(1)?.toInt()
            ?: error("Prompt sem número de página: $prompt")
}
