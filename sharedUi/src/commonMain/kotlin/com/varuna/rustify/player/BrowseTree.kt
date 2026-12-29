// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/BrowseTree.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LocalAlbums
import com.varuna.rustify.bridge.PlaylistRef
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.appString
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.util.LocalSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The library as a tree of plain nodes, for whatever has only lists to show it in: Android Auto, CarPlay and the watch.
 *
 * Liked, playlists, albums, artists, what is on the device and YouTube Music, plus what is playing, whose items jump to
 * that point. What is in the lists of Spotify is asked of the network; the rest is already here.
 */
object BrowseTree {
    data class Node(
        val id: String,
        val title: String,
        val subtitle: String,
        val browsable: Boolean,
        val track: FullTrack?,
        val imageUrl: String? = null
    )

    /** What is under [parentId]; "root" is the first page. Empty when there is nothing, or it could not be had. */
    suspend fun children(platform: AppPlatform, player: PlayerController?, parentId: String, ytmRepo: YtMusicRepository): List<Node> {
        val repo = SpotifyRepository.instance ?: return emptyList()
        val nodes = try {
            nodes(platform, player, parentId, repo, ytmRepo)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        remember(nodes)
        return nodes
    }

    private suspend fun nodes(platform: AppPlatform, player: PlayerController?, parentId: String, repo: SpotifyRepository, ytmRepo: YtMusicRepository): List<Node> {
        val playing = player?.state?.value?.queue.orEmpty()
        return when {
            parentId == "root" -> rootSections(playing.isNotEmpty())

            // ── Now playing / queue (jump to a point) ──
            parentId == "sec_queue" -> playing.filter { it.id != null }.map { trackNode(it, id = "queue:${it.id}") }
            // From the local history: with no account and no network, for whatever is downloaded or local.
            parentId == "sec_recent" -> {
                val now = currentTimeMillis()
                ListeningTracker.stats(platform, now - 30L * 86_400_000L, now).recent.distinctBy { it.trackId }.take(50).map { trackNode(it.toFullTrack()) }
            }

            // ── Spotify ──
            parentId == "cat_liked" -> repo.likedTracks.map { trackNode(it) }
            parentId == "cat_playlists" -> repo.savedPlaylists.map {
                Node("spl:${it.id}", it.name, "", true, null, it.images.firstOrNull()?.url)
            }
            parentId == "cat_albums" -> repo.savedAlbums.map {
                Node("salb:${it.id}", it.name, it.artists.joinToString(", ") { a -> a.name }, true, null, it.images.firstOrNull()?.url)
            }
            parentId == "cat_artists" -> repo.followedArtists.map {
                Node("sart:${it.id}", it.name, "", true, null, it.images.firstOrNull()?.url)
            }

            parentId.startsWith("spl:") -> repo.getPlaylistTracks(parentId.removePrefix("spl:"), limit = 100).items.map { trackNode(it) }
            parentId.startsWith("salb:") -> repo.getAlbumTracks(parentId.removePrefix("salb:"), limit = 100).items.map { trackNode(it) }
            parentId.startsWith("sart:") -> repo.getArtistTopTracks(parentId.removePrefix("sart:"), limit = 50).items.map { trackNode(it) }

            // ── Local ──
            parentId == "cat_local" -> localSections()
            parentId == "local_favs" -> repo.localTracks.filter { t -> t.id.let { id -> id != null && repo.isLocalFavorite(id) } }.map { trackNode(it) }
            parentId == "local_tracks" -> repo.localTracks.map { trackNode(it) }
            parentId == "local_playlists" -> repo.localPlaylists.map {
                Node("localfolder:${it.id}", it.name, "", true, null, repo.localPlaylistTracks(it.id).firstOrNull()?.album?.images?.firstOrNull()?.url)
            }
            parentId.startsWith("localfolder:") ->
                repo.localPlaylistTracks(parentId.removePrefix("localfolder:")).map { trackNode(it) }
            parentId == "local_albums" -> LocalAlbums.all(repo.localTracks.toList()).mapNotNull { songs ->
                val album = songs.first().album ?: return@mapNotNull null
                Node("localalbum:${album.id}", album.name, LocalAlbums.artistOf(songs).orEmpty(), true, null, album.images.firstOrNull()?.url)
            }
            parentId.startsWith("localalbum:") ->
                LocalAlbums.songs(repo.localTracks.toList(), parentId.removePrefix("localalbum:")).map { trackNode(it) }
            parentId == "local_artists" -> repo.localTracks.flatMap { t -> t.artists.map { it.name } }.distinct().sorted().map { name ->
                Node("localartist:$name", name, "", true, null, null)
            }
            parentId.startsWith("localartist:") -> {
                val name = parentId.removePrefix("localartist:")
                repo.localTracks.filter { t -> t.artists.any { it.name == name } }.map { trackNode(it) }
            }

            // ── YouTube Music ──
            parentId == "cat_ytm" -> ytmSections()
            parentId == "ytm_favs" -> ytmRepo.allFavorites.map { trackNode(it.toFullTrack(), imageUrl = it.thumbnailUrl) }
            parentId == "ytm_playlists" -> ytmRepo.playlists.map {
                Node("ytmpl:${it.localId}", it.name, "", true, null, it.items.firstOrNull()?.thumbnailUrl)
            }
            PlaylistRef.isYtmLocal(parentId) -> {
                val lid = PlaylistRef.deviceLocalIdOf(parentId)
                ytmRepo.playlists.firstOrNull { it.localId == lid }?.items?.map { trackNode(it.toFullTrack(), imageUrl = it.thumbnailUrl) } ?: emptyList()
            }

            else -> emptyList()
        }
    }

    /**
     * Search from the head unit (4.4): Spotify's catalogue — which works without an account — plus
     * the local library, matched by the core's accent-folding search.
     */
    suspend fun search(query: String): List<Node> {
        val repo = SpotifyRepository.instance ?: return emptyList()
        val local = runCatching {
            LocalSearch.index("aa-local", repo.localTracks.toList(), { it.id.orEmpty() }) {
                listOf(it.name, it.artists.joinToString(" ") { a -> a.name }, it.album?.name.orEmpty())
            }
            LocalSearch.filter("aa-local", repo.localTracks.toList(), query) { it.id.orEmpty() }
        }.getOrDefault(emptyList()).take(10)
        val remote = runCatching { repo.searchTracks(query, limit = 20).items }.getOrDefault(emptyList())
        val nodes = (local + remote).map { trackNode(it) }
        remember(nodes)
        return nodes
    }

    /**
     * Every list the head unit was shown, by track id: the list and the track's place in it.
     *
     * A tap arrives as a bare media id. Resolving it used to look only at liked, local and YouTube
     * Music favourites, so a song inside a Spotify playlist or album that was not also liked did not
     * play at all. And playing it alone is not what anyone expects from tapping a song in an album:
     * the album is the queue. Bounded, newest lists win.
     */
    private val shown = MutableStateFlow<Map<String, Pair<List<FullTrack>, Int>>>(emptyMap())

    private fun remember(nodes: List<Node>) {
        val tracks = nodes.mapNotNull { it.track }
        if (tracks.isEmpty()) return
        var place = 0
        val these = nodes.filter { it.track != null }.associate { it.id to (tracks to place++) }
        shown.update { (if (it.size > 2_000) emptyMap() else it) + these }
    }

    /** The list a tapped track was shown in, and its index there; null for anything never shown. */
    fun contextOf(mediaId: String): Pair<List<FullTrack>, Int>? = shown.value[mediaId]

    fun resolveTrack(mediaId: String, ytmRepo: YtMusicRepository): FullTrack? {
        val repo = SpotifyRepository.instance ?: return null
        shown.value[mediaId]?.let { (list, i) -> list.getOrNull(i)?.let { return it } }
        return when {
            mediaId.startsWith("queue:") -> {
                val id = mediaId.removePrefix("queue:")
                repo.likedTracks.firstOrNull { it.id == id }
                    ?: repo.localTracks.firstOrNull { it.id == id }
                    ?: ytmRepo.allFavorites.firstOrNull { "ytm:${it.videoId}" == id }?.toFullTrack()
            }
            TrackRef.isYtm(mediaId) -> ytmRepo.allFavorites.firstOrNull { "ytm:${it.videoId}" == mediaId }?.toFullTrack()
            TrackRef.isLocal(mediaId) -> repo.localTracks.firstOrNull { it.id == mediaId }
            else -> repo.likedTracks.firstOrNull { it.id == mediaId }
        }
    }

    // ── Section structure ──────────────────────────────────────────────────────────────────
    private suspend fun rootSections(hasQueue: Boolean): List<Node> {
        val out = ArrayList<Node>()
        if (hasQueue) out += Node("sec_queue", appString(Res.string.auto_section_queue), "", true, null)
        out += Node("sec_recent", appString(Res.string.auto_section_recent), "", true, null)
        out += Node("cat_liked", appString(Res.string.library_tab_liked_tracks), "", true, null)
        out += Node("cat_playlists", appString(Res.string.library_tab_playlists), "", true, null)
        out += Node("cat_albums", appString(Res.string.library_tab_albums), "", true, null)
        out += Node("cat_artists", appString(Res.string.library_tab_artists), "", true, null)
        out += Node("cat_local", appString(Res.string.auto_section_local), "", true, null)
        out += Node("cat_ytm", appString(Res.string.ytm_title), "", true, null)
        return out
    }

    private suspend fun localSections(): List<Node> = listOf(
        Node("local_favs", appString(Res.string.auto_local_favorites), "", true, null),
        Node("local_playlists", appString(Res.string.local_group_playlists), "", true, null),
        Node("local_tracks", appString(Res.string.auto_local_tracks), "", true, null),
        Node("local_albums", appString(Res.string.library_tab_albums), "", true, null),
        Node("local_artists", appString(Res.string.library_tab_artists), "", true, null),
    )

    private suspend fun ytmSections(): List<Node> = listOf(
        Node("ytm_favs", appString(Res.string.auto_local_favorites), "", true, null),
        Node("ytm_playlists", appString(Res.string.local_group_playlists), "", true, null),
    )

    private fun trackNode(t: FullTrack, id: String = t.id ?: "", imageUrl: String? = t.album?.images?.firstOrNull()?.url) =
        Node(id, t.name, t.artists.joinToString(", ") { it.name }, false, t, imageUrl)
}
