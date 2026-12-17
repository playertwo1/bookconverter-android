package io.github.playertwo1.bookconverter.ui.verify

import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.Verification
import io.github.playertwo1.bookconverter.data.Book
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class VerificationViewModelTest {

    private fun sampleBook() = Book(
        id = 1L,
        title = "Moby Dick",
        author = "Herman Melville",
        language = "en",
        format = "EPUB",
        sha256 = "abc123",
        privatePath = "/tmp/moby.epub",
        sourceName = "moby.epub",
        sizeBytes = 1024L,
        importedAt = 100L,
    )

    private fun sampleVerification() = Verification(
        version = "3.0",
        spineDocs = 10,
        tocEntries = 10,
        tocBroken = 0,
        blocks = 200,
        chars = 50_000L,
        coverage = 0.99,
        obfuscatedFonts = false,
    )

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    @Test
    fun retryResetsToLoadingAndTransitionsToReadyAfterInitialFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val attempts = AtomicInteger(0)
        val retryGate = CompletableDeferred<Unit>()
        val book = sampleBook()
        val verification = sampleVerification()

        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                verifyAction = {
                    val attempt = attempts.incrementAndGet()
                    if (attempt == 1) {
                        throw EpubException("Arquivo EPUB corrompido")
                    }
                    retryGate.await()
                    VerifyState.Ready(book = book, v = verification, series = null)
                },
            )

            runner.verify()
            waitUntil { runner.state.value is VerifyState.Failed }
            val failed = runner.state.value as VerifyState.Failed
            assertEquals("Arquivo EPUB corrompido", failed.message)

            runner.retry()
            assertEquals(VerifyState.Loading, runner.state.value)

            retryGate.complete(Unit)
            waitUntil { runner.state.value is VerifyState.Ready }
            val ready = runner.state.value as VerifyState.Ready
            assertEquals(book, ready.book)
            assertEquals(verification, ready.v)
            assertEquals(2, attempts.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retrySurfacesUnexpectedExceptionMessage() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val runner = VerificationRunner(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                verifyAction = {
                    throw IllegalStateException("Disco indisponível")
                },
            )

            runner.retry()
            waitUntil { runner.state.value is VerifyState.Failed }
            val failed = runner.state.value as VerifyState.Failed
            assertEquals("Falha na verificação: Disco indisponível", failed.message)
        } finally {
            scope.cancel()
        }
    }
}
