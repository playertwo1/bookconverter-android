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
}
