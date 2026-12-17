package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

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

    private fun currentThreadBaseName(): String = Thread.currentThread().name.substringBefore(" @")

    private fun singleThreadDispatcher(threadName: String) =
        Executors.newSingleThreadExecutor { runnable ->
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
}
