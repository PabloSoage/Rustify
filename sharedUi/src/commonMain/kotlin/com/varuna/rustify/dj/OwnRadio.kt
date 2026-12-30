// sharedUi/src/commonMain/kotlin/com/varuna/rustify/dj/OwnRadio.kt
package com.varuna.rustify.dj

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.Blocklist
import com.varuna.rustify.player.WhySong
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * A radio made of one to five things at once: songs, artists, genres or moods, in one's own words. [newness] is how much of it is
 * by somebody one does not listen to, 0 to 100, and [from] and [to] the years it is of (0: any).
 */
@Serializable
data class OwnRadio(val seeds: List<Seed> = emptyList(), val newness: Int = 40, val from: Int = 0, val to: Int = 0) {
    /** [song]: a song itself, and not words to look for. */
    @Serializable
    data class Seed(val text: String, val song: String? = null)

    val name: String get() = seeds.joinToString(" + ") { it.text }

    companion object {
        const val MOST_SEEDS = 5
        private const val LONGEST = 50
        /** How many songs' years are asked for: a request each. */
        private const val YEARS_ASKED = 70
        private const val KEY = "own_radios"
        private const val KEPT = 12

        fun kept(prefs: KeyValueStore): List<OwnRadio> =
            prefs.getString(KEY)?.let { runCatching { RustifyJson.decodeFromString(ListSerializer(serializer()), it) }.getOrNull() }.orEmpty()

        /** The last one played goes first. */
        fun keep(prefs: KeyValueStore, radio: OwnRadio): List<OwnRadio> =
            save(prefs, listOf(radio) + kept(prefs).filter { it.seeds != radio.seeds })

        fun forget(prefs: KeyValueStore, radio: OwnRadio): List<OwnRadio> = save(prefs, kept(prefs) - radio)

        private fun save(prefs: KeyValueStore, all: List<OwnRadio>): List<OwnRadio> = all.take(KEPT).also {
            prefs.putString(KEY, RustifyJson.encodeToString(ListSerializer(serializer()), it))
        }

        suspend fun make(radio: OwnRadio, platform: AppPlatform, spotify: SpotifyRepository, ytm: YtMusicRepository?): List<FullTrack> = withContext(Dispatchers.IO) {
            val finder = DjEngine(platform, spotify) { HeuristicDjProvider() }
            val asking = Semaphore(4)
            val bySeed = coroutineScope {
                radio.seeds.take(MOST_SEEDS).map { seed ->
                    async {
                        val own = seed.song?.let { emptyList() } ?: asking.withPermit { finder.found(DjSeed(DjSeed.Type.QUERY, seed.text)).tracks }
                        // Two songs' radios: with one, an artist's is only that of their most famous song.
                        val starts = seed.song?.let { listOf(it) } ?: own.take(6).shuffled().mapNotNull { it.id }.take(2)
                        val radios = starts.map { id -> async { asking.withPermit { finder.radioOf(id) } } }.awaitAll()
                        DjEngine.inTurns(radios + listOf(own), each = 2)
                    }
                }.awaitAll()
            }
            val wanted = Blocklist.current(platform.prefs())
            val whose = HashMap<String, String>()
            bySeed.forEachIndexed { i, songs -> songs.forEach { t -> t.id?.let { if (it !in whose) whose[it] = radio.seeds[i].text } } }
            var pool = oncePerSong(wanted.choose(DjEngine.inTurns(bySeed, each = 1)))
            if (radio.from > 0 || radio.to > 0) pool = ofYears(pool, radio.from, radio.to, spotify)
            val now = currentTimeMillis()
            val stats = ListeningTracker.stats(platform, now - 180 * 86_400_000L, now + 1)
            val known = (stats.topArtists.map { it.name } + (spotify.likedTracks.toList() + ytm?.allFavorites.orEmpty().map { it.toFullTrack() }).flatMap { t -> t.artists.map { it.name } })
                .mapTo(HashSet()) { it.trim().lowercase() }
            finder.spreadByArtist(share(pool, radio.newness, LONGEST) { t -> t.artists.any { it.name.trim().lowercase() in known } })
                .also { songs -> WhySong.note(platform, songs) { WhySong.Reason(WhySong.Kind.RADIO, whose[it.id].orEmpty()) } }
        }

        /** The same recording has an id in each service, and its name says which. */
        internal fun oncePerSong(songs: List<FullTrack>): List<FullTrack> = songs.filter { it.id != null }.distinctBy {
            it.name.substringBefore(" (").substringBefore(" - ").trim().lowercase() + "|" + it.artists.firstOrNull()?.name?.trim()?.lowercase()
        }

        /** [most] of [songs], [newness] in a hundred of them by nobody [known]: where one kind runs out, the other fills. */
        internal fun share(songs: List<FullTrack>, newness: Int, most: Int, known: (FullTrack) -> Boolean): List<FullTrack> {
            val (old, new) = songs.partition(known)
            val size = minOf(most, songs.size)
            val fresh = (size * newness / 100f + 0.5f).toInt().coerceIn((size - old.size).coerceAtLeast(0), minOf(size, new.size))
            val chosen = (new.take(fresh) + old.take(size - fresh)).mapTo(HashSet()) { it.id }
            return songs.filter { it.id in chosen }
        }

        /** Those of [from] to [to]; the ones whose year nobody says go last, and only while there is little else. */
        private suspend fun ofYears(songs: List<FullTrack>, from: Int, to: Int, spotify: SpotifyRepository): List<FullTrack> = coroutineScope {
            val asking = Semaphore(6)
            val years = HashMap<String, Int>()
            songs.forEach { t -> t.album?.let { a -> a.releaseDate?.take(4)?.toIntOrNull()?.let { years[a.id] = it } } }
            songs.filter { TrackRef.isSpotify(it.id) }.mapNotNull { it.album?.id?.ifBlank { null } }.distinct().filter { it !in years }.take(YEARS_ASKED)
                .map { id ->
                    async {
                        id to asking.withPermit {
                            try {
                                spotify.getAlbum(id).releaseDate?.take(4)?.toIntOrNull()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }.awaitAll().forEach { (id, year) -> if (year != null) years[id] = year }
            val (dated, undated) = songs.partition { it.album?.id in years }
            val right = dated.filter { years.getValue(it.album!!.id).let { y -> y >= from && (to == 0 || y <= to) } }
            if (right.size >= 20) right else right + undated
        }
    }
}
