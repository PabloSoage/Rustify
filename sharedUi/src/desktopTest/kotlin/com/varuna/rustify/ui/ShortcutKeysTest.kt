package com.varuna.rustify.ui

import androidx.compose.ui.input.key.Key
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.engine.GlobalShortcuts
import com.varuna.rustify.player.AudioPlayerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShortcutKeysTest {
    @Test
    fun `a press becomes the keys the core reads`() {
        assertEquals("Control+Alt+ArrowRight", ShortcutKeys.of(Key.DirectionRight, ctrl = true, alt = true, shift = false, meta = false))
        assertEquals("Shift+Super+KeyP", ShortcutKeys.of(Key.P, ctrl = false, alt = false, shift = true, meta = true))
        assertEquals("Alt+Digit5", ShortcutKeys.of(Key.Five, ctrl = false, alt = true, shift = false, meta = false))
        assertEquals("F9", ShortcutKeys.of(Key.F9, ctrl = false, alt = false, shift = false, meta = false))
        assertNull(ShortcutKeys.of(Key.P, ctrl = false, alt = false, shift = true, meta = false), "a plain letter belongs to everybody")
        assertNull(ShortcutKeys.of(Key.CtrlLeft, ctrl = true, alt = false, shift = false, meta = false))
        assertEquals(GlobalShortcuts.Action.entries.size, GlobalShortcuts.Action.entries.map { it.usual }.toSet().size)
    }

    @Test
    fun `the icon says how far the song is`() {
        val state = AudioPlayerState(currentTrack = FullTrack(id = "a", name = "A"), isPlaying = true, positionMs = 30_000, durationMs = 120_000)
        assertEquals(25 to false, TaskbarProgress.of(true, state))
        assertEquals(25 to true, TaskbarProgress.of(true, state.copy(isPlaying = false)))
        assertNull(TaskbarProgress.of(false, state))
        assertNull(TaskbarProgress.of(true, AudioPlayerState()))
    }
}
