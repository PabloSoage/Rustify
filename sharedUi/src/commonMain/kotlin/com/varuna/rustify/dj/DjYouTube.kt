// sharedUi/src/commonMain/kotlin/com/varuna/rustify/dj/DjYouTube.kt
package com.varuna.rustify.dj

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.YtmPlaylist
import com.varuna.rustify.bridge.YtmSearchResults
import com.varuna.rustify.bridge.decodeWire
import kotlinx.coroutines.CancellationException

/**
 * The DJ's second place to look: YouTube Music, for what Spotify does not have and for whoever has no
 * Spotify account, who until 5.9 got an empty answer whatever they asked for.
 */
internal object DjYouTube {
    private const val PER_PLAYLIST = 40

    suspend fun songs(query: String, limit: Int): List<FullTrack> =
        search(query)?.tracks.orEmpty().take(limit).map { it.toFullTrack() }

    /** Songs for a mood, out of the first playlists made for it, as [DjMoodTracks] does on Spotify. */
    suspend fun mood(query: String): List<FullTrack> =
        search(query)?.playlists.orEmpty().take(2).flatMap { list ->
            asked { decodeWire<YtmPlaylist>(NativeEngine.getYtmPlaylist(list.playlistId)) }?.tracks.orEmpty().take(PER_PLAYLIST)
        }.distinctBy { it.videoId }.map { it.toFullTrack() }

    private suspend fun search(query: String): YtmSearchResults? = asked { decodeWire<YtmSearchResults>(NativeEngine.searchYtMusic(query)) }

    private suspend fun <T> asked(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
