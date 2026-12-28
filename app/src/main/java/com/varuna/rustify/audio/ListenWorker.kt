package com.varuna.rustify.audio

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.player.LibraryEar
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.AndroidAppPlatform
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/** Listens to the songs of the phone ([LibraryEar]) while it charges and nobody uses it, ten minutes at a time. */
class ListenWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val platform = AndroidAppPlatform(applicationContext)
        if (!SongInsights.enabled(platform.prefs())) return Result.success()
        // The core may have been loaded for this alone: it needs to know where its things are.
        NativeEngine.initCacheDir(applicationContext.filesDir.absolutePath)
        // The system takes ten minutes for too long; what is left goes on in the next one.
        val whole = withTimeoutOrNull(TimeUnit.MINUTES.toMillis(9)) { LibraryEar.listen(platform); true }
        return if (whole == true) Result.success() else Result.retry()
    }

    companion object {
        fun schedule(context: Context) {
            val work = PeriodicWorkRequestBuilder<ListenWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("listen", ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}
