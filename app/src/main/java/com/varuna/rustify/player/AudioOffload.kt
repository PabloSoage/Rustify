package com.varuna.rustify.player

import android.content.Context

/**
 * Audio offload (4.7.1): the phone's audio DSP decodes the song and the CPU sleeps between buffers
 * of several minutes, instead of waking every few milliseconds to decode in software. The biggest
 * battery saving there is for listening with the screen off.
 *
 * **Off by default since 5.7** (it was on from 4.7.1). On the POCO F8 Ultra with Android 17 it
 * skipped to the next song before the end, with no pause or call to set it off, and a seek sometimes
 * played an earlier part of the song than the one asked for; with offload off neither happened
 * (owner, 2026-11-09, docs `serie-4.x/31` §2). [PositionSanity] and [PlaybackRecovery] did not catch
 * it, which fits the player's clock running on while the DSP had stopped: the end then looks like a
 * real one. Not reproduced yet with a log, so it is switched off rather than patched blind: a
 * session without offload costs battery, a song cut in half costs the song. Whoever turned it on
 * keeps it on (the stored choice wins); nobody else gets it.
 *
 * media3 only offloads when the device says it can, for an audio-only track, and releases the wake
 * lock while it sleeps. Several things in the app need the CPU awake and so turn it off while they
 * are on ([Blocker]).
 */
object AudioOffload {
    const val KEY_ENABLED = "audio_offload_enabled"

    /** What a phone that never touched the switch gets. See the class comment for why it is off. */
    const val DEFAULT_ENABLED = false

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, DEFAULT_ENABLED)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply()
    }

    /** The audio lab is open: it reads the PCM, and with offload there is none in the app. The lights that follow the beat read it too. */
    @Volatile var labOpen = false

    /** The Video tab is playing: audio has to stay in step with the picture, which offload would not. */
    @Volatile var videoMode = false

    /**
     * The player's clock came loose from the audio while offloaded (PositionSanity), so offload is
     * off until the app restarts. Reported on 5.0 as a progress bar looping and songs ending early;
     * a session without offload costs battery, a song cut in half costs the song.
     */
    @Volatile var distrusted = false

    /** Why offload is not used right now, or null when it is wanted. */
    enum class Blocker { SWITCHED_OFF, POSITION_DRIFT, EQUALIZER, FADE, AUDIO_LAB, VIDEO, SPEED, SKIP_SILENCE, AUTOEQ, BIT_PERFECT, STEREO, KARAOKE, METRONOME }

    fun blocker(enabled: Boolean, equalizerOn: Boolean, fadeSeconds: Int, labOpen: Boolean = false, video: Boolean = false, speedChanged: Boolean = false, skipSilence: Boolean = false, autoEq: Boolean = false, bitPerfect: Boolean = false, stereo: Boolean = false, drifted: Boolean = false, karaoke: Boolean = false, metronome: Boolean = false): Blocker? = when {
        !enabled -> Blocker.SWITCHED_OFF
        drifted -> Blocker.POSITION_DRIFT
        labOpen -> Blocker.AUDIO_LAB
        video -> Blocker.VIDEO
        // Bit-perfect needs the PCM in the app: offload hands the encoded file to the DSP instead.
        bitPerfect -> Blocker.BIT_PERFECT
        equalizerOn -> Blocker.EQUALIZER
        fadeSeconds > 0 -> Blocker.FADE
        speedChanged -> Blocker.SPEED
        skipSilence -> Blocker.SKIP_SILENCE
        autoEq -> Blocker.AUTOEQ
        stereo -> Blocker.STEREO
        // The voice is mixed back in the app.
        karaoke -> Blocker.KARAOKE
        metronome -> Blocker.METRONOME
        else -> null
    }

    fun blocker(context: Context): Blocker? =
        blocker(isEnabled(context), EqualizerController.isEnabled(context), if (TransitionFade.active(context)) 1 else 0, labOpen || AudioTap.forLights, videoMode, !PlaybackSpeed.isDefault(com.varuna.rustify.ui.AndroidAppPlatform(context).prefs()), SkipSilence.enabled(context), AutoEqController.isActive(), BitPerfect.active(context), StereoTools.settings.active, distrusted, Karaoke.on.value, com.varuna.rustify.studio.Clicks.now.value != null)
}
