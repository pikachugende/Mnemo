package dev.mnemo.gateway.reminders

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.mnemo.gateway.MainActivity
import dev.mnemo.gateway.MnemoApplication
import dev.mnemo.gateway.R
import dev.mnemo.gateway.data.BackendMemoryClient
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime

class ReminderWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as MnemoApplication
        val config = app.preferences.current()
        if (!config.isServerConfigured || app.secrets.memoryToken().isNullOrBlank()) {
            return Result.success()
        }
        val client = BackendMemoryClient(app.preferences, app.secrets)
        val tasks = runCatching { client.tasks() }.getOrElse { return Result.retry() }
        if (!notificationsAllowed()) return Result.success()
        createChannel()
        val now = Instant.now()
        val notified = applicationContext.getSharedPreferences("task_reminders", Context.MODE_PRIVATE)
        for (task in tasks) {
            val due = task.dueAt?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: continue
            val until = Duration.between(now, due)
            if (until < Duration.ofHours(-12) || until > Duration.ofMinutes(30)) continue
            val marker = "${task.id}:${task.dueAt}"
            if (notified.getString(task.id, null) == marker) continue
            val openApp = PendingIntent.getActivity(
                applicationContext,
                0,
                Intent(applicationContext, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mnemo)
                .setContentTitle("Mnemo-Erinnerung")
                .setContentText(task.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(task.text))
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
            NotificationManagerCompat.from(applicationContext)
                .notify(task.id.hashCode(), notification)
            notified.edit().putString(task.id, marker).apply()
        }
        val localNow = ZonedDateTime.now()
        val summaryDay = localNow.toLocalDate().toString()
        if (localNow.hour >= 20 && notified.getString(SUMMARY_MARKER, null) != summaryDay) {
            val summary = runCatching { client.summary("day") }.getOrElse { return Result.retry() }
            if (summary.eventIds.isNotEmpty()) {
                val openApp = PendingIntent.getActivity(
                    applicationContext,
                    1,
                    Intent(applicationContext, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_mnemo)
                    .setContentTitle("Mnemo-Tagesrückblick")
                    .setContentText(summary.summary.take(180))
                    .setStyle(NotificationCompat.BigTextStyle().bigText(summary.summary))
                    .setContentIntent(openApp)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .build()
                NotificationManagerCompat.from(applicationContext)
                    .notify(SUMMARY_NOTIFICATION_ID, notification)
            }
            notified.edit().putString(SUMMARY_MARKER, summaryDay).apply()
        }
        return Result.success()
    }

    private fun notificationsAllowed(): Boolean =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            applicationContext.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Mnemo-Aufgaben",
                        NotificationManager.IMPORTANCE_HIGH,
                    ),
                )
        }
    }

    companion object {
        private const val CHANNEL_ID = "mnemo_reminders"
        private const val SUMMARY_MARKER = "daily_summary"
        private const val SUMMARY_NOTIFICATION_ID = 2002
    }
}
