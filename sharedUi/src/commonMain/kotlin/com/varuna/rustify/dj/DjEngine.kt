package com.varuna.rustify.dj

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullArtist
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CancellationException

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
            resolved.filter { it.id != null && it.id !in alreadyQueued }.distinctBy { it.id }
        ).take(targetCount)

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

        // The radio seed must come from the REQUEST's resolved seed, not from the currently-playing
        // track. Seeding from now-playing made every session re-seed off whatever was on (so asking
        // "energetic" while a chill track played kept returning chill). Fall back to now-playing only
        // if the request produced no usable seed (e.g. a blank automix request that resolved nothing).
        var radioSeedTrackId: String? = null
        var moodResolved = false

        for (seed in seeds) {
            if (pool.size >= targetCount * 2) break
            runCatching {
                when (seed.type) {
                    DjSeed.Type.ARTIST -> {
                        val artist = artistNamed(seed.value, exact = false)
                        val top = artist?.let { orNone { repo.getArtistTopTracks(it.id, limit = 10).items } }.orEmpty()
                            .ifEmpty { DjYouTube.songs(seed.value, limit = 10) }
                        add(top)
                        if (radioSeedTrackId == null) radioSeedTrackId = top.firstOrNull()?.id
                    }
                    DjSeed.Type.MOOD -> {
                        // A mood is what editorial playlists are for ("Chill Hits", "Lofi Beats").
                        // It used to be searched as a track *title*, so "chill" brought back songs
                        // literally called "Calming White Noise…" and then the radio of that — seen on
                        // the emulator in 4.4.
                        val found = orNone { DjMoodTracks.of(repo, seed.value) }.ifEmpty { DjYouTube.mood(seed.value) }
                        add(found)
                        moodResolved = moodResolved || found.isNotEmpty()
                    }
                    DjSeed.Type.TRACK -> {
                        // That one song: the rest of the results are songs with a title like it.
                        val found = song(seed.value)
                        add(found)
                        if (radioSeedTrackId == null) radioSeedTrackId = found.firstOrNull()?.id
                    }
                    DjSeed.Type.QUERY -> {
                        // An artist by name, or else a mood or a genre in the person's own words; a
                        // title only when it is neither.
                        // "Artist - Song" is that song: looked for among playlists it brought lists that
                        // happen to carry both words.
                        val named = " - " in seed.value || " — " in seed.value || " – " in seed.value
                        val artist = if (named) null else artistNamed(seed.value, exact = true)
                        val listed = if (named || artist != null) emptyList() else orNone { DjMoodTracks.of(repo, seed.value) }
                        val found = when {
                            named -> song(seed.value)
                            artist != null -> orNone { repo.getArtistTopTracks(artist.id, limit = 10).items }
                            listed.isNotEmpty() -> listed
                            else -> orNone { repo.searchTracks(seed.value, limit = 8).items }
                        }.ifEmpty { DjYouTube.songs(seed.value, limit = 8) }
                        add(found)
                        moodResolved = moodResolved || listed.isNotEmpty()
                        if (listed.isEmpty() && radioSeedTrackId == null) radioSeedTrackId = found.firstOrNull()?.id
                    }
                }
            }
        }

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
    private suspend fun radioOf(id: String): List<FullTrack> = when (val ref = TrackRef.parse(id)) {
        is TrackRef.Spotify -> orNone { repo.getTrackRadio(ref.id) }
        is TrackRef.Ytm -> orNone { CoreRequests.ytmRadio(ref.videoId).map { it.toFullTrack() } }
        is TrackRef.Local, is TrackRef.SpotifyLocal, is TrackRef.Radio, is TrackRef.Episode, null -> emptyList()
    }

    /**
     * Avoids two consecutive songs from the same artist (smooth transition). Distributes round-robin
     * by primary artist; deterministic given the same input (no randomness).
     */
    private fun spreadByArtist(tracks: List<FullTrack>): List<FullTrack> {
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
}
