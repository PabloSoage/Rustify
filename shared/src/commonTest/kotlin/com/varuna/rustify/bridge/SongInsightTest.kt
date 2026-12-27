package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SongInsightTest {
    @Test
    fun `keys have their names and their numbers`() {
        assertEquals(listOf("8B", "9B", "8A", "5A", "2B"), listOf(0, 7, 21, 12, 6).map { SongInsight.camelot(it) })
        assertEquals(listOf("C", "Am", "F♯"), listOf(0, 21, 6).map { SongInsight.chordName(it) })
        assertNull(SongInsight.chordName(24))
        assertNull(SongInsight.camelot(-1))
    }

    @Test
    fun `the chord and the beat are those of the moment`() {
        val song = SongInsight(
            beats = listOf(100, 600, 1_100, 1_600, 2_100), bar = 1,
            chords = listOf(listOf(0L, 24L), listOf(500L, 0L), listOf(1_500L, 24L), listOf(2_000L, 21L)),
        )
        assertEquals(null to "C", song.chordsAt(0))
        assertEquals("C" to "Am", song.chordsAt(700))
        assertEquals(null to "Am", song.chordsAt(1_700))
        assertEquals("Am" to null, song.chordsAt(9_000))
        assertEquals(listOf(-1, 3, 0, 0, 1), listOf(0L, 100L, 600L, 1_000L, 1_100L).map { song.beatAt(it) })
    }
}
