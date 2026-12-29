// shared/src/commonMain/kotlin/com/varuna/rustify/studio/Pitch.kt
package com.varuna.rustify.studio

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The note a microphone hears, by YIN as `pitch.rs` does for a whole song: an instrument being tuned, or somebody singing. */
class PitchEar(private val rate: Int, lowestHz: Float = 60f, highestHz: Float = 1_400f) {
    private val shortest = (rate / highestHz).toInt().coerceAtLeast(2)
    private val longest = (rate / lowestHz).toInt() + 1
    private val window = longest * 2

    /** Samples [hear] looks at: the last ones there are. */
    val needs: Int = window + longest

    /** In hertz; null when what sounds is no note. */
    fun hear(samples: ShortArray, length: Int = samples.size): Float? {
        if (length < needs) return null
        val from = length - needs
        var power = 0.0
        for (i in from until length) power += samples[i].toDouble() * samples[i]
        if (sqrt(power / needs) < QUIET) return null
        val differ = FloatArray(longest + 1)
        differ[0] = 1f
        var sum = 0.0
        for (lag in 1..longest) {
            var d = 0.0
            for (i in from until from + window) {
                val x = (samples[i] - samples[i + lag]).toDouble()
                d += x * x
            }
            sum += d
            differ[lag] = if (sum > 0) (d * lag / sum).toFloat() else 1f
        }
        var lag = (shortest until longest).firstOrNull { differ[it] < SURE } ?: return null
        while (lag + 1 < longest && differ[lag + 1] < differ[lag]) lag++
        val (a, b, c) = Triple(differ[lag - 1], differ[lag], differ[lag + 1])
        val bend = a - 2 * b + c
        val between = if (abs(bend) > 1e-9f) (0.5f * (a - c) / bend).coerceIn(-0.5f, 0.5f) else 0f
        return rate / (lag + between)
    }

    private companion object {
        const val SURE = 0.15f
        const val QUIET = 110.0
    }
}

/** A note as a tuner shows it: the nearest one and how far off it is, from -50 to 50 hundredths of a semitone. */
data class Tuned(val midi: Int, val cents: Int) {
    val name: String get() = Chord.NOTES[midi.mod(12)]
    val octave: Int get() = midi / 12 - 1

    companion object {
        fun of(hz: Float, a4: Float = 440f): Tuned {
            val exact = 69 + 12 * log2(hz / a4)
            val midi = exact.roundToInt()
            return Tuned(midi, ((exact - midi) * 100).roundToInt())
        }

        fun hzOf(midi: Int, a4: Float = 440f): Float = a4 * 2f.pow((midi - 69) / 12f)
    }
}

/** What each string is tuned to, from the lowest. */
enum class Tuning(val strings: List<Int>) {
    GUITAR(listOf(40, 45, 50, 55, 59, 64)),
    GUITAR_DROP_D(listOf(38, 45, 50, 55, 59, 64)),
    GUITAR_HALF_DOWN(listOf(39, 44, 49, 54, 58, 63)),
    GUITAR_OPEN_G(listOf(38, 43, 50, 55, 59, 62)),
    GUITAR_DADGAD(listOf(38, 45, 50, 55, 57, 62)),
    BASS(listOf(28, 33, 38, 43)),
    BASS_5(listOf(23, 28, 33, 38, 43)),
    UKULELE(listOf(67, 60, 64, 69)),
    VIOLIN(listOf(55, 62, 69, 76)),
    VIOLA(listOf(48, 55, 62, 69)),
    CELLO(listOf(36, 43, 50, 57)),
    MANDOLIN(listOf(55, 62, 69, 76)),
    CHROMATIC(emptyList()),
}

/**
 * When each piece of what a microphone hears was heard. They come late, and not always as late: some systems hand over
 * several at once. The one that came soonest says how the pieces go with the clock, and each lasts what it lasts.
 */
class EarClock {
    private var heard = 0.0
    private var least: Double? = null

    /** When the piece of [lengthMs] that comes at [nowMs] ended, by the same clock as [nowMs]. */
    fun at(nowMs: Long, lengthMs: Double): Long {
        heard += lengthMs
        val late = nowMs - heard
        val before = least
        // Two clocks are never quite the same, so it forgets, slowly. A jump of the clock is another song or another place in it.
        least = if (before == null || late < before || late > before + JUMP) late else before + lengthMs / 1_000
        return (heard + least!!).toLong()
    }

    private companion object {
        const val JUMP = 1_000.0
    }
}

/**
 * How well a song is sung: the note one sings against the one the singer does, at the same moment. In any octave, since
 * voices differ, and a little early or late, since microphones do.
 */
class SingingScore(private val notes: List<Int>, private val stepMs: Int) {
    private val hits = HashMap<Int, Float>()

    /** [hz] was sung for [lengthMs], until [atMs] of the song. */
    fun sang(atMs: Long, hz: Float?, lengthMs: Int = 0): Float? {
        val last = (atMs / stepMs).toInt()
        val first = ((atMs - lengthMs).coerceAtLeast(0) / stepMs).toInt()
        return (first..last).mapNotNull { sangAt(it, hz) }.lastOrNull()
    }

    private fun sangAt(step: Int, hz: Float?): Float? {
        val target = notes.getOrNull(step)?.takeIf { it > 0 } ?: return null
        val near = (step - LATE..step + LATE).mapNotNull { notes.getOrNull(it)?.takeIf { n -> n > 0 } }
        val sung = hz?.let { (69 + 12 * log2(it / 440f)) * 100 }
        val off = sung?.let { s -> near.minOf { n -> abs(((s - n + 600).mod(1_200f)) - 600) } }
        // Within a third of a semitone is right; past one and a half it is another note.
        val hit = if (off == null) 0f else (1f - (off - 35f) / 115f).coerceIn(0f, 1f)
        hits[step] = maxOf(hits[step] ?: 0f, hit)
        return if (target > 0) hit else null
    }

    /** 0 to 100, over what there was to sing of what has gone by. */
    val score: Int
        get() = if (hits.isEmpty()) 0 else (hits.values.sum() / hits.size * 100).roundToInt()

    /** How much of the song's singing one was there for. */
    val sungPart: Float
        get() = hits.size / notes.count { it > 0 }.coerceAtLeast(1).toFloat()

    fun forget() = hits.clear()

    private companion object {
        /** Steps either way: a tenth of a second. */
        const val LATE = 2
    }
}
