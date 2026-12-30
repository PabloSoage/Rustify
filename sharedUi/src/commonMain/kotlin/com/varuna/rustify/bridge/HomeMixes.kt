// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/HomeMixes.kt
package com.varuna.rustify.bridge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.player.Blocklist
import com.varuna.rustify.player.WhySong
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.deviceZoneOffsetsJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlin.random.Random

/**
 * The mixes on Home. Two are the history's own songs, with no network: this week in other years, and
 * the favourites left behind (`metrics::memories` in the core). The other two are made here each day out of what was listened to lately and what is liked, whatever
 * service it is from: each of a few songs is asked for its own service's radio, and the answers are dealt
 * into one list. "Your mix" stays near what is known; "Discoveries" is by artists not in the history.
 *
 * Nothing about the listening goes anywhere: a service is asked for the radio of a song of its own, as
 * when a radio is started by hand.
 */
object HomeMixes {
    private const val TAG = "HomeMixes"
    private const val FILE = "home_mixes.json"
    private const val DAY_MS = 24 * 3_600_000L
    private const val SEEDS = 5
    private const val LONGEST = 50
    /** Fewer than this is a handful of songs, not a mix. */
    private const val SHORTEST = 12
    private const val FEWEST_MEMORIES = 6
    private const val FEWEST_THAT_DAY = 3

    @Serializable
    data class Mixes(
        val day: Long = 0,
        val yours: List<FullTrack> = emptyList(),
        val discoveries: List<FullTrack> = emptyList(),
        /** Played in this week of other years, the first of them [thisWeekSince]. */
        val thisWeek: List<FullTrack> = emptyList(),
        val thisWeekSince: Long = 0,
        /** Favourites nobody has played for months. */
        val forgotten: List<FullTrack> = emptyList(),
        /** This very day of other years. */
        val thisDay: List<ThatDay> = emptyList(),
    )

    @Serializable
    data class ThatDay(val years: Int = 0, val songs: List<FullTrack> = emptyList())

    var current by mutableStateOf(Mixes())
        private set

    /** What is played at this hour, made again each time Home opens: it is only the history's own. Null when there is too little. */
    var moment by mutableStateOf<ListeningMoment?>(null)
        private set

    suspend fun refreshMoment() {
        val found = CoreRequests.listeningMoment(deviceZoneOffsetsJson(), LONGEST)
        val next = found.takeIf { it.songs.size >= SHORTEST }
        // While the part of the day lasts, the list stays: it would change under the finger with every song played.
        if (next?.part != moment?.part) moment = next
    }

    private fun today() = currentTimeMillis() / DAY_MS

    /** Shows the mixes kept from the last time; true when they are today's. */
    suspend fun restore(platform: AppPlatform): Boolean {
        if (current.day == 0L) {
            withContext(Dispatchers.IO) {
                platform.cacheDir.child(FILE).readTextOrNull()?.let { text ->
                    runCatching { RustifyJson.decodeFromString(Mixes.serializer(), text) }.getOrNull()
                }
            }?.let { current = it }
        }
        return current.day == today()
    }

    /** Makes today's. With nothing listened to, liked or answered, what there was stays. */
    suspend fun refresh(platform: AppPlatform, spotify: SpotifyRepository, ytm: YtMusicRepository) {
        val now = currentTimeMillis()
        val made = withContext(Dispatchers.IO) {
            val memories = runCatching { CoreRequests.memories(LONGEST) }.onFailure { Log.w(TAG, "no memories", it) }.getOrDefault(Memories())
            val stats = ListeningTracker.stats(platform, now - 90 * DAY_MS, now + 1)
            val liked = spotify.likedTracks.toList() + ytm.allFavorites.map { it.toFullTrack() }
            // "n:" is a song known by its name only (an imported history).
            val seeds = seeds(stats.topTracks.map { it.key }.filterNot { it.startsWith("n:") }, liked.mapNotNull { it.id }, today(), spotify.hasSavedSession())
            val wanted = Blocklist.current(platform.prefs())
            val radios = coroutineScope { seeds.map { async { wanted.choose(radioOf(it, spotify)) } }.awaitAll() }
            deal(
                radios,
                heard = stats.topTracks.mapTo(HashSet()) { it.key },
                familiar = (stats.topArtists.map { it.name } + liked.flatMap { t -> t.artists.map { it.name } }).mapTo(HashSet(), ::fold),
            ).copy(
                day = today(),
                thisWeek = memories.thisWeek.takeIf { it.size >= FEWEST_MEMORIES }.orEmpty().map { it.toFullTrack() },
                thisWeekSince = memories.since,
                thisDay = memories.thisDay.filter { it.songs.size >= FEWEST_THAT_DAY }.map { day -> ThatDay(day.years, day.songs.map { it.toFullTrack() }) },
                forgotten = memories.forgotten.takeIf { it.size >= FEWEST_MEMORIES }.orEmpty().map { it.toFullTrack() },
            )
        }
        if (made.copy(day = 0, thisWeekSince = 0) == Mixes()) return
        current = made
        WhySong.note(platform, made.discoveries) { WhySong.Reason(WhySong.Kind.NEW) }
        WhySong.note(platform, made.yours) { WhySong.Reason(WhySong.Kind.YOURS) }
        withContext(Dispatchers.IO) {
            runCatching { platform.cacheDir.child(FILE).writeTextAtomically(RustifyJson.encodeToString(Mixes.serializer(), made)) }
                .onFailure { Log.w(TAG, "the mixes could not be kept", it) }
        }
    }

    private suspend fun radioOf(ref: TrackRef, spotify: SpotifyRepository): List<FullTrack> = try {
        when (ref) {
            is TrackRef.Spotify -> spotify.getTrackRadio(ref.id)
            is TrackRef.Ytm -> CoreRequests.ytmRadio(ref.videoId).map { it.toFullTrack() }
            is TrackRef.Local, is TrackRef.SpotifyLocal, is TrackRef.Radio, is TrackRef.Episode -> emptyList()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "no radio for one of the songs: ${e.message}")
        emptyList()
    }

    /** Three of the songs played most and the rest from the liked ones, others each [day]. */
    internal fun seeds(top: List<String>, liked: List<String>, day: Long, withSpotify: Boolean): List<TrackRef> {
        fun usable(ids: List<String>) = ids.mapNotNull { TrackRef.parse(it) }.distinct().filter {
            it is TrackRef.Ytm || (withSpotify && it is TrackRef.Spotify)
        }
        val random = Random(day)
        val played = usable(top).take(15).shuffled(random)
        val others = (usable(liked) - played.toSet()).shuffled(random)
        return (played.take(3) + others.take(SEEDS - minOf(3, played.size)) + played.drop(3)).take(SEEDS)
    }

    /** One from each radio in turn, each song once and no artist more than twice (once in the discoveries). */
    internal fun deal(radios: List<List<FullTrack>>, heard: Set<String>, familiar: Set<String>): Mixes {
        val dealt = (0 until (radios.maxOfOrNull { it.size } ?: 0)).flatMap { i -> radios.mapNotNull { it.getOrNull(i) } }
        val codes = HashSet<String>()
        val names = HashSet<String>()
        // The same recording has another id in each service: its ISRC says so, or else its name.
        val songs = dealt.filter { t ->
            val byName = names.add(fold(t.name.substringBefore(" (").substringBefore(" - ")) + "|" + fold(t.artists.firstOrNull()?.name.orEmpty()))
            val byCode = t.isrc.isBlank() || codes.add(t.isrc)
            t.id != null && byName && byCode
        }
        fun List<FullTrack>.atMost(perArtist: Int): List<FullTrack> {
            val count = HashMap<String, Int>()
            return filter { t ->
                val artist = fold(t.artists.firstOrNull()?.name.orEmpty())
                val n = count.getOrElse(artist) { 0 } + 1
                count[artist] = n
                n <= perArtist
            }.take(LONGEST)
        }
        val (unknown, known) = songs.partition { t -> t.id !in heard && t.artists.none { fold(it.name) in familiar } }
        val discoveries = unknown.atMost(1)
        val near = known.atMost(2)
        // Someone who likes few artists has almost nothing near: filled up from the rest.
        val yours = if (near.size >= SHORTEST) near else (near + discoveries).take(LONGEST)
        return Mixes(yours = yours.takeIf { it.size >= SHORTEST }.orEmpty(), discoveries = discoveries.takeIf { it.size >= SHORTEST }.orEmpty())
    }

    private fun fold(s: String) = s.trim().lowercase()
}
