// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/Suitcase.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.dj.OwnRadio
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.bring
import com.varuna.rustify.ui.byteSize
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileExists
import com.varuna.rustify.ui.fileName
import com.varuna.rustify.ui.freeBytes
import com.varuna.rustify.ui.listChildren
import com.varuna.rustify.ui.makeDirs
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * So many hours of music and so many episodes, on the device for a trip. Unlike [SmartDownloads], which come and go with what is
 * played, what is packed stays until it is unpacked; the players ask for both at the same door ([SmartDownloads.streamFor]).
 */
object Suitcase {
    private const val TAG = "Suitcase"
    private const val INDEX = "index.json"
    /** What a minute takes before there are songs to measure, and an episode nobody says the length of. */
    private const val MINUTE_BYTES = 1_100_000L
    private const val EPISODE_BYTES = 60_000_000L
    /** Never the last of the device's room. */
    const val RESERVE_BYTES = 500_000_000L
    private const val RETRY_MS = 60_000L
    /** After being told no several times: whoever refuses is not to be pestered. */
    private const val REFUSED_MS = 10 * 60_000L
    private const val FAILURES_MAX = 4

    @Serializable
    data class Packed(val track: FullTrack, val file: String, val bytes: Long, val loudnessDb: Double? = null)

    /** [songs] is more than fits in [minutes], as not all of them can be had. [mine]: the episodes that were not here before. */
    @Serializable
    data class Trip(
        val at: Long = 0,
        val minutes: Int = 0,
        val songs: List<FullTrack> = emptyList(),
        val packed: List<Packed> = emptyList(),
        val episodes: List<Episode> = emptyList(),
        val mine: List<String> = emptyList(),
        val closed: Boolean = false,
    ) {
        val packedMs: Long get() = packed.sumOf { it.track.durationMs.toLong() }
        val bytes: Long get() = packed.sumOf { it.bytes }
    }

    enum class Doing { NOTHING, CHOOSING, PACKING, WAITING, FULL, REFUSED }

    private val _trip = MutableStateFlow<Trip?>(null)
    val trip: StateFlow<Trip?> = _trip.asStateFlow()
    private val _doing = MutableStateFlow(Doing.NOTHING)
    val doing: StateFlow<Doing> = _doing.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val lock = Lock()
    private var read = false
    private var started = false

    private fun folder(platform: AppPlatform): AppFile =
        (if (platform.kind == AppPlatform.Kind.IOS) platform.cacheDir else platform.filesDir).child("suitcase")

    private fun current(platform: AppPlatform): Trip? = lock.locked {
        if (!read) {
            read = true
            _trip.value = folder(platform).child(INDEX).readTextOrNull()?.let { text ->
                runCatching { RustifyJson.decodeFromString(Trip.serializer(), text) }.onFailure { Log.w(TAG, "the list could not be read", it) }.getOrNull()
            }
        }
        _trip.value
    }

    /** Changes the trip of [at], if it is still that one. */
    private fun change(platform: AppPlatform, at: Long, with: (Trip) -> Trip): Boolean = lock.locked {
        val now = current(platform)?.takeIf { it.at == at } ?: return@locked false
        keep(platform, with(now))
        true
    }

    private fun keep(platform: AppPlatform, trip: Trip) {
        _trip.value = trip
        runCatching {
            folder(platform).makeDirs()
            folder(platform).child(INDEX).writeTextAtomically(RustifyJson.encodeToString(Trip.serializer(), trip))
        }.onFailure { Log.w(TAG, "the list could not be written", it) }
    }

    private fun entry(platform: AppPlatform, id: String): Packed? = current(platform)?.packed?.firstOrNull { it.track.id == id }

    /** The song of [id] that is packed, whole. */
    internal fun packed(platform: AppPlatform, id: String): Pair<AppFile, Double?>? {
        val entry = entry(platform, id) ?: return null
        val file = folder(platform).child(entry.file)
        return if (file.fileExists() && file.byteSize() == entry.bytes) file to entry.loudnessDb else null
    }

    /** The copy of [id] failed, or another recording was chosen for the song: something else takes its place. */
    internal fun forget(platform: AppPlatform, id: String) {
        val entry = entry(platform, id) ?: return
        change(platform, current(platform)?.at ?: return) { t ->
            t.copy(packed = t.packed.filter { it.track.id != id }, songs = t.songs.filter { it.id != id }, closed = false)
        }
        folder(platform).child(entry.file).deleteFile()
        kick.trySend(Unit)
    }

    /** What [minutes] of music and [episodes] take, going by [so] when something is packed already. */
    fun estimate(minutes: Int, episodes: Int, so: Trip? = null): Long {
        val minute = so?.takeIf { it.packedMs > 600_000 }?.let { it.bytes * 60_000 / it.packedMs } ?: MINUTE_BYTES
        return minutes * minute + episodes * EPISODE_BYTES
    }

    fun free(platform: AppPlatform): Long? = platform.filesDir.freeBytes()

    /**
     * Chooses what goes in, from [radio] or from what is played most (from [queue] with no history yet), and starts bringing it. False when there is nothing to choose
     * from. What was packed before goes, except what is wanted again.
     */
    suspend fun pack(platform: AppPlatform, spotify: SpotifyRepository, ytm: YtMusicRepository, minutes: Int, episodes: Int, radio: OwnRadio?, queue: List<FullTrack>): Boolean =
        withContext(Dispatchers.IO) {
            _doing.value = Doing.CHOOSING
            try {
                val songs = if (minutes == 0) emptyList() else choose(minutes, radio?.let { OwnRadio.make(it, platform, spotify, ytm) } ?: SmartDownloads.wanted(platform, ytm).ifEmpty { queue.filter(::canPack) }) { from ->
                    OwnRadio.make(OwnRadio(from.map { OwnRadio.Seed(it.name, it.id) }), platform, spotify, ytm)
                }
                val shows = if (episodes == 0) emptyList() else
                    try {
                        CoreRequests.podcastLatest().filter { !it.heard }.take(episodes)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "no episodes: ${e.message}")
                        emptyList()
                    }
                if (songs.isEmpty() && shows.isEmpty()) return@withContext false
                unpack(platform)
                lock.locked { keep(platform, Trip(at = currentTimeMillis(), minutes = if (songs.isEmpty()) 0 else minutes, songs = songs, episodes = shows)) }
                kick.trySend(Unit)
                true
            } finally {
                _doing.value = Doing.NOTHING
            }
        }

    /** A third more than [minutes] of songs, in no order: [first], and while it is short, the radios of what there is ([more]). */
    internal suspend fun choose(minutes: Int, first: List<FullTrack>, more: suspend (List<FullTrack>) -> List<FullTrack>): List<FullTrack> {
        val enough = minutes * 80_000L
        var pool = OwnRadio.oncePerSong(first)
        for (from in pool.chunked(3).take(12)) {
            if (pool.sumOf { it.durationMs.toLong() } >= enough) break
            val found = try {
                more(from)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "no more like these: ${e.message}")
                emptyList()
            }
            pool = OwnRadio.oncePerSong(pool + found.filter(::canPack))
        }
        var total = 0L
        return pool.takeWhile { t -> (total < enough).also { total += t.durationMs } }.shuffled()
    }

    private fun canPack(song: FullTrack) = TrackRef.isSpotify(song.id) || TrackRef.isYtm(song.id)

    fun unpack(platform: AppPlatform) {
        val gone = lock.locked { current(platform).also { _trip.value = null } } ?: return
        gone.mine.forEach { EpisodeFiles.delete(platform, it) }
        folder(platform).listChildren().forEach { it.deleteFile() }
    }

    /** Once per process, from the root. The browser has nowhere to pack. */
    fun start(platform: AppPlatform, lyrics: LyricsChain) {
        if (platform.kind == AppPlatform.Kind.WEB || started) return
        started = true
        scope.launch {
            while (true) {
                val wait = try {
                    fill(platform, lyrics)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "it stopped", e)
                    REFUSED_MS
                }
                if (wait != null) withTimeoutOrNull(wait) { kick.receive() } else kick.receive()
            }
        }
    }

    /** How long until it has to be tried again; null when there is nothing left to do. */
    private suspend fun fill(platform: AppPlatform, lyrics: LyricsChain): Long? {
        val at = current(platform)?.at ?: return null
        val dir = folder(platform).also { it.makeDirs() }
        // A song the process died in the middle of.
        val known = current(platform)?.packed.orEmpty().mapTo(HashSet()) { it.file } + INDEX
        dir.listChildren().filter { it.fileName !in known }.forEach { it.deleteFile() }
        val tried = HashSet<String>()
        var failures = 0
        val refused = mutableListOf<FullTrack>()
        fun end(how: Doing, wait: Long?): Long? {
            if (_doing.value != Doing.CHOOSING) _doing.value = how
            return wait
        }
        while (true) {
            val trip = current(platform)?.takeIf { it.at == at } ?: return end(Doing.NOTHING, current(platform)?.let { 0L })
            val episode = trip.episodes.firstOrNull { it.id !in tried && EpisodeFiles.of(platform, it.id) == null }
            val song = if (trip.closed || trip.packedMs >= trip.minutes * 60_000L) null
            else trip.songs.firstOrNull { s -> s.id != null && s.id !in tried && trip.packed.none { it.track.id == s.id } }
            if (episode == null && song == null) {
                if (!trip.closed && failures == 0) change(platform, at) { it.copy(closed = true) }
                return end(Doing.NOTHING, null)
            }
            if (!platform.isOnline() || platform.isMetered()) return end(Doing.WAITING, RETRY_MS)
            if ((free(platform) ?: Long.MAX_VALUE) < RESERVE_BYTES) return end(Doing.FULL, RETRY_MS)
            end(Doing.PACKING, null)
            val id = episode?.id ?: song?.id ?: return null
            tried += id
            try {
                if (episode != null) {
                    EpisodeFiles.download(platform, id) {}
                    if (!change(platform, at) { it.copy(mine = it.mine + id) }) EpisodeFiles.delete(platform, id)
                } else if (song != null) {
                    val (file, loudness) = SmartDownloads.bring(dir, song) ?: throw IllegalStateException("no file")
                    if (!change(platform, at) { it.copy(packed = it.packed + Packed(song, file.fileName, file.byteSize(), loudness)) }) file.deleteFile()
                    lyrics.bring(song)
                }
                failures = 0
                refused.clear()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not pack $id: ${e.message}")
                song?.let { refused += it }
                if (++failures < FAILURES_MAX) continue
                // The next time it starts by others: some of these may never be had.
                change(platform, at) { it.copy(songs = it.songs - refused.toSet() + refused) }
                return end(Doing.REFUSED, REFUSED_MS)
            }
        }
    }
}
