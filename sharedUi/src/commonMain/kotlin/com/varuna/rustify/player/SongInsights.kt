package com.varuna.rustify.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongMix
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.engine.SongEar
import com.varuna.rustify.engine.SongJoin
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What songs are made of (`insight.rs` in the core): each is listened to once, while it or the one before it
 * plays, and what was heard is kept. Its tempo, key, chords and waveform come from here, and so does
 * mixing one song into the next.
 */
object SongInsights {
    private const val TAG = "SongInsights"
    private const val KEY = "song_insights"

    /** Past this it is a podcast, a set or an audiobook. */
    private const val LONGEST_MS = 15 * 60_000

    private val _heard = MutableStateFlow(0)

    /** Moves each time a song has been listened to. */
    val heard: StateFlow<Int> = _heard.asStateFlow()

    fun enabled(prefs: KeyValueStore): Boolean = prefs.getBoolean(KEY, true)
    fun setEnabled(prefs: KeyValueStore, on: Boolean) = prefs.putBoolean(KEY, on)

    fun worthIt(track: FullTrack): Boolean = track.id != null && track.durationMs in 0..LONGEST_MS &&
        TrackRef.parse(track.id!!).let { it != null && it !is TrackRef.Radio && it !is TrackRef.Episode }

    /** What is known of [trackId]; null until it has been listened to. */
    suspend fun of(trackId: String): SongInsight? = asked("songInsight") { CoreRequests.songInsight(trackId) }

    /** How to mix [from] into [to]; null while either has not been listened to, and inside an album, which is already joined. */
    suspend fun mix(from: FullTrack, to: FullTrack): SongMix? {
        val album = from.album?.id
        if (album != null && album == to.album?.id) return null
        return asked("songMix") { CoreRequests.songMix(from.id ?: return null, to.id ?: return null) }
    }

    /** Says a song has been listened to, for what is on the screen. */
    fun tell() {
        _heard.value++
    }

    internal suspend inline fun <T> asked(what: String, ask: () -> T?): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$what: ${e.message}")
        null
    }
}

/** [SongInsights] where the core's engine decodes: the desktop and iOS. */
class EngineSongEar(private val prefs: KeyValueStore) : SongEar {
    override suspend fun listen(track: FullTrack, url: String) {
        val id = track.id ?: return
        if (!SongInsights.enabled(prefs) || !SongInsights.worthIt(track) || url.isEmpty()) return
        // What is not on this device is fetched again to be listened to, so only to mix it.
        val here = url.startsWith("file:") || !url.startsWith("http")
        if (!here && SongJoin.of(prefs) != SongJoin.MIX) return
        if (SongInsights.of(id) != null) return
        if (SongInsights.asked("songListen") { CoreRequests.songListen(id, url) } != null) SongInsights.tell()
    }

    override suspend fun mix(from: FullTrack, to: FullTrack): SongMix? =
        if (SongJoin.of(prefs) == SongJoin.MIX) SongInsights.mix(from, to) else null
}

/** What is known of [trackId], as soon as it is. */
@Composable
fun rememberSongInsight(trackId: String?): SongInsight? {
    val heard by SongInsights.heard.collectAsState()
    var known by remember(trackId) { mutableStateOf<SongInsight?>(null) }
    LaunchedEffect(trackId, heard) { if (known == null && trackId != null) known = SongInsights.of(trackId) }
    return known
}
