package com.varuna.rustify.studio

import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.bridge.SongInsight
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StudioTest {
    private fun chord(root: Int, shape: Chord.Shape = Chord.Shape.MAJOR) = Chord(root, shape)

    @Test
    fun aChordHasItsNameAndItsNotes() {
        assertEquals(listOf("C", "Am", "G7", "F♯m7", null), listOf(0, 21, 25 + 7, 25 + 24 + 6, 24).map { Chord.of(it)?.name })
        for (n in 0..108) assertEquals(SongInsight.chordName(n), Chord.of(n)?.name, "$n")
        assertEquals(listOf(7, 11, 2, 5), chord(7, Chord.Shape.SEVENTH).notes)
        assertEquals("B", chord(0).up(-1).name)
    }

    @Test
    fun theFirstChordsAnybodyLearnsArePressedAsTheyAreTaught() {
        fun guitar(root: Int, shape: Chord.Shape = Chord.Shape.MAJOR) = Fingering.of(Fretted.GUITAR, chord(root, shape))?.frets
        assertEquals(listOf(-1, 3, 2, 0, 1, 0), guitar(0))
        assertEquals(listOf(0, 2, 2, 1, 0, 0), guitar(4))
        assertEquals(listOf(0, 2, 2, 0, 0, 0), guitar(4, Chord.Shape.MINOR))
        assertEquals(listOf(-1, -1, 0, 2, 3, 2), guitar(2))
        assertEquals(listOf(-1, 0, 2, 2, 1, 0), guitar(9, Chord.Shape.MINOR))
        assertEquals(listOf(0, 0, 0, 3), Fingering.of(Fretted.UKULELE, chord(0))?.frets)
    }

    @Test
    fun everyChordCanBePressedOnEveryInstrument() {
        for (instrument in Fretted.entries) for (root in 0..11) for (shape in Chord.Shape.entries) {
            val fingering = assertNotNull(Fingering.of(instrument, chord(root, shape)), "$instrument ${chord(root, shape).name}")
            val sounding = fingering.frets.mapIndexedNotNull { i, fret -> if (fret < 0) null else (instrument.strings[i] + fret) % 12 }
            assertTrue(sounding.all { it in chord(root, shape).notes })
        }
    }

    @Test
    fun aCapoTurnsBarresIntoOpenChords() {
        val hard = mapOf(chord(1) to 10_000L, chord(6) to 10_000L, chord(8) to 10_000L, chord(10, Chord.Shape.MINOR) to 10_000L)
        val capo = Capo.best(hard)
        assertTrue(capo.fret > 0 && capo.chords.all { Fingering.of(Fretted.GUITAR, it)?.barre == null }, "$capo")
        assertEquals(0, Capo.best(mapOf(chord(0) to 1L, chord(7) to 1L, chord(9, Chord.Shape.MINOR) to 1L)).fret)
    }

    private val song = SongInsight(
        durationMs = 16_000, bpm = 120f, key = 0, meter = 4,
        beats = List(32) { it * 500L }, bars = List(8) { it * 2_000L },
        chords = listOf(listOf(0L, 0L), listOf(1_950L, 21L), listOf(5_000L, 32L), listOf(8_000L, 0L)), endsMs = 16_000,
    )

    @Test
    fun aSongIsReadBarByBar() {
        val chart = song.chart()
        assertEquals(8, chart.size)
        fun names(bar: Int) = chart[bar].chords.map { it.first to it.second?.name }
        assertEquals(listOf(0 to "C"), names(0))
        assertEquals(listOf(0 to "Am"), names(1))
        assertEquals(listOf(0 to "Am", 2 to "G7"), names(2))
        assertEquals(listOf(0 to "G7"), names(3))
        assertEquals("D", song.chart(2)[0].chords.single().second?.name)
    }

    @Test
    fun aSongbookReadsIt() {
        val lyrics = listOf(LyricLine(0, "Hello my friend"), LyricLine(4_000, "Goodbye now [oh]"))
        val text = chordPro("Song", "Someone", song, lyrics)
        assertTrue("{title: Song}\n{artist: Someone}\n{key: C}\n{tempo: 120}\n{time: 4/4}" in text, text)
        assertTrue("[C]Hello " in text && "[Am]" in text.lines()[6] && "(oh)" in text, text)
        assertTrue("| [C] | [Am] | [Am] [G7] | [G7] |" in chordPro("Song", "", song, emptyList()))
    }

    @Test
    fun theMidiFileIsOne() {
        val notes = List(40) { if (it in 10..19) 6_910 else if (it in 20..29) 7_100 else 0 }
        val bytes = assertNotNull(MidiFile.write("Song", song, notes))
        assertEquals("MThd", bytes.copyOf(4).decodeToString())
        assertEquals(5, bytes[11].toInt())
        // Every track is as long as it says, and the file ends with the last.
        var at = 14
        repeat(5) {
            assertEquals("MTrk", bytes.copyOfRange(at, at + 4).decodeToString())
            val size = (4..7).fold(0) { n, i -> n shl 8 or (bytes[at + i].toInt() and 0xFF) }
            at += 8 + size
        }
        assertEquals(bytes.size, at)
        assertEquals(listOf(Triple(69, 10, 20), Triple(71, 20, 30)), MidiFile.sung(notes))
        assertNull(MidiFile.write("Song", SongInsight()))
    }

    private fun tone(hz: Double, rate: Int, n: Int) =
        ShortArray(n) { (6_000 * sin(2 * PI * hz * it / rate) + 4_000 * sin(4 * PI * hz * it / rate)).toInt().toShort() }

    @Test
    fun aStringIsHeardAndSaidHowFarOffItIs() {
        for ((hz, name, octave) in listOf(Triple(82.41, "E", 2), Triple(196.0, "G", 3), Triple(440.0, "A", 4), Triple(659.3, "E", 5))) {
            val ear = PitchEar(16_000)
            val tuned = Tuned.of(assertNotNull(ear.hear(tone(hz, 16_000, ear.needs + 100))))
            assertEquals(name to octave, tuned.name to tuned.octave)
            assertTrue(tuned.cents in -4..4, "$tuned")
        }
        assertEquals(20, Tuned.of(445.11f).cents)
        val ear = PitchEar(16_000)
        assertNull(ear.hear(ShortArray(ear.needs)))
        assertNull(ear.hear(ShortArray(10)))
    }

    @Test
    fun singingRightInAnyOctaveScores() {
        val notes = List(100) { if (it in 20..79) 6_900 else 0 }
        val right = SingingScore(notes, 50)
        for (step in 0..99) right.sang(step * 50L, 220f)
        assertEquals(100, right.score)
        assertEquals(1f, right.sungPart)
        val wrong = SingingScore(notes, 50)
        for (step in 20..79) wrong.sang(step * 50L, if (step < 50) 330f else null)
        assertEquals(0, wrong.score)
        assertNull(right.sang(0, 220f))
    }

    @Test
    fun whatComesInLumpsWasHeardInOrder() {
        val clock = EarClock()
        // Pieces of 50 ms handed over eight at a time.
        val at = (1..80).map { i -> clock.at(10_000L + (i + 7) / 8 * 400L, 50.0) }
        at.drop(8).forEachIndexed { i, ms -> assertTrue(abs(ms - (10_000 + (i + 9) * 50)) <= 5, "$i: $ms") }
        // And a jump in the song is one.
        assertEquals(60_000, clock.at(60_000, 50.0))
        assertEquals(3_000, clock.at(3_000, 50.0))
    }

    @Test
    fun theClicksKnowTheBar() {
        val clicks = assertNotNull(Clicks.of(song, 0.5f, dance = true))
        assertEquals(listOf(1, 0, 0, 0, 2, 0, 0, 0, 1), clicks.kinds.take(9))
        assertNull(Clicks.of(SongInsight(), 0.5f))
    }

    @Test
    fun `two singers take a pair of lines each`() {
        val lines = (0 until 6).map { com.varuna.rustify.bridge.LyricLine(it * 1_000L, "line") }
        assertEquals(listOf(0, 0, 1, 1, 0, 0), lines.map { singerAt(lines, it.timeMs) })
        assertEquals(0, singerAt(emptyList(), 5_000))
    }

    @Test
    fun `the notes of a song come back and what is empty is not kept`() {
        var kept = ""
        val notes = SongNotes(null) { kept = it }
        notes.change("a") { it.copy(capo = 3, loops = listOf(SavedLoop("solo", 1_000, 9_000))) }
        notes.change("b") { it.withSung(0, 60).withSung(0, 80) }
        notes.change("c") { it }
        val again = SongNotes(kept) {}
        assertEquals(3, again.of("a").capo)
        assertEquals("solo", again.of("a").loops.single().name)
        assertEquals(listOf(80, 60), again.of("b").sung.map { it.score })
        assertEquals(setOf("a", "b"), again.all.value.keys)
    }
}
