package com.varuna.rustify.player

import com.varuna.rustify.player.SilentPause.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class SilentPauseTest {
    @Test
    fun `zero pauses and one goes on`() {
        val s = SilentPause { true }
        assertEquals(Action.NONE, s.onVolume(5, true))
        assertEquals(Action.PAUSE, s.onVolume(0, true))
        assertEquals(Action.NONE, s.onVolume(0, false))
        assertEquals(Action.RESUME, s.onVolume(1, false))
        assertEquals(Action.NONE, s.onVolume(2, true))
    }

    @Test
    fun `a song paused by hand stays paused`() {
        val s = SilentPause { true }
        s.onVolume(5, false)
        assertEquals(Action.NONE, s.onVolume(0, false))
        assertEquals(Action.NONE, s.onVolume(4, false))
    }

    @Test
    fun `playing again at zero is a choice`() {
        val s = SilentPause { true }
        s.onVolume(5, true)
        s.onVolume(0, true)
        assertEquals(Action.NONE, s.onVolume(0, true))
        assertEquals(Action.NONE, s.onVolume(3, false))
    }

    @Test
    fun `off it does nothing`() {
        val s = SilentPause { false }
        s.onVolume(5, true)
        assertEquals(Action.NONE, s.onVolume(0, true))
    }
}
