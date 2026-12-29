// shared/src/commonMain/kotlin/com/varuna/rustify/studio/Clicks.kt
package com.varuna.rustify.studio

import com.varuna.rustify.bridge.SongInsight
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable

/** The metronome over a song (`engine/effects/clicks.rs`): a click on each of [beats], as strong as [kinds] says. */
@Serializable
data class Clicks(
    val beats: List<Long>,
    val kinds: List<Int> = emptyList(),
    val level: Float = 0.6f,
    /** Until here only the clicks are heard. */
    val silentUntilMs: Long = 0,
) {
    companion object {
        /** What sounds now, and over which song: whoever plays puts it over the sound. */
        val now = MutableStateFlow<Pair<String, Clicks>?>(null)

        const val BEAT = 0
        const val FIRST = 1
        const val HALF = 2

        /**
         * On the beats of [insight]; [dance]: in eights, as steps are counted, the five a little stronger. [silentUntil]:
         * the bar before is counted in.
         */
        fun of(insight: SongInsight, level: Float, dance: Boolean = false, silentUntil: Long = 0): Clicks? {
            if (insight.beats.isEmpty()) return null
            var eight = 0
            val kinds = insight.beats.map { beat ->
                val place = insight.beatAt(beat)
                if (place == 0) eight++
                when {
                    place != 0 -> BEAT
                    dance && eight % 2 == 0 -> HALF
                    else -> FIRST
                }
            }
            return Clicks(insight.beats, kinds, level, silentUntil)
        }

        /** Hertz and loudness of each kind, and how long it rings: `clicks.rs` sounds the same ones. */
        val SOUNDS = listOf(1_000.0 to 0.7, 1_600.0 to 1.0, 1_250.0 to 0.85)
        const val RINGS_MS = 45.0
    }
}
