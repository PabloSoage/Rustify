// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/MusicOnly.kt
package com.varuna.rustify.player

import com.varuna.rustify.audio.AudioSourceRegistry
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.NonMusic
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs

/**
 * Skips what of a music video is not its song (a spoken intro, a scene, the credits), as SponsorBlock's
 * users marked it. Off until asked for: it asks someone else about what plays, if only by four digits of
 * a hash (`youtube::segments` in the core).
 *
 * It sits on [PlayerController], so every platform's player has it alike. Each part is skipped once: who
 * goes back into it wants to hear it.
 */
object MusicOnly {
    const val ENABLED = "skip_non_music"
    private const val TAG = "MusicOnly"

    /** What plays a YouTube video as it is; anything else has a recording of its own. */
    private val FROM_YOUTUBE = setOf("innertube", "ytdlp", "invidious")

    suspend fun follow(player: PlayerController, prefs: KeyValueStore) {
        // The switch is read each time the clock moves: not every platform's store says when it changes.
        player.state.map { s -> s.currentTrack?.id?.takeIf { s.isPlaying && s.durationMs > 0 && prefs.getBoolean(ENABLED, false) } }
            .distinctUntilChanged()
            .collectLatest { id -> if (id != null && !player.isWebPlayerMode) skipIn(player, id) }
    }

    private suspend fun skipIn(player: PlayerController, id: String) {
        val parts = partsOf(id, player.state.value.durationMs)
        if (parts.isEmpty()) return
        val skip = SkipOnce(parts)
        player.state.collect { s ->
            if (s.currentTrack?.id != id || player.abRepeat.value.isLooping) return@collect
            skip.at(s.positionMs, s.durationMs)?.let { to ->
                Log.d(TAG, "$id: not music at ${s.positionMs}, on to $to")
                player.seekTo(to)
            }
        }
    }

    // The last few songs', since a pause starts over.
    private val known = LinkedHashMap<String, NonMusic>()

    private suspend fun partsOf(id: String, durationMs: Long): List<List<Long>> = try {
        val source = AudioSourceRegistry.servedBy(id)
        val ref = TrackRef.parse(id)
        when {
            source != null && source !in FROM_YOUTUBE -> emptyList()
            ref !is TrackRef.Ytm && ref !is TrackRef.Spotify -> emptyList()
            else -> {
                val marks = known[id] ?: CoreRequests.nonMusic(TrackRef.youtubeVideoIdOf(id) ?: NativeEngine.resolveYouTubeId(id, "")).also {
                    if (known.size >= 20) known.remove(known.keys.first())
                    known[id] = it
                }
                // Out of the stored songs nobody says where it came from: then the length has to be the video's.
                val sure = source != null || ref is TrackRef.Ytm || abs(marks.videoMs - durationMs) < 2_500
                if (sure) marks.cuts else emptyList()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.d(TAG, "nothing known of $id: ${e.message}")
        emptyList()
    }
}

/** Where to go from a position, for [parts] (start and end each) that are skipped once a play. */
internal class SkipOnce(private val parts: List<List<Long>>) {
    private val done = HashSet<Int>()
    private var last = 0L

    fun at(positionMs: Long, durationMs: Long): Long? {
        // Round again (repeat one): the song starts over, and so does this.
        if (positionMs < 3_000 && durationMs > 0 && last > durationMs - 6_000) done.clear()
        last = positionMs
        val i = parts.indexOfFirst { (start, end) -> positionMs >= start && positionMs < end - 500 }
        if (i < 0 || !done.add(i)) return null
        val end = parts[i][1]
        // Up to the end of the video: the song ends, as if it had played out.
        return if (durationMs > 0 && end > durationMs - 1_500) (durationMs - 250).coerceAtLeast(positionMs) else end
    }
}
