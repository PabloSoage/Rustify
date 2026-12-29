// shared/src/commonMain/kotlin/com/varuna/rustify/studio/Chords.kt
package com.varuna.rustify.studio

import com.varuna.rustify.bridge.SongInsight

/** A chord by its root (0 to 11 from C) and what is over it. */
data class Chord(val root: Int, val shape: Shape) {
    enum class Shape(val suffix: String, val notes: List<Int>) {
        MAJOR("", listOf(0, 4, 7)),
        MINOR("m", listOf(0, 3, 7)),
        SEVENTH("7", listOf(0, 4, 7, 10)),
        MAJOR_SEVENTH("maj7", listOf(0, 4, 7, 11)),
        MINOR_SEVENTH("m7", listOf(0, 3, 7, 10)),
        SUS2("sus2", listOf(0, 2, 7)),
        SUS4("sus4", listOf(0, 5, 7)),
        DIMINISHED("dim", listOf(0, 3, 6)),
        AUGMENTED("aug", listOf(0, 4, 8)),
    }

    val name: String get() = name(NOTES)

    /** As it is written with [notes] ([SongInsight.notesOf]). */
    fun name(notes: List<String>): String = notes[root] + shape.suffix

    /** Its notes, the root first. */
    val notes: List<Int> get() = shape.notes.map { (root + it) % 12 }

    fun up(semitones: Int) = Chord((root + semitones).mod(12), shape)

    companion object {
        val NOTES get() = SongInsight.NOTES

        /** Of the core's number ([SongInsight.chords]); null for none. */
        fun of(number: Int): Chord? = when {
            number in 0..11 -> Chord(number, Shape.MAJOR)
            number in 12..23 -> Chord(number - 12, Shape.MINOR)
            number > SongInsight.NO_CHORD -> Shape.entries.getOrNull((number - SongInsight.NO_CHORD - 1) / 12 + 2)
                ?.let { Chord((number - SongInsight.NO_CHORD - 1) % 12, it) }
            else -> null
        }
    }
}

/** A fretted instrument by its open strings, as MIDI numbers from the first one drawn. */
enum class Fretted(val strings: List<Int>) {
    GUITAR(listOf(40, 45, 50, 55, 59, 64)),
    UKULELE(listOf(67, 60, 64, 69)),
    MANDOLIN(listOf(55, 62, 69, 76)),
    BANJO(listOf(67, 50, 55, 59, 62)),
}

/** Where to press each string, from the first: a fret, 0 for the open string, or [MUTED]. */
data class Fingering(val frets: List<Int>, val barre: Int? = null) {
    /** The fret the diagram starts at: 1 for a chord by the nut. */
    val from: Int get() = if (frets.max() <= SPAN) 1 else frets.filter { it > 0 }.min()

    companion object {
        const val MUTED = -1
        const val SPAN = 4

        private val found = HashMap<Pair<Fretted, Chord>, Fingering?>()

        /** The easiest way to press [chord]: every note of it, its root at the bottom, and as near the nut as it goes. */
        fun of(instrument: Fretted, chord: Chord): Fingering? = found.getOrPut(instrument to chord) { search(instrument, chord) }

        private fun search(instrument: Fretted, chord: Chord): Fingering? {
            val wanted = chord.notes
            // The fifth is the one that may be left out of a chord of four notes.
            val needed = if (wanted.size > 3) wanted - wanted[2] else wanted
            val strings = instrument.strings
            var best: Fingering? = null
            var bestScore = Int.MAX_VALUE
            for (base in 0..9) {
                val options = strings.map { open ->
                    listOf(MUTED) + (listOf(0) + ((base + 1)..(base + SPAN))).distinct().filter { (open + it) % 12 in wanted }
                }
                val at = IntArray(strings.size)
                while (true) {
                    val frets = List(strings.size) { options[it][at[it]] }
                    score(instrument, chord, needed, frets, base)?.let { (score, barre) ->
                        if (score < bestScore) {
                            bestScore = score
                            best = Fingering(frets, barre)
                        }
                    }
                    var i = 0
                    while (i < at.size && ++at[i] == options[i].size) at[i++] = 0
                    if (i == at.size) break
                }
            }
            return best
        }

        /** The less the easier; null when it cannot be played or is not the chord. */
        private fun score(instrument: Fretted, chord: Chord, needed: List<Int>, frets: List<Int>, base: Int): Pair<Int, Int?>? {
            val sounding = frets.indices.filter { frets[it] != MUTED }
            if (sounding.size < minOf(4, frets.size)) return null
            // Only strings at the edge are left out: one in the middle has to be damped by hand.
            if (sounding.last() - sounding.first() + 1 != sounding.size || sounding.last() != frets.lastIndex) return null
            val notes = sounding.map { (instrument.strings[it] + frets[it]) % 12 }
            if (!notes.containsAll(needed)) return null
            val lowest = sounding.minBy { instrument.strings[it] + frets[it] }
            val rootAtBottom = (instrument.strings[lowest] + frets[lowest]) % 12 == chord.root
            val pressed = frets.filter { it > 0 }
            var fingers = pressed.size
            var barre: Int? = null
            if (fingers > 0) {
                val low = pressed.min()
                val span = pressed.max() - low
                if (span >= SPAN) return null
                val first = frets.indexOf(low)
                // One finger across, when nothing behind it is meant to sound open.
                if (frets.count { it == low } > 1 && frets.drop(first).none { it == 0 }) {
                    val saved = frets.count { it == low } - 1
                    if (fingers > 3 || saved > 1) {
                        fingers -= saved
                        barre = low
                    }
                }
                if (fingers > 4) return null
            }
            val muted = frets.size - sounding.size
            val score = fingers * 4 + (if (barre != null) 7 else 0) + base * 3 + pressed.sumOf { it } + muted * 3 +
                (if (rootAtBottom || instrument.strings.size < 6) 0 else 14) - frets.count { it == 0 } * 2
            return score to barre
        }
    }
}

/** Where to put a capo for a song to be played with easy chords. */
data class Capo(val fret: Int, val chords: List<Chord>) {
    companion object {
        /** The best fret from 0 to 7 for a guitar: each chord counts by how long it sounds ([weights]). */
        fun best(weights: Map<Chord, Long>, instrument: Fretted = Fretted.GUITAR): Capo {
            val total = weights.values.sum().coerceAtLeast(1)
            val fret = (0..7).minBy { capo ->
                val hard = weights.entries.sumOf { (chord, long) ->
                    val fingering = Fingering.of(instrument, chord.up(-capo))
                    val cost = when {
                        fingering == null -> 10.0
                        fingering.barre != null -> 6.0
                        else -> fingering.frets.count { it > 0 } * 0.5 + (fingering.from - 1)
                    }
                    cost * long / total
                }
                // A capo is a nuisance too, more the further up.
                hard + if (capo == 0) 0.0 else 0.6 + capo * 0.12
            }
            return Capo(fret, weights.keys.map { it.up(-fret) })
        }
    }
}
