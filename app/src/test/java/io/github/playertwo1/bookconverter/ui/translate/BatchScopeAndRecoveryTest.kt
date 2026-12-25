package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.CHARS_PER_TOKEN
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.Estimate
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.data.Book
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchScopeAndRecoveryTest {

    private fun sampleBook(id: Long, title: String = "Volume $id") = Book(
        id = id,
        title = title,
        author = "Author",
        language = "en",
        format = "EPUB",
        sha256 = "sha-$id",
        privatePath = "/tmp/vol-$id.epub",
        sourceName = "vol-$id.epub",
        sizeBytes = 2048L,
        importedAt = 1_000L + id,
    )

    private fun sampleChunk(text: String, spineIndex: Int = 0, blockIndex: Int = 0): Chunk = Chunk(
        listOf(
            Block(
                spineIndex = spineIndex,
                index = blockIndex,
                html = "<p>$text</p>",
                text = text,
            ),
        ),
    )

    @Test
    fun scanBatchBookScopesProcessesOneBookAtATimeAndHandlesEmptyOrFailingBooks() = runBlocking {
        val books = listOf(
            sampleBook(1L, "Vol 1"),
            sampleBook(2L, "Empty Vol"),
            sampleBook(3L, "Corrupt Vol"),
            sampleBook(4L, "Vol 4"),
        )
        val events = mutableListOf<Pair<Long, BatchBookScope>>()

        scanBatchBookScopes(
            books = books,
            loadChunksForBook = { book ->
                when (book.id) {
                    1L -> listOf(sampleChunk("Hello world", 0, 0), sampleChunk("Second block", 0, 1))
                    2L -> emptyList()
                    3L -> error("Corrupt zip")
                    4L -> listOf(sampleChunk("Final chapter", 0, 0))
                    else -> error("unexpected")
                }
            },
            onBookScopeUpdated = { bookId, scope -> events += bookId to scope },
        )

        val expectedBook1Chars = "<p>Hello world</p>".length.toLong() + "<p>Second block</p>".length.toLong()
        val expectedBook4Chars = "<p>Final chapter</p>".length.toLong()

        assertEquals(
            listOf(
                1L to BatchBookScope.Scanning,
                1L to BatchBookScope.Ready(chunkCount = 2, charCount = expectedBook1Chars),
                2L to BatchBookScope.Scanning,
                2L to BatchBookScope.Unavailable("Nenhum texto traduzível encontrado."),
                3L to BatchBookScope.Scanning,
                3L to BatchBookScope.Unavailable("Corrupt zip"),
                4L to BatchBookScope.Scanning,
                4L to BatchBookScope.Ready(chunkCount = 1, charCount = expectedBook4Chars),
            ),
            events,
        )
    }

    @Test
    fun scanBatchBookScopesSkipsRemovedBooksAndStopsOnCancellation() = runBlocking {
        val books = listOf(sampleBook(1L), sampleBook(2L), sampleBook(3L))
        val scannedIds = mutableListOf<Long>()
        val updates = mutableListOf<Pair<Long, BatchBookScope>>()
        lateinit var scanJob: Job

        scanJob = launch {
            scanBatchBookScopes(
                books = books,
                shouldScanBook = { it != 2L },
                loadChunksForBook = { book ->
                    scannedIds += book.id
                    if (book.id == 1L) {
                        scanJob.cancel()
                    }
                    listOf(sampleChunk("Chapter text"))
                },
                onBookScopeUpdated = { bookId, scope -> updates += bookId to scope },
            )
        }
        scanJob.join()

        assertTrue(scanJob.isCancelled)
        assertEquals(listOf(1L), scannedIds)
        assertEquals(listOf(1L to BatchBookScope.Scanning), updates)
    }

    @Test
    fun scanBatchBookScopesRethrowsCancellationExceptionImmediately() = runBlocking {
        val books = listOf(sampleBook(1L), sampleBook(2L))
        val updates = mutableListOf<Pair<Long, BatchBookScope>>()

        val caught = runCatching {
            scanBatchBookScopes(
                books = books,
                loadChunksForBook = { throw CancellationException("User left screen") },
                onBookScopeUpdated = { bookId, scope -> updates += bookId to scope },
            )
        }.exceptionOrNull()

        assertTrue(caught is CancellationException)
        assertEquals(listOf(1L to BatchBookScope.Scanning), updates)
    }

    @Test
    fun estimateBatchQueueScopeUsesCharsPerTokenAndEstimateMarginAndUpdatesOnRemoval() {
        val item1 = BatchBookItem(sampleBook(1L), scope = BatchBookScope.Ready(chunkCount = 4, charCount = 4_000L))
        val item2 = BatchBookItem(sampleBook(2L), scope = BatchBookScope.Ready(chunkCount = 6, charCount = 8_000L))
        val item3 = BatchBookItem(sampleBook(3L), scope = BatchBookScope.Unavailable("Falha"))

        val state = BatchTranslationState(
            loading = false,
            items = listOf(item1, item2, item3),
            provider = Provider.OPENAI,
            model = "gpt-5.2",
        )
        val summary = state.scopeSummary

        assertEquals(3, summary.totalBooks)
        assertEquals(2, summary.scannedBooks)
        assertEquals(1, summary.unavailableBooks)
        assertFalse(summary.isScanning)
        assertEquals(10, summary.totalChunks)
        assertEquals(12_000L, summary.totalChars)
        assertTrue(summary.hasEstimate)
        assertTrue(state.canStart)

        val fixedPerCall = (Prompt.systemPrompt(customInstructions = null).length / CHARS_PER_TOKEN).toLong()
        val textTokens = 12_000L / CHARS_PER_TOKEN
        val expectedEstimate = Estimate(
            calls = 10,
            inputTokens = 10 * fixedPerCall + textTokens,
            outputTokens = textTokens,
        )
        assertEquals(expectedEstimate.low.total, summary.estimatedTokensLow)
        assertEquals(expectedEstimate.high.total, summary.estimatedTokensHigh)

        val afterRemove = state.removeBook(2L)
        assertEquals(2, afterRemove.scopeSummary.totalBooks)
        assertEquals(4, afterRemove.scopeSummary.totalChunks)
        assertEquals(4_000L, afterRemove.scopeSummary.totalChars)
        assertTrue(afterRemove.scopeSummary.estimatedTokensHigh < summary.estimatedTokensHigh)
    }

    @Test
    fun withBatchModePreservesTypedBudgetWithoutBlockingQueueing() {
        val normal = BatchTranslationState(
            loading = false,
            items = listOf(BatchBookItem(sampleBook(1L))),
            provider = Provider.OPENAI,
            model = "gpt-5.2",
            useBatchMode = false,
            budget = "25000",
        )
        assertFalse(normal.batchMode)
        assertFalse(normal.batchCeilingConflict)
        assertTrue(normal.canStart)

        val batchEnabled = normal.withBatchMode(true)
        assertTrue(batchEnabled.batchMode)
        assertEquals("25000", batchEnabled.budget)
        assertFalse(batchEnabled.batchCeilingConflict)
        assertTrue(batchEnabled.canStart)

        val backToNormal = batchEnabled.withBatchMode(false)
        assertFalse(backToNormal.batchMode)
        assertEquals("25000", backToNormal.budget)
        assertFalse(backToNormal.batchCeilingConflict)
        assertTrue(backToNormal.canStart)
    }

    @Test
    fun partialEnqueueStateTracksCreatedCountAndAllowsRetryForRemainingBooks() {
        val state = BatchTranslationState(
            loading = false,
            items = listOf(BatchBookItem(sampleBook(2L))),
            provider = Provider.OPENAI,
            model = "gpt-5.2",
            startError = "1 enfileirado(s), mas houve falha em 1: Volume 2: Nenhum texto traduzível encontrado.",
            partialEnqueueCreatedCount = 1,
        )

        assertEquals(1, state.partialEnqueueCreatedCount)
        assertTrue(state.canStart)
    }
}
