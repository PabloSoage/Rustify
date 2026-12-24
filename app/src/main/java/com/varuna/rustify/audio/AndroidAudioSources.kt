package com.varuna.rustify.audio

import android.content.Context
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.KeystoreSecrets

/**
 * The audio sources (in :shared since docs serie-4.x/27 §2.5) over what the phone has: the
 * `rustify_settings` preferences file, with the ARL and the server's password sealed; the
 * stream cache ([StreamRouting]); and youtubedl-android's yt-dlp.
 */
object AndroidAudioSources {

    /** The preferences file the sources always kept their settings in. */
    fun settings(context: Context): KeyValueStore =
        KeystoreSecrets.prefs(context, "rustify_settings")

    fun environment(context: Context): AudioSourceEnvironment {
        val app = context.applicationContext
        return AudioSourceEnvironment(settings = settings(app), streamCache = AndroidStreamCache(app))
    }

    /** [AudioSourceRegistry.initialize] with the phone's providers. Idempotent, as that is. */
    fun initialize(context: Context) {
        val app = context.applicationContext
        AudioSourceRegistry.initialize(environment(app), YtDlpAudioSource(app))
    }

    /** [StreamRouting] as the sources see it. */
    private class AndroidStreamCache(private val context: Context) : StreamCacheAccess {
        override fun isEnabled(): Boolean = StreamRouting.isEnabled(context)
        override fun keyFor(trackId: String): String = StreamRouting.keyFor(context, trackId)
        override fun cacheRoot(): String = StreamRouting.cacheRoot(context)
        override fun bumpGeneration() = StreamRouting.bumpGeneration(context)
    }
}
