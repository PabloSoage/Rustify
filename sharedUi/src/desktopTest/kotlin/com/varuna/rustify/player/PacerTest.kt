package com.varuna.rustify.player

import com.varuna.rustify.bridge.PacedSong
import com.varuna.rustify.metrics.PlayEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PacerTest {
    @Test
    fun aCrossingIsNotAnotherPace() {
        val change = Pacer.PaceChange()
        assertNull(change.of(160f, 0))
        assertEquals(161f, change.of(161f, 3_000))
        // Slower for five seconds, and back.
        for (t in 4..9) assertNull(change.of(110f, t * 1000L))
        assertNull(change.of(160f, 10_000))
        assertNull(change.of(110f, 20_000))
        assertNull(change.of(112f, 31_000))
        assertEquals(111f, change.of(111f, 32_000))
        assertEquals(2, change.times)
    }

    @Test
    fun onlyTheSongsThatNeedItChangeTheirSpeed() {
        fun song(id: String, speed: Float) = PacedSong(PlayEvent(trackId = id), 160f, speed)
        assertEquals(mapOf("b" to 0.96f), Pacer.speedsOf(listOf(song("a", 1.001f), song("b", 0.959f))))
    }
}
