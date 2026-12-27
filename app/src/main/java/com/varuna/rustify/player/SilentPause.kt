package com.varuna.rustify.player

import android.content.Context

/**
 * Pause when the volume is brought to zero, and carry on when it comes back up (6.0). Off by default: who mutes a phone for a
 * moment may want the song to go on. The decisions are here, without Android, and [AudioPlayerService] carries them out.
 */
class SilentPause(private val enabled: () -> Boolean) {
    enum class Action { NONE, PAUSE, RESUME }

    private var last = -1
    private var paused = false

    /** The music's volume is [level] now, and the song is [playing] or not. */
    fun onVolume(level: Int, playing: Boolean): Action {
        val before = last
        last = level
        if (playing) paused = false
        return when {
            level == before || !enabled() -> Action.NONE
            level == 0 && playing -> {
                paused = true
                Action.PAUSE
            }
            level > 0 && paused -> {
                paused = false
                Action.RESUME
            }
            else -> Action.NONE
        }
    }

    companion object {
        private const val KEY = "pause_at_volume_zero"
        private fun prefs(context: Context) = context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE)
        fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY, false)
        fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY, on).apply()
    }
}
