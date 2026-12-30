package com.varuna.rustify.player

import android.content.Context
import com.varuna.rustify.engine.SongJoin

/**
 * Fading between songs (4.7): the end of one fades out and the start of the next fades in.
 *
 * The two never sound at once: that is [SongJoiner]. No abrupt cut and no blast at the start. Off by default.
 */
object TransitionFade {
    const val KEY_SECONDS = "fade_between_songs_seconds"
    const val MAX_SECONDS = 12

    fun seconds(context: Context): Int =
        context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE).getInt(KEY_SECONDS, 0)

    fun setSeconds(context: Context, s: Int) {
        context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE).edit()
            .putInt(KEY_SECONDS, s.coerceIn(0, MAX_SECONDS)).apply()
        // The fade needs the CPU awake at the end of this song too: re-decide offload now.
        AudioPlayerService.instance?.applyAudioOffload()
    }

    /** How long each fade lasts now; 0 when songs are joined in another way ([SongJoin]). */
    fun fadeMs(context: Context): Long =
        if (SongJoin.of(com.varuna.rustify.ui.AndroidAppPlatform(context).prefs()) == SongJoin.FADE) seconds(context) * 1000L else 0L

    /** Whether the end of a song needs the samples in the app: any join but the plain one. */
    fun active(context: Context): Boolean = GivenMixes.any || when (SongJoin.of(com.varuna.rustify.ui.AndroidAppPlatform(context).prefs())) {
        SongJoin.GAPLESS -> false
        SongJoin.FADE, SongJoin.OVERLAP -> seconds(context) > 0
        SongJoin.MIX -> true
    }

    /**
     * The volume multiplier at [positionMs] of a song [durationMs] long, fading over [fadeMs] at each
     * end. A song shorter than two fades gets fades of a third of its length each, so it is never
     * silent in the middle. Unknown duration: fade in only.
     */
    fun gain(positionMs: Long, durationMs: Long, fadeMs: Long): Float {
        if (fadeMs <= 0) return 1f
        val fade = if (durationMs > 0) minOf(fadeMs, durationMs / 3) else fadeMs
        if (fade <= 0) return 1f
        val fadeIn = (positionMs.toFloat() / fade).coerceIn(0f, 1f)
        val fadeOut = if (durationMs > 0) ((durationMs - positionMs).toFloat() / fade).coerceIn(0f, 1f) else 1f
        return minOf(fadeIn, fadeOut)
    }
}
