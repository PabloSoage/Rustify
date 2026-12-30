package com.varuna.rustify.metrics

import com.varuna.rustify.bridge.LocalAlbums
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtmArtist
import com.varuna.rustify.bridge.decodeWire
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The pictures of a [Recap]'s rows. The history keeps the cover of each play and never the artist's
 * photo, and an imported play has neither cover nor, in the older export, an id. What is missing is
 * asked for here, each row on its own: one that cannot be found keeps what it had.
 */
object RecapArt {
    private const val TAG = "RecapArt"
    private const val ROW_MS = 6_000L

    /** The songs alone, first: which one opens the recap depends on the ids found here. */
    suspend fun songs(r: Recap, repo: SpotifyRepository): Recap = coroutineScope {
        val tracks = r.topTracks.map { async { row(it) { track(it, repo) } } }
        r.withRows(r.topArtists, tracks.awaitAll(), r.topAlbums)
    }

    /** Artists and albums, and the song of each, after [songs]. */
    suspend fun complete(r: Recap, repo: SpotifyRepository): Recap = coroutineScope {
        val artists = r.topArtists.map { async { row(it) { artist(it, r, repo) } } }
        val albums = r.topAlbums.map { async { row(it) { album(it, repo) } } }
        // Mostly the same few songs: each is looked for once.
        val known = r.topTracks.associateBy { it.name to it.subtitle }
        val theirs = (r.artistSongs + r.albumSongs).distinctBy { it.key }
            .map { song -> async { song.key to (known[song.name to song.subtitle] ?: row(song) { track(song, repo) }) } }
            .awaitAll().toMap()
        r.withRows(artists.awaitAll(), r.topTracks, albums.awaitAll()).copy(
            artistSongs = r.artistSongs.map { theirs[it.key] ?: it },
            albumSongs = r.albumSongs.map { theirs[it.key] ?: it },
        )
    }

    private suspend fun row(row: TopRow, find: suspend () -> TopRow?): TopRow =
        withTimeoutOrNull(ROW_MS) { attempt { find() } } ?: row

    private suspend fun <T> attempt(ask: suspend () -> T): T? = try {
        ask()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "a picture is missing", e)
        null
    }

    private suspend fun track(row: TopRow, repo: SpotifyRepository): TopRow? {
        // What was heard from a file sounds from it.
        if (!RecapMusic.hasId(row)) LocalAlbums.again(repo.localTracks.toList(), row.key, row.name, row.subtitle)?.let { file ->
            return row.copy(key = file.id ?: row.key, imageUrl = row.imageUrl.ifBlank { file.album?.images?.firstOrNull()?.url.orEmpty() })
        }
        if (RecapMusic.trackOf(row) == null) {
            // By name only: the song it was is also what lets its card sound.
            val found = repo.searchTracks("${row.name} ${row.subtitle}", limit = 10).items
                .filter { t -> t.id != null && t.artists.any { row.subtitle.contains(it.name, ignoreCase = true) } }
                .let { theirs ->
                    // "Get Lucky" is "Get Lucky (feat. Pharrell Williams…)" today.
                    theirs.firstOrNull { it.name.equals(row.name, ignoreCase = true) }
                        ?: theirs.firstOrNull { it.name.startsWith("${row.name} ", ignoreCase = true) }
                } ?: return null
            return row.copy(key = found.id!!, imageUrl = found.album?.images?.firstOrNull()?.url.orEmpty())
        }
        if (row.imageUrl.isNotBlank()) return row
        val id = (TrackRef.parse(row.key) as? TrackRef.Spotify)?.id ?: return row
        return row.copy(imageUrl = repo.getTrack(id).album?.images?.firstOrNull()?.url.orEmpty())
    }

    private suspend fun artist(row: TopRow, r: Recap, repo: SpotifyRepository): TopRow {
        val theirs = (r.topTracks + r.artistSongs).filter { it.subtitle.contains(row.name, ignoreCase = true) }
        // The id is YouTube Music's when their songs are; nothing in the id itself says so.
        val onYtm = theirs.isNotEmpty() && theirs.all { TrackRef.isYtm(it.key) }
        val known = RecapMusic.hasId(row)
        val photo = when {
            known && onYtm -> attempt { decodeWire<YtmArtist>(NativeEngine.getYtmArtist(row.key)).thumbnailUrl }
            known -> attempt { repo.getArtist(row.key).images.firstOrNull()?.url }
            else -> null
        }?.takeIf { it.isNotBlank() }
            // The exact name or nobody: a stranger's face is worse than a record's cover.
            ?: attempt {
                repo.searchArtists(row.name, limit = 5).items
                    .firstOrNull { it.name.equals(row.name, ignoreCase = true) }?.images?.firstOrNull()?.url
            }
        return row.copy(imageUrl = photo ?: theirs.firstOrNull { it.imageUrl.isNotBlank() }?.imageUrl.orEmpty())
    }

    private suspend fun album(row: TopRow, repo: SpotifyRepository): TopRow {
        if (row.imageUrl.isNotBlank()) return row
        val found = repo.searchAlbums("${row.name} ${row.subtitle}", limit = 5).items
            .firstOrNull { it.name.equals(row.name, ignoreCase = true) }
        return row.copy(imageUrl = found?.images?.firstOrNull()?.url.orEmpty())
    }
}
