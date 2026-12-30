package com.varuna.rustify.dj

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullArtist
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.player.Blocklist
import com.varuna.rustify.player.WhySong
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * DJ engine. Orchestrates the full flow:
 *  1. Builds the [DjContext] (metrics + player state) via [DjContextBuilder].
 *  2. Picks the [DjProvider] according to [DjSettings.mode] and asks it for a [DjPlan].
 *  3. Resolves the plan's seeds to real tracks via [SpotifyRepository] (search for
 *     artists/tracks/queries + radio of the best seed) or, where Spotify has nothing or there is no
 *     account, YouTube Music; deduplicates, and spreads by artist for smooth transitions.
 *
 * Does not touch the player: it returns the result and the caller (DjScreen) enqueues with the
 * public `loadPlaylist` / `enqueueAll` methods.
 *
 * [localProvider] is the platform's "local" mode (`AppServices.localDjProvider`: Gemini Nano on
 * Android).
 */
class DjEngine(
    private val platform: AppPlatform,
    private val repo: SpotifyRepository,
    private val localProvider: () -> DjProvider
) {
    data class Result(val intro: String, val tracks: List<FullTrack>)

    /**
     * Generates a DJ session. An empty [request] ⇒ automix from the seed (now playing / top).
     */
    suspend fun run(
        request: String,
        nowPlaying: FullTrack?,
        queue: List<FullTrack>,
        targetCount: Int = 30
    ): Result {
        val djContext = DjContextBuilder.build(platform, nowPlaying, queue)
        val provider = providerFor()
        val plan = provider.plan(djContext, request)

        // If the provider already returned resolved tracks, keep them; otherwise resolve the seeds.
        val resolved = if (plan.tracks.isNotEmpty()) {
            plan.tracks
        } else {
            resolveSeeds(plan.seeds, nowPlaying, targetCount, asked = request.isNotBlank())
        }

        val alreadyQueued = queue.mapNotNull { it.id }.toHashSet()
        val ordered = spreadByArtist(
            Blocklist.current(platform.prefs()).choose(resolved).filter { it.id != null && it.id !in alreadyQueued }.distinctBy { it.id }
        ).take(targetCount)
        WhySong.note(platform, ordered) { WhySong.Reason(WhySong.Kind.DJ, request.trim()) }

        return Result(intro = plan.intro, tracks = ordered)
    }

    private fun providerFor(): DjProvider = when (DjSettings.mode(platform)) {
        DjMode.HEURISTIC -> HeuristicDjProvider()
        DjMode.LOCAL -> localProvider()
        DjMode.API -> ApiDjProvider(
            baseUrl = DjSettings.apiBaseUrl(platform),
            model = DjSettings.apiModel(platform),
            apiKey = DjSettings.apiKey(platform)
        )
    }

    /**
     * Resolves soft seeds to tracks. Strategy:
     *  - Each seed becomes tracks by searching or by resolving an artist → top tracks.
     *  - The best seed (the first resolved track) feeds [SpotifyRepository.getTrackRadio], which is
     *    the primary similarity signal (Spotify computes the affinity).
     *  - If the pool is short, it is expanded with the seed's related artists.
     */
    private suspend fun resolveSeeds(
        seeds: List<DjSeed>,
        nowPlaying: FullTrack?,
        targetCount: Int,
        asked: Boolean,
    ): List<FullTrack> {
        val pool = LinkedHashMap<String, FullTrack>()
        fun add(tracks: List<FullTrack>) {
            tracks.forEach { t -> t.id?.let { id -> if (!pool.containsKey(id)) pool[id] = t } }
        }

        val asking = Semaphore(SEEDS_AT_ONCE)
        val found = coroutineScope { seeds.map { seed -> async { asking.withPermit { found(seed) } } }.awaitAll() }
        // In turns: one after another, the first seeds filled the session and the last were never heard.
        add(inTurns(found.map { it.tracks }).take(targetCount * 2))
        val moodResolved = found.any { it.mood && it.tracks.isNotEmpty() }
        // The radio seed must come from the REQUEST's resolved seed, not from the currently-playing
        // track. Seeding from now-playing made every session re-seed off whatever was on (so asking
        // "energetic" while a chill track played kept returning chill). Fall back to now-playing only
        // if the request produced no usable seed (e.g. a blank automix request that resolved nothing).
        var radioSeedTrackId = found.firstOrNull { !it.mood && it.tracks.isNotEmpty() }?.tracks?.first()?.id

        // Fall back to the now-playing track only if the request produced no usable seed — and never
        // after a mood: the radio of whatever happens to be playing is the opposite of "something chill"
        // half the time. Nor in place of something asked for by name and not found: an empty answer says
        // so, and the radio of another song passes for the answer.
        if (radioSeedTrackId == null && !moodResolved && !asked) radioSeedTrackId = nowPlaying?.id

        // Primary signal: radio of the best seed (≈50 similar tracks).
        radioSeedTrackId?.let { id ->
            add(radioOf(id))
        }

        // Reinforcement when there are few: related artists of the first artist seed.
        if (pool.size < targetCount) {
            val artistSeed = seeds.firstOrNull { it.type == DjSeed.Type.ARTIST }?.value
                ?: nowPlaying?.takeIf { !asked }?.artists?.firstOrNull()?.name
            if (artistSeed != null) {
                runCatching {
                    val artist = artistNamed(artistSeed, exact = false)
                    if (artist != null) {
                        val related = repo.getRelatedArtists(artist.id, limit = 5).items
                        related.forEach { ra ->
                            if (pool.size >= targetCount * 2) return@forEach
                            runCatching { add(repo.getArtistTopTracks(ra.id, limit = 5).items) }
                        }
                    }
                }
            }
        }

        return pool.values.toList()
    }

    /** What a seed came to. A [mood]'s songs have no one song to take the radio of. */
    internal class Found(val tracks: List<FullTrack>, val mood: Boolean = false)

    internal suspend fun found(seed: DjSeed): Found = when (seed.type) {
        DjSeed.Type.ARTIST -> Found(
            artistNamed(seed.value, exact = false)?.let { orNone { repo.getArtistTopTracks(it.id, limit = 10).items } }.orEmpty()
                .ifEmpty { DjYouTube.songs(seed.value, limit = 10) }
        )
        // A mood is what editorial playlists are for ("Chill Hits", "Lofi Beats"). Searched as a track *title*,
        // "chill" brought back songs literally called "Calming White Noise…" and then the radio of that.
        DjSeed.Type.MOOD -> mood(seed.value)
        // That one song: the rest of the results are songs with a title like it.
        DjSeed.Type.TRACK -> Found(song(seed.value))
        DjSeed.Type.QUERY -> asWritten(seed.value)
    }

    /** An artist by name, or else a mood or a genre in the person's own words; a title only when it is neither. */
    private suspend fun asWritten(text: String): Found {
        // "Artist - Song" is that song: looked for among playlists it brought lists that happen to carry both words.
        if (" - " in text || " — " in text || " – " in text) return Found(song(text))
        // Before the artists: there is somebody called "Classic Rock".
        if (DjGenres.isOne(text)) mood(text).takeIf { it.tracks.isNotEmpty() }?.let { return it }
        val artist = artistNamed(text, exact = true)
        if (artist != null) {
            return Found(orNone { repo.getArtistTopTracks(artist.id, limit = 10).items }.ifEmpty { DjYouTube.songs(text, limit = 8) })
        }
        val listed = orNone { DjMoodTracks.of(repo, text) }
        if (listed.isNotEmpty()) return Found(listed, mood = true)
        return Found(orNone { repo.searchTracks(text, limit = 8).items }.ifEmpty { DjYouTube.songs(text, limit = 8) })
    }

    private suspend fun mood(name: String) = Found(orNone { DjMoodTracks.of(repo, name) }.ifEmpty { DjYouTube.mood(name) }, mood = true)

    /** [block]'s tracks, or none when the service refuses or cannot be reached: the next one is asked. */
    private suspend fun orNone(block: suspend () -> List<FullTrack>): List<FullTrack> = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * The artist called [name]. The first result is the most listened to one, which for a short or shared
     * name is somebody else, so the one written the same wins; without one, the first unless [exact].
     */
    private suspend fun artistNamed(name: String, exact: Boolean): FullArtist? {
        val found = try {
            repo.searchArtists(name, limit = 10).items
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return found.firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) } ?: found.firstOrNull().takeIf { !exact }
    }

    private suspend fun song(name: String): List<FullTrack> =
        orNone { repo.searchTracks(name, limit = 1).items }.ifEmpty { DjYouTube.songs(name, limit = 1) }

    /** What the service the track is from plays after it. */
    internal suspend fun radioOf(id: String): List<FullTrack> = when (val ref = TrackRef.parse(id)) {
        is TrackRef.Spotify -> orNone { repo.getTrackRadio(ref.id) }
        is TrackRef.Ytm -> orNone { CoreRequests.ytmRadio(ref.videoId).map { it.toFullTrack() } }
        is TrackRef.Local, is TrackRef.SpotifyLocal, is TrackRef.Radio, is TrackRef.Episode, null -> emptyList()
    }

    /**
     * Avoids two consecutive songs from the same artist (smooth transition). Distributes round-robin
     * by primary artist; deterministic given the same input (no randomness).
     */
    internal fun spreadByArtist(tracks: List<FullTrack>): List<FullTrack> {
        if (tracks.size <= 2) return tracks
        val byArtist = LinkedHashMap<String, ArrayDeque<FullTrack>>()
        tracks.forEach { t ->
            val key = t.artists.firstOrNull()?.id?.ifBlank { null }
                ?: t.artists.firstOrNull()?.name?.lowercase()
                ?: "?"
            byArtist.getOrPut(key) { ArrayDeque() }.add(t)
        }
        val result = ArrayList<FullTrack>(tracks.size)
        var lastKey: String? = null
        while (result.size < tracks.size) {
            var progressed = false
            for ((key, deque) in byArtist) {
                if (deque.isEmpty()) continue
                if (key == lastKey && byArtist.count { it.value.isNotEmpty() } > 1) continue
                result.add(deque.removeFirst())
                lastKey = key
                progressed = true
            }
            // Safeguard: if everything remaining is from the same artist, drain it to avoid an infinite loop.
            if (!progressed) {
                byArtist.values.forEach { d -> while (d.isNotEmpty()) result.add(d.removeFirst()) }
            }
        }
        return result
    }

    internal companion object {
        /** Services answer several questions at once; a model gives up to a dozen seeds. */
        private const val SEEDS_AT_ONCE = 4

        /** A few of each list and round again, until all are used. */
        fun <T> inTurns(lists: List<List<T>>, each: Int = 3): List<T> {
            val rounds = lists.map { it.chunked(each) }
            return (0 until (rounds.maxOfOrNull { it.size } ?: 0)).flatMap { round -> rounds.flatMap { it.getOrNull(round).orEmpty() } }
        }
    }
}
