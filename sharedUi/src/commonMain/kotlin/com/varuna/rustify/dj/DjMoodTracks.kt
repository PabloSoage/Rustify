// sharedUi/src/commonMain/kotlin/com/varuna/rustify/dj/DjMoodTracks.kt
package com.varuna.rustify.dj

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimplePlaylist
import com.varuna.rustify.bridge.SpotifyRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Songs for a mood or a genre ("chill", "sunset drive", "bossa nova"): out of the playlists made for it.
 *
 * Searched as *tracks*, a genre finds the songs that carry the words in their title, which have
 * nothing else in common: that was "Sunset drive" mixing unrelated music, and it was fixed for the
 * offline DJ's moods in 4.4 but not for the model's queries nor the autonomous DJ.
 */
object DjMoodTracks {
    private const val PLAYLISTS = 3
    private const val PER_PLAYLIST = 40

    suspend fun of(repo: SpotifyRepository, query: String): List<FullTrack> {
        val chosen = choose(query, repo.searchPlaylists(query, limit = 20).items)
        val lists = coroutineScope {
            chosen.map { pl ->
                async { runCatching { repo.getPlaylistTracks(pl.id, limit = PER_PLAYLIST).items }.getOrDefault(emptyList()) }
            }.awaitAll()
        }
        // A song in two of the lists says more about the mood than one in a single list.
        val seen = lists.flatten().filter { it.id != null }.groupBy { it.id }
        return seen.values.sortedByDescending { it.size }.map { it.first() }
    }

    /**
     * Spotify's own playlists first, then those whose name says every word of [query]; whatever else
     * the search brought only when neither is there.
     */
    internal fun choose(query: String, found: List<SimplePlaylist>): List<SimplePlaylist> {
        val words = query.lowercase().split(' ', ',', '/').filter { it.length > 2 }
        fun named(p: SimplePlaylist) = words.isNotEmpty() && words.all { it in p.name.lowercase() }
        val editorial = found.filter { it.owner?.id == "spotify" }
        return (editorial.filter(::named) + editorial + found.filter(::named)).distinctBy { it.id }
            .ifEmpty { found }
            .take(PLAYLISTS)
    }
}
