package com.varuna.rustify.ui

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.engine.PrivateSession
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.PlayerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlin.math.abs

/** What plays, on the person's Discord profile (the core's `discord.rs`). Off until it is turned on in Settings. */
object DiscordStatus {
    /**
     * The Discord application Rustify is there, from discord.com/developers/applications. Its name is
     * what the profile says; it is not a secret. Empty, the setting is not offered.
     */
    const val APP = "1586402538817851546"

    private const val KEY = "discord_status"
    /** A jump in the song: less than this is only the clock being read late. */
    private const val JUMP_MS = 3_000L

    val on = MutableStateFlow(false)

    fun offered(platform: AppPlatform) = APP.isNotEmpty() && platform.kind == AppPlatform.Kind.DESKTOP

    fun choose(prefs: KeyValueStore, chosen: Boolean) {
        prefs.putBoolean(KEY, chosen)
        on.value = chosen
    }

    /** Tells Discord each song as it starts, and takes it back when paused, for as long as the caller lives. */
    suspend fun follow(player: PlayerController, platform: AppPlatform) {
        if (!offered(platform)) return
        on.value = platform.prefs().getBoolean(KEY, false)
        var told: String? = null
        var start = 0L
        combine(on, player.state, PrivateSession.on) { wanted, now, unseen -> now.takeIf { wanted && !unseen && it.isPlaying && it.currentTrack != null } }.collect { now ->
            val track = now?.currentTrack
            val began = if (now == null) 0 else currentTimeMillis() - now.positionMs
            val which = track?.let { "${it.id} ${it.name}" }
            if (which == told && abs(began - start) < JUMP_MS) return@collect
            try {
                CoreRequests.discord(
                    APP, track?.name.orEmpty(), track?.artists.orEmpty().joinToString(", ") { it.name },
                    track?.album?.name.orEmpty(), track?.effectiveCoverUrl().orEmpty(), began,
                    now?.durationMs?.takeIf { it > 0 } ?: track?.durationMs?.toLong() ?: 0,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("DiscordStatus", "not told", e)
            }
            told = which
            start = began
        }
    }
}
