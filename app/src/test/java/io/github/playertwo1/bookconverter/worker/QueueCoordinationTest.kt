package io.github.playertwo1.bookconverter.worker

import androidx.work.BackoffPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
