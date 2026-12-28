package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.data.Book
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class NewTranslationLoadRetryTest {

    private fun sampleBook() = Book(
        id = 7L,
        title = "Animal Farm",
        author = "George Orwell",
        language = "en",
        format = "EPUB",
        sha256 = "def456",
        privatePath = "/tmp/animal_farm.epub",
        sourceName = "animal_farm.epub",
        sizeBytes = 2048L,
        importedAt = 200L,
        seriesId = 3L,
    )

    private fun sampleChunks() = listOf(
        Chunk(
            listOf(
                Block(
                    spineIndex = 0,
                    index = 0,
                    html = "<p>Mr. Jones, of the Manor Farm.</p>",
                    text = "Mr. Jones, of the Manor Farm.",
                ),
            ),
        ),
    )

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    @Test
    fun retryLoadBookClearsLoadErrorAndLoadsBookAndChunks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = MutableStateFlow(NewTranslationState())
        val attempts = AtomicInteger(0)
        val retryGate = CompletableDeferred<Unit>()
        val metadataTriggered = AtomicInteger(0)
        val book = sampleBook()
        val chunks = sampleChunks()

        try {
            val runner = BookLoadRunner(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                loadAction = {
                    val attempt = attempts.incrementAndGet()
                    if (attempt == 1) {
                        throw IOException("Falha de leitura")
                    }
                    retryGate.await()
                    book to chunks
                },
                onLoadedNeedingMetadata = { metadataTriggered.incrementAndGet() },
            )

            runner.loadBook()
            waitUntil { state.value.loadError != null }
            assertEquals("Falha ao ler o livro: Falha de leitura", state.value.loadError)
            assertNull(state.value.book)
            assertNull(state.value.chunks)

            runner.retryLoadBook()
            assertNull("retryLoadBook must clear loadError immediately", state.value.loadError)
            assertNull(state.value.book)
            assertNull(state.value.chunks)

            retryGate.complete(Unit)
            waitUntil { state.value.book != null && state.value.chunks != null }

            assertNull(state.value.loadError)
            assertEquals(book, state.value.book)
            assertEquals(chunks, state.value.chunks)
            assertEquals(
                chunks.map(io.github.playertwo1.bookconverter.core.translate.Prompt::encode),
                state.value.encodedChunks,
            )
            assertEquals(3L, state.value.selectedSeriesId)
            assertEquals(1, metadataTriggered.get())
            assertEquals(2, attempts.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rechunkIfLoadedUpdatesChunksChaptersAndSampleWithoutReloadingEpub() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = MutableStateFlow(NewTranslationState(maxChunkChars = 3_000))
        val loadCount = AtomicInteger(0)
        val book = sampleBook()
        // 12 blocks of ~400 chars each in two chapters (~2400 chars per chapter).
        val spineBlocks = (0 until 2).flatMap { spineIndex ->
            (0 until 6).map { blockIndex ->
                val text = "Chapter ${spineIndex + 1} paragraph ${blockIndex + 1}: " + "a".repeat(360)
                Block(
                    spineIndex = spineIndex,
                    index = blockIndex,
                    html = "<p>$text</p>",
                    text = text,
                )
            }
        }
        val rawBlocks = RawBookBlocks(
            spineBlocks = spineBlocks,
            metadataAndTocBlocks = emptyList(),
            spine = listOf("ch1.xhtml", "ch2.xhtml"),
            toc = emptyList(),
        )

        try {
            val runner = BookLoadRunner(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                loadContentAction = {
                    loadCount.incrementAndGet()
                    val rechunked = rechunkRawBookBlocks(rawBlocks, state.value.maxChunkChars)
                    LoadedBookContent(
                        book = book,
                        chunks = rechunked.chunks,
                        chapters = rechunked.chapters,
                        metadataAndTocChunks = rechunked.metadataAndTocChunks,
                        encodedChunks = rechunked.encodedChunks,
                        encodedMetadataAndTocChunks = rechunked.encodedMetadataAndTocChunks,
                        rawBlocks = rawBlocks,
                        chunkedMaxChars = rechunked.maxChunkChars,
                    )
                },
            )

            runner.loadBook()
            waitUntil { state.value.chunks != null }

            assertEquals(1, loadCount.get())
            assertEquals(2, state.value.chunks!!.size)
            assertEquals(listOf(1, 1), state.value.chapters.map { it.chunkCount })

            // Keep only chapter 2 selected before switching provider chunk size.
            state.value = state.value.copy(selectedSpineIndices = setOf(1))

            // Switch to a provider with maxChunkChars = 1000: must re-chunk in memory without reloading EPUB.
            runner.rechunkIfLoaded(1_000)
            waitUntil { state.value.chunks!!.size > 2 }

            assertEquals(1, loadCount.get())
            assertEquals(1_000, state.value.maxChunkChars)
            assertEquals(6, state.value.chunks!!.size)
            assertEquals(listOf(3, 3), state.value.chapters.map { it.chunkCount })
            assertEquals(setOf(1), state.value.selectedSpineIndices)
            assertEquals(3, state.value.selectedChunks.size)
            assertTrue(state.value.sample!!.htmlChars <= 1_000)
            assertEquals(
                state.value.chunks!!.map(io.github.playertwo1.bookconverter.core.translate.Prompt::encode),
                state.value.encodedChunks,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun loadBookReconcilesStaleMaxChunkCharsWhenChangedWhileSuspended() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = MutableStateFlow(NewTranslationState(maxChunkChars = 3_000))
        val book = sampleBook()
        val loadStarted = CompletableDeferred<Unit>()
        val loadGate = CompletableDeferred<Unit>()
        val spineBlocks = (0 until 6).map { blockIndex ->
            val text = "Chapter 1 paragraph ${blockIndex + 1}: " + "b".repeat(360)
            Block(
                spineIndex = 0,
                index = blockIndex,
                html = "<p>$text</p>",
                text = text,
            )
        }
        val rawBlocks = RawBookBlocks(
            spineBlocks = spineBlocks,
            metadataAndTocBlocks = emptyList(),
            spine = listOf("ch1.xhtml"),
            toc = emptyList(),
        )

        try {
            val runner = BookLoadRunner(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                loadContentAction = {
                    val initialChunked = rechunkRawBookBlocks(rawBlocks, 3_000)
                    loadStarted.complete(Unit)
                    loadGate.await()
                    LoadedBookContent(
                        book = book,
                        chunks = initialChunked.chunks,
                        chapters = initialChunked.chapters,
                        metadataAndTocChunks = initialChunked.metadataAndTocChunks,
                        encodedChunks = initialChunked.encodedChunks,
                        encodedMetadataAndTocChunks = initialChunked.encodedMetadataAndTocChunks,
                        rawBlocks = rawBlocks,
                        chunkedMaxChars = initialChunked.maxChunkChars,
                    )
                },
            )

            runner.loadBook()
            loadStarted.await()

            // Change maxChunkChars while initial EPUB load is suspended.
            state.value = state.value.copy(maxChunkChars = 1_000)
            loadGate.complete(Unit)
            waitUntil { state.value.book != null && state.value.chunks != null }

            assertEquals(1_000, state.value.maxChunkChars)
            assertEquals(3, state.value.chunks!!.size)
            assertEquals(listOf(3), state.value.chapters.map { it.chunkCount })
            assertEquals(
                state.value.chunks!!.map(io.github.playertwo1.bookconverter.core.translate.Prompt::encode),
                state.value.encodedChunks,
            )
        } finally {
            scope.cancel()
        }
    }
}
