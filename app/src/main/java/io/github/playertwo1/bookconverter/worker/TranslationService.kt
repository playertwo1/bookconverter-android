package io.github.playertwo1.bookconverter.worker

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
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
import kotlinx.coroutines.withTimeoutOrNull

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
            QueueManager.scheduleWork(this, 0L, ExistingWorkPolicy.REPLACE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        wake.trySend(Unit)
        if (loop?.isActive != true) loop = scope.launch { drive() }
        return START_NOT_STICKY
    }

    private suspend fun drive() {
        var attempt = 0
        var keepNotification = false
        while (true) {
            wake.tryReceive()
            val runner = TranslationRunner(applicationContext)
            val result = try {
                withContext(Dispatchers.IO) { runner.run() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Queue stopped: ${e.javaClass.simpleName}")
                RunResult.WAIT_BATCH
            }
            if (runner.progressed) attempt = 0
            when (result) {
                RunResult.DONE -> if (wake.tryReceive().isFailure) break
                // The recovery worker is running the queue; take over when it stops.
                RunResult.BUSY -> pause(BUSY_POLL_MS)
                RunResult.WAIT_NETWORK -> {
                    notify("Aguardando rede ou o limite do provedor…")
                    if (attempt >= RETRY_DELAYS_MS.size) {
                        handOff()
                        keepNotification = true
                        break
                    }
                    pause(RETRY_DELAYS_MS[attempt++])
                }
                RunResult.WAIT_BATCH -> {
                    handOff()
                    keepNotification = true
                    break
                }
            }
        }
        stopForeground(if (keepNotification) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    /** Waits with the CPU awake; a new start request ends the wait early. */
    private suspend fun pause(millis: Long) {
        val wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bookconverter:translation-wait")
        wakeLock.acquire(millis + 10_000L)
        try {
            withTimeoutOrNull(millis) { wake.receive() }
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun handOff() {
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

    private companion object {
        const val TAG = "TranslationService"
        const val BUSY_POLL_MS = 5_000L
        const val HANDOFF_DELAY_SECONDS = 30L
        val RETRY_DELAYS_MS = longArrayOf(15_000L, 30_000L, 60_000L, 120_000L, 300_000L)
    }
}
