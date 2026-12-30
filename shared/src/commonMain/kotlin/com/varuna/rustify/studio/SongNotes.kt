// shared/src/commonMain/kotlin/com/varuna/rustify/studio/SongNotes.kt
package com.varuna.rustify.studio

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** A stretch of a song kept by name, to go back to it another day. */
@Serializable
data class SavedLoop(val name: String, val a: Long, val b: Long)

/** Something written at a moment of a song. */
@Serializable
data class SongMark(val atMs: Long, val text: String)

/** How a song is heard each time it plays ([startMs] to [endMs] of it, 0 for all); null leaves what there is. */
@Serializable
data class SongWay(
    val startMs: Long = 0,
    val endMs: Long = 0,
    val speed: Float? = null,
    val semitones: Int? = null,
    val eqPreset: Int? = null,
    /** Whether the equaliser was on, in what is kept to go back to. */
    val eqWasOn: Boolean? = null,
    /** An effect, by its [com.varuna.rustify.engine.SceneKind.wire]. */
    val scene: String? = null,
)

/** How somebody plays a song: kept with it, and set again when it is practised. */
@Serializable
data class SongNote(
    val capo: Int = 0,
    val semitones: Int = 0,
    val speed: Float = 1f,
    val loops: List<SavedLoop> = emptyList(),
    val text: String = "",
    /** The best it was sung, best first. */
    val sung: List<Sung> = emptyList(),
    /** The song itself, while it is one of those that are practised. */
    val track: FullTrack? = null,
    /** What was written at a minute of it, in order. */
    val marks: List<SongMark> = emptyList(),
    val way: SongWay? = null,
) {
    val isEmpty: Boolean get() = this == SongNote()

    fun withSung(by: Int, score: Int) = copy(sung = (sung + Sung(by, score)).sortedByDescending(Sung::score).take(5))
}

/** 0 to 100, [by] one alone (0) or one of two (1 and 2). */
@Serializable
data class Sung(val by: Int, val score: Int)

/** Whose turn it is of two who sing by pairs of [lines]. */
fun singerAt(lines: List<LyricLine>, positionMs: Long): Int =
    lines.count { it.text.isNotBlank() && it.timeMs <= positionMs + 400 }.let { (it - 1).coerceAtLeast(0) / 2 % 2 }

/** What is written of each song. [write] is given the whole of it each time it changes. */
class SongNotes(stored: String?, private val write: (String) -> Unit) {
    private val lock = Lock()
    private val _all = MutableStateFlow(stored?.let { runCatching { RustifyJson.decodeFromString<Map<String, SongNote>>(it) }.getOrNull() }.orEmpty())
    val all: StateFlow<Map<String, SongNote>> = _all

    fun of(trackId: String): SongNote = _all.value[trackId] ?: SongNote()

    fun change(trackId: String, change: (SongNote) -> SongNote) {
        val now = lock.locked {
            val note = change(of(trackId))
            val all = if (note.isEmpty) _all.value - trackId else _all.value + (trackId to note)
            if (all == _all.value) return
            all.also { _all.value = it }
        }
        write(RustifyJson.encodeToString(now))
    }
}

/** A loop that goes a little faster each time round, up to how the song is played. */
class Faster(private val step: Float = 0.05f, private val until: Float = 1f) {
    private var last = -1L

    /** The speed to go on at when [positionMs] went back to the start of the loop from [a]; null to leave it as it is. */
    fun heard(positionMs: Long, a: Long, speed: Float): Float? {
        val round = last >= 0 && positionMs < last - 500 && positionMs < a + 1_500
        last = positionMs
        return if (round && speed < until - 0.001f) minOf(until, speed + step) else null
    }
}
