package com.varuna.rustify.watch

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.varuna.rustify.audio.DownloadFormat
import com.varuna.rustify.audio.StreamRouting
import com.varuna.rustify.bridge.DavMusic
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LocalLibrary
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.SmartDownloads
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.ui.AndroidAppPlatform
import com.varuna.rustify.ui.AppFile
import kotlinx.coroutines.CancellationException
import java.io.File

/** Sends one song to the watch: from this phone when it is here, or fetched for it. The watch asks for the next when it has it. */
class WatchSongWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val to = inputData.getString(TO) ?: return Result.failure()
        val song = runCatching { RustifyJson.decodeFromString(PlayEvent.serializer(), inputData.getString(SONG)!!) }.getOrNull() ?: return Result.failure()
        val app = applicationContext
        val wire = WatchSide.wire(app)
        // Its own folder: another song may still be on its way out.
        val dir = File(app.cacheDir, "watch/$id").apply { mkdirs() }
        NativeEngine.initCacheDir(app.filesDir.absolutePath)
        try {
            val track = song.toFullTrack()
            val file = audioOf(app, track, dir)
            check(file.length() > 0) { "the file is empty" }
            val head = WatchSongHead(song, file.extension, file.length(), lyrics = WatchDesk.lyricsOf(app, track))
            val cover = WatchCover.of(app, track, WatchCover.SCREEN)
            val sent = wire.stream(to, WatchPaths.SONG) { out -> file.inputStream().use { WatchWords.writeSong(out, head, cover, it) } }
            Log.i(TAG, "${song.trackId}: ${file.length() / 1024} KB of ${file.extension}, sent: $sent")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "${song.trackId} could not be had", e)
            wire.say(to, WatchPaths.NO_SONG, WatchWords.pack(WatchNoSong(song.trackId, e.message.orEmpty().take(200))))
        } finally {
            dir.deleteRecursively()
        }
        return Result.success()
    }

    /** A copy of the song's audio, no bigger than it has to be. */
    private suspend fun audioOf(app: Context, track: FullTrack, dir: File): File {
        val platform = AndroidAppPlatform(app)
        val id = track.id!!
        val here = TrackRef.localUriOf(id)
            ?: LocalLibrary.findLocalMatch(platform.filesDir, track)?.id?.let { TrackRef.localUriOf(it) }
            ?: SmartDownloads.streamFor(platform, track)?.url
        val source = here?.takeUnless(DavMusic::isHere)?.let(Uri::parse) ?: StreamRouting.keptFile(app, id)
        val copy = if (source != null) {
            File(dir, "copy").also { to ->
                app.contentResolver.openInputStream(source)!!.use { from -> to.outputStream().use(from::copyTo) }
            }
        } else {
            File(SmartDownloads.bring(AppFile(dir.path), track)!!.first.path)
        }
        val format = DownloadFormat.sniff(copy)?.extension ?: copy.extension.ifEmpty { "mp3" }
        val kbps = if (track.durationMs > 0) copy.length() * 8 / track.durationMs else 0
        val small = File(dir, "song.m4a")
        if (kbps > MOST_KBPS || format == "flac" || format == "wav") {
            val made = File(dir, "small")
            if (AudioShrink.toAac(app, Uri.fromFile(copy), made)) {
                copy.delete()
                made.renameTo(small)
                return small
            }
            made.delete()
        }
        return File(dir, "song.$format").also { if (it != copy) copy.renameTo(it) }
    }

    companion object {
        private const val TAG = "WatchSong"
        private const val TO = "to"
        private const val SONG = "song"

        /** Above this it is made smaller: a watch has little room, and Bluetooth takes a minute per 10 MB. */
        private const val MOST_KBPS = 260

        fun start(app: Context, to: String, song: PlayEvent) {
            val work = OneTimeWorkRequestBuilder<WatchSongWorker>()
                .setInputData(workDataOf(TO to to, SONG to RustifyJson.encodeToString(PlayEvent.serializer(), song)))
                // Until Android 12 this kind needs a notification, and nothing stops ordinary work there.
                .apply { if (Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
                .build()
            WorkManager.getInstance(app).enqueueUniqueWork("watch-${song.trackId}", ExistingWorkPolicy.KEEP, work)
        }
    }
}
