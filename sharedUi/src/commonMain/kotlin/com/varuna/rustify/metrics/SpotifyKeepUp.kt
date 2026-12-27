package com.varuna.rustify.metrics

import com.varuna.rustify.ui.appString
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.keepup_playlist_about
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.bridge.RustifyJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/**
 * «Keep Spotify up to date» (docs `31` §13.3), off unless switched on.
 *
 * Spotify has no way to be told a song was played somewhere else, so what Rustify plays from YouTube,
 * Deezer or a file never reaches its history or its Wrapped. What it does read for recommendations is
 * what the account keeps: playlists, liked songs, followed artists. With this on, what is played a lot
 * here is written there as those, in one batch at most once a day:
 *  - a private playlist with the most played songs of the last four weeks, renewed each time;
 *  - optionally, a like for a song played to the end [LIKE_AFTER] times in 30 days;
 *  - optionally, following an artist played [FOLLOW_AFTER] times in 30 days.
 *
 * Plays that already happened in Spotify (the web player mode, imported history) are left out: they
 * count there already. A like or a follow the user made is never undone; the automatic ones are noted
 * so that [undoAutomatic] can take back exactly those.
 */
object SpotifyKeepUp {
    private const val TAG = "SpotifyKeepUp"

    const val K_ENABLED = "spotify_keepup"
    const val K_LIKE = "spotify_keepup_like"
    const val K_FOLLOW = "spotify_keepup_follow"
    private const val K_LAST_RUN = "spotify_keepup_last_run"
    private const val K_PLAYLIST = "spotify_keepup_playlist"
    private const val K_AUTO_LIKED = "spotify_keepup_auto_liked"
    private const val K_AUTO_FOLLOWED = "spotify_keepup_auto_followed"

    const val PLAYLIST_NAME = "Escuchado en Rustify"

    private const val DAY_MS = 24L * 3_600_000
    const val PLAYLIST_WINDOW_MS = 28 * DAY_MS
    const val THRESHOLD_WINDOW_MS = 30 * DAY_MS
    const val PLAYLIST_SIZE = 50
    const val LIKE_AFTER = 5
    const val FOLLOW_AFTER = 15

    data class Plan(val playlist: List<String>, val like: List<String>, val follow: List<String>)

    /** The source of a play heard through Spotify's own web player, which Spotify counts by itself. */
    const val HEARD_ON_SPOTIFY = "spotify-web"

    /** What to write, from the history alone. Track and artist ids are Spotify's. */
    fun plan(events: List<PlayEvent>, now: Long): Plan {
        val ours = events.filter {
            it.counted && it.origin == null && it.source != HEARD_ON_SPOTIFY &&
                TrackRef.parse(it.trackId) is TrackRef.Spotify
        }
        val month = ours.filter { it.startedAt >= now - THRESHOLD_WINDOW_MS }
        val playlist = ours.filter { it.startedAt >= now - PLAYLIST_WINDOW_MS }
            .groupingBy { it.trackId }.eachCount()
            .entries.sortedByDescending { it.value }
            .take(PLAYLIST_SIZE).map { spotifyId(it.key) }
        val like = month.filter { it.completed }
            .groupingBy { it.trackId }.eachCount()
            .filterValues { it >= LIKE_AFTER }.keys.map { spotifyId(it) }
        val follow = month.flatMap { e -> e.artistIds.filter { it.isNotBlank() } }
            .groupingBy { it }.eachCount()
            .filterValues { it >= FOLLOW_AFTER }.keys.toList()
        return Plan(playlist, like, follow)
    }

    private fun spotifyId(trackId: String): String = (TrackRef.parse(trackId) as TrackRef.Spotify).id

    fun due(prefs: KeyValueStore, now: Long = currentTimeMillis()): Boolean =
        prefs.getBoolean(K_ENABLED, false) && now - prefs.getLong(K_LAST_RUN, 0L) >= DAY_MS

    /** Runs the day's batch if it is switched on and a day has passed. Never throws. */
    suspend fun runIfDue(prefs: KeyValueStore, repo: SpotifyRepository, now: Long = currentTimeMillis()) {
        if (!due(prefs, now)) return
        runCatching { run(prefs, repo, now) }
            .onSuccess { prefs.putLong(K_LAST_RUN, now) }
            .onFailure { Log.w(TAG, "keeping Spotify up to date failed; tomorrow again", it) }
    }

    private suspend fun run(prefs: KeyValueStore, repo: SpotifyRepository, now: Long) {
        val events = RustifyJson.decodeFromString(ListSerializer(PlayEvent.serializer()), NativeEngine.allPlays())
        val plan = plan(events, now)

        if (plan.playlist.isNotEmpty()) {
            val id = playlistId(prefs, repo)
            val current = repo.getAllPlaylistTracks(id).mapNotNull { it.id }
            if (current != plan.playlist) {
                if (current.isNotEmpty()) check(repo.removeTracksFromPlaylist(id, current.distinct()).success)
                repo.addAllTracksToPlaylist(id, plan.playlist)
            }
        }

        if (prefs.getBoolean(K_LIKE, false) && plan.like.isNotEmpty()) {
            val liked = repo.getAllLikedTracks().mapNotNull { it.id }.toSet()
            val toLike = plan.like.filter { it !in liked }
            if (toLike.isNotEmpty()) {
                toLike.chunked(50).forEach { check(repo.saveTracks(it).success) }
                remember(prefs, K_AUTO_LIKED, toLike)
            }
        }

        if (prefs.getBoolean(K_FOLLOW, false) && plan.follow.isNotEmpty()) {
            repo.syncArtists()
            val toFollow = plan.follow.filter { !repo.isArtistFollowed(it) }
            if (toFollow.isNotEmpty()) {
                toFollow.chunked(50).forEach { check(repo.followArtists(it).success) }
                remember(prefs, K_AUTO_FOLLOWED, toFollow)
            }
        }
        Log.i(TAG, "playlist ${plan.playlist.size}, like ${plan.like.size}, follow ${plan.follow.size}")
    }

    /** The playlist made last time, or a new one if there was none or it is gone. */
    private suspend fun playlistId(prefs: KeyValueStore, repo: SpotifyRepository): String {
        prefs.getString(K_PLAYLIST)?.let { id ->
            if (runCatching { repo.getPlaylist(id) }.isSuccess) return id
        }
        val me = repo.getMe()
        val made = repo.createPlaylist(me.id, PLAYLIST_NAME, appString(Res.string.keepup_playlist_about), public = false)
        prefs.putString(K_PLAYLIST, made.id)
        return made.id
    }

    /** How many likes and follows were made automatically and are still noted. */
    fun automaticCounts(prefs: KeyValueStore): Pair<Int, Int> = noted(prefs, K_AUTO_LIKED).size to noted(prefs, K_AUTO_FOLLOWED).size

    /** Takes back every automatic like and follow; nothing the user did. */
    suspend fun undoAutomatic(prefs: KeyValueStore, repo: SpotifyRepository): Boolean = runCatching {
        noted(prefs, K_AUTO_LIKED).chunked(50).forEach { check(repo.unsaveTracks(it).success) }
        prefs.putString(K_AUTO_LIKED, null)
        noted(prefs, K_AUTO_FOLLOWED).chunked(50).forEach { check(repo.unfollowArtists(it).success) }
        prefs.putString(K_AUTO_FOLLOWED, null)
    }.onFailure { Log.w(TAG, "undoing the automatic likes and follows failed", it) }.isSuccess

    private val ids = ListSerializer(String.serializer())

    private fun noted(prefs: KeyValueStore, key: String): List<String> =
        prefs.getString(key)?.let { runCatching { RustifyJson.decodeFromString(ids, it) }.getOrNull() }.orEmpty()

    private fun remember(prefs: KeyValueStore, key: String, more: List<String>) =
        prefs.putString(key, RustifyJson.encodeToString(ids, (noted(prefs, key) + more).distinct()))
}
