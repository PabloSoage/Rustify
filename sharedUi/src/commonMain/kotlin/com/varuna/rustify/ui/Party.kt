// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/Party.kt
package com.varuna.rustify.ui

import com.varuna.rustify.bridge.YtmArtistRef
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlayerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** The party as `server/src/party.rs` tells it. */
@Serializable
data class PartyState(val open: Boolean = false, val address: String? = null, val code: List<String>? = null, val songs: List<Wish> = emptyList()) {
    @Serializable
    data class Song(val title: String = "", val artist: String = "", val cover: String = "", val seconds: Int = 0)

    @Serializable
    data class Wish(val id: String, val song: Song, val votes: Int = 0) {
        fun track() = YtmTrack(id, song.title, listOf(YtmArtistRef(name = song.artist)), durationSec = song.seconds, thumbnailUrl = song.cover).toFullTrack()
    }
}

/**
 * The guests vote and this plays: what most ask for goes into the queue when little of it is left, so that a vote still
 * counts until then. Goes on with its page closed.
 */
object Party {
    private const val EACH_MS = 4_000L
    private const val AHEAD = 2

    val state = MutableStateFlow(PartyState())
    val failed = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var going: Job? = null

    fun open(player: PlayerController, services: AppServices) {
        if (going?.isActive == true) return
        going = scope.launch {
            var opening: Boolean? = true
            var took = emptyList<String>()
            while (true) {
                val st = player.state.value
                // With what is already in the queue, or whoever asked for it would think it lost.
                val ahead = st.queue.drop(player.currentQueuePosition(st) + 1).take(AHEAD)
                val names = (listOfNotNull(st.currentTrack) + ahead).joinToString("  →  ") { "${it.artists.joinToString(", ") { a -> a.name }} – ${it.name}" }
                try {
                    val now = services.party(opening, took, names.ifEmpty { null }) ?: break
                    failed.value = false
                    opening = null
                    took = emptyList()
                    state.value = now
                    // Ended somewhere else.
                    if (!now.open) break
                    val playing = player.state.value
                    val left = playing.queue.size - 1 - player.currentQueuePosition(playing)
                    val wish = now.songs.firstOrNull()
                    if (wish != null && left < AHEAD) {
                        if (playing.queue.isEmpty()) player.loadAndPlay(wish.track()) else player.enqueue(wish.track())
                        took = listOf(wish.id)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Party", "the server did not answer", e)
                    failed.value = true
                }
                delay(if (took.isEmpty()) EACH_MS else 200)
            }
        }
    }

    fun end(services: AppServices) {
        going?.cancel()
        going = scope.launch {
            try {
                state.value = services.party(false, emptyList(), null) ?: PartyState()
                failed.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Party", "not ended", e)
                failed.value = true
            }
        }
    }
}
