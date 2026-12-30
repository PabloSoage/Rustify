package com.varuna.rustify.desktop

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.screens.Overlays
import com.varuna.rustify.ui.theme.Look

/**
 * The window's keys: Space, the arrows for five seconds, and with Ctrl (⌘) the previous and next song
 * and the volume, Ctrl with + - and 0 for how big everything is, and Ctrl+K, which finds anything by its name. Asked last, for what nothing on screen wanted: a text field or a slider in focus
 * keeps its arrows.
 */
class Shortcuts(private val player: PlayerController, private val volume: () -> Float, private val setVolume: (Float) -> Unit, private val setSize: (Int) -> Unit) {
    // A text field leaves the press of a space alone and takes the character it types, which comes
    // after; a button takes the press. So it is ours when nobody took either.
    private var spaceDown = false

    /** Asked first: a text field would write the + and the 0. */
    fun handleFirst(event: KeyEvent): Boolean {
        // AltGr is Ctrl and Alt, and it writes.
        if (event.isAltPressed || !(event.isCtrlPressed || event.isMetaPressed)) return false
        val typed = (event.nativeKeyEvent as? java.awt.event.KeyEvent)?.takeIf { it.id == java.awt.event.KeyEvent.KEY_TYPED }
        if (typed != null) return typed.keyChar in "+-=0"
        val percent = when (event.key) {
            Key.Plus, Key.Equals, Key.NumPadAdd -> Look.size + 10
            Key.Minus, Key.NumPadSubtract -> Look.size - 10
            Key.Zero, Key.NumPad0 -> 100
            else -> return false
        }
        if (event.type == KeyEventType.KeyDown) setSize(percent)
        return true
    }

    fun handle(event: KeyEvent): Boolean {
        val typed = (event.nativeKeyEvent as? java.awt.event.KeyEvent)?.takeIf { it.id == java.awt.event.KeyEvent.KEY_TYPED }
        if (typed != null) {
            val ours = typed.keyChar == ' ' && spaceDown
            spaceDown = false
            if (ours) player.togglePlayPause()
            return ours
        }
        if (event.type != KeyEventType.KeyDown || event.isAltPressed) return false
        if (event.isShiftPressed) return false
        val ctrl = event.isCtrlPressed || event.isMetaPressed
        if (event.key == Key.Spacebar) {
            spaceDown = !ctrl
            return false
        }
        if (ctrl && event.key == Key.K) {
            Overlays.palette = true
            return true
        }
        val s = player.state.value
        if (s.currentTrack == null) return false
        when (event.key) {
            Key.DirectionRight -> if (ctrl) player.skipToNext() else player.seekTo((s.positionMs + STEP_MS).coerceAtMost((s.durationMs - 500).coerceAtLeast(0)))
            Key.DirectionLeft -> if (ctrl) player.skipToPrevious() else player.seekTo((s.positionMs - STEP_MS).coerceAtLeast(0))
            Key.DirectionUp -> if (ctrl) setVolume((volume() + 0.05f).coerceAtMost(1f)) else return false
            Key.DirectionDown -> if (ctrl) setVolume((volume() - 0.05f).coerceAtLeast(0f)) else return false
            else -> return false
        }
        return true
    }

    private companion object {
        const val STEP_MS = 5_000L
    }
}
