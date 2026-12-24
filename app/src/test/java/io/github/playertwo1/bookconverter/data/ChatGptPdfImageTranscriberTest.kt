package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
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
            maxConcurrency = 1,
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
                    maxConcurrency = 1,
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
    fun transcribePagesOffloadsEncodingParsingModelResolutionAndCallModelWhileCallbackRunsOnCaller() = runBlocking {
        val mainDispatcher = singleThreadDispatcher("test-main")
        val ioDispatcher = singleThreadDispatcher("test-io")
        val defaultDispatcher = singleThreadDispatcher("test-default")
        try {
            val resolveThreads = mutableListOf<String>()
            val encodeThreads = mutableListOf<String>()
            val callThreads = mutableListOf<String>()
            val parseThreads = mutableListOf<String>()
            val callbackThreads = mutableListOf<String>()

            val transcriber = ChatGptPdfImageTranscriber(
                isConnected = { true },
                resolveModel = {
                    resolveThreads += currentThreadBaseName()
                    "gpt-5"
                },
                callModel = { _, _, prompt, base64 ->
                    callThreads += currentThreadBaseName()
                    assertTrue(base64.isNotBlank())
                    val pageNum = if (prompt.contains("página 1")) 1 else 2
                    """{"blocks":[{"order":0,"text":"Página $pageNum"}],"unreadableMarker":null}"""
                },
                onPageTranscribed = {
                    callbackThreads += currentThreadBaseName()
                },
                ioDispatcher = ioDispatcher,
                defaultDispatcher = defaultDispatcher,
            ).apply {
                encodeBase64 = { bytes ->
                    encodeThreads += currentThreadBaseName()
                    Base64.getEncoder().encodeToString(bytes)
                }
                parsePage = { page, raw ->
                    parseThreads += currentThreadBaseName()
                    ChatGptPdfImageTranscriber.parsePageResponse(page, raw)
                }
            }

            val result = withContext(mainDispatcher) {
                val callerThread = currentThreadBaseName()
                assertEquals("test-main", callerThread)
                transcriber.transcribePages(
                    listOf(
                        PdfImagePage("p1", 1, byteArrayOf(1, 2, 3)),
                        PdfImagePage("p2", 2, byteArrayOf(4, 5, 6)),
                    ),
                )
            }

            assertEquals(listOf(1, 2), result.map { it.pageNumber })
            assertEquals(listOf("test-io"), resolveThreads)
            assertEquals(listOf("test-default", "test-default"), encodeThreads)
            assertEquals(listOf("test-io", "test-io"), callThreads)
            assertEquals(listOf("test-default", "test-default"), parseThreads)
            assertEquals(listOf("test-main", "test-main"), callbackThreads)
            assertNotEquals("test-main", resolveThreads.single())
            assertTrue(encodeThreads.all { it != "test-main" })
            assertTrue(parseThreads.all { it != "test-main" })
            assertTrue(callThreads.all { it != "test-main" })
        } finally {
            mainDispatcher.close()
            ioDispatcher.close()
            defaultDispatcher.close()
        }
    }

    @Test
    fun defaultBase64AndParsingDispatchToDefaultDispatcherWithoutTestHooks() = runBlocking {
        val mainDispatcher = singleThreadDispatcher("test-main")
        val ioBacking = singleThreadDispatcher("test-io")
        val defaultBacking = singleThreadDispatcher("test-default")
        val countingIo = CountingDispatcher(ioBacking)
        val countingDefault = CountingDispatcher(defaultBacking)
        try {
            val callbackThreads = mutableListOf<String>()
            val transcriber = ChatGptPdfImageTranscriber(
                isConnected = { true },
                resolveModel = { "gpt-5" },
                callModel = { _, _, prompt, _ ->
                    val pageNum = if (prompt.contains("página 1")) 1 else 2
                    """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                },
                onPageTranscribed = { callbackThreads += currentThreadBaseName() },
                ioDispatcher = countingIo,
                defaultDispatcher = countingDefault,
            )

            val result = withContext(mainDispatcher) {
                transcriber.transcribePages(
                    listOf(
                        PdfImagePage("p1", 1, byteArrayOf(10, 20, 30)),
                        PdfImagePage("p2", 2, byteArrayOf(40, 50, 60)),
                    ),
                )
            }

            assertEquals(listOf("Página 1", "Página 2"), result.map { it.blocks.single().text })
            assertEquals(4, countingDefault.dispatches.get())
            assertEquals(3, countingIo.dispatches.get())
            assertEquals(listOf("test-main", "test-main"), callbackThreads)
        } finally {
            mainDispatcher.close()
            ioBacking.close()
            defaultBacking.close()
        }
    }

    @Test
    fun createFallbackListsModelsOnIoDispatcherWhenSelectedAndSavedModelsAreUnset() = runBlocking {
        val mainDispatcher = singleThreadDispatcher("test-main")
        val ioDispatcher = singleThreadDispatcher("test-io")
        val defaultDispatcher = singleThreadDispatcher("test-default")
        try {
            val listModelsThreads = mutableListOf<String>()
            val transcribeThreads = mutableListOf<String>()
            val callbackThreads = mutableListOf<String>()
            var savedModel: String? = null
            var usedModel: String? = null

            val transcriber = ChatGptPdfImageTranscriber.createWithDependencies(
                isConnected = { true },
                selectedModel = null,
                savedModel = { savedModel },
                saveLastModel = { savedModel = it },
                listModels = {
                    listModelsThreads += currentThreadBaseName()
                    listOf("text-embedding-3-large", "gpt-5")
                },
                transcribeImage = { model, _, _, _ ->
                    transcribeThreads += currentThreadBaseName()
                    usedModel = model
                    """{"blocks":[{"order":0,"text":"Texto descoberto"}]}"""
                },
                onPageTranscribed = { callbackThreads += currentThreadBaseName() },
                ioDispatcher = ioDispatcher,
                defaultDispatcher = defaultDispatcher,
            )

            val result = withContext(mainDispatcher) {
                transcriber.transcribePages(listOf(PdfImagePage("p1", 1, byteArrayOf(1, 2, 3))))
            }

            assertEquals("gpt-5", savedModel)
            assertEquals("gpt-5", usedModel)
            assertEquals("Texto descoberto", result.single().blocks.single().text)
            assertEquals(listOf("test-io"), listModelsThreads)
            assertEquals(listOf("test-io"), transcribeThreads)
            assertEquals(listOf("test-main"), callbackThreads)
        } finally {
            mainDispatcher.close()
            ioDispatcher.close()
            defaultDispatcher.close()
        }
    }

    @Test
    fun createFallbackThrowsWhenModelDiscoveryFailsOffMainThread() = runBlocking {
        val mainDispatcher = singleThreadDispatcher("test-main")
        val ioDispatcher = singleThreadDispatcher("test-io")
        val defaultDispatcher = singleThreadDispatcher("test-default")
        try {
            val listModelsThreads = mutableListOf<String>()
            val transcriber = ChatGptPdfImageTranscriber.createWithDependencies(
                isConnected = { true },
                selectedModel = null,
                savedModel = { null },
                saveLastModel = { error("não deve salvar modelo em falha") },
                listModels = {
                    listModelsThreads += currentThreadBaseName()
                    throw RuntimeException("falha de rede")
                },
                transcribeImage = { _, _, _, _ -> error("não deve chamar transcribeImage") },
                ioDispatcher = ioDispatcher,
                defaultDispatcher = defaultDispatcher,
            )

            try {
                withContext(mainDispatcher) {
                    transcriber.transcribePages(listOf(PdfImagePage("p1", 1, byteArrayOf(1))))
                }
                org.junit.Assert.fail("Descoberta de modelos com erro deve falhar")
            } catch (e: IllegalStateException) {
                assertTrue(e.message.orEmpty().contains("Nenhum modelo"))
                assertEquals(listOf("test-io"), listModelsThreads)
            }
        } finally {
            mainDispatcher.close()
            ioDispatcher.close()
            defaultDispatcher.close()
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
        val perPageLatencyMs = 200L

        fun buildTranscriber(concurrency: Int, latencyMs: Long = perPageLatencyMs) = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                withContext(Dispatchers.Default) {
                    delay(latencyMs)
                    val pageNum = extractPageNumber(prompt)
                    """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                }
            },
            maxConcurrency = concurrency,
        )

        // Warm up Dispatchers.Default worker threads before measuring concurrent speedup
        buildTranscriber(
            concurrency = ChatGptPdfImageTranscriber.DEFAULT_MAX_CONCURRENCY,
            latencyMs = 1L,
        ).transcribePages(pages)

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

    @Test
    fun transcribeLazyPagesRendersOnDemandIsolatesPerPageFailuresAndAbortsOnSignedOut() = runBlocking {
        val renderedPages = Collections.synchronizedList(mutableListOf<Int>())
        val succeededPages = Collections.synchronizedList(mutableListOf<Int>())
        val failedPages = Collections.synchronizedList(mutableListOf<Pair<Int, String>>())
        val transcriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, prompt, _ ->
                val pageNum = extractPageNumber(prompt)
                if (pageNum == 2) {
                    "not-json"
                } else {
                    """{"blocks":[{"order":0,"text":"Página $pageNum"}]}"""
                }
            },
            onPageTranscribed = { succeededPages += it.pageNumber },
            onPageFailed = { _, pageNum, msg -> failedPages += pageNum to msg },
            maxConcurrency = 2,
        )

        val descriptors = (1..3).map { PdfPageDescriptor("p$it", it) }
        val outcomes = transcriber.transcribeLazyPages(descriptors) { desc ->
            renderedPages += desc.pageNumber
            byteArrayOf(desc.pageNumber.toByte())
        }

        assertEquals(setOf(1, 2, 3), renderedPages.toSet())
        assertEquals(3, outcomes.size)
        assertTrue(outcomes[0] is PdfPageTranscriptionOutcome.Success)
        assertTrue(outcomes[1] is PdfPageTranscriptionOutcome.Failure)
        assertTrue(outcomes[2] is PdfPageTranscriptionOutcome.Success)
        assertEquals(setOf(1, 3), succeededPages.toSet())
        assertEquals(1, failedPages.size)
        assertEquals(2, failedPages.single().first)

        // SIGNED_OUT must abort the batch with ProviderError rather than isolating as Failure
        val signedOutTranscriber = ChatGptPdfImageTranscriber(
            isConnected = { true },
            resolveModel = { "gpt-5" },
            callModel = { _, _, _, _ ->
                throw ProviderError(401, "Sessão expirada", ErrorKind.SIGNED_OUT)
            },
            maxConcurrency = 2,
        )
        try {
            signedOutTranscriber.transcribeLazyPages(descriptors) { byteArrayOf(1) }
            org.junit.Assert.fail("SIGNED_OUT deve abortar o lote")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.SIGNED_OUT, e.kind)
        }
    }

    private fun currentThreadBaseName(): String = Thread.currentThread().name.substringBefore(" @")

    private fun singleThreadDispatcher(threadName: String) = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, threadName).apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private class CountingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val dispatches = AtomicInteger(0)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches.incrementAndGet()
            delegate.dispatch(context, block)
        }
    }

    private fun extractPageNumber(prompt: String): Int = Regex("página (\\d+)").find(prompt)?.groupValues?.get(1)?.toInt()
        ?: error("Prompt sem número de página: $prompt")
}
