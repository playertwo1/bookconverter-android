package io.github.playertwo1.bookconverter.worker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.playertwo1.bookconverter.MainActivity
import io.github.playertwo1.bookconverter.data.DriveProcessOutcome
import io.github.playertwo1.bookconverter.data.DriveProcessReport
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import io.github.playertwo1.bookconverter.data.DriveUploadStatus
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

internal data class DriveNotificationContent(
    val title: String,
    val text: String,
)

class DriveUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val notificationManager: NotificationManager
        get() = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    override suspend fun doWork(): Result {
        val report = DriveUploadCoordinator(applicationContext).processPendingUploadsWithReport()
        postAttentionNotificationIfNeeded(report)
        return when (report.outcome) {
            DriveProcessOutcome.DONE -> Result.success()
            DriveProcessOutcome.RETRY -> Result.retry()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun postAttentionNotificationIfNeeded(report: DriveProcessReport) {
        val content = buildFailureNotificationContent(report) ?: return
        if (!canPostNotifications(applicationContext)) return
        try {
            createNotificationChannel()
            val notification = buildNotification(content)
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "Permissão de notificação negada para alertas do Google Drive: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao exibir notificação do Google Drive: ${e.message}")
        }
    }

    internal fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Envios ao Google Drive",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Avisos quando um envio automático ao Google Drive precisa de atenção"
        }
        notificationManager.createNotificationChannel(channel)
    }

    internal fun buildNotification(content: DriveNotificationContent): Notification {
        val openActivityIntent = MainActivity.createOpenActivityTabIntent(applicationContext)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            NOTIFICATION_REQUEST_CODE,
            openActivityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.text))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "drive_upload_queue"
        const val CHANNEL_ID = "drive_uploads"
        const val NOTIFICATION_ID = 4002
        private const val NOTIFICATION_REQUEST_CODE = 4002
        private const val TAG = "DriveUploadWorker"

        fun clearAttentionNotification(context: Context) {
            NotificationManagerCompat.from(context.applicationContext).cancel(NOTIFICATION_ID)
        }

        internal fun canPostNotifications(context: Context): Boolean {
            val permissionGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            return permissionGranted && NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

        internal fun buildFailureNotificationContent(report: DriveProcessReport): DriveNotificationContent? {
            val items = report.attentionItems
            if (items.isEmpty()) return null
            if (items.size == 1) {
                val item = items.first()
                return when (item.status) {
                    DriveUploadStatus.NEEDS_RECONNECT -> DriveNotificationContent(
                        title = "Envio ao Google Drive pausado",
                        text = "Reconecte o Google Drive para enviar \"${item.bookTitle}\".",
                    )
                    DriveUploadStatus.FOLDER_INACCESSIBLE -> DriveNotificationContent(
                        title = "Pasta do Google Drive inacessível",
                        text = "Recrie a pasta BookConverter para enviar \"${item.bookTitle}\".",
                    )
                    DriveUploadStatus.FAILED_RETRYABLE -> DriveNotificationContent(
                        title = "Envio ao Google Drive interrompido",
                        text = "\"${item.bookTitle}\" não foi enviado após várias tentativas. Toque para tentar de novo em Atividade.",
                    )
                    else -> {
                        val reason = item.lastError?.takeIf { it.isNotBlank() }
                            ?: "Falha permanente no envio."
                        DriveNotificationContent(
                            title = "Falha ao enviar para o Google Drive",
                            text = "\"${item.bookTitle}\": $reason",
                        )
                    }
                }
            }

            val firstTitle = items.first().bookTitle
            val remaining = items.size - 1
            val text = when {
                report.needsReconnect.size == items.size ->
                    "Reconecte o Google Drive para retomar ${items.size} envios (ex.: \"$firstTitle\")."
                report.folderInaccessible.size == items.size ->
                    "Pasta BookConverter inacessível para ${items.size} envios (ex.: \"$firstTitle\")."
                else ->
                    "\"$firstTitle\" e mais $remaining livro(s) não foram enviados. Toque para resolver em Atividade."
            }
            return DriveNotificationContent(
                title = "${items.size} envios ao Google Drive precisam de atenção",
                text = text,
            )
        }

        /**
         * [newTask] chains after a running worker, whose task snapshot may already be past the new row.
         * Plain reconciliation keeps the existing work, so reopening the app never grows the chain.
         */
        fun enqueue(context: Context, newTask: Boolean) {
            val policy = if (newTask) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
            val request = OneTimeWorkRequestBuilder<DriveUploadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, policy, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
        }

        @Suppress("TooGenericExceptionCaught")
        fun isRunning(context: Context): Boolean = try {
            WorkManager.getInstance(context.applicationContext)
                .getWorkInfosForUniqueWork(UNIQUE_WORK_NAME)
                .get()
                .any { it.state == WorkInfo.State.RUNNING }
        } catch (e: CancellationException) {
            throw e
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao verificar status do worker do Google Drive: ${e.message}")
            false
        }
    }
}
