// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/SongWays.kt
package com.varuna.rustify.player

import androidx.compose.runtime.snapshotFlow
import com.varuna.rustify.bridge.ListWays
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.engine.SceneKind
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.studio.SongNotes
import com.varuna.rustify.studio.SongWay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * How each song is to be heard, when somebody said so: from here to there of it, at its own speed and pitch, with its own
 * equaliser. Set as it starts and taken back as it ends, for the next one to sound as always.
 */
class SongWays(private val player: PlayerController, private val notes: SongNotes, private val audio: AudioSettings, private val prefs: KeyValueStore) {
    /** Follows what plays for as long as [scope] lives. */
    fun follow(scope: CoroutineScope) {
        // Closed in the middle of one that had its own way.
        restore()
        ClearVoice.open(prefs)
        scope.launch {
            val song = player.state.map { s -> s.currentTrack?.let { it.id to ClearVoice.showOf(it) } }.distinctUntilChanged()
            // What somebody set for it themselves goes before the pace of their steps.
            combine(song, notes.all, Pacer.speeds, ClearVoice.shows, snapshotFlow { ListWays.all }) { now, all, paced, clear, _ ->
                val id = now?.first
                val own = id?.let { all[it]?.way ?: paced[it]?.let { speed -> SongWay(speed = speed) } }
                // And what they set for it in the list that plays, before what they set for it anywhere.
                val way = id?.let { ListWays.speedNow(it) }?.let { (own ?: SongWay()).copy(speed = it) } ?: own
                id to if (now?.second in clear) (way ?: SongWay()).copy(scene = SceneKind.SPEECH.wire) else way
            }.distinctUntilChanged().collectLatest { (id, way) ->
                restore()
                if (id == null || way == null) return@collectLatest
                apply(way)
                bounds(id, way)
            }
        }
        scope.launch {
            // Heard is half a minute of it, for the fair shuffle to leave it for later.
            player.state.map { s -> s.currentTrack?.id?.takeIf { s.isPlaying } }.distinctUntilChanged().collectLatest { id ->
                delay(30_000)
                if (id != null) FairShuffle.heard(prefs, id)
            }
        }
    }

    private suspend fun bounds(id: String, way: SongWay) {
        var begun = way.startMs <= 0
        while (true) {
            val now = player.state.value
            if (now.currentTrack?.id == id && now.isPlaying) {
                if (!begun && now.positionMs > 0) {
                    // Resumed further on, it stays there.
                    if (now.positionMs < way.startMs) player.seekTo(way.startMs)
                    begun = true
                }
                if (way.endMs in 1..now.positionMs) {
                    if (now.isRepeat) player.seekTo(way.startMs) else player.skipToNext()
                    delay(1_500)
                }
            }
            delay(if (way.endMs > 0 && way.endMs - now.positionMs < 3_000) 100 else 500)
        }
    }

    private fun apply(way: SongWay) {
        val before = SongWay(
            speed = PlaybackSpeed.chosen(prefs).takeIf { way.speed != null }, semitones = PlaybackSpeed.semitones(prefs).takeIf { way.semitones != null },
            eqPreset = way.eqPreset?.let { audio.eqPreset() }, eqWasOn = way.eqPreset?.let { audio.eqEnabled() },
            scene = way.scene?.let { PlaybackSpeed.scene(prefs).wire },
        )
        if (before == SongWay()) return
        prefs.putString(BEFORE, RustifyJson.encodeToString(SongWay.serializer(), before))
        set(way.copy(eqWasOn = true.takeIf { way.eqPreset != null }))
    }

    private fun restore() {
        val before = prefs.getString(BEFORE)?.takeIf { it.isNotEmpty() } ?: return
        prefs.remove(BEFORE)
        runCatching { RustifyJson.decodeFromString(SongWay.serializer(), before) }.onSuccess(::set)
    }

    private fun set(way: SongWay) {
        way.scene?.let { PlaybackSpeed.setScene(prefs, SceneKind.of(it)) }
        if (way.speed != null || way.semitones != null || way.scene != null) {
            PlaybackSpeed.set(prefs, way.speed ?: PlaybackSpeed.chosen(prefs), way.semitones ?: PlaybackSpeed.semitones(prefs))
            player.applyPlaybackSpeed()
        }
        way.eqPreset?.let { audio.setEqPreset(it) }
        way.eqWasOn?.let { audio.setEqEnabled(it) }
    }

    companion object {
        private const val BEFORE = "song_way_before"
    }
}

/** A beat that is felt: the phone's motor with the drums, for whoever hears little or dances with it in a pocket. */
object BeatPulse {
    private const val KEY = "beat_pulse"

    val on = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun choose(prefs: KeyValueStore, chosen: Boolean) {
        prefs.putBoolean(KEY, chosen)
        on.value = chosen
    }

    /** [pulse] is told whether the beat starts a bar. */
    suspend fun follow(player: PlayerController, prefs: KeyValueStore, pulse: (Boolean) -> Unit) {
        on.value = prefs.getBoolean(KEY, false)
        combine(on, player.state.map { it.currentTrack?.id to it.isPlaying }.distinctUntilChanged(), SongInsights.heard) { wanted, now, _ -> now.first?.takeIf { wanted && now.second } }
            .distinctUntilChanged().collectLatest { id ->
                val song = id?.let { SongInsights.of(it) } ?: return@collectLatest
                // Between two readings of the player's clock, this one's own.
                var said = -1L
                var at = 0L
                var last = -1L
                while (song.beats.isNotEmpty()) {
                    val now = currentTimeMillis()
                    val position = player.state.value.positionMs
                    if (position != said) { said = position; at = now }
                    val here = said + ((now - at).coerceAtMost(1_200) * PlaybackSpeed.speed(prefs)).toLong()
                    val next = song.beats.firstOrNull { it > maxOf(here, if (last in here - 400..here + 400) last else -1) } ?: break
                    val wait = next - here
                    if (wait > 400) { delay(300); continue }
                    delay(wait)
                    if (!player.state.value.isPlaying) break
                    pulse(next in song.bars)
                    last = next
                }
            }
    }
}
