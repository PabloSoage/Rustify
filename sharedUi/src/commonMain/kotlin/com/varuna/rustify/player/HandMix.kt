// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/HandMix.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongMix
import com.varuna.rustify.engine.Recipe
import kotlin.math.abs

/**
 * A transition being made by hand: where a song [fromMs] long is left, where one [toMs] long is entered and for how long both sound.
 * Whatever is asked of it stays one that can be played: the first song has sound to the end of it, and the second goes on after it.
 */
data class HandMix(val mix: SongMix, val fromMs: Long, val toMs: Long) {
    fun leaveAt(ms: Long) = with(mix.copy(outMs = ms))
    fun enterAt(ms: Long) = with(mix.copy(inMs = ms))
    fun lasting(ms: Long) = with(mix.copy(lengthMs = ms))
    fun like(recipe: Recipe) = with(mix.copy(how = recipe))
    fun atRate(rate: Float) = with(mix.copy(rate = rate))

    /** A beat on or back, or [STEP_MS] where the beats are not known. */
    fun leaveBeat(heard: SongInsight?, by: Int) = leaveAt(step(mix.outMs, heard, by))
    fun enterBeat(heard: SongInsight?, by: Int) = enterAt(step(mix.inMs, heard, by))

    private fun with(m: SongMix): HandMix {
        val length = m.lengthMs.coerceIn(SHORTEST_MS, LONGEST_MS).coerceAtMost(maxOf(SHORTEST_MS, minOf(fromMs, toMs) / 3))
        return copy(
            mix = m.copy(
                lengthMs = length,
                outMs = m.outMs.coerceIn(0, maxOf(0, fromMs - (length * m.rate).toLong())),
                inMs = m.inMs.coerceIn(0, maxOf(0, toMs - 2 * length)),
            )
        )
    }

    companion object {
        const val SHORTEST_MS = 500L
        const val LONGEST_MS = 30_000L
        const val STEP_MS = 100L

        fun of(mix: SongMix?, fromMs: Long, toMs: Long) =
            HandMix(SongMix(0, 0, 0, 1f), fromMs, toMs).with(mix ?: SongMix(fromMs - 6_000, 0, 6_000, 1f))

        private fun step(ms: Long, heard: SongInsight?, by: Int): Long {
            val beats = heard?.beats.orEmpty()
            val next = if (by > 0) beats.firstOrNull { it > ms + 5 } else beats.lastOrNull { it < ms - 5 }
            // Past the last beat, or in a stretch without any, it still moves.
            return next?.takeIf { abs(it - ms) < 3_000 } ?: (ms + by * STEP_MS)
        }

        /** The beat nearest to [ms]; itself where there is none near. */
        fun onBeat(ms: Long, heard: SongInsight?): Long = heard?.beats?.minByOrNull { abs(it - ms) }?.takeIf { abs(it - ms) < 1_500 } ?: ms
    }
}
