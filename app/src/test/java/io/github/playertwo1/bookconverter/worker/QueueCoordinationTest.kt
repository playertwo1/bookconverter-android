package io.github.playertwo1.bookconverter.worker

import androidx.work.BackoffPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import io.github.playertwo1.bookconverter.core.provider.BatchItemResult
import io.github.playertwo1.bookconverter.core.provider.BatchJobState
import io.github.playertwo1.bookconverter.core.provider.BatchProviderClient
import io.github.playertwo1.bookconverter.core.provider.BatchRequestItem
import io.github.playertwo1.bookconverter.core.provider.BatchStatus
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.data.BatchApplySummary
import io.github.playertwo1.bookconverter.data.BatchChunkMeta
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import io.github.playertwo1.bookconverter.data.TranslationJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueCoordinationTest {

    @Test
    fun buildWorkRequestUsesExponentialBackoffAndConnectedConstraint() {
        val request = QueueManager.buildWorkRequest(delaySeconds = 30L)
        val spec = request.workSpec
        assertEquals(BackoffPolicy.EXPONENTIAL, spec.backoffPolicy)
        assertEquals(30_000L, spec.backoffDelayDuration)
        assertEquals(30_000L, spec.initialDelay)
        assertEquals(NetworkType.CONNECTED, spec.constraints.requiredNetworkType)
    }

    @Test
    fun enqueueDoesNotScheduleFallbackWhenServiceStarts() {
        var serviceStarts = 0
        var fallbacks = 0

        QueueManager.enqueueWith(
            startService = { serviceStarts++ },
            scheduleFallback = { fallbacks++ },
        )

        assertEquals(1, serviceStarts)
        assertEquals(0, fallbacks)
    }

    @Test
    fun enqueueSchedulesFallbackWhenServiceStartThrowsRuntimeException() {
        var fallbacks = 0

        QueueManager.enqueueWith(
            startService = { throw IllegalStateException("ForegroundServiceStartNotAllowed") },
            scheduleFallback = { fallbacks++ },
        )

        assertEquals(1, fallbacks)
    }

    @Test
    fun cancelWorkIfIdleCancelsOnlyWhenNoRunnableJobsRemain() = runBlocking {
        var cancelCalls = 0

        QueueManager.cancelWorkIfIdle(
            hasRunnableJob = { true },
            cancelWork = { cancelCalls++ },
        )
        assertEquals(0, cancelCalls)

        QueueManager.cancelWorkIfIdle(
            hasRunnableJob = { false },
            cancelWork = { cancelCalls++ },
        )
        assertEquals(1, cancelCalls)
    }

    @Test
    fun workerSkipsForegroundAndReturnsSuccessWhenRunnerLockIsHeld() = runBlocking {
        var setForegroundCalled = false
        var runnerExecuted = false

        TranslationRunner.lock.withLock {
            val runResult = TranslationRunner.runWithLock(
                onLockAcquired = { setForegroundCalled = true },
                block = {
                    runnerExecuted = true
                    RunResult.DONE
                },
            )
            assertEquals(RunResult.BUSY, runResult)
            assertEquals(ListenableWorker.Result.success(), TranslationWorker.resultFor(runResult))
        }

        assertFalse(setForegroundCalled)
        assertFalse(runnerExecuted)
    }

    @Test
    fun workerAcquiresLockBeforeForegroundAndMapsWaitResultsToRetry() = runBlocking {
        val events = mutableListOf<String>()

        val runResult = TranslationRunner.runWithLock(
            onLockAcquired = {
                assertTrue(TranslationRunner.lock.isLocked)
                events += "foreground"
            },
            block = {
                assertTrue(TranslationRunner.lock.isLocked)
                events += "runQueue"
                RunResult.WAIT_NETWORK
            },
        )

        assertFalse(TranslationRunner.lock.isLocked)
        assertEquals(listOf("foreground", "runQueue"), events)
        assertEquals(ListenableWorker.Result.retry(), TranslationWorker.resultFor(runResult))
        assertEquals(ListenableWorker.Result.retry(), TranslationWorker.resultFor(RunResult.WAIT_BATCH))
        assertEquals(ListenableWorker.Result.success(), TranslationWorker.resultFor(RunResult.DONE))
    }

    @Test
    fun awaitIdleSuspendsUntilRunnerLockIsReleased() = runBlocking {
        val lockAcquired = CompletableDeferred<Unit>()
        val releaseLock = CompletableDeferred<Unit>()

        val holder = async {
            TranslationRunner.lock.withLock {
                lockAcquired.complete(Unit)
                releaseLock.await()
            }
        }
        lockAcquired.await()

        val waiter = async { TranslationRunner.awaitIdle() }
        yield()
        assertFalse(waiter.isCompleted)

        releaseLock.complete(Unit)
        holder.await()
        waiter.await()
        assertTrue(waiter.isCompleted)
    }

    @Test
    fun driveLoopCancelsWorkOnDoneAndRemovesNotification() = runBlocking {
        var cancelCalls = 0
        var handOffCalls = 0

        val keepNotification = TranslationService.runDriveLoop(
            runOnce = { RunResult.DONE },
            tryConsumeWake = { false },
            awaitIdle = {},
            notifyWaiting = {},
            handOff = { handOffCalls++ },
            cancelWork = { cancelCalls++ },
        )

        assertFalse(keepNotification)
        assertEquals(1, cancelCalls)
        assertEquals(0, handOffCalls)
    }

    @Test
    fun driveLoopHandsOffWaitNetworkImmediatelyWithoutCancelingWork() = runBlocking {
        var runCalls = 0
        var notifyCalls = 0
        var handOffCalls = 0
        var cancelCalls = 0

        val keepNotification = TranslationService.runDriveLoop(
            runOnce = {
                runCalls++
                RunResult.WAIT_NETWORK
            },
            tryConsumeWake = { false },
            awaitIdle = {},
            notifyWaiting = { notifyCalls++ },
            handOff = { handOffCalls++ },
            cancelWork = { cancelCalls++ },
        )

        assertTrue(keepNotification)
        assertEquals(1, runCalls)
        assertEquals(1, notifyCalls)
        assertEquals(1, handOffCalls)
        assertEquals(0, cancelCalls)
    }

    @Test
    fun driveLoopAwaitsIdleOnBusyThenCompletesAndCancelsWork() = runBlocking {
        val results = ArrayDeque(listOf(RunResult.BUSY, RunResult.DONE))
        var awaitIdleCalls = 0
        var cancelCalls = 0

        val keepNotification = TranslationService.runDriveLoop(
            runOnce = { results.removeFirst() },
            tryConsumeWake = { false },
            awaitIdle = { awaitIdleCalls++ },
            notifyWaiting = {},
            handOff = {},
            cancelWork = { cancelCalls++ },
        )

        assertFalse(keepNotification)
        assertEquals(1, awaitIdleCalls)
        assertEquals(1, cancelCalls)
    }

    @Test
    fun withMaintenanceLockWaitsForActiveRunAndBlocksNewRuns() = runBlocking {
        val lockAcquired = CompletableDeferred<Unit>()
        val releaseLock = CompletableDeferred<Unit>()

        val activeRun = async {
            TranslationRunner.runWithLock(
                block = {
                    lockAcquired.complete(Unit)
                    releaseLock.await()
                    RunResult.DONE
                },
            )
        }
        lockAcquired.await()

        val maintenanceStarted = CompletableDeferred<Unit>()
        val releaseMaintenance = CompletableDeferred<Unit>()
        val maintenance = async {
            TranslationRunner.withMaintenanceLock {
                maintenanceStarted.complete(Unit)
                val nestedRun = TranslationRunner.runWithLock(block = { RunResult.DONE })
                assertEquals(RunResult.BUSY, nestedRun)
                releaseMaintenance.await()
                "restored"
            }
        }

        yield()
        assertFalse(maintenanceStarted.isCompleted)

        releaseLock.complete(Unit)
        assertEquals(RunResult.DONE, activeRun.await())

        maintenanceStarted.await()
        assertTrue(TranslationRunner.lock.isLocked)

        releaseMaintenance.complete(Unit)
        assertEquals("restored", maintenance.await())
        assertFalse(TranslationRunner.lock.isLocked)
    }

    @Test
    fun withQuiescedWorkersSuppressesEnqueueAndReleasesOnError() = runBlocking {
        var cancelCalls = 0
        var stopCalls = 0
        var enqueueCalls = 0

        try {
            QueueManager.withQuiescedWorkers(
                cancelWork = { cancelCalls++ },
                stopService = { stopCalls++ },
                withMaintenanceLock = { inner -> TranslationRunner.withMaintenanceLock(inner) },
                block = {
                    assertTrue(QueueManager.isQuiesced())
                    QueueManager.enqueueWith(
                        startService = { enqueueCalls++ },
                        scheduleFallback = { enqueueCalls++ },
                    )
                    throw IllegalStateException("boom")
                },
            )
        } catch (_: IllegalStateException) {
            // expected
        }

        assertEquals(1, cancelCalls)
        assertEquals(1, stopCalls)
        assertEquals(0, enqueueCalls)
        assertFalse(QueueManager.isQuiesced())
        assertFalse(TranslationRunner.lock.isLocked)

        QueueManager.enqueueWith(
            startService = { enqueueCalls++ },
            scheduleFallback = { enqueueCalls++ },
        )
        assertEquals(1, enqueueCalls)
    }

    @Test
    fun driveLoopExitsWithoutHandOffWhenQuiesced() = runBlocking {
        var handOffCalls = 0
        var notifyCalls = 0
        var awaitIdleCalls = 0
        var quiesced = false

        val keepNotification = TranslationService.runDriveLoop(
            runOnce = {
                quiesced = true
                RunResult.WAIT_NETWORK
            },
            tryConsumeWake = { false },
            awaitIdle = { awaitIdleCalls++ },
            notifyWaiting = { notifyCalls++ },
            handOff = { handOffCalls++ },
            cancelWork = {},
            isQuiesced = { quiesced },
        )

        assertFalse(keepNotification)
        assertEquals(0, handOffCalls)
        assertEquals(0, notifyCalls)
        assertEquals(0, awaitIdleCalls)
    }

    @Test
    fun resumeJobWithRunsAtomicStoreResumeBeforeEnqueue() = runBlocking {
        val events = mutableListOf<String>()

        QueueManager.resumeJobWith(
            resumeInStore = { events += "resumeInStore" },
            enqueue = { events += "enqueue" },
        )

        assertEquals(listOf("resumeInStore", "enqueue"), events)
    }

    @Test
    fun resumeJobWithDoesNotEnqueueWhenStoreTransactionFails() = runBlocking {
        var enqueued = false
        var threw = false

        try {
            QueueManager.resumeJobWith(
                resumeInStore = { error("DB failure") },
                enqueue = { enqueued = true },
            )
        } catch (_: IllegalStateException) {
            threw = true
        }

        assertTrue(threw)
        assertFalse(enqueued)
    }

    private class InMemoryBatchHarness(
        initialBatchId: String?,
        initialChunks: List<TranslationChunk>,
    ) {
        var job = TranslationJob(
            id = 1L,
            bookId = 10L,
            status = if (initialBatchId == null) JobStatus.QUEUED else JobStatus.WAITING_BATCH,
            provider = "OPENAI",
            modelId = "gpt-4o",
            blockTotal = initialChunks.size,
            createdAt = 100L,
            updatedAt = 100L,
            executionMode = "BATCH",
            remoteBatchId = initialBatchId,
        )
        val chunks = initialChunks.toMutableList()
        var autoUploadCalls = 0

        fun resumeAtomically(clearBudget: Boolean = false) {
            for (i in chunks.indices) {
                if (chunks[i].status == ChunkStatus.FAILED) {
                    chunks[i] = chunks[i].copy(status = ChunkStatus.PENDING, errorMessage = null)
                }
            }
            job = job.copy(
                status = JobStatus.QUEUED,
                failureReason = null,
                tokenBudget = if (clearBudget) null else job.tokenBudget,
            )
        }

        suspend fun step(client: BatchProviderClient): BatchRunResult {
            return TranslationRunner.executeBatchJobStep(
                job = job,
                batchClient = client,
                pendingChunks = { chunks.filter { it.status == ChunkStatus.PENDING } },
                failedChunkCount = { chunks.count { it.status == ChunkStatus.FAILED } },
                totalChunkCount = { chunks.size },
                buildRequestItems = { pending ->
                    pending.map { c ->
                        BatchRequestItem(
                            customId = c.id.toString(),
                            systemPrompt = "sys",
                            userText = c.sourceText,
                        )
                    }
                },
                batchChunkMeta = {
                    chunks.associate { c ->
                        c.id to BatchChunkMeta(c.id, c.status, c.blockCount, c.attemptCount)
                    }
                },
                applyBatchResults = { completed, failed, _ ->
                    for (item in failed) {
                        val idx = chunks.indexOfFirst { it.id == item.chunkId }
                        if (idx >= 0) {
                            chunks[idx] = chunks[idx].copy(
                                status = ChunkStatus.FAILED,
                                attemptCount = item.attemptCount,
                                errorMessage = item.errorMessage,
                            )
                        }
                    }
                    for (item in completed) {
                        val idx = chunks.indexOfFirst { it.id == item.chunkId }
                        if (idx >= 0) {
                            chunks[idx] = chunks[idx].copy(
                                status = ChunkStatus.COMPLETED,
                                translatedText = item.translatedText,
                                inputTokens = item.inputTokens,
                                outputTokens = item.outputTokens,
                            )
                        }
                    }
                    BatchApplySummary(
                        totalChunks = chunks.size,
                        pendingChunks = chunks.count { it.status == ChunkStatus.PENDING },
                        failedChunks = chunks.count { it.status == ChunkStatus.FAILED },
                    )
                },
                updateJobStatus = { status, reason, ts ->
                    job = job.copy(status = status, failureReason = reason, updatedAt = ts)
                },
                updateJobBatchId = { batchId, status, ts ->
                    job = job.copy(remoteBatchId = batchId, status = status, updatedAt = ts)
                },
                clearJobBatchIdAndUpdateStatus = { status, reason, ts ->
                    job = job.copy(remoteBatchId = null, status = status, failureReason = reason, updatedAt = ts)
                },
                onAutoUpload = { autoUploadCalls++ },
                nowProvider = { 1000L },
            )
        }
    }

    private fun sampleChunk(id: Long, index: Int, status: String = ChunkStatus.PENDING): TranslationChunk =
        TranslationChunk(
            id = id,
            jobId = 1L,
            chunkIndex = index,
            spineIndex = 0,
            startBlockIndex = index,
            endBlockIndex = index,
            blockCount = 1,
            sourceText = "⟦1⟧\nChunk $id",
            status = status,
            updatedAt = 100L,
        )

    @Test
    fun batchPartialFailureClearsRemoteBatchIdAndResumeSubmitsOnlyRemainingChunks() = runBlocking {
        val harness = InMemoryBatchHarness(
            initialBatchId = "batch_1",
            initialChunks = listOf(
                sampleChunk(1L, 0),
                sampleChunk(2L, 1),
                sampleChunk(3L, 2),
            ),
        )
        val submittedBatches = mutableListOf<List<String>>()
        val polledBatches = mutableListOf<String>()

        val firstClient = object : BatchProviderClient {
            override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>): String {
                submittedBatches += items.map { it.customId }
                return "batch_unexpected"
            }
            override suspend fun pollBatch(batchId: String): BatchStatus {
                polledBatches += batchId
                return BatchStatus(batchId, BatchJobState.COMPLETED, doneCount = 3, totalCount = 3)
            }
            override suspend fun fetchResults(batchId: String): List<BatchItemResult> = listOf(
                BatchItemResult("1", "⟦1⟧\nTraduzido 1", 10L, 12L),
                BatchItemResult("2", null, errorMessage = "Server error"),
                // Chunk 3 omitted -> stays PENDING
            )
        }

        val firstResult = harness.step(firstClient)
        assertEquals(BatchRunResult.DONE, firstResult)
        assertEquals(JobStatus.FAILED, harness.job.status)
        assertNull("Partial batch failure must clear remoteBatchId", harness.job.remoteBatchId)
        assertEquals(0, harness.autoUploadCalls)
        assertEquals(listOf("batch_1"), polledBatches)

        // Resume resets FAILED chunk 2 -> PENDING, keeps COMPLETED chunk 1, and submits a fresh batch for chunks 2 & 3.
        harness.resumeAtomically()
        val secondClient = object : BatchProviderClient {
            override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>): String {
                submittedBatches += items.map { it.customId }
                return "batch_2"
            }
            override suspend fun pollBatch(batchId: String): BatchStatus = error("Should submit fresh batch, not poll")
            override suspend fun fetchResults(batchId: String): List<BatchItemResult> = error("Should submit fresh batch")
        }

        val resumeResult = harness.step(secondClient)
        assertEquals(BatchRunResult.RETRY, resumeResult)
        assertEquals("batch_2", harness.job.remoteBatchId)
        assertEquals(JobStatus.WAITING_BATCH, harness.job.status)
        assertEquals(listOf(listOf("2", "3")), submittedBatches)
    }

    @Test
    fun batchTerminalStatesClearRemoteBatchIdAndMarkFailed() = runBlocking {
        for (terminalState in listOf(BatchJobState.FAILED, BatchJobState.EXPIRED, BatchJobState.CANCELLED)) {
            val harness = InMemoryBatchHarness(
                initialBatchId = "batch_terminal_${terminalState.name}",
                initialChunks = listOf(sampleChunk(1L, 0)),
            )
            val client = object : BatchProviderClient {
                override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>) = error("unused")
                override suspend fun pollBatch(batchId: String) = BatchStatus(batchId, terminalState, 0, 1)
                override suspend fun fetchResults(batchId: String) = error("unused")
            }

            val result = harness.step(client)
            assertEquals(BatchRunResult.DONE, result)
            assertEquals(JobStatus.FAILED, harness.job.status)
            assertNull("Terminal state $terminalState must clear remoteBatchId", harness.job.remoteBatchId)
            assertEquals(0, harness.autoUploadCalls)
        }
    }

    @Test
    fun batchRecoverableProviderErrorsPreserveRemoteBatchIdAcrossPollAndFetch() = runBlocking {
        val scenarios = listOf(
            Triple(ErrorKind.INVALID_KEY, JobStatus.FAILED, BatchRunResult.DONE),
            Triple(ErrorKind.NETWORK, JobStatus.WAITING_NETWORK, BatchRunResult.RETRY),
            Triple(ErrorKind.RATE_LIMIT, JobStatus.WAITING_RATE_LIMIT, BatchRunResult.RETRY),
        )

        for ((errorKind, expectedStatus, expectedRunResult) in scenarios) {
            // 1. Error during pollBatch
            val pollHarness = InMemoryBatchHarness("batch_active", listOf(sampleChunk(1L, 0)))
            val pollErrorClient = object : BatchProviderClient {
                override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>) = error("must not resubmit")
                override suspend fun pollBatch(batchId: String): BatchStatus =
                    throw ProviderError(401, "Error $errorKind", errorKind)
                override suspend fun fetchResults(batchId: String) = error("unused")
            }
            assertEquals(expectedRunResult, pollHarness.step(pollErrorClient))
            assertEquals(expectedStatus, pollHarness.job.status)
            assertEquals("batch_active", pollHarness.job.remoteBatchId)

            // 2. Error during fetchResults
            val fetchHarness = InMemoryBatchHarness("batch_active", listOf(sampleChunk(1L, 0)))
            val fetchErrorClient = object : BatchProviderClient {
                override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>) = error("must not resubmit")
                override suspend fun pollBatch(batchId: String) = BatchStatus(batchId, BatchJobState.COMPLETED, 1, 1)
                override suspend fun fetchResults(batchId: String): List<BatchItemResult> =
                    throw ProviderError(401, "Error $errorKind", errorKind)
            }
            assertEquals(expectedRunResult, fetchHarness.step(fetchErrorClient))
            assertEquals(expectedStatus, fetchHarness.job.status)
            assertEquals("batch_active", fetchHarness.job.remoteBatchId)
        }

        // Resuming after INVALID_KEY polls the existing remoteBatchId instead of submitting a new batch.
        val recoverHarness = InMemoryBatchHarness("batch_existing", listOf(sampleChunk(1L, 0)))
        val invalidKeyClient = object : BatchProviderClient {
            override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>) = error("must not resubmit")
            override suspend fun pollBatch(batchId: String): BatchStatus =
                throw ProviderError(401, "Chave inválida", ErrorKind.INVALID_KEY)
            override suspend fun fetchResults(batchId: String) = error("unused")
        }
        assertEquals(BatchRunResult.DONE, recoverHarness.step(invalidKeyClient))
        assertEquals(JobStatus.FAILED, recoverHarness.job.status)
        assertEquals("batch_existing", recoverHarness.job.remoteBatchId)

        recoverHarness.resumeAtomically()
        val polledIds = mutableListOf<String>()
        val fixedKeyClient = object : BatchProviderClient {
            override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>) = error("must not resubmit")
            override suspend fun pollBatch(batchId: String): BatchStatus {
                polledIds += batchId
                return BatchStatus(batchId, BatchJobState.COMPLETED, 1, 1)
            }
            override suspend fun fetchResults(batchId: String): List<BatchItemResult> = listOf(
                BatchItemResult("1", "⟦1⟧\nTraduzido", 10L, 12L),
            )
        }
        assertEquals(BatchRunResult.DONE, recoverHarness.step(fixedKeyClient))
        assertEquals(listOf("batch_existing"), polledIds)
        assertEquals(JobStatus.COMPLETED, recoverHarness.job.status)
        assertEquals(1, recoverHarness.autoUploadCalls)
    }

    @Test
    fun batchEmptyPendingGuardBlocksCompletionAndAutoUploadWhenFailedChunksExist() = runBlocking {
        val harness = InMemoryBatchHarness(
            initialBatchId = null,
            initialChunks = listOf(
                sampleChunk(1L, 0, ChunkStatus.COMPLETED),
                sampleChunk(2L, 1, ChunkStatus.FAILED),
            ),
        )
        val unusedClient = object : BatchProviderClient {
            override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>) = error("unused")
            override suspend fun pollBatch(batchId: String) = error("unused")
            override suspend fun fetchResults(batchId: String) = error("unused")
        }

        val result = harness.step(unusedClient)
        assertEquals(BatchRunResult.DONE, result)
        assertEquals(JobStatus.FAILED, harness.job.status)
        assertEquals(0, harness.autoUploadCalls)
    }

    @Test
    fun batchEmptyPendingCompletesAndUploadsWhenNoFailedChunksExist() = runBlocking {
        val harness = InMemoryBatchHarness(
            initialBatchId = null,
            initialChunks = listOf(
                sampleChunk(1L, 0, ChunkStatus.COMPLETED),
                sampleChunk(2L, 1, ChunkStatus.COMPLETED),
            ),
        )
        val unusedClient = object : BatchProviderClient {
            override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>) = error("unused")
            override suspend fun pollBatch(batchId: String) = error("unused")
            override suspend fun fetchResults(batchId: String) = error("unused")
        }

        val result = harness.step(unusedClient)
        assertEquals(BatchRunResult.DONE, result)
        assertEquals(JobStatus.COMPLETED, harness.job.status)
        assertEquals(1, harness.autoUploadCalls)
    }
}
