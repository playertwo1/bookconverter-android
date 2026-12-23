package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.Translation
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.TranslationEngine
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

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
        assertEquals("Retraduzir filtrados (8)", batchRetranslateButtonLabel(ReviewFilter.TODOS, 8, false))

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
    fun startByChunkResetDuringNonCancellableSaveIsolatesOldRunFromNewBatchState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val oldBlock1 = ReviewBlockKey(200L, 0)
            val oldBlock2 = ReviewBlockKey(201L, 0)
            val newBlock = ReviewBlockKey(300L, 0)

            val oldEnteredNonCancellable = CompletableDeferred<Unit>()
            val releaseOldNonCancellable = CompletableDeferred<Unit>()
            val oldProcessed = CopyOnWriteArrayList<Long>()

            assertTrue(
                runner.startByChunk(
                    targets = listOf(oldBlock1, oldBlock2),
                    maxConcurrency = 1,
                ) { chunkId, blocks ->
                    oldProcessed.add(chunkId)
                    if (chunkId == 200L) {
                        withContext(NonCancellable) {
                            oldEnteredNonCancellable.complete(Unit)
                            releaseOldNonCancellable.await()
                            BatchChunkRetranslationResult(succeeded = emptyList(), failed = blocks)
                        }
                    } else {
                        BatchChunkRetranslationResult(succeeded = blocks)
                    }
                },
            )

            withTimeout(2_000L) { oldEnteredNonCancellable.await() }
            val oldRunJob = scope.coroutineContext[Job]!!.children.single()

            runner.reset()

            val newBatchStarted = CompletableDeferred<Unit>()
            val releaseNewBatch = CompletableDeferred<Unit>()
            val newProcessed = CopyOnWriteArrayList<Long>()

            assertTrue(
                runner.startByChunk(
                    targets = listOf(newBlock),
                    maxConcurrency = 1,
                ) { chunkId, blocks ->
                    newProcessed.add(chunkId)
                    newBatchStarted.complete(Unit)
                    releaseNewBatch.await()
                    BatchChunkRetranslationResult(succeeded = blocks)
                },
            )

            withTimeout(2_000L) { newBatchStarted.await() }
            assertTrue(state.value.batchRetranslate.isRunning)
            assertEquals(1, state.value.batchRetranslate.totalCount)
            assertEquals(newBlock.key, state.value.batchRetranslate.activeBlockKey)
            assertEquals(setOf(newBlock.key), state.value.batchRetranslate.activeBlockKeys)

            releaseOldNonCancellable.complete(Unit)
            withTimeout(2_000L) { oldRunJob.join() }

            assertEquals(listOf(200L), oldProcessed.toList())
            assertTrue(state.value.batchRetranslate.isRunning)
            assertEquals(1, state.value.batchRetranslate.totalCount)
            assertEquals(0, state.value.batchRetranslate.completedCount)
            assertEquals(newBlock.key, state.value.batchRetranslate.activeBlockKey)
            assertEquals(setOf(newBlock.key), state.value.batchRetranslate.activeBlockKeys)
            assertTrue(state.value.batchRetranslate.failedBlockKeys.isEmpty())
            assertFalse(state.value.batchRetranslate.cancelled)
            assertNull(state.value.errorMessage)

            releaseNewBatch.complete(Unit)
            val finishedNew = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(listOf(300L), newProcessed.toList())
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
    fun mergeEditedBlocksMergesMultipleIndicesPreservesUnchangedAndValidatesBounds() {
        val existing = EpubExporter.encodeEditedBlocks(listOf("Existente 0", "", "Existente 2", ""))

        val partial = mergeEditedBlocks(
            existingTranslatedText = existing,
            blockCount = 4,
            updatesByBlockIndex = mapOf(1 to "  Novo 1  ", 3 to "Novo 3"),
        )
        assertNotNull(partial)
        assertTrue(partial!!.allBlocksTranslated)
        assertEquals(
            listOf("Existente 0", "Novo 1", "Existente 2", "Novo 3"),
            EpubExporter.decodeChunkBlocks(partial.encodedText, 4),
        )

        val clearedAll = mergeEditedBlocks(
            existingTranslatedText = partial.encodedText,
            blockCount = 4,
            updatesByBlockIndex = mapOf(0 to " ", 1 to "", 2 to "\t", 3 to ""),
        )
        assertNotNull(clearedAll)
        assertFalse(clearedAll!!.allBlocksTranslated)
        assertNull(clearedAll.encodedText)

        assertNull(mergeEditedBlocks(existing, 4, emptyMap()))
        assertNull(mergeEditedBlocks(existing, 4, mapOf(-1 to "bad")))
        assertNull(mergeEditedBlocks(existing, 4, mapOf(4 to "bad")))
    }

    @Test
    fun startByChunkGroupsBlocksByChunkPreservingOrderAndDeduplicating() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val receivedGroups = CopyOnWriteArrayList<Pair<Long, List<Int>>>()
            val targets = listOf(
                ReviewBlockKey(10L, 0),
                ReviewBlockKey(20L, 1),
                ReviewBlockKey(10L, 2),
                ReviewBlockKey(10L, 0), // duplicate
                ReviewBlockKey(20L, 0),
            )

            assertTrue(
                runner.startByChunk(
                    targets = targets,
                    maxConcurrency = 1,
                ) { chunkId, blocks ->
                    receivedGroups.add(chunkId to blocks.map { it.blockInChunkIndex })
                    BatchChunkRetranslationResult(succeeded = blocks)
                },
            )

            val finished = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(
                listOf(
                    10L to listOf(0, 2),
                    20L to listOf(1, 0),
                ),
                receivedGroups.toList(),
            )
            assertEquals(4, finished.batchRetranslate.totalCount)
            assertEquals(4, finished.batchRetranslate.completedCount)
            assertEquals(4, finished.batchRetranslate.succeededCount)
            assertTrue(finished.batchRetranslate.failedBlockKeys.isEmpty())
            assertTrue(finished.batchRetranslate.activeBlockKeys.isEmpty())
            assertNull(finished.batchRetranslate.activeBlockKey)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun startByChunkEnforcesBoundedConcurrencyAndTracksAllActiveBlockKeys() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val inFlight = AtomicInteger(0)
            val maxObserved = AtomicInteger(0)
            val reachedFour = CompletableDeferred<Unit>()
            val releaseWave = CompletableDeferred<Unit>()

            val targets = (1L..8L).flatMap { chunkId ->
                listOf(ReviewBlockKey(chunkId, 0), ReviewBlockKey(chunkId, 1))
            }

            assertTrue(
                runner.startByChunk(
                    targets = targets,
                    maxConcurrency = TranslationEngine.DEFAULT_MAX_CONCURRENCY,
                ) { _, blocks ->
                    val current = inFlight.incrementAndGet()
                    maxObserved.accumulateAndGet(current, ::maxOf)
                    if (current == TranslationEngine.DEFAULT_MAX_CONCURRENCY) {
                        reachedFour.complete(Unit)
                    }
                    releaseWave.await()
                    delay(10L)
                    inFlight.decrementAndGet()
                    BatchChunkRetranslationResult(succeeded = blocks)
                },
            )

            withTimeout(2_000L) { reachedFour.await() }
            val activeState = state.value.batchRetranslate
            assertTrue(activeState.isRunning)
            assertNotNull(activeState.activeBlockKey)
            assertEquals(TranslationEngine.DEFAULT_MAX_CONCURRENCY * 2, activeState.activeBlockKeys.size)
            assertTrue(activeState.activeBlockKey in activeState.activeBlockKeys)

            releaseWave.complete(Unit)
            val finished = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(TranslationEngine.DEFAULT_MAX_CONCURRENCY, maxObserved.get())
            assertEquals(16, finished.batchRetranslate.succeededCount)
            assertEquals(16, finished.batchRetranslate.completedCount)
            assertTrue(finished.batchRetranslate.activeBlockKeys.isEmpty())
            assertNull(finished.batchRetranslate.activeBlockKey)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun translateAndSaveChunkBlocksFallsBackPerBlockOnBadOutputAndPreservesHealthyBlocks() = runBlocking {
        val chunk = TranslationChunk(
            id = 100L,
            jobId = 7L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 2,
            blockCount = 3,
            sourceText = EpubExporter.encodeEditedBlocks(listOf("First sword", "Broken block", "Third shield")),
            translatedText = null,
            status = ChunkStatus.PENDING,
            updatedAt = 0L,
        )

        val requestCount = AtomicInteger(0)
        val savedWrites = CopyOnWriteArrayList<Triple<String?, Boolean, Long>>()
        val fakeClient = object : ProviderClient {
            override fun listModels(): List<String> = listOf("gpt-test")
            override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                requestCount.incrementAndGet()
                return when {
                    text.contains("⟦2⟧") -> {
                        // Malformed multi-block response triggers BAD_OUTPUT
                        Translation("⟦1⟧\nResposta incompleta sem outros marcadores", model, 10, 10)
                    }
                    text.contains("Broken block") -> {
                        throw ProviderError(500, "temporary error on single block", ErrorKind.SERVER)
                    }
                    text.contains("First sword") -> {
                        Translation("⟦1⟧\nPrimeira espada", model, 5, 5)
                    }
                    else -> {
                        Translation("⟦1⟧\nTerceiro escudo", model, 5, 5)
                    }
                }
            }
        }

        val ctx = ResolvedRetranslationContext(
            job = testTranslationJob(id = 7L),
            provider = Provider.OPENAI,
            client = fakeClient,
            model = "gpt-test",
            glossaryIndex = Glossary.buildIndex(listOf(GlossaryTerm(source = "sword", target = "espada"))),
        )

        val result = translateAndSaveChunkBlocksCore(
            chunkId = 100L,
            blockIndices = listOf(0, 1, 2),
            ctx = ctx,
            loadChunk = { chunk },
            saveChunk = { _, _, translatedText, updatedAt, markCompleted ->
                savedWrites.add(Triple(translatedText, markCompleted, updatedAt))
            },
            nowMs = { 1234L },
        )

        // 1 failed chunk request + 3 fallback single-block requests
        assertEquals(4, requestCount.get())
        // All healthy fallback blocks persisted in a single SQLite write
        assertEquals(1, savedWrites.size)
        val (savedText, markCompleted, _) = savedWrites.first()
        assertFalse(markCompleted)
        assertEquals(
            listOf("Primeira espada", "", "Terceiro escudo"),
            EpubExporter.decodeChunkBlocks(savedText, 3),
        )
        assertEquals(
            listOf(ReviewBlockKey(100L, 0), ReviewBlockKey(100L, 2)),
            result.succeeded,
        )
        assertEquals(listOf(ReviewBlockKey(100L, 1)), result.failed)
    }

    @Test
    fun startByChunkHandlesPartialChunkFailuresAndFailedOnlyRetry() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val targets = listOf(
                ReviewBlockKey(1L, 0),
                ReviewBlockKey(1L, 1),
                ReviewBlockKey(2L, 0),
                ReviewBlockKey(2L, 1),
                ReviewBlockKey(3L, 0),
            )

            assertTrue(
                runner.startByChunk(targets = targets, maxConcurrency = 2) { chunkId, blocks ->
                    when (chunkId) {
                        2L -> throw ProviderError(429, "rate limit", ErrorKind.RATE_LIMIT)
                        else -> BatchChunkRetranslationResult(succeeded = blocks)
                    }
                },
            )

            val afterFirst = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(5, afterFirst.batchRetranslate.totalCount)
            assertEquals(5, afterFirst.batchRetranslate.completedCount)
            assertEquals(3, afterFirst.batchRetranslate.succeededCount)
            assertEquals(
                listOf(ReviewBlockKey(2L, 0), ReviewBlockKey(2L, 1)),
                afterFirst.batchRetranslate.failedBlockKeys,
            )
            assertNull(afterFirst.batchRetranslate.fatalErrorMessage)

            val retriedChunks = CopyOnWriteArrayList<Long>()
            assertTrue(
                runner.startByChunk(targets = afterFirst.batchRetranslate.failedBlockKeys) { chunkId, blocks ->
                    retriedChunks.add(chunkId)
                    BatchChunkRetranslationResult(succeeded = blocks)
                },
            )

            val afterRetry = withTimeout(2_000L) {
                state.first {
                    !it.batchRetranslate.isRunning &&
                        it.batchRetranslate.totalCount == 2 &&
                        it.batchRetranslate.completedCount == 2
                }
            }

            assertEquals(listOf(2L), retriedChunks.toList())
            assertEquals(2, afterRetry.batchRetranslate.succeededCount)
            assertTrue(afterRetry.batchRetranslate.failedBlockKeys.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun startByChunkCancellationStopsPendingChunksAndLetsFinishedChunkPersistInNonCancellable() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val startedChunks = CopyOnWriteArrayList<Long>()
            val persistedChunks = CopyOnWriteArrayList<Long>()
            val chunk1InNonCancellable = CompletableDeferred<Unit>()
            val chunk2Started = CompletableDeferred<Unit>()
            val allowChunk1Persist = CompletableDeferred<Unit>()
            val chunk2Gate = CompletableDeferred<Unit>()

            val targets = (1L..4L).map { ReviewBlockKey(it, 0) }

            assertTrue(
                runner.startByChunk(targets = targets, maxConcurrency = 2) { chunkId, blocks ->
                    startedChunks.add(chunkId)
                    when (chunkId) {
                        1L -> {
                            withContext(NonCancellable) {
                                chunk1InNonCancellable.complete(Unit)
                                allowChunk1Persist.await()
                                persistedChunks.add(1L)
                            }
                            BatchChunkRetranslationResult(succeeded = blocks)
                        }
                        2L -> {
                            chunk2Started.complete(Unit)
                            chunk2Gate.await()
                            BatchChunkRetranslationResult(succeeded = blocks)
                        }
                        else -> BatchChunkRetranslationResult(succeeded = blocks)
                    }
                },
            )

            withTimeout(2_000L) {
                chunk1InNonCancellable.await()
                chunk2Started.await()
            }

            runner.cancel()
            allowChunk1Persist.complete(Unit)

            val afterCancel = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning }
            }

            assertFalse(afterCancel.batchRetranslate.isRunning)
            assertTrue(afterCancel.batchRetranslate.cancelled)
            assertTrue(afterCancel.batchRetranslate.activeBlockKeys.isEmpty())
            assertNull(afterCancel.batchRetranslate.activeBlockKey)
            assertEquals(listOf(1L), persistedChunks.toList())
            assertFalse("Pending chunk 3 must not start after cancel", 3L in startedChunks)
            assertFalse("Pending chunk 4 must not start after cancel", 4L in startedChunks)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun startByChunkFatalCredentialErrorCancelsSiblingWorkersAndAbortsQueuedChunks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val startedChunks = CopyOnWriteArrayList<Long>()
            val siblingStarted = CompletableDeferred<Unit>()
            val siblingCancelled = CompletableDeferred<Boolean>()

            val targets = (1L..6L).map { ReviewBlockKey(it, 0) }

            assertTrue(
                runner.startByChunk(targets = targets, maxConcurrency = 2) { chunkId, blocks ->
                    startedChunks.add(chunkId)
                    when (chunkId) {
                        1L -> {
                            siblingStarted.complete(Unit)
                            try {
                                delay(10_000L)
                                siblingCancelled.complete(false)
                                BatchChunkRetranslationResult(succeeded = blocks)
                            } finally {
                                siblingCancelled.complete(true)
                            }
                        }
                        2L -> {
                            siblingStarted.await()
                            throw ProviderError(401, "invalid api key", ErrorKind.INVALID_KEY)
                        }
                        else -> BatchChunkRetranslationResult(succeeded = blocks)
                    }
                },
            )

            val finished = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertTrue(withTimeout(2_000L) { siblingCancelled.await() })
            assertNotNull(finished.batchRetranslate.fatalErrorMessage)
            assertNotNull(finished.errorMessage)
            assertFalse(finished.batchRetranslate.cancelled)
            assertEquals(listOf(ReviewBlockKey(2L, 0)), finished.batchRetranslate.failedBlockKeys)
            assertFalse("Queued chunk 3 must not start after fatal error", 3L in startedChunks)
            assertFalse("Queued chunk 4 must not start after fatal error", 4L in startedChunks)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun effortRejectionIsCachedAndSharedAcrossConcurrentChunkWorkers() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val persistCalls = AtomicInteger(0)
            val effortsSeen = CopyOnWriteArrayList<String?>()
            val fakeClient = object : ProviderClient {
                override fun listModels(): List<String> = listOf("gpt-test")
                override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                    effortsSeen.add(effort)
                    if (effort != null) {
                        throw ProviderError(400, "effort is not supported", ErrorKind.EFFORT_REJECTED)
                    }
                    val count = Regex("⟦(\\d+)⟧").findAll(text).count().coerceAtLeast(1)
                    val out = (1..count).joinToString("\n\n") { i -> "⟦$i⟧\nTraduzido $i" }
                    return Translation(out, model, 10, 10)
                }
            }

            val chunks = (1L..4L).associateWith { chunkId ->
                TranslationChunk(
                    id = chunkId,
                    jobId = 1L,
                    chunkIndex = chunkId.toInt() - 1,
                    spineIndex = 0,
                    startBlockIndex = 0,
                    endBlockIndex = 1,
                    blockCount = 2,
                    sourceText = EpubExporter.encodeEditedBlocks(listOf("A $chunkId", "B $chunkId")),
                    translatedText = null,
                    status = ChunkStatus.PENDING,
                    updatedAt = 0L,
                )
            }

            val ctx = ResolvedRetranslationContext(
                job = testTranslationJob(id = 1L, effort = "high"),
                provider = Provider.OPENAI,
                client = fakeClient,
                model = "gpt-test",
                glossaryIndex = Glossary.buildIndex(emptyList()),
                initialRejectedEfforts = emptySet(),
                onPersistRejectedEffort = { persistCalls.incrementAndGet() },
            )

            val targets = chunks.keys.flatMap { chunkId ->
                listOf(ReviewBlockKey(chunkId, 0), ReviewBlockKey(chunkId, 1))
            }

            // Run sequentially first chunk -> triggers effort downgrade, remaining 3 reuse cached downgrade
            assertTrue(
                runner.startByChunk(targets = targets, maxConcurrency = 1) { chunkId, blocks ->
                    translateAndSaveChunkBlocksCore(
                        chunkId = chunkId,
                        blockIndices = blocks.map { it.blockInChunkIndex },
                        ctx = ctx,
                        loadChunk = { chunks[it] },
                        saveChunk = { _, _, _, _, _ -> },
                    )
                },
            )

            val finished = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(8, finished.batchRetranslate.succeededCount)
            assertEquals(1, persistCalls.get())
            assertEquals(listOf("high", null, null, null, null), effortsSeen.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun benchmark40BlocksAcross8ChunksReducesRequestsWritesAndWallClockByOver15x() = runBlocking {
        val chunkCount = 8
        val blocksPerChunk = 5
        val simulatedLlmDelayMs = 50L
        val chunksById = ConcurrentHashMap<Long, TranslationChunk>()
        for (c in 0 until chunkCount) {
            val chunkId = c + 1L
            val sourceBlocks = (0 until blocksPerChunk).map { b -> "Chunk $chunkId block $b with Dragon" }
            chunksById[chunkId] = TranslationChunk(
                id = chunkId,
                jobId = 42L,
                chunkIndex = c,
                spineIndex = 0,
                startBlockIndex = c * blocksPerChunk,
                endBlockIndex = c * blocksPerChunk + blocksPerChunk - 1,
                blockCount = blocksPerChunk,
                sourceText = EpubExporter.encodeEditedBlocks(sourceBlocks),
                translatedText = null,
                status = ChunkStatus.PENDING,
                updatedAt = 0L,
            )
        }
        val targets = (1L..chunkCount.toLong()).flatMap { chunkId ->
            (0 until blocksPerChunk).map { blockIdx -> ReviewBlockKey(chunkId, blockIdx) }
        }
        assertEquals(40, targets.size)

        // Baseline: serial per-block retranslation (1 LLM request + 1 SQLite write per block)
        val serialRequests = AtomicInteger(0)
        val serialWrites = AtomicInteger(0)
        val serialScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val serialNanos = try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(serialScope, state, Dispatchers.IO)
            measureNanoTime {
                runner.start(targets = targets) { target ->
                    serialRequests.incrementAndGet()
                    delay(simulatedLlmDelayMs)
                    val chunk = chunksById.getValue(target.chunkId)
                    val merged = mergeEditedBlock(
                        existingTranslatedText = chunk.translatedText,
                        blockCount = chunk.blockCount,
                        blockInChunkIndex = target.blockInChunkIndex,
                        newBlockText = "Traduzido ${target.chunkId}:${target.blockInChunkIndex}",
                    )!!
                    serialWrites.incrementAndGet()
                    chunksById[target.chunkId] = chunk.copy(translatedText = merged.encodedText)
                    true
                }
                withTimeout(10_000L) {
                    state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
                }
            }
        } finally {
            serialScope.cancel()
        }

        // Reset chunks for chunked concurrent run
        chunksById.replaceAll { _, chunk -> chunk.copy(translatedText = null) }

        val chunkedRequests = AtomicInteger(0)
        val chunkedWrites = AtomicInteger(0)
        val glossaryIndex = Glossary.buildIndex(listOf(GlossaryTerm(source = "Dragon", target = "Dragão")))
        val fakeClient = object : ProviderClient {
            override fun listModels(): List<String> = listOf("gpt-test")
            override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                chunkedRequests.incrementAndGet()
                Thread.sleep(simulatedLlmDelayMs)
                assertTrue(system.contains("Dragon → Dragão"))
                val decoded = Prompt.decode(text, blocksPerChunk)
                val reply = EpubExporter.encodeEditedBlocks(decoded.map { "PT:$it" })
                return Translation(reply, model, 50, 50)
            }
        }
        val ctx = ResolvedRetranslationContext(
            job = testTranslationJob(id = 42L),
            provider = Provider.OPENAI,
            client = fakeClient,
            model = "gpt-test",
            glossaryIndex = glossaryIndex,
        )

        val chunkedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val chunkedNanos = try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(chunkedScope, state, Dispatchers.IO)
            measureNanoTime {
                runner.startByChunk(
                    targets = targets,
                    maxConcurrency = TranslationEngine.DEFAULT_MAX_CONCURRENCY,
                ) { chunkId, blocks ->
                    translateAndSaveChunkBlocksCore(
                        chunkId = chunkId,
                        blockIndices = blocks.map { it.blockInChunkIndex },
                        ctx = ctx,
                        loadChunk = { chunksById[it] },
                        saveChunk = { _, id, translatedText, updatedAt, markCompleted ->
                            chunkedWrites.incrementAndGet()
                            val current = chunksById.getValue(id)
                            chunksById[id] = current.copy(
                                translatedText = translatedText,
                                status = if (markCompleted) ChunkStatus.COMPLETED else current.status,
                                updatedAt = updatedAt,
                            )
                        },
                    )
                }
                val finished = withTimeout(5_000L) {
                    state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
                }
                assertEquals(40, finished.batchRetranslate.succeededCount)
                assertTrue(finished.batchRetranslate.failedBlockKeys.isEmpty())
            }
        } finally {
            chunkedScope.cancel()
        }

        assertEquals(40, serialRequests.get())
        assertEquals(40, serialWrites.get())
        assertEquals(8, chunkedRequests.get())
        assertEquals(8, chunkedWrites.get())
        for (c in 1L..chunkCount.toLong()) {
            val saved = EpubExporter.decodeChunkBlocks(chunksById.getValue(c).translatedText, blocksPerChunk)
            assertEquals(blocksPerChunk, saved?.size)
            assertEquals(ChunkStatus.COMPLETED, chunksById.getValue(c).status)
        }

        val speedup = serialNanos.toDouble() / chunkedNanos.toDouble()
        assertTrue(
            "Expected >15x speedup from chunked concurrent retranslation, got ${"%.2f".format(speedup)}x (serial=${serialNanos / 1_000_000}ms, chunked=${chunkedNanos / 1_000_000}ms)",
            speedup > 15.0,
        )
    }

    @Test
    fun translateAndSaveChunkBlocksPreservesSiblingUserEditMadeDuringInFlightLlmCall() = runBlocking {
        var persistedChunk = TranslationChunk(
            id = 500L,
            jobId = 7L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 2,
            blockCount = 3,
            sourceText = EpubExporter.encodeEditedBlocks(listOf("Source 0", "Source 1", "Source 2")),
            translatedText = EpubExporter.encodeEditedBlocks(listOf("Old 0", "Old 1", "Old 2")),
            status = ChunkStatus.COMPLETED,
            updatedAt = 10L,
        )

        val fakeClient = object : ProviderClient {
            override fun listModels(): List<String> = listOf("gpt-test")
            override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                // Simulate user editing sibling block 1 while LLM request for blocks [0, 2] is in flight.
                val manualMerge = mergeEditedBlock(
                    existingTranslatedText = persistedChunk.translatedText,
                    blockCount = persistedChunk.blockCount,
                    blockInChunkIndex = 1,
                    newBlockText = "Edição manual do usuário no bloco 1",
                )!!
                persistedChunk = persistedChunk.copy(
                    translatedText = manualMerge.encodedText,
                    updatedAt = 20L,
                )
                return Translation("⟦1⟧\nIA bloco 0\n\n⟦2⟧\nIA bloco 2", model, 10, 10)
            }
        }

        val ctx = ResolvedRetranslationContext(
            job = testTranslationJob(id = 7L),
            provider = Provider.OPENAI,
            client = fakeClient,
            model = "gpt-test",
            glossaryIndex = Glossary.buildIndex(emptyList()),
        )

        val result = translateAndSaveChunkBlocksCore(
            chunkId = 500L,
            blockIndices = listOf(0, 2),
            ctx = ctx,
            loadChunk = { persistedChunk },
            saveChunk = { _, _, translatedText, updatedAt, markCompleted ->
                persistedChunk = persistedChunk.copy(
                    translatedText = translatedText,
                    status = if (markCompleted) ChunkStatus.COMPLETED else ChunkStatus.PENDING,
                    updatedAt = updatedAt,
                )
            },
            nowMs = { 30L },
        )

        assertEquals(listOf(ReviewBlockKey(500L, 0), ReviewBlockKey(500L, 2)), result.succeeded)
        assertTrue(result.failed.isEmpty())
        assertEquals(
            listOf("IA bloco 0", "Edição manual do usuário no bloco 1", "IA bloco 2"),
            EpubExporter.decodeChunkBlocks(persistedChunk.translatedText, 3),
        )
    }

    @Test
    fun translateAndSaveChunkBlocksPreservesTargetBlockUserEditMadeDuringInFlightLlmCall() = runBlocking {
        var persistedChunk = TranslationChunk(
            id = 501L,
            jobId = 7L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 2,
            blockCount = 3,
            sourceText = EpubExporter.encodeEditedBlocks(listOf("Source 0", "Source 1", "Source 2")),
            translatedText = EpubExporter.encodeEditedBlocks(listOf("Old 0", "Old 1", "Old 2")),
            status = ChunkStatus.COMPLETED,
            updatedAt = 10L,
        )

        val fakeClient = object : ProviderClient {
            override fun listModels(): List<String> = listOf("gpt-test")
            override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                // Simulate user editing targeted block 0 while LLM request for [0, 2] is in flight.
                val manualMerge = mergeEditedBlock(
                    existingTranslatedText = persistedChunk.translatedText,
                    blockCount = persistedChunk.blockCount,
                    blockInChunkIndex = 0,
                    newBlockText = "Edição manual no bloco 0",
                )!!
                persistedChunk = persistedChunk.copy(
                    translatedText = manualMerge.encodedText,
                    updatedAt = 20L,
                )
                return Translation("⟦1⟧\nIA bloco 0 antiga\n\n⟦2⟧\nIA bloco 2", model, 10, 10)
            }
        }

        val ctx = ResolvedRetranslationContext(
            job = testTranslationJob(id = 7L),
            provider = Provider.OPENAI,
            client = fakeClient,
            model = "gpt-test",
            glossaryIndex = Glossary.buildIndex(emptyList()),
        )

        val result = translateAndSaveChunkBlocksCore(
            chunkId = 501L,
            blockIndices = listOf(0, 2),
            ctx = ctx,
            loadChunk = { persistedChunk },
            saveChunk = { _, _, translatedText, updatedAt, markCompleted ->
                persistedChunk = persistedChunk.copy(
                    translatedText = translatedText,
                    status = if (markCompleted) ChunkStatus.COMPLETED else ChunkStatus.PENDING,
                    updatedAt = updatedAt,
                )
            },
            nowMs = { 30L },
        )

        assertEquals(listOf(ReviewBlockKey(501L, 0), ReviewBlockKey(501L, 2)), result.succeeded)
        assertTrue(result.failed.isEmpty())
        assertEquals(
            listOf("Edição manual no bloco 0", "Old 1", "IA bloco 2"),
            EpubExporter.decodeChunkBlocks(persistedChunk.translatedText, 3),
        )
    }

    @Test
    fun translateAndSaveChunkBlocksSkipsDbWriteWhenAllTargetedBlocksWereEditedByUserInFlight() = runBlocking {
        var persistedChunk = TranslationChunk(
            id = 502L,
            jobId = 7L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 1,
            blockCount = 2,
            sourceText = EpubExporter.encodeEditedBlocks(listOf("Source 0", "Source 1")),
            translatedText = EpubExporter.encodeEditedBlocks(listOf("Old 0", "Old 1")),
            status = ChunkStatus.COMPLETED,
            updatedAt = 10L,
        )
        val saveCalls = AtomicInteger(0)

        val fakeClient = object : ProviderClient {
            override fun listModels(): List<String> = listOf("gpt-test")
            override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                val manualMerge = mergeEditedBlocks(
                    existingTranslatedText = persistedChunk.translatedText,
                    blockCount = persistedChunk.blockCount,
                    updatesByBlockIndex = mapOf(0 to "Manual 0", 1 to "Manual 1"),
                )!!
                persistedChunk = persistedChunk.copy(translatedText = manualMerge.encodedText, updatedAt = 20L)
                return Translation("⟦1⟧\nIA 0\n\n⟦2⟧\nIA 1", model, 10, 10)
            }
        }

        val ctx = ResolvedRetranslationContext(
            job = testTranslationJob(id = 7L),
            provider = Provider.OPENAI,
            client = fakeClient,
            model = "gpt-test",
            glossaryIndex = Glossary.buildIndex(emptyList()),
        )

        val result = translateAndSaveChunkBlocksCore(
            chunkId = 502L,
            blockIndices = listOf(0, 1),
            ctx = ctx,
            loadChunk = { persistedChunk },
            saveChunk = { _, _, _, _, _ -> saveCalls.incrementAndGet() },
        )

        assertEquals(0, saveCalls.get())
        assertEquals(listOf(ReviewBlockKey(502L, 0), ReviewBlockKey(502L, 1)), result.succeeded)
        assertTrue(result.failed.isEmpty())
        assertEquals(
            listOf("Manual 0", "Manual 1"),
            EpubExporter.decodeChunkBlocks(persistedChunk.translatedText, 2),
        )
    }

    @Test
    fun translateAndSaveChunkBlocksPreservesUserEditDuringBadOutputFallback() = runBlocking {
        var persistedChunk = TranslationChunk(
            id = 503L,
            jobId = 7L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 2,
            blockCount = 3,
            sourceText = EpubExporter.encodeEditedBlocks(listOf("Block A", "Block B", "Block C")),
            translatedText = EpubExporter.encodeEditedBlocks(listOf("Old A", "Old B", "Old C")),
            status = ChunkStatus.COMPLETED,
            updatedAt = 10L,
        )

        val fakeClient = object : ProviderClient {
            override fun listModels(): List<String> = listOf("gpt-test")
            override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                return when {
                    text.contains("⟦2⟧") -> Translation("⟦1⟧\nResposta malformada", model, 10, 10)
                    text.contains("Block A") -> {
                        // User edits Block B while fallback is running on Block A
                        val manual = mergeEditedBlock(
                            existingTranslatedText = persistedChunk.translatedText,
                            blockCount = 3,
                            blockInChunkIndex = 1,
                            newBlockText = "Edição manual durante fallback",
                        )!!
                        persistedChunk = persistedChunk.copy(translatedText = manual.encodedText)
                        Translation("⟦1⟧\nFallback A", model, 5, 5)
                    }
                    text.contains("Block B") -> Translation("⟦1⟧\nFallback B (deve ser ignorado)", model, 5, 5)
                    else -> Translation("⟦1⟧\nFallback C", model, 5, 5)
                }
            }
        }

        val ctx = ResolvedRetranslationContext(
            job = testTranslationJob(id = 7L),
            provider = Provider.OPENAI,
            client = fakeClient,
            model = "gpt-test",
            glossaryIndex = Glossary.buildIndex(emptyList()),
        )

        val result = translateAndSaveChunkBlocksCore(
            chunkId = 503L,
            blockIndices = listOf(0, 1, 2),
            ctx = ctx,
            loadChunk = { persistedChunk },
            saveChunk = { _, _, translatedText, updatedAt, markCompleted ->
                persistedChunk = persistedChunk.copy(
                    translatedText = translatedText,
                    status = if (markCompleted) ChunkStatus.COMPLETED else ChunkStatus.PENDING,
                    updatedAt = updatedAt,
                )
            },
        )

        assertTrue(result.failed.isEmpty())
        assertEquals(
            listOf("Fallback A", "Edição manual durante fallback", "Fallback C"),
            EpubExporter.decodeChunkBlocks(persistedChunk.translatedText, 3),
        )
    }

    @Test
    fun translateAndSaveChunkBlocksSkipsQueuedBlockAlreadyManuallyEditedDuringBatch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val runner = ReviewBatchRetranslationRunner(scope, state, Dispatchers.Default)

            val chunks = ConcurrentHashMap<Long, TranslationChunk>().apply {
                put(
                    1L,
                    TranslationChunk(
                        id = 1L,
                        jobId = 7L,
                        chunkIndex = 0,
                        spineIndex = 0,
                        startBlockIndex = 0,
                        endBlockIndex = 0,
                        blockCount = 1,
                        sourceText = EpubExporter.encodeEditedBlocks(listOf("Chunk 1 src")),
                        translatedText = EpubExporter.encodeEditedBlocks(listOf("Old 1")),
                        status = ChunkStatus.COMPLETED,
                        updatedAt = 0L,
                    ),
                )
                put(
                    2L,
                    TranslationChunk(
                        id = 2L,
                        jobId = 7L,
                        chunkIndex = 1,
                        spineIndex = 0,
                        startBlockIndex = 1,
                        endBlockIndex = 2,
                        blockCount = 2,
                        sourceText = EpubExporter.encodeEditedBlocks(listOf("Chunk 2 block 0", "Chunk 2 block 1")),
                        translatedText = EpubExporter.encodeEditedBlocks(listOf("Old 2:0", "Old 2:1")),
                        status = ChunkStatus.COMPLETED,
                        updatedAt = 0L,
                    ),
                )
            }

            val promptsSent = CopyOnWriteArrayList<String>()
            val fakeClient = object : ProviderClient {
                override fun listModels(): List<String> = listOf("gpt-test")
                override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                    promptsSent.add(text)
                    if (text.contains("Chunk 1 src")) {
                        // While chunk 1 is running, user manually edits queued (chunk 2, block 0).
                        val chunk2 = chunks.getValue(2L)
                        val manual = mergeEditedBlock(
                            existingTranslatedText = chunk2.translatedText,
                            blockCount = 2,
                            blockInChunkIndex = 0,
                            newBlockText = "Editado na fila 2:0",
                        )!!
                        chunks[2L] = chunk2.copy(translatedText = manual.encodedText)
                        runner.markBlockManuallyEdited(ReviewBlockKey(2L, 0))
                        return Translation("⟦1⟧\nIA 1:0", model, 5, 5)
                    }
                    return Translation("⟦1⟧\nIA 2:1", model, 5, 5)
                }
            }

            val ctx = ResolvedRetranslationContext(
                job = testTranslationJob(id = 7L),
                provider = Provider.OPENAI,
                client = fakeClient,
                model = "gpt-test",
                glossaryIndex = Glossary.buildIndex(emptyList()),
            )

            assertTrue(
                runner.startByChunk(
                    targets = listOf(
                        ReviewBlockKey(1L, 0),
                        ReviewBlockKey(2L, 0),
                        ReviewBlockKey(2L, 1),
                    ),
                    maxConcurrency = 1,
                ) { chunkId, blocks ->
                    translateAndSaveChunkBlocksCore(
                        chunkId = chunkId,
                        blockIndices = blocks.map { it.blockInChunkIndex },
                        ctx = ctx,
                        loadChunk = { chunks[it] },
                        saveChunk = { _, id, translatedText, updatedAt, markCompleted ->
                            val cur = chunks.getValue(id)
                            chunks[id] = cur.copy(
                                translatedText = translatedText,
                                status = if (markCompleted) ChunkStatus.COMPLETED else ChunkStatus.PENDING,
                                updatedAt = updatedAt,
                            )
                        },
                        isBlockManuallyEdited = { id, idx ->
                            runner.isBlockManuallyEdited(ReviewBlockKey(id, idx))
                        },
                    )
                },
            )

            val finished = withTimeout(2_000L) {
                state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }

            assertEquals(3, finished.batchRetranslate.succeededCount)
            assertTrue(finished.batchRetranslate.failedBlockKeys.isEmpty())
            assertFalse(
                "Queued block manually edited by user must not be sent to LLM",
                promptsSent.any { it.contains("Chunk 2 block 0") },
            )
            assertEquals(
                listOf("Editado na fila 2:0", "IA 2:1"),
                EpubExporter.decodeChunkBlocks(chunks.getValue(2L).translatedText, 2),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun concurrentManualEditAndChunkRetranslationWithWriteLockNeverLoseUpdates() = runBlocking {
        val chunkLock = Mutex()
        var persistedChunk = TranslationChunk(
            id = 504L,
            jobId = 7L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 1,
            blockCount = 2,
            sourceText = EpubExporter.encodeEditedBlocks(listOf("Source 0", "Source 1")),
            translatedText = EpubExporter.encodeEditedBlocks(listOf("Init 0", "Init 1")),
            status = ChunkStatus.COMPLETED,
            updatedAt = 0L,
        )

        val llmStarted = CompletableDeferred<Unit>()
        val allowLlmFinish = CompletableDeferred<Unit>()

        val fakeClient = object : ProviderClient {
            override fun listModels(): List<String> = listOf("gpt-test")
            override fun translate(model: String, system: String, text: String, effort: String?): Translation {
                llmStarted.complete(Unit)
                runBlocking { allowLlmFinish.await() }
                return Translation("⟦1⟧\nIA 0", model, 5, 5)
            }
        }

        val ctx = ResolvedRetranslationContext(
            job = testTranslationJob(id = 7L),
            provider = Provider.OPENAI,
            client = fakeClient,
            model = "gpt-test",
            glossaryIndex = Glossary.buildIndex(emptyList()),
        )

        val retranslateJob = launch(Dispatchers.IO) {
            translateAndSaveChunkBlocksCore(
                chunkId = 504L,
                blockIndices = listOf(0),
                ctx = ctx,
                loadChunk = { persistedChunk },
                saveChunk = { _, _, translatedText, updatedAt, markCompleted ->
                    delay(30L)
                    persistedChunk = persistedChunk.copy(
                        translatedText = translatedText,
                        status = if (markCompleted) ChunkStatus.COMPLETED else ChunkStatus.PENDING,
                        updatedAt = updatedAt,
                    )
                },
                withChunkWriteLock = { _, action -> chunkLock.withLock { action() } },
            )
        }

        withTimeout(2_000L) { llmStarted.await() }

        // Fire manual edit on block 1 concurrently right as LLM finishes and tries to persist block 0.
        val manualEditJob = launch(Dispatchers.IO) {
            chunkLock.withLock {
                val current = persistedChunk
                delay(30L)
                val merged = mergeEditedBlock(
                    existingTranslatedText = current.translatedText,
                    blockCount = current.blockCount,
                    blockInChunkIndex = 1,
                    newBlockText = "Manual 1 concorrente",
                )!!
                persistedChunk = current.copy(translatedText = merged.encodedText)
            }
        }
        allowLlmFinish.complete(Unit)

        withTimeout(2_000L) {
            retranslateJob.join()
            manualEditJob.join()
        }

        assertEquals(
            listOf("IA 0", "Manual 1 concorrente"),
            EpubExporter.decodeChunkBlocks(persistedChunk.translatedText, 2),
        )
    }

    private fun testTranslationJob(
        id: Long = 1L,
        effort: String? = "medium",
    ): TranslationJob = TranslationJob(
        id = id,
        bookId = 1L,
        status = "COMPLETED",
        provider = Provider.OPENAI.name,
        modelId = "gpt-test",
        effort = effort,
        blockTotal = 10,
        blockDone = 0,
        createdAt = 0L,
        updatedAt = 0L,
    )
}
