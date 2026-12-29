package com.varuna.rustify.audio

import android.content.Context
import android.net.Uri
import android.os.PowerManager
import com.varuna.rustify.bridge.DavMusic
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.JniCore
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.AndroidAppPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.nullable
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The songs listened to on this phone: decoded here with MediaCodec and heard by the core, once each. Two
 * things come out of it and are kept: the loudness (`audio::loudness`) of local files no tagger measured, so
 * [LocalReplayGain] can level them too, and what the song is made of ([SongInsights]). The whole song has to be, a second or two of several cores: it is
 * done for the song that plays and the one after it, and only once a song has been left to play: skipping through a
 * list started a measure per song and finished none. While saving battery, only what plays.
 */
object LocalLoudness {
    private const val TAG = "LocalLoudness"
    /** One JSON object per line, appended. */
    private const val FILE = "loudness.jsonl"
    private const val SETTLED_MS = 1_500L
    /** How long the stream cache is waited for before the song is fetched for this. */
    private const val KEPT_MS = 20_000L

    /** Under the music and the screen, but not [android.os.Process.THREAD_PRIORITY_BACKGROUND]: that one is only
     *  given the slow cores, all of those listening at once with it. */
    private const val PRIORITY = 5

    private val measured = ConcurrentHashMap<String, LocalReplayGain.Tags>()
    @Volatile private var loaded = false
    private var job: Job? = null

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread({
            android.os.Process.setThreadPriority(PRIORITY)
            r.run()
        }, "local-loudness")
    }.asCoroutineDispatcher()

    /** What was measured of [trackId]; no fields when it has no loudness, null when not measured yet. */
    fun cached(context: Context, trackId: String): LocalReplayGain.Tags? {
        ensureLoaded(context)
        return measured[trackId]
    }

    /** Listens to those of [tracks] nothing is known of, in order; a streamed one, once it is in the cache. */
    fun prepare(context: Context, scope: CoroutineScope, tracks: List<FullTrack>, streamOf: (String) -> String?) {
        job?.cancel()
        val prefs = AndroidAppPlatform(context).prefs()
        job = scope.launch(worker) {
            delay(SETTLED_MS)
            for ((place, track) in tracks.withIndex()) {
                val id = track.id ?: continue
                if (place > 0 && context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return@launch
                val local = TrackRef.isLocal(id)
                val level = local && LocalReplayGain.mode(context) != LocalReplayGain.Mode.OFF &&
                    cached(context, id) == null && !LocalReplayGain.hasTags(context, id)
                val listen = SongInsights.enabled(prefs) && SongInsights.worthIt(track) && !SongInsights.knows(id)
                if (!level && !listen) continue
                val uri = (if (local) TrackRef.localUriOf(id)?.let { DavMusic.playable(it) }?.let(Uri::parse) else StreamRouting.keptFile(context, id, KEPT_MS) ?: streamOf(id)?.let(Uri::parse)) ?: continue
                val started = android.os.SystemClock.elapsedRealtime()
                val tags = listen(context, id, uri) ?: continue
                android.util.Log.i(TAG, "$tags in ${android.os.SystemClock.elapsedRealtime() - started} ms")
                if (level) put(context, id, tags)
                if (listen) SongInsights.heard(track)
            }
        }
    }

    /** Hears the whole song at [uri] and keeps what it is made of. Null when it could not be read to its end: tried again another time. */
    suspend fun listen(context: Context, trackId: String, uri: Uri): LocalReplayGain.Tags? {
        var meter: JniCore.Hearing? = null
        try {
            val whole = AudioDecode.decode(context, uri) { rate, channels ->
                val to = JniCore.Hearing(rate, channels)
                meter = to
                fun(pcm: FloatArray, n: Int): Boolean {
                    to.push(pcm, n)
                    return true
                }
            }
            if (!whole) return null
            val json = meter?.end(trackId) ?: return null
            meter = null
            return RustifyJson.decodeFromString(LocalReplayGain.Tags.serializer().nullable, json) ?: LocalReplayGain.Tags()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "could not measure a file: ${e.message}")
            return null
        } finally {
            meter?.end(null)
        }
    }

    private fun put(context: Context, trackId: String, tags: LocalReplayGain.Tags) {
        measured[trackId] = tags
        val line = JSONObject().put("id", trackId).put("gain", tags.trackGainDb).put("peak", tags.trackPeak)
        runCatching { File(context.filesDir, FILE).appendText("$line\n") }
    }

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (loaded) return
        runCatching {
            File(context.filesDir, FILE).takeIf { it.exists() }?.forEachLine { line ->
                runCatching {
                    val json = JSONObject(line)
                    fun number(key: String) = json.optDouble(key).takeIf { it.isFinite() }
                    measured[json.getString("id")] =
                        LocalReplayGain.Tags(trackGainDb = number("gain"), trackPeak = number("peak"))
                }
            }
        }
        loaded = true
    }
}
