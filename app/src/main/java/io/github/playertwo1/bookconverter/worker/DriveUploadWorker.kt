package io.github.playertwo1.bookconverter.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.playertwo1.bookconverter.MainActivity
import io.github.playertwo1.bookconverter.data.DriveProcessOutcome
import io.github.playertwo1.bookconverter.data.DriveProcessReport
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import io.github.playertwo1.bookconverter.ui.Tab
import java.util.concurrent.TimeUnit

class DriveUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val report = DriveUploadCoordinator(applicationContext).processPendingUploadsWithReport()
        if (report.hasAttentionItems) {
            postAttentionNotification(applicationContext, report)
        }
        return when (report.outcome) {
            DriveProcessOutcome.DONE -> Result.success()
            DriveProcessOutcome.RETRY -> Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "drive_upload_queue"
        const val CHANNEL_ID = "drive_uploads"
        const val NOTIFICATION_ID = 4002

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

        internal fun buildNotificationCopy(report: DriveProcessReport): Pair<String, String> {
            val all = report.needsReconnect + report.folderInaccessible + report.failedPermanent
            val total = all.size
            val firstTitle = all.firstOrNull()?.bookTitle ?: "Livro"
            val title = when {
                report.needsReconnect.isNotEmpty() -> "Google Drive precisa ser reconectado"
                report.folderInaccessible.isNotEmpty() -> "Pasta BookConverter inacessível"
                total == 1 -> "Falha ao enviar para o Google Drive"
                else -> "$total envios ao Google Drive precisam de atenção"
            }
            val body = when {
                total == 1 && report.needsReconnect.isNotEmpty() ->
                    "\"$firstTitle\" aguarda reconexão do Google Drive. Toque para resolver em Atividade."
                total == 1 && report.folderInaccessible.isNotEmpty() ->
                    "\"$firstTitle\" não pôde ser enviado porque a pasta BookConverter está inacessível."
                total == 1 -> {
                    val reason = report.failedPermanent.first().lastError?.takeIf { it.isNotBlank() }
                    if (reason != null) {
                        "\"$firstTitle\": $reason"
                    } else {
                        "Não foi possível enviar \"$firstTitle\" ao Google Drive."
                    }
                }
                else -> {
                    val others = total - 1
                    "\"$firstTitle\" e mais $others envio(s) aguardam ação em Atividade."
                }
            }
            return title to body
        }

        @Suppress("TooGenericExceptionCaught")
        internal fun postAttentionNotification(context: Context, report: DriveProcessReport) {
            if (!report.hasAttentionItems) return
            val hasPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) return

            runCatching {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Envios ao Google Drive",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Avisos quando um envio automático para o Google Drive precisa de ação."
                }
                manager.createNotificationChannel(channel)

                val (title, body) = buildNotificationCopy(report)
                val openIntent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(MainActivity.EXTRA_OPEN_TAB, Tab.Atividade.name)
                }
                val pendingIntent = PendingIntent.getActivity(
                    context,
                    NOTIFICATION_ID,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent)
                    .build()
                manager.notify(NOTIFICATION_ID, notification)
            }
        }
    }
}
