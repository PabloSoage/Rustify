package com.varuna.rustify.bridge

import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * One answer to "is this song saved, and how do I flip it" for every kind of track Rustify plays.
 *
 * Saving a song was only reachable from the screens that list it, because each of those knows which
 * of the three stores the song belongs to and calls it directly: Spotify likes for a plain id, the
 * local favorites file for `local:`, the YouTube Music library for `ytm:`. Anywhere that holds a
 * track without knowing where it came from — the notification, the miniplayer — could not offer it at
 * all without repeating that fork.
 *
 * So the fork lives here once. Everything else asks for a track and gets a boolean.
 *
 * [SpotifyRepository] is read through its singleton rather than constructed: its `init` assigns
 * `instance`, so building one from a service would quietly steal the identity of the one the UI is
 * using, and take the loaded likes with it. When there is no instance yet nothing is saved and
 * nothing can be — reported as "not saved", which is the honest answer for a library that has not
 * been loaded.
 */
object TrackFavorites {

    /** Process-wide, like the state it reads: rebuilding one per recomposition would reload it. */
    @Volatile private var ytmRepo: YtMusicRepository? = null
    private val lock = Lock()

    private fun ytm(filesDir: AppFile): YtMusicRepository =
        ytmRepo ?: lock.locked {
            ytmRepo ?: YtMusicRepository(filesDir).also { ytmRepo = it }
        }

    /**
     * Whether [track] is in the user's library.
     *
     * Reads Compose snapshot state (`likedTrackIds`, the local favorites map, the YTM favorites
     * list), so a composable calling this recomposes when the answer changes, and a
     * `snapshotFlow { }` outside composition emits — which is how the notification keeps its icon
     * honest while the song is hearted from somewhere else.
     */
    fun isSaved(filesDir: AppFile, track: FullTrack?): Boolean =
        when (val ref = TrackRef.parse(track?.id)) {
            is TrackRef.Ytm -> ytm(filesDir).isFavorite(ref.videoId)
            is TrackRef.Local -> SpotifyRepository.instance?.isLocalFavorite(ref.raw) == true
            is TrackRef.Spotify -> SpotifyRepository.instance?.isTrackLiked(ref.id) == true
            // A local file inside a Spotify playlist has no Spotify id, so there is nothing to like
            // and no store that would hold it. This used to fall into the `else` branch and ask
            // Spotify about an id that does not exist.
            is TrackRef.SpotifyLocal -> false
            // A station's heart follows it; an episode has none, its show is what is followed.
            is TrackRef.Radio -> Feeds.follows(ref.raw)
            is TrackRef.Episode -> false
            null -> false
        }

    /** Whether there is somewhere to keep [track]: a heart that can do nothing is not drawn. */
    fun canSave(track: FullTrack): Boolean = when (TrackRef.parse(track.id)) {
        is TrackRef.Ytm, is TrackRef.Local, is TrackRef.Spotify, is TrackRef.Radio -> true
        is TrackRef.SpotifyLocal, is TrackRef.Episode, null -> false
    }

    /**
     * Flips it, and returns the state it ended up in — read back from the store rather than assumed,
     * so a Spotify call that failed reports the truth instead of an optimistic toggle that the next
     * refresh would undo.
     *
     * The two local stores are written on the main thread: they are Compose state that the UI is
     * observing, and that is the thread the screens already write them from. Only the Spotify path
     * touches the network, and it does its own dispatching.
     */
    suspend fun toggle(filesDir: AppFile, track: FullTrack?): Boolean {
        if (track == null) return false
        return when (val ref = TrackRef.parse(track.id)) {
            is TrackRef.Ytm -> {
                val repo = ytm(filesDir)
                withContext(Dispatchers.Main) {
                    repo.toggleFavorite(
                        YtmTrack(
                            videoId = ref.videoId,
                            title = track.name,
                            artists = track.artists.map { YtmArtistRef(it.id, it.name) },
                            albumId = null,
                            durationSec = track.durationMs / 1000,
                            thumbnailUrl = track.album?.images?.firstOrNull()?.url ?: ""
                        )
                    )
                    repo.isFavorite(ref.videoId)
                }
            }
            is TrackRef.Local -> {
                val repo = SpotifyRepository.instance ?: return false
                withContext(Dispatchers.Main) {
                    repo.toggleLocalFavorite(ref.raw)
                    repo.isLocalFavorite(ref.raw)
                }
            }
            is TrackRef.Spotify -> {
                val repo = SpotifyRepository.instance ?: return false
                repo.toggleLikeTrack(track)
                repo.isTrackLiked(ref.id)
            }
            // Nothing to save, and nowhere to save it — see [isSaved].
            is TrackRef.SpotifyLocal -> false
            is TrackRef.Radio -> Feeds.toggle(FeedItem(ref.raw, track.name, track.album?.name.orEmpty(), track.album?.images?.firstOrNull()?.url.orEmpty()))
            is TrackRef.Episode -> false
            null -> false
        }
    }
}
