package com.varuna.rustify.metrics

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.varuna.rustify.bridge.AndroidLocalMusicScanner
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.ui.AndroidAppPlatform
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * [SpotifyPlays] with the app closed. Spotify remembers 50 plays, about two hours and a half of
 * music, and an afternoon of it in the car would be lost by the time Rustify was opened again.
 *
 * The system's own scheduler and not WorkManager, whose old version pulled in by Glance is what broke
 * every minified build in 4.9.
 */
class SpotifyPlaysJob : JobService() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = scope.launch {
            val platform = AndroidAppPlatform(applicationContext)
            // The core may have been loaded for this alone: it needs to know where the history is.
            NativeEngine.initCacheDir(filesDir.absolutePath)
            val repo = SpotifyRepository(platform, AndroidLocalMusicScanner(applicationContext))
            if (repo.hasSavedSession()) SpotifyPlays.syncIfDue(platform.prefs(), repo)
            jobFinished(params, false)
        }
        return true
    }

    /** Out of time or network: the next one asks for the same 50. */
    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return false
    }

    companion object {
        private const val JOB_ID = 5840

        fun schedule(context: Context, on: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (!on) return scheduler.cancel(JOB_ID)
            // Already there: scheduling again would start its two hours over on every launch.
            if (scheduler.getPendingJob(JOB_ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, SpotifyPlaysJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(TimeUnit.HOURS.toMillis(2))
                    .setPersisted(true)
                    .build()
            )
        }
    }
}
