// sharedUi/src/commonMain/kotlin/com/varuna/rustify/dj/Discover.kt
package com.varuna.rustify.dj

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongPartKind
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppPlatform

/** Songs by people one does not listen to yet, near the ones one does, to be tried half a minute at a time. */
object Discover {
    const val CLIP_MS = 30_000L
    private const val SEEDS = 3
    private const val KEY = "discover_seen"
    private const val REMEMBERED = 600

    /** Another handful, none of them shown before; empty when there is nothing to start from. */
    suspend fun more(platform: AppPlatform, spotify: SpotifyRepository, ytm: YtMusicRepository): List<FullTrack> {
        val now = currentTimeMillis()
        val played = ListeningTracker.stats(platform, now - 180 * 86_400_000L, now + 1).topTracks.take(60).map { it.key to it.name }
        val liked = (spotify.likedTracks.toList() + ytm.allFavorites.map { it.toFullTrack() })
        val seeds = seeds(played + liked.shuffled().take(60).map { it.id.orEmpty() to it.name })
        if (seeds.isEmpty()) return emptyList()
        val seen = seen(platform.prefs()).toHashSet() + liked.mapNotNull { it.id } + played.map { it.first }
        return OwnRadio.make(OwnRadio(seeds, newness = 100), platform, spotify, ytm).filter { it.id !in seen }
    }

    /** What can have a radio: songs of the two services. */
    internal fun seeds(songs: List<Pair<String, String>>): List<OwnRadio.Seed> =
        songs.filter { (id, _) -> TrackRef.isSpotify(id) || TrackRef.isYtm(id) }.distinctBy { it.first }.shuffled().take(SEEDS).map { OwnRadio.Seed(it.second, it.first) }

    private fun seen(prefs: KeyValueStore): List<String> = prefs.getString(KEY).orEmpty().split(' ').filter { it.isNotEmpty() }

    fun saw(prefs: KeyValueStore, id: String) = prefs.putString(KEY, (seen(prefs) - id + id).takeLast(REMEMBERED).joinToString(" "))

    /** Its chorus where it is known, and if not somewhere past the beginning; always with the whole clip left. */
    fun startOf(durationMs: Long, heard: SongInsight?): Long {
        val chorus = heard?.parts?.firstOrNull { it.kind == SongPartKind.CHORUS }?.startMs
        return (chorus ?: (durationMs * 35 / 100)).coerceIn(0, maxOf(0, durationMs - CLIP_MS - 2_000))
    }
}
