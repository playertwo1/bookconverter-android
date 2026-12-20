package io.github.playertwo1.bookconverter.worker

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.work.ExistingWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps translating with the screen locked. A plain foreground service (not a WorkManager job) because, since
 * Android 16, jobs running next to a foreground service still spend the app's job runtime quota.
 */
class TranslationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loop: Job? = null
    private var lastStartId = 0

    /** Signals a new start request (new job, resume) to a loop that is waiting or about to finish. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            startForeground(
                TranslationRunner.NOTIFICATION_ID,
                notification("Traduzindo…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "startForeground refused: ${e.javaClass.simpleName}")
            if (!QueueManager.isQuiesced()) {
                QueueManager.scheduleWork(this, 0L, ExistingWorkPolicy.REPLACE)
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (QueueManager.isQuiesced()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        QueueManager.cancelWork(this)
        wake.trySend(Unit)
        if (loop?.isActive != true) loop = scope.launch { drive() }
        return START_NOT_STICKY
    }

    private suspend fun drive() {
        val keepNotification = runDriveLoop(
            runOnce = { withContext(Dispatchers.IO) { TranslationRunner(applicationContext).run() } },
            tryConsumeWake = { wake.tryReceive().isSuccess },
            awaitIdle = { TranslationRunner.awaitIdle() },
            notifyWaiting = { notify("Aguardando rede ou o limite do provedor…") },
            handOff = { handOff() },
            cancelWork = { QueueManager.cancelWork(this) },
            onError = { e -> Log.w(TAG, "Queue stopped: ${e.javaClass.simpleName}") },
        )
        stopForeground(if (keepNotification) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    private fun handOff() {
        if (QueueManager.isQuiesced()) return
        QueueManager.scheduleWork(this, HANDOFF_DELAY_SECONDS, ExistingWorkPolicy.REPLACE)
    }

    /** dataSync services get a limited number of hours per day (Android 15+). */
    override fun onTimeout(startId: Int, fgsType: Int) {
        loop?.cancel()
        handOff()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(text: String): Notification =
        TranslationRunner(applicationContext).run {
            createNotificationChannel()
            buildNotification("Tradução de livros", text, 0, 0, 0L)
        }

    private fun notify(text: String) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(TranslationRunner.NOTIFICATION_ID, notification(text))
    }

    internal companion object {
        const val TAG = "TranslationService"
        const val HANDOFF_DELAY_SECONDS = 30L

        internal suspend fun runDriveLoop(
            runOnce: suspend () -> RunResult,
            tryConsumeWake: () -> Boolean,
            awaitIdle: suspend () -> Unit,
            notifyWaiting: () -> Unit,
            handOff: () -> Unit,
            cancelWork: () -> Unit,
            onError: (Exception) -> Unit = {},
            isQuiesced: () -> Boolean = { QueueManager.isQuiesced() },
        ): Boolean {
            var keepNotification = false
            while (true) {
                if (isQuiesced()) break
                tryConsumeWake()
                val result = try {
                    runOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onError(e)
                    RunResult.WAIT_BATCH
                }
                if (isQuiesced()) break
                when (result) {
                    RunResult.DONE -> if (!tryConsumeWake()) {
                        cancelWork()
                        break
                    }
                    // The recovery worker is running the queue; wait without a wake lock until it releases the lock.
                    RunResult.BUSY -> awaitIdle()
                    RunResult.WAIT_NETWORK -> {
                        notifyWaiting()
                        handOff()
                        keepNotification = true
                        break
                    }
                    RunResult.WAIT_BATCH -> {
                        if (tryConsumeWake()) continue
                        handOff()
                        keepNotification = true
                        break
                    }
                }
            }
            return keepNotification
        }
    }
}
