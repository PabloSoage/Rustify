package com.varuna.rustify.bridge

import com.varuna.rustify.metrics.PlayEvent
import kotlinx.serialization.SerialName
import com.varuna.rustify.engine.Recipe
import kotlinx.serialization.Serializable

/** What a song is made of (`core_engine/src/insight.rs`), known once it has been listened to. */
@Serializable
data class SongInsight(
    val durationMs: Long = 0,
    /** With a clear beat only. */
    val bpm: Float? = null,
    val beats: List<Long> = emptyList(),
    /** Which of the first beats starts a bar. */
    val bar: Int = 0,
    /** Beats in a bar; null in what was heard before 6.2, counted in fours. */
    val meter: Int? = null,
    /** Where each bar starts. */
    val bars: List<Long> = emptyList(),
    val parts: List<SongPart> = emptyList(),
    /** 0–11 major on C…B, 12–23 minor. */
    val key: Int? = null,
    /** How loud each stretch is, 0–255. */
    val wave: List<Int> = emptyList(),
    /** `[start, chord]`: the chord as [key], 24 for none, and from 25 on, by twelves from C, those of [SHAPES]. */
    val chords: List<List<Long>> = emptyList(),
    val startsMs: Long = 0,
    val endsMs: Long = 0,
    /** What it sounds like; null for a song listened to before 6.1, until it is again. */
    val sound: SongSound? = null,
    /** How well it is recorded; null in what was heard before 6.2. */
    val quality: AudioQuality? = null,
    /** Not listened to yet: it is what Spotify says of its own recording. */
    val told: Boolean = false,
) {
    /** The chord sounding at [positionMs] and the one after it; null where there is none. */
    fun chordsAt(positionMs: Long): Pair<String?, String?> {
        val i = chords.indexOfLast { it[0] <= positionMs }
        val next = chords.drop(i + 1).firstOrNull { it[1] != NO_CHORD.toLong() }
        val notes = notesOf(key)
        return chords.getOrNull(i)?.let { chordName(it[1].toInt(), notes) } to next?.let { chordName(it[1].toInt(), notes) }
    }

    /** The beat of the bar at [positionMs], from 0; -1 before the first. */
    fun beatAt(positionMs: Long): Int {
        val i = lastUpTo(beats, positionMs)
        if (i < 0) return -1
        val count = meter ?: 4
        // From where the bar began: a song that adds a beat somewhere is followed.
        val from = lastUpTo(bars, positionMs + BAR_NEAR_MS).takeIf { it >= 0 } ?: return (i - bar).mod(count)
        return (i - lastUpTo(beats, bars[from] + BAR_NEAR_MS)).coerceIn(0, count - 1)
    }

    /** Which of [parts] sounds at [positionMs]; -1 when it is not known. */
    fun partAt(positionMs: Long): Int = parts.indexOfLast { it.startMs <= positionMs }

    private fun lastUpTo(list: List<Long>, ms: Long): Int = list.binarySearch(ms).let { if (it >= 0) it else -it - 2 }

    companion object {
        const val NO_CHORD = 24
        private const val BAR_NEAR_MS = 30L

        /** What is written after the root of the chords numbered past [NO_CHORD]. */
        private val SHAPES = listOf("7", "maj7", "m7", "sus2", "sus4", "dim", "aug")
        val NOTES = listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")

        /**
         * The twelve notes as they are written in [key]: with its flats or its sharps, so that a song in F has a
         * D♭ and one in E a D♯. The others are as they are usually borrowed.
         */
        fun notesOf(key: Int?): List<String> {
            if (key == null || key !in 0 until NO_CHORD) return NOTES
            // E♭ minor is written with flats, though its relative major is usually F♯.
            val flatMinor = key == 12 + 3
            val major = if (key >= 12) (key + 3) % 12 else key
            // Sharps, going up by fifths from C; from D♭ on, the flats left.
            val sharps = (major * 7) % 12
            val flats = if (flatMinor) 6 else (12 - sharps) % 12
            return NOTES.mapIndexed { note, usual ->
                when {
                    flats in 1..6 && (sharps > 6 || flatMinor) -> when (note) { 1 -> "D♭"; 6 -> if (flats >= 2) "G♭" else usual; else -> usual }
                    note == 8 && sharps >= 3 -> "G♯"
                    note == 3 && sharps >= 4 -> "D♯"
                    note == 10 && sharps >= 5 -> "A♯"
                    else -> usual
                }
            }
        }

        /** Also those with a minor third and something else. */
        fun isMinor(chord: Int): Boolean =
            if (chord < NO_CHORD) chord >= 12 else SHAPES.getOrNull((chord - NO_CHORD - 1) / 12).let { it == "m7" || it == "dim" }

        /** Its root, from C; null for none. */
        fun rootOf(chord: Int): Int? = when {
            chord < 0 || chord == NO_CHORD -> null
            else -> (if (chord > NO_CHORD) chord - NO_CHORD - 1 else chord) % 12
        }

        /** "Am", "F♯7"; null for none. */
        fun chordName(chord: Int, notes: List<String> = NOTES): String? = when {
            chord in 0 until NO_CHORD -> notes[chord % 12] + if (chord >= 12) "m" else ""
            chord > NO_CHORD -> SHAPES.getOrNull((chord - NO_CHORD - 1) / 12)?.let { notes[(chord - NO_CHORD - 1) % 12] + it }
            else -> null
        }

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

/** What `quality.rs` measured of a recording. */
@Serializable
data class AudioQuality(
    val lufs: Float? = null,
    val range: Float? = null,
    val dr: Int? = null,
    val peakDb: Float? = null,
    val cutoffHz: Int? = null,
    val cliffDb: Int? = null,
    val bits: Int? = null,
    val rate: Int = 0,
) {
    /**
     * Its treble ends in a cliff where a lossy encoder leaves one, though the file promises all of it. A master may be
     * cut there on purpose, which is why this is a suspicion.
     */
    val looksLossy: Boolean get() = (cliffDb ?: 0) >= 24 && (cutoffHz ?: 0) in 10_000..20_600 && rate >= 44_100
}

/** One part of a song (`structure.rs`); those with the same [group] are the same music again. */
@Serializable
data class SongPart(val startMs: Long, val kind: SongPartKind = SongPartKind.VERSE, val group: Int = 0)

@Serializable
enum class SongPartKind {
    @SerialName("intro") INTRO,
    @SerialName("verse") VERSE,
    @SerialName("chorus") CHORUS,
    @SerialName("bridge") BRIDGE,
    @SerialName("outro") OUTRO,
}

/** [energy] is 0 to 1 from calm to lively, [valence] from dark to bright; [words] are the core's tags for it, best first. */
@Serializable
data class SongSound(val energy: Float = 0f, val valence: Float = 0f, val words: List<String> = emptyList())

/** One song of a long recording. */
@Serializable
data class Chapter(val startMs: Long = 0, val title: String = "", val artist: String = "", val isrc: String = "", val image: String = "")

/** With [cuts], the recording is cut there into [dir]; without, its songs are recognised. */
@Serializable
data class SessionAsk(val trackId: String, val album: String = "", val dir: String = "", val cuts: List<Chapter> = emptyList())

@Serializable
data class SessionProgress(
    val running: Boolean = false,
    val doneMs: Long = 0,
    val chapters: List<Chapter> = emptyList(),
    val files: List<String> = emptyList(),
    val error: String? = null,
)

/** [path] once it is made; until then, how much of it is. */
@Serializable
data class Mashup(val path: String? = null, val part: Float = 0f)

/** How to go from one song to the next (`insight::Mix`). */
@Serializable
data class SongMix(val outMs: Long, val inMs: Long, val lengthMs: Long, val rate: Float, val how: Recipe? = null) {
    /** [recipe] unless it has its own. */
    fun or(recipe: Recipe) = if (how != null) this else copy(how = recipe)
}

/**
 * [order] is indices into what was asked, and [songs] goes as it was asked; [heard], how many of them could be placed. [before] and
 * [after]: how well each song goes into the next, 0 to 1.
 */
@Serializable
data class SongsFlow(val order: List<Int> = emptyList(), val heard: Int = 0, val before: Float = 0f, val after: Float = 0f, val songs: List<FlowSong> = emptyList())

@Serializable
data class FlowSong(val bpm: Float? = null, val key: Int? = null, val energy: Float? = null)

/** A song for a step: [speed] is what makes the step fall on its beat, or on every other one. */
@Serializable
data class PacedSong(val song: PlayEvent, val bpm: Float = 0f, val speed: Float = 1f)

/** A song that goes well after another; [score] is 0 to 1. */
@Serializable
data class GoesWell(val song: PlayEvent, val bpm: Float? = null, val key: Int? = null, val score: Float = 0f)
