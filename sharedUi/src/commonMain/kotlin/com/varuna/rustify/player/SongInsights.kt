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
import com.varuna.rustify.bridge.SessionAsk
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongMix
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.SUNG_ENDING
import com.varuna.rustify.engine.QueuePlayer
import com.varuna.rustify.engine.SongEar
import com.varuna.rustify.engine.SongJoin
import com.varuna.rustify.engine.TransitionStyle
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.studio.AbxPair
import com.varuna.rustify.studio.Taken
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.metrics.playEventOf
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.LocalAppPlatform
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

    /** What Spotify says of [trackId], one of its songs: known at once, but of its own recording. */
    suspend fun told(trackId: String): SongInsight? =
        if (TrackRef.parse(trackId) !is TrackRef.Spotify) null else asked("songTold") { CoreRequests.songTold(trackId) }

    /** How to mix [from] into [to]; null while either has not been listened to, and inside an album, which is already joined. */
    suspend fun mix(from: FullTrack, to: FullTrack): SongMix? {
        GivenMixes.of(from, to)?.let { return it }
        return worked(from, to)
    }

    /** The one worked out here, whatever was given or made by hand. */
    suspend fun worked(from: FullTrack, to: FullTrack): SongMix? {
        val album = from.album?.id
        if (album != null && album == to.album?.id) return null
        return asked("songMix") { CoreRequests.songMix(from.id ?: return null, to.id ?: return null) }
    }

    /** [track] has been listened to: it goes among the songs whose sound is known, and the screen is told. */
    suspend fun heard(track: FullTrack) {
        asked("soundsKeep") { CoreRequests.soundsKeep(listOfNotNull(track.toSong())) }
        _heard.value++
    }

    /** Whether what is fetched now is paid for. */
    var metered: () -> Boolean = { false }

    /** Who listens on this platform. */
    var ears: Ears = CoreEars

    /** Whether [trackId] was listened to for all there is to hear now: those before 6.2 have no bars nor parts. */
    suspend fun knows(trackId: String): Boolean = of(trackId)?.let { it.sound != null && it.meter != null } == true

    internal suspend inline fun <T> asked(what: String, ask: () -> T?): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$what: ${e.message}")
        null
    }
}

/** Who opens a song to listen to it or to take its voice out: the core's engine, Android's own decoders, or the web's server. */
interface Ears {
    /** Listens to the song at [url] unless it already was; null when nothing could be heard. */
    suspend fun listen(trackId: String, url: String): SongInsight?

    /** Starts taking the voice out of it, or all its [parts] apart, into [dir]; `voiceState` says how it goes. */
    suspend fun takeVoice(dir: String, trackId: String, url: String, parts: Boolean)

    /** Starts going through a long recording (`session` in the core); `sessionState` says how it goes. */
    suspend fun session(ask: SessionAsk, url: String)

    /** Eight seconds of the song at [url] from [atMs], and the same without [take], in [dir]. */
    suspend fun abx(dir: String, url: String, atMs: Long, take: Taken): AbxPair

    /** Runs [block] with the song at [url] as the core can read it: an address, or a path on this device. */
    suspend fun <T> readable(trackId: String, url: String, block: suspend (String) -> T): T = block(url)

    /** Whether the voice of [trackId] would be taken out on another machine: this one needs neither the strength nor the network. */
    fun elsewhere(trackId: String): Boolean = false

    /** Whether, that having failed with [trackId], this device has yet to try. */
    fun another(trackId: String): Boolean = false

    /** Whether this device can take a voice out without running out of memory. */
    val strongEnough: Boolean get() = true

    /** Whether the player can listen to a streamed song while it plays it: then nothing is fetched twice. */
    val whilePlaying: Boolean get() = false
}

/** The core's engine: the desktop and iOS. */
object CoreEars : Ears {
    override suspend fun listen(trackId: String, url: String) = CoreRequests.songListen(trackId, url)
    override suspend fun takeVoice(dir: String, trackId: String, url: String, parts: Boolean) = CoreRequests.voiceStart(dir, trackId, url, parts)
    override suspend fun session(ask: SessionAsk, url: String) = CoreRequests.sessionStart(ask, url)
    override suspend fun abx(dir: String, url: String, atMs: Long, take: Taken) = CoreRequests.abxMake(dir, url, atMs, take)
    // Fetched once more it is known in seconds; heard as it plays, only at its end, and only if one did not move about in it.
    override val whilePlaying get() = SongInsights.metered()
}

/** The song as the core keeps it. */
fun FullTrack.toSong(): PlayEvent? = playEventOf(this, 0, 0, completed = false, errored = false)?.copy(source = "")

/** [SongInsights] where [QueuePlayer] plays: the desktop, iOS and the web. */
class EngineSongEar(private val prefs: KeyValueStore) : SongEar {
    override suspend fun listen(track: FullTrack, url: String) {
        val id = track.id ?: return
        if (!wanted(track, url) || overhears(track, url)) return
        if (SongInsights.knows(id)) return
        if (SongInsights.asked("songListen") { SongInsights.ears.listen(id, url) } != null) SongInsights.heard(track)
    }

    private fun wanted(track: FullTrack, url: String): Boolean =
        SongInsights.enabled(prefs) && SongInsights.worthIt(track) && url.isNotEmpty() && !url.endsWith(SUNG_ENDING)

    // What is not on this device would be fetched again to be listened to ahead, so only to mix it.
    override fun overhears(track: FullTrack, url: String): Boolean =
        SongInsights.ears.whilePlaying && wanted(track, url) && url.startsWith("http") && SongJoin.of(prefs) != SongJoin.MIX

    override suspend fun overheard(track: FullTrack) = SongInsights.heard(track)

    override suspend fun mix(from: FullTrack, to: FullTrack): SongMix? =
        (GivenMixes.of(from, to) ?: if (SongJoin.of(prefs) == SongJoin.MIX) SongInsights.mix(from, to) else null)?.or(TransitionStyle.of(prefs).recipe)
}

/** What is known of [trackId], as soon as it is: what Spotify says of it until it has been listened to. */
@Composable
fun rememberSongInsight(trackId: String?): SongInsight? {
    val heard by SongInsights.heard.collectAsState()
    val prefs = LocalAppPlatform.current.prefs()
    var known by remember(trackId) { mutableStateOf<SongInsight?>(null) }
    LaunchedEffect(trackId, heard) {
        if (trackId == null || known?.let { it.meter != null && !it.told } == true) return@LaunchedEffect
        SongInsights.of(trackId)?.let { known = it }
        if (known == null && SongInsights.enabled(prefs)) known = SongInsights.told(trackId)
    }
    return known
}
