// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/HomeFeedMixer.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.platform.KeyValueStore

/** Which recommendations are shown on Home. Persisted across restarts. */
enum class HomeFeedMode(val prefValue: String) {
    ALL("all"),
    SPOTIFY("spotify"),
    YOUTUBE_MUSIC("youtube_music"),
    MIX("mix");

    companion object {
        const val PREF_KEY = "home_feed_mode"

        fun load(prefs: KeyValueStore): HomeFeedMode =
            entries.firstOrNull { it.prefValue == prefs.getString(PREF_KEY) } ?: ALL

        fun save(prefs: KeyValueStore, mode: HomeFeedMode) {
            prefs.putString(PREF_KEY, mode.prefValue)
        }
    }
}

enum class FeedProvider {
    SPOTIFY,
    YOUTUBE_MUSIC,
}

/** A track in Mix mode, preserving its originating provider and native playback payload. */
data class MixedTrackItem(
    val provider: FeedProvider,
    val track: FullTrack,
)

/** A playlist or album in Mix mode, preserving exact navigation target per provider. */
sealed class MixedCollectionItem {
    abstract val key: String
    abstract val provider: FeedProvider
    abstract val title: String
    abstract val subtitle: String
    abstract val imageUrl: String

    data class SpotifyItem(
        val item: BrowseSectionItem,
        override val key: String,
        override val title: String,
        override val subtitle: String,
        override val imageUrl: String,
    ) : MixedCollectionItem() {
        override val provider: FeedProvider = FeedProvider.SPOTIFY
    }

    data class YtmAlbumItem(
        val album: YtmAlbumSlim,
    ) : MixedCollectionItem() {
        override val key: String = "ytm:album:${album.browseId}"
        override val provider: FeedProvider = FeedProvider.YOUTUBE_MUSIC
        override val title: String = album.title
        override val subtitle: String = album.year?.toString().orEmpty()
        override val imageUrl: String = album.thumbnailUrl
    }

    data class YtmPlaylistItem(
        val playlist: YtmPlaylist,
    ) : MixedCollectionItem() {
        override val key: String = "ytm:playlist:${playlist.playlistId}"
        override val provider: FeedProvider = FeedProvider.YOUTUBE_MUSIC
        override val title: String = playlist.title
        override val subtitle: String = playlist.author.orEmpty()
        override val imageUrl: String = playlist.thumbnailUrl
    }
}

data class MixedHomeFeed(
    val tracks: List<MixedTrackItem> = emptyList(),
    val collections: List<MixedCollectionItem> = emptyList(),
) {
    val isEmpty: Boolean get() = tracks.isEmpty() && collections.isEmpty()
}

/**
 * Combines Spotify and YouTube Music recommendations for Mix mode while strictly preserving each
 * item's source provider, preventing false merges on unrelated same-named songs, and degrading
 * gracefully when either provider is unavailable or empty.
 */
object HomeFeedMixer {
    private const val DURATION_TOLERANCE_MS = 5_000

    fun buildMix(
        spotifySections: List<BrowseSection>,
        spotifyTracks: List<FullTrack>,
        ytmHome: YtmHome?,
        maxTracks: Int = 30,
        maxCollections: Int = 24,
    ): MixedHomeFeed {
        val spTrackItems = spotifyTracks
            .filter { !it.id.isNullOrBlank() && it.name.isNotBlank() }
            .map { MixedTrackItem(FeedProvider.SPOTIFY, it) }

        val ytmTrackItems = ytmHome?.shelves.orEmpty()
            .filter { it.kind in setOf("quick_picks", "tracks", "ranked") }
            .flatMap { it.tracks }
            .filter { it.videoId.isNotBlank() && it.title.isNotBlank() }
            .map { MixedTrackItem(FeedProvider.YOUTUBE_MUSIC, it.toFullTrack()) }

        val tracks = interleaveAndDedupeTracks(spTrackItems, ytmTrackItems, maxTracks)

        val spCollections = spotifySections
            .flatMap { it.items }
            .map { item ->
                when (item) {
                    is BrowseSectionItem.PlaylistItem -> MixedCollectionItem.SpotifyItem(
                        item = item,
                        key = "sp:playlist:${item.playlist.id}",
                        title = item.playlist.name,
                        subtitle = item.playlist.description.orEmpty(),
                        imageUrl = item.playlist.images.firstOrNull()?.url.orEmpty(),
                    )
                    is BrowseSectionItem.AlbumItem -> MixedCollectionItem.SpotifyItem(
                        item = item,
                        key = "sp:album:${item.album.id}",
                        title = item.album.name,
                        subtitle = item.album.artists.joinToString(", ") { it.name },
                        imageUrl = item.album.images.firstOrNull()?.url.orEmpty(),
                    )
                }
            }
            .distinctBy { it.key }

        val ytmCollections = ytmHome?.shelves.orEmpty()
            .flatMap { shelf ->
                shelf.playlists.map { MixedCollectionItem.YtmPlaylistItem(it) } +
                    shelf.albums.map { MixedCollectionItem.YtmAlbumItem(it) }
            }
            .distinctBy { it.key }

        val collections = interleave(spCollections, ytmCollections, maxCollections)
        return MixedHomeFeed(tracks = tracks, collections = collections)
    }

    /**
     * Interleaves tracks from both providers and removes duplicates without falsely collapsing
     * unrelated songs that merely share a title:
     * 1. Exact track ID match (e.g. same `spotify:<id>` or `ytm:<videoId>`).
     * 2. Exact ISRC match (when non-blank).
     * 3. Normalised `(title, primaryArtist)` match ONLY when BOTH title and primary artist are
     *    present AND durations (when both are known > 0) agree within [DURATION_TOLERANCE_MS].
     */
    internal fun interleaveAndDedupeTracks(
        spotify: List<MixedTrackItem>,
        ytm: List<MixedTrackItem>,
        limit: Int,
    ): List<MixedTrackItem> {
        val candidates = interleave(spotify, ytm, limit = Int.MAX_VALUE)
        val seenIds = HashSet<String>()
        val seenIsrcs = HashSet<String>()
        val seenByTitleArtist = HashMap<Pair<String, String>, MutableList<Int>>()
        val result = ArrayList<MixedTrackItem>(minOf(candidates.size, limit))

        for (candidate in candidates) {
            if (result.size >= limit) break
            val track = candidate.track
            val id = track.id?.trim().orEmpty()
            if (id.isNotEmpty() && !seenIds.add(id)) continue

            val isrc = track.isrc.trim().uppercase()
            if (isrc.isNotEmpty() && !seenIsrcs.add(isrc)) continue

            val normTitle = normaliseText(track.name)
            val normArtist = normaliseText(track.artists.firstOrNull()?.name.orEmpty())
            if (normTitle.isNotEmpty() && normArtist.isNotEmpty()) {
                val key = normTitle to normArtist
                val knownDurations = seenByTitleArtist[key]
                val isSameSong = knownDurations != null && knownDurations.any { prevDuration ->
                    prevDuration <= 0 || track.durationMs <= 0 ||
                        kotlin.math.abs(prevDuration - track.durationMs) <= DURATION_TOLERANCE_MS
                }
                if (isSameSong) continue
                seenByTitleArtist.getOrPut(key) { ArrayList() }.add(track.durationMs)
            }

            result.add(candidate)
        }
        return result
    }

    internal fun <T> interleave(first: List<T>, second: List<T>, limit: Int): List<T> {
        if (first.isEmpty()) return second.take(limit)
        if (second.isEmpty()) return first.take(limit)
        val out = ArrayList<T>(minOf(first.size + second.size, limit))
        val maxLen = maxOf(first.size, second.size)
        for (i in 0 until maxLen) {
            if (i < first.size) {
                out.add(first[i])
                if (out.size >= limit) break
            }
            if (i < second.size) {
                out.add(second[i])
                if (out.size >= limit) break
            }
        }
        return out
    }

    private fun normaliseText(raw: String): String =
        raw.trim()
            .lowercase()
            .replace(Regex("\\s*\\((?:feat\\.|ft\\.|remaster|official|audio|video).*?\\)"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
}
