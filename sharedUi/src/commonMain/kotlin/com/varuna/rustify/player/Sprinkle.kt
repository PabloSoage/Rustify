package com.varuna.rustify.player

import com.varuna.rustify.bridge.ListEdits
import com.varuna.rustify.bridge.ListWays
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CancellationException

/** Shuffling a playlist with songs that are not in it but would go well with it. */
object Sprinkle {
    private const val EVERY = 4
    private const val MOST = 30

    /** Puts them among what [player] has to come of [playlist], whose songs are [own]. Nothing when another list plays by then. */
    suspend fun into(player: PlayerController, repo: SpotifyRepository, platform: AppPlatform, playlist: String, name: String, own: List<FullTrack>) {
        val skip = (own.mapNotNull { it.id } + ListWays.of(playlist).refused).distinct()
        val more = try {
            repo.extendPlaylist(playlist, skip, (own.size / EVERY).coerceIn(1, MOST))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Log.w("Sprinkle", "nothing to add", e).let { }
        }
        if (more.isEmpty() || ListWays.playing(player) != playlist) return
        val now = player.state.value
        val upcoming = now.queue.drop(player.currentQueuePosition(now) + 1)
        val known = now.queue.mapTo(HashSet()) { it.id }
        val fresh = more.filter { it.id !in known }
        WhySong.note(platform, fresh) { WhySong.Reason(WhySong.Kind.LIST, name) }
        player.replaceAutoQueueAfterCurrent(ListEdits.sprinkled(upcoming, fresh, EVERY))
    }
}
