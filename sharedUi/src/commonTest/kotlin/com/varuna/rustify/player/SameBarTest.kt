package com.varuna.rustify.player

import com.varuna.rustify.bridge.SongInsight
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SameBarTest {
    private val verse = listOf(9 + 12, 5, 0, 7)
    private val chorus = listOf(5, 7, 4 + 12, 9 + 12)
    private val bridge = listOf(2 + 12, 10, 2 + 12, 4)

    /** One chord a bar, [barMs] each, every one [up] semitones. */
    private fun song(chords: List<Int>, barMs: Long, up: Int = 0) = SongInsight(
        durationMs = chords.size * barMs,
        bars = chords.indices.map { it * barMs },
        chords = chords.mapIndexed { i, c -> listOf(i * barMs, (if (c == 24) 24 else c / 12 * 12 + (c + up) % 12).toLong()) },
    )

    private val studio = verse + verse + chorus + verse + chorus + bridge + chorus

    @Test
    fun the_same_song_faster_and_in_another_key() {
        val two = assertNotNull(SameBar.of(song(studio, 2_000), song(studio, 1_600, up = 3)))
        assertEquals(20_000L to 16_000L, two.at(21_500, true))
        assertEquals(16_000L to 20_000L, two.at(16_000, false))
    }

    @Test
    fun a_longer_entrance_on_stage() {
        val live = List(6) { 24 } + studio
        val two = assertNotNull(SameBar.of(song(studio, 2_000), song(live, 2_000)))
        assertEquals(0L to 12_000L, two.at(500, true))
        // The entrance has no twin: it goes to the start.
        assertEquals(4_000L to 0L, two.at(4_100, false))
    }

    @Test
    fun a_verse_left_out() {
        val short = verse + chorus + verse + chorus + bridge + chorus
        val two = assertNotNull(SameBar.of(song(studio, 2_000), song(short, 2_000)))
        // The bridge is the bridge in both.
        assertEquals(40_000L to 32_000L, two.at(40_000, true))
        assertEquals(32_000L to 40_000L, two.at(32_000, false))
    }

    @Test
    fun bars_ahead_end_with_the_song() {
        val two = assertNotNull(SameBar.of(song(studio, 2_000), song(studio, 2_000)))
        assertEquals(12_000L, two.barsOn(4_500, 4, true))
        assertNull(two.barsOn(54_000, 4, true))
    }

    @Test
    fun another_song_is_not_a_version() {
        assertNull(SameBar.of(song(studio, 2_000), song(List(28) { listOf(0, 1, 2 + 12, 6, 11)[it * it % 5] }, 2_000)))
        assertNull(SameBar.of(song(studio, 2_000), SongInsight(durationMs = 1_000)))
    }
}
