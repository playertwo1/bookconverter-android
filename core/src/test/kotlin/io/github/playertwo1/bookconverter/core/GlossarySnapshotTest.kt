package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.ChunkStatus
import io.github.playertwo1.bookconverter.core.translate.Effort
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.JobOutcome
import io.github.playertwo1.bookconverter.core.translate.JobProgress
import io.github.playertwo1.bookconverter.core.translate.JobStatus
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.StoredChunk
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.core.translate.TranslationStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossarySnapshotTest {
    @Test
    fun snapshotRestoresLeadingHashAndMatchesTheSourceText() {
        val term = GlossaryTerm("#Capítulo", "Chapter", notes = "não incluir no trabalho")
        val snapshot = Glossary.serializeSnapshot(listOf(term))
        val restored = Glossary.parseSnapshot(snapshot)

        assertEquals("#Capítulo → Chapter", snapshot)
        assertEquals(listOf(GlossaryTerm("#Capítulo", "Chapter")), restored)
        assertEquals(restored, Glossary.matchTerms("Leia #Capítulo agora.", restored))
    }

    @Test
    fun leadingHashSurvivesSnapshotAndReachesTranslationPromptRules() = runBlocking {
        val registered = listOf(GlossaryTerm("#Capítulo", "Chapter", notes = "nota interna"))
        val snapshot = Glossary.serializeSnapshot(registered)
        val restored = Glossary.parseSnapshot(snapshot)

        val chunks = mutableListOf(
            StoredChunk(1L, 0, 1, "⟦1⟧\n<p>#Capítulo 1: O início</p>", 0) to ChunkStatus.PENDING,
            StoredChunk(2L, 1, 1, "⟦1⟧\n<p>Outro trecho sem o termo.</p>", 0) to ChunkStatus.PENDING,
        )
        val store = object : TranslationStore {
            override suspend fun reconcileInProgress(jobId: Long) = Unit
            override suspend fun nextPendingChunk(jobId: Long): StoredChunk? = chunks.firstOrNull { it.second == ChunkStatus.PENDING }?.first
            override suspend fun markChunkInProgress(chunkId: Long) {
                val i = chunks.indexOfFirst { it.first.id == chunkId }
                chunks[i] = chunks[i].first to ChunkStatus.IN_PROGRESS
            }
            override suspend fun resetChunkToPending(chunkId: Long) {
                val i = chunks.indexOfFirst { it.first.id == chunkId }
                chunks[i] = chunks[i].first to ChunkStatus.PENDING
            }
            override suspend fun markChunkCompleted(jobId: Long, chunkId: Long, translatedText: String, inputTokens: Long, outputTokens: Long) {
                val i = chunks.indexOfFirst { it.first.id == chunkId }
                chunks[i] = chunks[i].first to ChunkStatus.COMPLETED
            }
            override suspend fun markChunkFailed(chunkId: Long, attemptCount: Int, errorMessage: String) = Unit
            override suspend fun currentProgress(jobId: Long): JobProgress = JobProgress(chunks.count { it.second == ChunkStatus.COMPLETED }, chunks.size, 0L)
            override suspend fun stopSignal(jobId: Long): JobStatus? = null
            override suspend fun onEffortDowngraded(jobId: Long, newEffort: Effort?) = Unit
        }

        val recordedPrompts = mutableListOf<String>()
        val client = object : ProviderClient {
            override fun listModels(): List<String> = listOf("fake-model")
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                recordedPrompts += system
                return Translation("⟦1⟧\n<p>Traduzido</p>", model, 5L, 5L)
            }
        }

        val outcome = TranslationEngine(delayFn = {}).runJob(
            jobId = 42L,
            client = client,
            model = "fake-model",
            store = store,
            glossary = restored,
            maxConcurrency = 1,
        )

        assertEquals(JobOutcome.Completed, outcome)
        assertEquals(2, recordedPrompts.size)
        assertTrue(recordedPrompts[0].contains("Glossário obrigatório (use exatamente estas traduções):\n- #Capítulo → Chapter"))
        assertFalse(recordedPrompts[0].contains("nota interna"))
        assertEquals(Prompt.SYSTEM, recordedPrompts[1])
    }

    @Test
    fun oldSnapshotsKeepLiteralHashesAndIgnoreBlankLines() {
        val snapshot = "\n#Abertura → Opening\nC# → C sharp\nRank → Item #1\n"
        assertEquals(
            listOf(GlossaryTerm("#Abertura", "Opening"), GlossaryTerm("C#", "C sharp"), GlossaryTerm("Rank", "Item #1")),
            Glossary.parseSnapshot(snapshot),
        )
    }

    @Test
    fun desktopTxtStillIgnoresCommentLinesAndPreservesInlineNotes() {
        val content = "# Comentário puro\n# Exemplo → não importar\nCapítulo → Chapter # título"
        val imported = Glossary.parseDesktopTxt(content)

        assertEquals(listOf(GlossaryTerm("Capítulo", "Chapter", notes = "título")), imported.terms)
        assertEquals(0, imported.skippedLines)
    }
}
