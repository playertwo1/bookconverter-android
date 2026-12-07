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
        val agent = FakeTranscriber { selected -> selected.map { page ->
            PdfPageTranscript(page.stableId, page.pageNumber, listOf(PdfTranscriptBlock("${page.stableId}-0", 0, "Texto ${page.pageNumber}")))
        } }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        val result = workflow.transcribe(listOf(page(1), page(2), page(3)), setOf("page-2"), approval("page-2"))

        assertEquals(listOf("page-2"), agent.sent.map { it.stableId })
        assertEquals(listOf(2), result.map { it.pageNumber })
        assertEquals("Texto 2", result.single().blocks.single().text)
    }

    @Test
    fun incompleteResponseIsRejectedBeforeItCanReachPdfExport() = runBlocking {
        val agent = FakeTranscriber { selected -> selected.take(1).map { page ->
            PdfPageTranscript(page.stableId, page.pageNumber, listOf(PdfTranscriptBlock("block-${page.stableId}", 0, "Texto")))
        } }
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
        val agent = FakeTranscriber { selected -> selected.map { page ->
            PdfPageTranscript(page.stableId, page.pageNumber, listOf(PdfTranscriptBlock("block", 0, "Texto")))
        } }
        val workflow = PdfTranscriptionWorkflow(PdfAgentRegistry(listOf(agent)))
        val result = workflow.transcribe(listOf(page(1), PdfImagePage("page-2", 2, byteArrayOf())), setOf("page-1"), approval("page-1"))
        assertEquals(listOf("page-1"), result.map { it.pageId })
    }
}
