package com.varuna.rustify.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShownStateTest {
    private val playing = AudioPlayerState(isPlaying = true, positionMs = 1_000, durationMs = 200_000, bufferPercent = 10)

    @Test
    fun theClockAloneIsNotAChange() {
        assertTrue(playing.copy(positionMs = 1_500, bufferPercent = 12).sameButTheClock(playing))
    }

    @Test
    fun aPauseIsAChangeWhateverTheClockSays() {
        assertFalse(playing.copy(isPlaying = false).sameButTheClock(playing))
        assertFalse(playing.copy(isPlaying = false, positionMs = 1_500).sameButTheClock(playing))
    }
}
