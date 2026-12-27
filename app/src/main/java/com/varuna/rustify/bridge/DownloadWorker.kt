package com.varuna.rustify.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.varuna.rustify.MainActivity
import com.varuna.rustify.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the app alive while there are downloads, with a notification of how they go. It downloads nothing itself: closed the
 * app, Android starts it again for this and the queue goes on where it was.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = coroutineScope {
        val app = applicationContext
        try {
            setForeground(info(app, DownloadManager.downloads(app).value))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not allowed from the background: it goes on as ordinary work, for as long as that is given.
            android.util.Log.w("DownloadWorker", "without a notification: ${e.message}")
        }
        if (DownloadManager.active(app).value == 0) DownloadManager.resume(app)
        val shown = launch {
            DownloadManager.downloads(app).collect { tasks ->
                app.getSystemService(NotificationManager::class.java).notify(ID, notification(app, tasks))
                delay(EVERY_MS)
            }
        }
        try {
            DownloadManager.untilDone(app)
        } finally {
            shown.cancel()
        }
        Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(applicationContext, DownloadManager.downloads(applicationContext).value)

    companion object {
        private const val WORK = "downloads"
        private const val CHANNEL = "downloads"
        private const val ID = 7341
        private const val EVERY_MS = 1_000L

        /** One for all of them; asked for while it is there, the one there is goes on. */
        fun start(context: Context) {
            val work = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, work)
        }

        private fun info(context: Context, tasks: List<DownloadTask>): ForegroundInfo {
            val shown = notification(context, tasks)
            return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(ID, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(ID, shown)
        }

        private fun notification(context: Context, tasks: List<DownloadTask>): android.app.Notification {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.downloads_channel), NotificationManager.IMPORTANCE_LOW),
            )
            val left = tasks.count { it.status != DownloadStatus.COMPLETE && it.status != DownloadStatus.ERROR }
            val now = tasks.firstOrNull { it.status == DownloadStatus.DOWNLOADING } ?: tasks.firstOrNull { it.status == DownloadStatus.RESOLVING }
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(context.getString(R.string.downloads_left, left.coerceAtLeast(1)))
                .setContentText(now?.let { "${it.title} · ${it.artist}" })
                .setProgress(100, now?.progress ?: 0, now == null || now.status == DownloadStatus.RESOLVING)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .build()
        }
    }
}
