package com.varuna.rustify.ui

import coil3.PlatformContext
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlayerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The lights of the keyboard and the desk, with the music: this tells the core (`lights.rs`) what is
 * on and what was chosen, and the core does the rest. Not tied to a screen, so the lights go on with
 * the window closed.
 */
object Lights {
    data class Choice(val beat: Boolean = false, val cover: Boolean = false, val address: String = "") {
        val any get() = beat || cover
    }

    private const val BEAT = "lights_beat"
    private const val COVER = "lights_cover"
    private const val ADDRESS = "lights_address"

    val choice = MutableStateFlow(Choice())
    private var following: Job? = null

    fun choose(prefs: KeyValueStore, chosen: Choice) {
        prefs.putBoolean(BEAT, chosen.beat)
        prefs.putBoolean(COVER, chosen.cover)
        prefs.putString(ADDRESS, chosen.address)
        choice.value = chosen
    }

    fun follow(player: PlayerController, prefs: KeyValueStore, services: AppServices, context: PlatformContext) {
        if (following != null) return
        choice.value = Choice(prefs.getBoolean(BEAT, false), prefs.getBoolean(COVER, false), prefs.getString(ADDRESS).orEmpty())
        val playing = player.state.map { it.currentTrack?.effectiveCoverUrl() to it.isPlaying }.distinctUntilChanged()
        following = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            var were = false
            var last: Pair<String?, Int>? = null
            combine(choice, playing) { chosen, now -> chosen to now }.collect { (chosen, now) ->
                if (!chosen.any && !were) return@collect
                val (cover, isPlaying) = now
                try {
                    if (chosen.cover && last?.first != cover) last = cover to (cover?.let { colourOf(it, context) } ?: WHITE)
                    CoreRequests.lights(chosen.beat, chosen.cover, last?.second ?: WHITE, isPlaying, chosen.address)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Lights", "not lit", e)
                }
                services.lights(chosen, isPlaying)
                were = chosen.any
            }
        }
    }

    /** Gives every device its own lights back: the app is closing. */
    suspend fun stop() {
        following?.cancel()
        if (choice.value.any) runCatching { CoreRequests.lights(beat = false, cover = false, colour = 0, playing = false, address = "") }
    }

    private const val WHITE = 0xFFFFFF
}
