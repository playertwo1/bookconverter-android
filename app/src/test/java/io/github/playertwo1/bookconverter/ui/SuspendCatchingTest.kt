package io.github.playertwo1.bookconverter.ui

import io.github.playertwo1.bookconverter.ui.library.PdfConversionFeedback
import io.github.playertwo1.bookconverter.ui.library.PdfConversionStateTransitions
import io.github.playertwo1.bookconverter.ui.library.PdfConversionUiState
import io.github.playertwo1.bookconverter.ui.library.runAddToLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class SuspendCatchingTest {

    @Test
    fun runSuspendCatchingReturnsSuccessValue() {
        val result = runSuspendCatching { 42 }
        assertTrue(result.isSuccess)
        assertEquals(42, result.getOrNull())
    }

    @Test
    fun runSuspendCatchingWrapsNormalExceptionInFailure() {
        val failure = IOException("disk full")
        var observed: Throwable? = null

        val result = runSuspendCatching<String> {
            throw failure
        }.onFailure { observed = it }

        assertTrue(result.isFailure)
        assertSame(failure, result.exceptionOrNull())
        assertSame(failure, observed)
    }

    @Test
    fun runSuspendCatchingRethrowsCancellationExceptionWithoutRunningOnFailure() {
        val onFailureCalled = AtomicBoolean(false)
        val cancellation = CancellationException("cancelled")

        val thrown = try {
            runSuspendCatching<Unit> {
                throw cancellation
            }.onFailure {
                onFailureCalled.set(true)
            }
            null
        } catch (ce: CancellationException) {
            ce
        }

        assertSame(cancellation, thrown)
        assertFalse(onFailureCalled.get())
    }

    @Test
    fun runSuspendCatchingPropagatesCoroutineCancellation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val onFailureCalled = AtomicBoolean(false)

        val job = launch(Dispatchers.Default) {
            runSuspendCatching {
                started.complete(Unit)
                awaitCancellation()
            }.onFailure {
                onFailureCalled.set(true)
            }
        }

        started.await()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(onFailureCalled.get())
    }

    @Test
    fun addToLibraryCancellationPreservesResetStateWithoutErrorBanner() = runBlocking {
        val state = MutableStateFlow(
            PdfConversionUiState(
                title = "Livro",
                outputFile = File("converted.epub"),
            ),
        )
        val started = CompletableDeferred<Unit>()
        val addedBookId = AtomicLong(-1L)

        val job = launch(Dispatchers.Default) {
            runAddToLibrary(
                state = state,
                importBookId = {
                    started.complete(Unit)
                    awaitCancellation()
                },
                onAdded = { addedBookId.set(it) },
            )
        }

        started.await()
        // Mirrors PdfConversionViewModel.reset(): cancel job and reset UI state.
        job.cancel()
        state.value = PdfConversionUiState()
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(PdfConversionUiState(), state.value)
        assertNull(state.value.feedback)
        assertFalse(state.value.busy)
        assertEquals(-1L, addedBookId.get())
    }

    @Test
    fun addToLibraryCancellationPreservesCancelledInfoStateWithoutErrorBanner() = runBlocking {
        val state = MutableStateFlow(
            PdfConversionUiState(
                title = "Livro",
                outputFile = File("converted.epub"),
            ),
        )
        val started = CompletableDeferred<Unit>()
        val addedBookId = AtomicLong(-1L)

        val job = launch(Dispatchers.Default) {
            runAddToLibrary(
                state = state,
                importBookId = {
                    started.complete(Unit)
                    awaitCancellation()
                },
                onAdded = { addedBookId.set(it) },
            )
        }

        started.await()
        // Mirrors PdfConversionViewModel.cancelCurrent(): cancel job and apply cancelled state.
        job.cancel()
        state.update(PdfConversionStateTransitions::cancelled)
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(state.value.feedback is PdfConversionFeedback.Info)
        assertFalse(state.value.busy)
        assertEquals(-1L, addedBookId.get())
    }

    @Test
    fun addToLibraryRoutesNormalExceptionToErrorStateAndSuccessToCallback() = runBlocking {
        val errorState = MutableStateFlow(PdfConversionUiState(outputFile = File("converted.epub")))
        val errorCallbackCalled = AtomicBoolean(false)

        runAddToLibrary(
            state = errorState,
            importBookId = { throw IOException("Falha ao importar EPUB") },
            onAdded = { errorCallbackCalled.set(true) },
        )

        assertEquals(PdfConversionFeedback.Error("Falha ao importar EPUB"), errorState.value.feedback)
        assertFalse(errorState.value.busy)
        assertFalse(errorCallbackCalled.get())

        val successState = MutableStateFlow(PdfConversionUiState(outputFile = File("converted.epub")))
        val addedBookId = AtomicLong(-1L)

        runAddToLibrary(
            state = successState,
            importBookId = { 99L },
            onAdded = { addedBookId.set(it) },
        )

        assertTrue(successState.value.feedback is PdfConversionFeedback.Success)
        assertFalse(successState.value.busy)
        assertEquals(99L, addedBookId.get())
    }
}
