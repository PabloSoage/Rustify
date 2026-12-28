package com.varuna.rustify.bridge

import com.varuna.rustify.metrics.PlayEvent
import kotlinx.serialization.Serializable

/** What a song is made of (`core_engine/src/insight.rs`), known once it has been listened to. */
@Serializable
data class SongInsight(
    val durationMs: Long = 0,
    /** With a clear beat only. */
    val bpm: Float? = null,
    val beats: List<Long> = emptyList(),
    /** Which of the first four beats starts a bar. */
    val bar: Int = 0,
    /** 0–11 major on C…B, 12–23 minor. */
    val key: Int? = null,
    /** How loud each stretch is, 0–255. */
    val wave: List<Int> = emptyList(),
    /** `[start, chord]`, the chord as [key]; 24 for none. */
    val chords: List<List<Long>> = emptyList(),
    val startsMs: Long = 0,
    val endsMs: Long = 0,
    /** What it sounds like; null for a song listened to before 6.1, until it is again. */
    val sound: SongSound? = null,
) {
    /** The chord sounding at [positionMs] and the one after it; null where there is none. */
    fun chordsAt(positionMs: Long): Pair<String?, String?> {
        val i = chords.indexOfLast { it[0] <= positionMs }
        val next = chords.drop(i + 1).firstOrNull { it[1] < NO_CHORD }
        return chords.getOrNull(i)?.let { chordName(it[1].toInt()) } to next?.let { chordName(it[1].toInt()) }
    }

    /** The beat of the bar at [positionMs], 0 to 3; -1 before the first. */
    fun beatAt(positionMs: Long): Int {
        val i = beats.binarySearch(positionMs).let { if (it >= 0) it else -it - 2 }
        return if (i < 0) -1 else (i - bar).mod(4)
    }

    companion object {
        const val NO_CHORD = 24
        private val NOTES = listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")

        /** "Am", "F♯"; null for none. */
        fun chordName(chord: Int): String? =
            if (chord !in 0 until NO_CHORD) null else NOTES[chord % 12] + if (chord >= 12) "m" else ""

        /** The key as DJs number them round the circle of fifths: C major is 8B, and what is next to it mixes well. */
        fun camelot(key: Int): String? {
            if (key !in 0 until NO_CHORD) return null
            val minor = key >= 12
            // A minor key is numbered with its relative major, three semitones up.
            val major = if (minor) (key + 3) % 12 else key
            return "${(major * 7 + 7) % 12 + 1}${if (minor) "A" else "B"}"
        }
    }
}

/** [energy] is 0 to 1 from calm to lively, [valence] from dark to bright; [words] are the core's tags for it, best first. */
@Serializable
data class SongSound(val energy: Float = 0f, val valence: Float = 0f, val words: List<String> = emptyList())

/** How to go from one song to the next (`insight::Mix`). */
@Serializable
data class SongMix(val outMs: Long, val inMs: Long, val lengthMs: Long, val rate: Float)

/** [order] is indices into what was asked; [heard], how many of them could be placed. */
@Serializable
data class SongsFlow(val order: List<Int> = emptyList(), val heard: Int = 0)

/** A song that goes well after another; [score] is 0 to 1. */
@Serializable
data class GoesWell(val song: PlayEvent, val bpm: Float? = null, val key: Int? = null, val score: Float = 0f)
