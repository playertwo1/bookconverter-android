package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class ReviewBatchRetranslationTest {

    @Test
    fun batchSnapshotIsolationDoesNotShiftOrSkipWhenFilteredListChangesLive() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            // Simulate a live Pendentes list that shrinks every time a block finishes translating.
            val livePendingBlocks = mutableListOf(
                ReviewBlockKey(1L, 0),
                ReviewBlockKey(1L, 1),
                ReviewBlockKey(2L, 0),
            )
            val processed = CopyOnWriteArrayList<ReviewBlockKey>()

            val started = runner.start(
                targets = livePendingBlocks,
                retranslateSingle = { target ->
                    processed.add(target)
                    // Mutate original list during execution to simulate live Room/filter updates
                    livePendingBlocks.remove(target)
                    true
                },
            )
            assertTrue(started)

            val finished = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(
                listOf(
                    ReviewBlockKey(1L, 0),
                    ReviewBlockKey(1L, 1),
                    ReviewBlockKey(2L, 0),
                ),
                processed.toList(),
            )
            assertEquals(3, finished.batchRetranslate.totalCount)
            assertEquals(3, finished.batchRetranslate.completedCount)
            assertEquals(3, finished.batchRetranslate.succeededCount)
            assertTrue(finished.batchRetranslate.failedBlockKeys.isEmpty())
            assertNull(finished.batchRetranslate.activeBlockKey)
            assertFalse(finished.batchRetranslate.cancelled)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationStopsQueuedRequestsClearsRunningStateAndPreservesCompletedBlocks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val savedBlocks = CopyOnWriteArrayList<ReviewBlockKey>()
            val secondBlockStarted = CompletableDeferred<Unit>()
            val secondBlockGate = CompletableDeferred<Unit>()

            val targets = listOf(
                ReviewBlockKey(10L, 0),
                ReviewBlockKey(10L, 1),
                ReviewBlockKey(10L, 2),
            )

            assertTrue(
                runner.start(targets = targets) { target ->
                    when (target) {
                        targets[0] -> {
                            savedBlocks.add(target)
                            true
                        }
                        targets[1] -> {
                            secondBlockStarted.complete(Unit)
                            secondBlockGate.await()
                            savedBlocks.add(target)
                            true
                        }
                        else -> {
                            savedBlocks.add(target)
                            true
                        }
                    }
                },
            )

            withTimeout(2_000L) { secondBlockStarted.await() }
            assertTrue(state.value.batchRetranslate.isRunning)
            assertEquals(1, state.value.batchRetranslate.completedCount)
            assertEquals("10:1", state.value.batchRetranslate.activeBlockKey)

            runner.cancel()

            val afterCancel = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning }
            }

            assertFalse(afterCancel.batchRetranslate.isRunning)
            assertTrue(afterCancel.batchRetranslate.cancelled)
            assertNull(afterCancel.batchRetranslate.activeBlockKey)
            assertEquals(1, afterCancel.batchRetranslate.succeededCount)
            assertEquals(1, afterCancel.batchRetranslate.completedCount)
            assertEquals(3, afterCancel.batchRetranslate.totalCount)
            assertEquals(listOf(targets[0]), savedBlocks.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun partialTransientFailuresAreRecordedAndFailedOnlyRetryRerunsOnlyFailedBlocks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val b1 = ReviewBlockKey(1L, 0)
            val b2 = ReviewBlockKey(1L, 1)
            val b3 = ReviewBlockKey(2L, 0)
            val b4 = ReviewBlockKey(2L, 1)

            val firstPassCalls = CopyOnWriteArrayList<ReviewBlockKey>()
            assertTrue(
                runner.start(targets = listOf(b1, b2, b3, b4)) { target ->
                    firstPassCalls.add(target)
                    when (target) {
                        b2 -> throw ProviderError(429, "rate limit", ErrorKind.RATE_LIMIT)
                        b4 -> throw ProviderError(null, "timeout", ErrorKind.NETWORK)
                        else -> true
                    }
                },
            )

            val afterFirstPass = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(listOf(b1, b2, b3, b4), firstPassCalls.toList())
            assertEquals(4, afterFirstPass.batchRetranslate.totalCount)
            assertEquals(4, afterFirstPass.batchRetranslate.completedCount)
            assertEquals(2, afterFirstPass.batchRetranslate.succeededCount)
            assertEquals(listOf(b2, b4), afterFirstPass.batchRetranslate.failedBlockKeys)
            assertTrue(afterFirstPass.batchRetranslate.hasFailures)
            assertNull(afterFirstPass.batchRetranslate.fatalErrorMessage)

            // Retry only the failed blocks
            val retryCalls = CopyOnWriteArrayList<ReviewBlockKey>()
            assertTrue(
                runner.start(targets = afterFirstPass.batchRetranslate.failedBlockKeys) { target ->
                    retryCalls.add(target)
                    true
                },
            )

            val afterRetry = withTimeout(2_000L) {
                state.first {
                    !it.batchRetranslate.isRunning &&
                        it.batchRetranslate.totalCount == 2 &&
                        it.batchRetranslate.completedCount == 2
                }
            }

            assertEquals(listOf(b2, b4), retryCalls.toList())
            assertEquals(2, afterRetry.batchRetranslate.succeededCount)
            assertTrue(afterRetry.batchRetranslate.failedBlockKeys.isEmpty())
            assertFalse(afterRetry.batchRetranslate.hasFailures)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun fatalCredentialErrorAbortsRemainingQueuedBlocksImmediately() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val b1 = ReviewBlockKey(1L, 0)
            val b2 = ReviewBlockKey(1L, 1)
            val b3 = ReviewBlockKey(2L, 0)
            val calls = CopyOnWriteArrayList<ReviewBlockKey>()

            assertTrue(
                runner.start(targets = listOf(b1, b2, b3)) { target ->
                    calls.add(target)
                    if (target == b2) {
                        throw ProviderError(401, "invalid api key", ErrorKind.INVALID_KEY)
                    }
                    true
                },
            )

            val finished = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            // b3 must never be called after INVALID_KEY on b2
            assertEquals(listOf(b1, b2), calls.toList())
            assertEquals(1, finished.batchRetranslate.succeededCount)
            assertEquals(listOf(b2), finished.batchRetranslate.failedBlockKeys)
            assertNotNull(finished.batchRetranslate.fatalErrorMessage)
            assertNotNull(finished.errorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun missingProviderKeyInPrecheckAbortsBeforeCallingAnyBlock() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val calls = CopyOnWriteArrayList<ReviewBlockKey>()
            assertTrue(
                runner.start(
                    targets = listOf(ReviewBlockKey(1L, 0), ReviewBlockKey(1L, 1)),
                    precheck = {
                        throw MissingCredentialException("Nenhum provedor configurado. Configure uma chave em Ajustes.")
                    },
                    retranslateSingle = { target ->
                        calls.add(target)
                        true
                    },
                ),
            )

            val finished = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertTrue(calls.isEmpty())
            assertEquals(0, finished.batchRetranslate.succeededCount)
            assertNotNull(finished.batchRetranslate.fatalErrorMessage)
            assertTrue(finished.batchRetranslate.fatalErrorMessage!!.contains("Nenhum provedor"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun exportAndBatchRetranslationCannotRunConcurrently() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val actionRunner = ReviewExportActionRunner()
            val batchRunner = ReviewBatchRetranslationRunner(scope, actionRunner.state, Dispatchers.Default)

            val batchStarted = CompletableDeferred<Unit>()
            val releaseBatch = CompletableDeferred<Unit>()

            assertTrue(
                batchRunner.start(targets = listOf(ReviewBlockKey(1L, 0))) {
                    batchStarted.complete(Unit)
                    releaseBatch.await()
                    true
                },
            )
            withTimeout(2_000L) { batchStarted.await() }

            // Export must be rejected while batch is running
            val exportResult = actionRunner.runExport(
                progressLabel = ReviewExportProgressLabels.EXPORT_EPUB,
                onError = { it.message ?: "err" },
            ) {
                "should-not-run"
            }
            assertNull(exportResult)

            // Second batch must also be rejected while first is running
            assertFalse(batchRunner.start(targets = listOf(ReviewBlockKey(2L, 0))) { true })

            releaseBatch.complete(Unit)
            withTimeout(2_000L) {
                actionRunner.state.first { !it.batchRetranslate.isRunning }
            }

            // Dismiss summary clears state
            batchRunner.dismissSummary()
            assertFalse(actionRunner.state.value.batchRetranslate.isFinished)
            assertEquals(0, actionRunner.state.value.batchRetranslate.totalCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun scopeAndSummaryFormattingHelpersProduceClearPortugueseCopy() {
        assertEquals(
            "Apenas pendentes · Capítulo: Prólogo · Busca: \"espada\"",
            describeActiveFilterScope(
                filter = ReviewFilter.PENDENTES,
                selectedChapterTitle = "Prólogo",
                searchQuery = " espada ",
            ),
        )
        assertEquals(
            "Todos os blocos",
            describeActiveFilterScope(
                filter = ReviewFilter.TODOS,
                selectedChapterTitle = null,
                searchQuery = "",
            ),
        )

        assertEquals("Retraduzir 1 bloco", batchRetranslateButtonLabel(ReviewFilter.PENDENTES, 1, false))
        assertEquals("Retraduzir pendentes (5)", batchRetranslateButtonLabel(ReviewFilter.PENDENTES, 5, false))
        assertEquals("Retraduzir filtrados (5)", batchRetranslateButtonLabel(ReviewFilter.PENDENTES, 5, true))
        assertEquals("Retraduzir tudo (8)", batchRetranslateButtonLabel(ReviewFilter.TODOS, 8, false))
        assertEquals("Retraduzir filtrados (8)", batchRetranslateButtonLabel(ReviewFilter.TODOS, 8, true))

        assertEquals(
            "Lote concluído: 3 de 3 blocos retraduzidos.",
            batchRetranslateSummaryText(BatchRetranslateState(completedCount = 3, succeededCount = 3, totalCount = 3)),
        )
        assertEquals(
            "Lote concluído: 2 traduzido(s), 1 falha(s).",
            batchRetranslateSummaryText(
                BatchRetranslateState(
                    completedCount = 3,
                    succeededCount = 2,
                    totalCount = 3,
                    failedBlockKeys = listOf(ReviewBlockKey(1L, 0)),
                ),
            ),
        )
        assertEquals(
            "Lote cancelado: 1 de 4 blocos salvos.",
            batchRetranslateSummaryText(
                BatchRetranslateState(
                    completedCount = 1,
                    succeededCount = 1,
                    totalCount = 4,
                    cancelled = true,
                ),
            ),
        )
    }

    @Test
    fun fatalCredentialErrorClassificationMatchesAuthErrorsOnly() {
        assertTrue(isFatalCredentialError(MissingCredentialException("missing")))
        assertTrue(isFatalCredentialError(ProviderError(401, "unauthorized", ErrorKind.INVALID_KEY)))
        assertTrue(isFatalCredentialError(ProviderError(401, "signed out", ErrorKind.SIGNED_OUT)))
        assertTrue(isFatalCredentialError(ProviderError(403, "plan", ErrorKind.PLAN_UNAVAILABLE)))

        assertFalse(isFatalCredentialError(ProviderError(429, "rate limit", ErrorKind.RATE_LIMIT)))
        assertFalse(isFatalCredentialError(ProviderError(500, "server", ErrorKind.SERVER)))
        assertFalse(isFatalCredentialError(ProviderError(null, "network", ErrorKind.NETWORK)))
        assertFalse(isFatalCredentialError(IllegalStateException("generic")))
    }

    @Test
    fun resetDuringNonCancellableSavePreventsStaleFailedBlockKeysAndErrorLeak() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val failedKey = ReviewBlockKey(100L, 0)
            val savingKey = ReviewBlockKey(100L, 1)
            val enteredNonCancellable = CompletableDeferred<Unit>()
            val releaseNonCancellable = CompletableDeferred<Unit>()
            var persistedInNonCancellable = false

            assertTrue(
                runner.start(targets = listOf(failedKey, savingKey)) { target ->
                    when (target) {
                        failedKey -> throw ProviderError(429, "rate limit", ErrorKind.RATE_LIMIT)
                        savingKey -> withContext(NonCancellable) {
                            enteredNonCancellable.complete(Unit)
                            releaseNonCancellable.await()
                            persistedInNonCancellable = true
                            true
                        }
                        else -> true
                    }
                },
            )

            withTimeout(2_000L) { enteredNonCancellable.await() }
            assertEquals(listOf(failedKey), state.value.batchRetranslate.failedBlockKeys)

            val run1Job = scope.coroutineContext[Job]!!.children.single()
            runner.reset()

            assertEquals(BatchRetranslateState(), state.value.batchRetranslate)
            assertNull(state.value.errorMessage)

            releaseNonCancellable.complete(Unit)
            withTimeout(2_000L) { run1Job.join() }

            assertTrue(persistedInNonCancellable)
            assertEquals(BatchRetranslateState(), state.value.batchRetranslate)
            assertFalse(state.value.batchRetranslate.isRunning)
            assertFalse(state.value.batchRetranslate.isFinished)
            assertTrue(state.value.batchRetranslate.failedBlockKeys.isEmpty())
            assertNull(state.value.errorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resetFollowedImmediatelyByNewBatchIsolatesOldRunFromNewBatchStateAndCancelFlag() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val oldBlock1 = ReviewBlockKey(200L, 0)
            val oldBlock2 = ReviewBlockKey(200L, 1)
            val newBlock = ReviewBlockKey(300L, 0)

            val oldEnteredNonCancellable = CompletableDeferred<Unit>()
            val releaseOldNonCancellable = CompletableDeferred<Unit>()
            val oldProcessed = CopyOnWriteArrayList<ReviewBlockKey>()

            assertTrue(
                runner.start(targets = listOf(oldBlock1, oldBlock2)) { target ->
                    oldProcessed.add(target)
                    if (target == oldBlock1) {
                        withContext(NonCancellable) {
                            oldEnteredNonCancellable.complete(Unit)
                            releaseOldNonCancellable.await()
                            false
                        }
                    } else {
                        true
                    }
                },
            )

            withTimeout(2_000L) { oldEnteredNonCancellable.await() }
            val oldRunJob = scope.coroutineContext[Job]!!.children.single()

            runner.reset()

            val newBatchStarted = CompletableDeferred<Unit>()
            val releaseNewBatch = CompletableDeferred<Unit>()
            val newProcessed = CopyOnWriteArrayList<ReviewBlockKey>()

            assertTrue(
                runner.start(targets = listOf(newBlock)) { target ->
                    newProcessed.add(target)
                    newBatchStarted.complete(Unit)
                    releaseNewBatch.await()
                    true
                },
            )

            withTimeout(2_000L) { newBatchStarted.await() }
            assertTrue(state.value.batchRetranslate.isRunning)
            assertEquals(1, state.value.batchRetranslate.totalCount)
            assertEquals(newBlock.key, state.value.batchRetranslate.activeBlockKey)

            // Let the old run finish its NonCancellable block and unwind while the new batch is active.
            releaseOldNonCancellable.complete(Unit)
            withTimeout(2_000L) { oldRunJob.join() }

            // Old run must not advance to oldBlock2, clear isRunning, or leak failedBlockKeys.
            assertEquals(listOf(oldBlock1), oldProcessed.toList())
            assertTrue(state.value.batchRetranslate.isRunning)
            assertEquals(1, state.value.batchRetranslate.totalCount)
            assertEquals(0, state.value.batchRetranslate.completedCount)
            assertEquals(newBlock.key, state.value.batchRetranslate.activeBlockKey)
            assertTrue(state.value.batchRetranslate.failedBlockKeys.isEmpty())
            assertFalse(state.value.batchRetranslate.cancelled)
            assertNull(state.value.errorMessage)

            // Complete the new batch and verify clean final state.
            releaseNewBatch.complete(Unit)
            val finishedNew = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(listOf(newBlock), newProcessed.toList())
            assertEquals(1, finishedNew.batchRetranslate.totalCount)
            assertEquals(1, finishedNew.batchRetranslate.completedCount)
            assertEquals(1, finishedNew.batchRetranslate.succeededCount)
            assertTrue(finishedNew.batchRetranslate.failedBlockKeys.isEmpty())
            assertFalse(finishedNew.batchRetranslate.cancelled)
            assertNull(finishedNew.errorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun chunkOwnershipGuardRejectsCrossJobChunks() {
        assertTrue(isChunkOwnedByJob(chunkJobId = 42L, expectedJobId = 42L))
        assertFalse(isChunkOwnedByJob(chunkJobId = 42L, expectedJobId = 99L))
    }

    @Test
    fun singleBlockRunnerRejectsOverlappingRunsAndSetsLockSynchronously() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val feedbacks = CopyOnWriteArrayList<String>()
            val runner = ReviewSingleBlockRetranslationRunner(
                scope = scope,
                state = state,
                emitFeedback = { msg, _, _, clearKey ->
                    feedbacks.add(msg)
                    if (clearKey) {
                        state.value = state.value.copy(retranslatingBlockKey = null)
                    }
                },
                dispatcher = Dispatchers.Default,
            )

            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()

            val firstStarted = runner.start(chunkId = 10L, blockInChunkIndex = 0) {
                started.complete(Unit)
                release.await()
                true
            }
            assertTrue(firstStarted)
            assertEquals("10:0", state.value.retranslatingBlockKey)

            val overlappingStarted = runner.start(chunkId = 10L, blockInChunkIndex = 1) { true }
            assertFalse("Overlapping single-block retranslation must be rejected", overlappingStarted)

            withTimeout(2_000L) { started.await() }
            release.complete(Unit)

            withTimeout(2_000L) {
                state.first { it.retranslatingBlockKey == null }
            }
            assertEquals(listOf("Bloco retraduzido com sucesso!"), feedbacks.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun singleBlockRunnerResetIsolatesStaleCompletionAndAllowsImmediateNewRun() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val feedbacks = CopyOnWriteArrayList<String>()
            val runner = ReviewSingleBlockRetranslationRunner(
                scope = scope,
                state = state,
                emitFeedback = { msg, _, _, clearKey ->
                    feedbacks.add(msg)
                    if (clearKey) {
                        state.value = state.value.copy(retranslatingBlockKey = null)
                    }
                },
                dispatcher = Dispatchers.Default,
            )

            val oldEnteredNonCancellable = CompletableDeferred<Unit>()
            val releaseOld = CompletableDeferred<Unit>()

            assertTrue(
                runner.start(chunkId = 1L, blockInChunkIndex = 0) {
                    withContext(NonCancellable) {
                        oldEnteredNonCancellable.complete(Unit)
                        releaseOld.await()
                        true
                    }
                },
            )
            withTimeout(2_000L) { oldEnteredNonCancellable.await() }
            val oldJob = scope.coroutineContext[Job]!!.children.single()

            // Simulate switching to a different job via load(jobId)
            runner.reset()
            assertNull(state.value.retranslatingBlockKey)

            val newStarted = CompletableDeferred<Unit>()
            val releaseNew = CompletableDeferred<Unit>()
            assertTrue(
                runner.start(chunkId = 2L, blockInChunkIndex = 0) {
                    newStarted.complete(Unit)
                    releaseNew.await()
                    true
                },
            )
            withTimeout(2_000L) { newStarted.await() }
            assertEquals("2:0", state.value.retranslatingBlockKey)

            // Old run finishes while new run is active: must not clear key or emit stale feedback
            releaseOld.complete(Unit)
            withTimeout(2_000L) { oldJob.join() }

            assertEquals("2:0", state.value.retranslatingBlockKey)
            assertTrue("Stale single-block run must not emit feedback", feedbacks.isEmpty())

            releaseNew.complete(Unit)
            withTimeout(2_000L) {
                state.first { it.retranslatingBlockKey == null }
            }
            assertEquals(listOf("Bloco retraduzido com sucesso!"), feedbacks.toList())
        } finally {
            scope.cancel()
        }
    }
}
