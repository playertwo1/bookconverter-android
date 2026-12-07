package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
