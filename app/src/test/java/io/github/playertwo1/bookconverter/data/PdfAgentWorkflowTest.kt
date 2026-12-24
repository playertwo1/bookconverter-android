package io.github.playertwo1.bookconverter.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfAgentWorkflowTest {
    private fun page(number: Int) = PdfImagePage("page-$number", number, byteArrayOf(1, 2, 3))

    private class FakeTranscriber(
        private val response: (List<PdfImagePage>) -> List<PdfPageTranscript>,
    ) : PdfImageTranscriber {
        override val id = PdfAgentId.CODEX
        override val acceptsImageInput = true
        var calls = 0
        var sent: List<PdfImagePage> = emptyList()
        override fun isAvailable() = true
        override suspend fun transcribePages(pages: List<PdfImagePage>): List<PdfPageTranscript> {
            calls++
            sent = pages
            return response(pages)
        }
    }

    private fun approval(vararg ids: String) = PdfAgentConsent(
        agentId = PdfAgentId.CODEX,
        selectedPageIds = ids.toSet(),
        externalProcessingConfirmed = true,
        quotaUseConfirmed = true,
    )

    @Test
    fun deniedConsentMakesZeroCalls() = runBlocking {
        val agent = FakeTranscriber { emptyList() }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        try {
            workflow.transcribe(listOf(page(1)), setOf("page-1"), null)
            org.junit.Assert.fail("Consentimento ausente deve bloquear envio")
        } catch (_: SecurityException) {
            assertEquals(0, agent.calls)
        }
    }

    @Test
    fun adapterReceivesOnlyTheExplicitlySelectedPages() = runBlocking {
        val agent = FakeTranscriber { selected ->
            selected.map { page ->
                PdfPageTranscript(page.stableId, page.pageNumber, listOf(PdfTranscriptBlock("${page.stableId}-0", 0, "Texto ${page.pageNumber}")))
            }
        }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        val result = workflow.transcribe(listOf(page(1), page(2), page(3)), setOf("page-2"), approval("page-2"))

        assertEquals(listOf("page-2"), agent.sent.map { it.stableId })
        assertEquals(listOf(2), result.map { it.pageNumber })
        assertEquals("Texto 2", result.single().blocks.single().text)
    }

    @Test
    fun incompleteResponseIsRejectedBeforeItCanReachPdfExport() = runBlocking {
        val agent = FakeTranscriber { selected ->
            selected.take(1).map { page ->
                PdfPageTranscript(page.stableId, page.pageNumber, listOf(PdfTranscriptBlock("block-${page.stableId}", 0, "Texto")))
            }
        }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        try {
            workflow.transcribe(listOf(page(1), page(2)), setOf("page-1", "page-2"), approval("page-1", "page-2"))
            org.junit.Assert.fail("Resposta incompleta deve ser recusada")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("omitiu, acrescentou ou reordenou páginas"))
        }
    }

    @Test
    fun emptyTranscriptWithoutUnreadableMarkerIsRejected() = runBlocking {
        val agent = FakeTranscriber { selected ->
            selected.map { PdfPageTranscript(it.stableId, it.pageNumber, emptyList()) }
        }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        try {
            workflow.transcribe(listOf(page(1)), setOf("page-1"), approval("page-1"))
            org.junit.Assert.fail("Uma página vazia precisa de marcador explícito")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("sem texto nem indicação"))
        }
    }

    @Test
    fun selectedImageValidationDoesNotRequireBytesForUnselectedPages() = runBlocking {
        val agent = FakeTranscriber { selected ->
            selected.map { page ->
                PdfPageTranscript(page.stableId, page.pageNumber, listOf(PdfTranscriptBlock("block", 0, "Texto")))
            }
        }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        val result = workflow.transcribe(listOf(page(1), PdfImagePage("page-2", 2, byteArrayOf())), setOf("page-1"), approval("page-1"))
        assertEquals(listOf("page-1"), result.map { it.pageId })
    }

    @Test
    fun unavailableAgentIsRejectedWithZeroCalls() = runBlocking {
        var calls = 0
        val offlineAgent = object : PdfImageTranscriber {
            override val id = PdfAgentId.CODEX
            override val acceptsImageInput = true
            override fun isAvailable() = false
            override suspend fun transcribePages(pages: List<PdfImagePage>): List<PdfPageTranscript> {
                calls++
                return emptyList()
            }
        }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(offlineAgent)))
        try {
            workflow.transcribe(listOf(page(1)), setOf("page-1"), approval("page-1"))
            org.junit.Assert.fail("Agente indisponível deve ser recusado")
        } catch (error: IllegalStateException) {
            assertTrue(error.message.orEmpty().contains("indisponível"))
            assertEquals(0, calls)
        }
    }

    @Test
    fun partialConsentRefusesSendWithZeroCalls() = runBlocking {
        val agent = FakeTranscriber { emptyList() }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        val partial = PdfAgentConsent(
            agentId = PdfAgentId.CODEX,
            selectedPageIds = setOf("page-1"),
            externalProcessingConfirmed = true,
            quotaUseConfirmed = false,
        )
        try {
            workflow.transcribe(listOf(page(1)), setOf("page-1"), partial)
            org.junit.Assert.fail("Consentimento parcial deve bloquear envio")
        } catch (_: IllegalArgumentException) {
            assertEquals(0, agent.calls)
        }
    }

    @Test
    fun repeatedPageInAgentResponseIsRejected() = runBlocking {
        val agent = FakeTranscriber { selected ->
            val first = selected.first()
            listOf(
                PdfPageTranscript(first.stableId, first.pageNumber, listOf(PdfTranscriptBlock("b0", 0, "A"))),
                PdfPageTranscript(first.stableId, first.pageNumber, listOf(PdfTranscriptBlock("b1", 0, "B"))),
            )
        }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        try {
            workflow.transcribe(listOf(page(1), page(2)), setOf("page-1", "page-2"), approval("page-1", "page-2"))
            org.junit.Assert.fail("Página repetida deve ser recusada")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("repetiu uma página"))
        }
    }

    @Test
    fun reviewedPagesSortsPagesAndBlocksAndPreservesUnreadableMarkers() {
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry())
        val reviewed = workflow.reviewedPages(
            listOf(
                PdfPageTranscript(
                    pageId = "page-2",
                    pageNumber = 2,
                    blocks = listOf(
                        PdfTranscriptBlock("b1", 1, "Linha 2"),
                        PdfTranscriptBlock("b0", 0, "Linha 1"),
                    ),
                    unreadableMarker = "Rodapé borrado",
                ),
                PdfPageTranscript(
                    pageId = "page-1",
                    pageNumber = 1,
                    blocks = listOf(PdfTranscriptBlock("b0", 0, "A reunião começa às 9h.")),
                ),
            ),
        )
        assertEquals(listOf(1, 2), reviewed.map { it.sourcePage })
        assertEquals("A reunião começa às 9h.", reviewed[0].text)
        assertEquals("Linha 1\n\nLinha 2", reviewed[1].text)
        assertEquals("Rodapé borrado", reviewed[1].unreadableMarker)
    }

    @Test
    fun transcribeStreamingValidatesConsentBeforeRenderingAnyPage() = runBlocking {
        var renderCalls = 0
        val agent = FakeTranscriber { emptyList() }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        val descriptors = listOf(PdfPageDescriptor("page-1", 1))
        try {
            workflow.transcribeStreaming(descriptors, setOf("page-1"), null) {
                renderCalls++
                byteArrayOf(1, 2, 3)
            }
            org.junit.Assert.fail("Consentimento ausente deve bloquear renderização")
        } catch (_: SecurityException) {
            assertEquals(0, renderCalls)
            assertEquals(0, agent.calls)
        }
    }

    @Test
    fun transcribeStreamingPreservesPerPageFailureOutcomesAndEnforcesByteLimits() = runBlocking {
        val mixedAgent = object : PdfImageTranscriber {
            override val id = PdfAgentId.CODEX
            override val acceptsImageInput = true
            override fun isAvailable() = true
            override suspend fun transcribePages(pages: List<PdfImagePage>): List<PdfPageTranscript> = emptyList()
            override suspend fun transcribeLazyPages(
                pages: List<PdfPageDescriptor>,
                renderPage: suspend (PdfPageDescriptor) -> ByteArray,
            ): List<PdfPageTranscriptionOutcome> = pages.map { desc ->
                renderPage(desc)
                if (desc.pageNumber == 2) {
                    PdfPageTranscriptionOutcome.Failure(desc.stableId, desc.pageNumber, "JSON inválido")
                } else {
                    PdfPageTranscriptionOutcome.Success(
                        PdfPageTranscript(desc.stableId, desc.pageNumber, listOf(PdfTranscriptBlock("b0", 0, "Texto ${desc.pageNumber}"))),
                    )
                }
            }
        }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(mixedAgent)))
        val descriptors = listOf(PdfPageDescriptor("page-1", 1), PdfPageDescriptor("page-2", 2))
        val outcomes = workflow.transcribeStreaming(
            pages = descriptors,
            selectedPageIds = setOf("page-1", "page-2"),
            consent = approval("page-1", "page-2"),
            enforceBatchByteLimit = false,
        ) { byteArrayOf(1, 2, 3) }

        assertEquals(2, outcomes.size)
        assertTrue(outcomes[0] is PdfPageTranscriptionOutcome.Success)
        assertTrue(outcomes[1] is PdfPageTranscriptionOutcome.Failure)
        assertEquals("JSON inválido", (outcomes[1] as PdfPageTranscriptionOutcome.Failure).message)
    }
}
