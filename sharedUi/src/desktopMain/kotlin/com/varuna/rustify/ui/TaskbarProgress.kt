package com.varuna.rustify.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.player.AudioPlayerState
import java.awt.Taskbar
import java.awt.Window

/** How far the song is, over the icon in Windows' taskbar and in the Dock. Off until Settings turns it on. */
object TaskbarProgress {
    private const val KEY = "taskbar_progress"
    private val bar = runCatching { if (Taskbar.isTaskbarSupported()) Taskbar.getTaskbar() else null }.getOrNull()
    private val overWindow = bar?.isSupported(Taskbar.Feature.PROGRESS_VALUE_WINDOW) == true
    private val overIcon = bar?.isSupported(Taskbar.Feature.PROGRESS_VALUE) == true

    val supported get() = overWindow || overIcon
    var on by mutableStateOf(false)
        private set
    private var shown: Pair<Int, Boolean>? = null

    fun load(prefs: KeyValueStore) {
        on = prefs.getBoolean(KEY, false)
    }

    fun set(prefs: KeyValueStore, on: Boolean) {
        prefs.putBoolean(KEY, on)
        this.on = on
    }

    /** What to show: the percent, and whether it is paused; null for nothing. */
    internal fun of(on: Boolean, state: AudioPlayerState): Pair<Int, Boolean>? =
        if (!on || state.currentTrack == null || state.durationMs <= 0) null
        else (state.positionMs * 100 / state.durationMs).toInt().coerceIn(0, 100) to !state.isPlaying

    /** On the window's thread. */
    fun show(window: Window, state: AudioPlayerState) {
        val now = of(on, state)
        if (now == shown) return
        shown = now
        runCatching {
            if (overWindow) {
                bar?.setWindowProgressState(window, if (now == null) Taskbar.State.OFF else if (now.second) Taskbar.State.PAUSED else Taskbar.State.NORMAL)
                if (now != null) bar?.setWindowProgressValue(window, now.first)
            } else if (overIcon) {
                bar?.setProgressValue(now?.first ?: -1)
            }
        }
    }
}
