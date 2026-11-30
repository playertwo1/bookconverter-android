package io.github.playertwo1.bookconverter.ui.series

import io.github.playertwo1.bookconverter.core.translate.ExtractionResult
import io.github.playertwo1.bookconverter.core.translate.ExtractionStatus
import io.github.playertwo1.bookconverter.core.translate.MemoryCategory
import io.github.playertwo1.bookconverter.core.translate.MemoryProposal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesMemoryMessageTest {
    private val proposal = MemoryProposal(MemoryCategory.TERM, "a", "b", null, "e", "Livro")

    private fun result(
        status: ExtractionStatus,
        proposals: List<MemoryProposal> = emptyList(),
        total: Int = 4,
        failed: Int = 0,
    ) = ExtractionResult(proposals, 10, 5, total, total, total - failed, failed, status)

    @Test
    fun noProposalMessageOnlyForValidEmptyAnalysis() {
        assertTrue(buildMemoryExtractionMessage(result(ExtractionStatus.EMPTY), "L").startsWith("Nenhuma proposta"))
    }

    @Test
    fun failureStatesAreErrorsNotNoProposal() {
        for (st in listOf(ExtractionStatus.FAILED, ExtractionStatus.UNREADABLE, ExtractionStatus.NO_TEXT)) {
            val m = buildMemoryExtractionMessage(result(st, failed = 4), "L")
            assertTrue(m, m.startsWith("Erro ao extrair memória"))
            assertFalse(m.contains("Nenhuma proposta"))
        }
    }

    @Test
    fun partialMentionsPartialAndKeptProposals() {
        val m = buildMemoryExtractionMessage(result(ExtractionStatus.PARTIAL, listOf(proposal), failed = 1), "L")
        assertTrue(m, m.contains("parcial"))
        assertTrue(m, m.contains("1 de 4"))
        assertTrue(m, m.contains("1 proposta"))
    }

    @Test
    fun successReportsCount() {
        val m = buildMemoryExtractionMessage(result(ExtractionStatus.SUCCESS, listOf(proposal)), "L")
        assertTrue(m, m.startsWith("Memória extraída: 1 proposta"))
    }
}
