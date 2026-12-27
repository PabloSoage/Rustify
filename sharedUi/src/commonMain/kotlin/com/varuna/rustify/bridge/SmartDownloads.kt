// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/SmartDownloads.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.audio.AudioSourceRegistry
import com.varuna.rustify.engine.StreamResolver
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.bring
import com.varuna.rustify.ui.byteSize
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileExists
import com.varuna.rustify.ui.fileName
import com.varuna.rustify.ui.fileUri
import com.varuna.rustify.ui.fullPath
import com.varuna.rustify.ui.listChildren
import com.varuna.rustify.ui.makeDirs
import com.varuna.rustify.ui.readHeadBytes
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.renameToFile
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.deviceZoneOffsetsJson
import com.varuna.rustify.util.locked
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlin.concurrent.Volatile

/** The track a play was of, to play it again: what the history kept of it. */
fun PlayEvent.toFullTrack(): FullTrack = FullTrack(
    id = trackId,
    name = trackName,
    externalUri = TrackRef.youtubeVideoIdOf(trackId)?.let { "https://music.youtube.com/watch?v=$it" }
        ?: if (TrackRef.isSpotify(trackId)) "https://open.spotify.com/track/$trackId" else "",
    explicit = false,
    durationMs = durationMs.toInt(),
    isrc = isrc,
    artists = artistNames.mapIndexed { i, name -> SimpleArtist(artistIds.getOrElse(i) { "" }, name, "", null) },
    album = SimpleAlbum(
        id = albumId, name = albumName, externalUri = "", releaseDate = null, releaseDatePrecision = null,
        images = if (imageUrl.isBlank()) emptyList() else listOf(SpotifyImage(imageUrl, 640, 640)),
        artists = emptyList(), albumType = null,
    ),
)

/**
 * Smart downloads: the songs most likely to be wanted next (what is played most lately, then the
 * newest likes) kept on the device under a size the user picks, so there is music with no network.
 * They are the app's own copies, not files for the user's folder ([EngineDownloads]): made only on a
 * network that is not metered, one at a time, and let go when something more likely needs the room.
 *
 * [streamFor] is what the players ask before resolving anything. It answers for the song, never for
 * a recording: with a chosen alternative it stays out of the way, and choosing one [forget]s the copy.
 */
object SmartDownloads {
    const val ENABLED = "smart_downloads"
    const val CAP_MB = "smart_downloads_cap_mb"
    const val DEFAULT_CAP_MB = 1024

    private const val TAG = "SmartDownloads"
    private const val INDEX = "index.json"
    private const val FROM_HISTORY = 100
    private const val FROM_LIKES = 200
    private const val START_DELAY_MS = 30_000L
    private const val AGAIN_MS = 6 * 3_600_000L
    private const val RETRY_MS = 10 * 60_000L
    private const val BETWEEN_MS = 1_500L
    private const val FAILURES_MAX = 4

    @Serializable
    internal data class Kept(
        val id: String = "",
        val file: String = "",
        val bytes: Long = 0,
        val at: Long = 0,
        val loudnessDb: Double? = null,
    )

    data class Status(val songs: Int = 0, val bytes: Long = 0, val working: Boolean = false, val waiting: Boolean = false)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val lock = Lock()
    private var kept: LinkedHashMap<String, Kept>? = null
    private var started = false

    @Volatile private var enabled = false
    private val fetcher by lazy { RangeFetcher(httpClient { install(HttpTimeout) }) }

    // iOS sends Application Support to iCloud; Android's backup rules leave this folder out.
    private fun folder(platform: AppPlatform): AppFile =
        (if (platform.kind == AppPlatform.Kind.IOS) platform.cacheDir else platform.filesDir).child("offline")

    private fun <T> withKept(platform: AppPlatform, use: (LinkedHashMap<String, Kept>) -> T): T = lock.locked {
        val map = kept ?: LinkedHashMap<String, Kept>().also { fresh ->
            folder(platform).child(INDEX).readTextOrNull()?.let { text ->
                runCatching { RustifyJson.decodeFromString(ListSerializer(Kept.serializer()), text) }
                    .onFailure { Log.w(TAG, "the index could not be read; starting over", it) }
                    .getOrDefault(emptyList())
                    .forEach { fresh[it.id] = it }
            }
            enabled = platform.prefs().getBoolean(ENABLED, false)
            kept = fresh
        }
        use(map)
    }

    private fun save(platform: AppPlatform) = withKept(platform) { map ->
        runCatching {
            // The first song kept makes the folder, and the index is written before it on some paths.
            folder(platform).makeDirs()
            folder(platform).child(INDEX).writeTextAtomically(
                RustifyJson.encodeToString(ListSerializer(Kept.serializer()), map.values.toList())
            )
        }.onFailure { Log.w(TAG, "the index could not be written", it) }
        _status.value = _status.value.copy(songs = map.size, bytes = map.values.sumOf { it.bytes })
    }

    /** The copy of [track] kept here, or null to resolve it as always. */
    fun streamFor(platform: AppPlatform, track: FullTrack): StreamResolver.Stream? {
        val file = fileFor(platform, track) ?: return null
        if (TrackRef.isEpisode(track.id)) return StreamResolver.Stream(url = file.fileUri())
        val loudness = withKept(platform) { it[track.id]?.loudnessDb }
        return StreamResolver.Stream(url = file.fileUri(), loudnessDb = loudness)
    }

    fun fileFor(platform: AppPlatform, track: FullTrack): AppFile? {
        val id = track.id ?: return null
        // An episode is kept because it was downloaded by hand, whatever these are set to.
        if (TrackRef.isEpisode(id)) return EpisodeFiles.of(platform, id)
        val entry = withKept(platform) { map -> if (enabled) map[id] else null } ?: return null
        if (UserAlternatives.isUserSet(platform.filesDir, id)) return null
        return folder(platform).child(entry.file).takeIf { it.fileExists() && it.byteSize() == entry.bytes }
    }

    /** Drops the copy of [trackId]: it failed to play, or another recording was chosen for the song. */
    fun forget(platform: AppPlatform, trackId: String) {
        val entry = withKept(platform) { it.remove(trackId) } ?: return
        folder(platform).child(entry.file).deleteFile()
        save(platform)
    }

    /** Turned on it starts now; turned off it gives the space back. */
    fun setEnabled(platform: AppPlatform, on: Boolean) {
        platform.prefs().putBoolean(ENABLED, on)
        withKept(platform) { enabled = on }
        if (on) kick.trySend(Unit) else scope.launch { clear(platform) }
    }

    fun setCapMb(platform: AppPlatform, mb: Int) {
        platform.prefs().putInt(CAP_MB, mb)
        kick.trySend(Unit)
    }

    private fun clear(platform: AppPlatform) {
        withKept(platform) { it.clear() }
        folder(platform).listChildren().forEach { it.deleteFile() }
        save(platform)
    }

    /** Once per process, from the root; the browser's copies are the server's cache, so never there. */
    fun start(platform: AppPlatform, ytm: YtMusicRepository, lyrics: LyricsChain) {
        if (platform.kind == AppPlatform.Kind.WEB || started) return
        started = true
        scope.launch {
            save(platform)
            withTimeoutOrNull(START_DELAY_MS) { kick.receive() }
            while (true) {
                val finished = if (!enabled) true else try {
                    fill(platform, ytm, lyrics)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "the run stopped", e)
                    false
                }
                _status.value = _status.value.copy(working = false, waiting = enabled && !finished)
                withTimeoutOrNull(if (finished) AGAIN_MS else RETRY_MS) { kick.receive() }
            }
        }
    }

    private fun mayFetch(platform: AppPlatform) = enabled && platform.isOnline() && !platform.isMetered()

    /** What to keep, the likeliest first: the history's own ranking, then the newest likes. */
    private suspend fun wanted(platform: AppPlatform, ytm: YtMusicRepository): List<FullTrack> {
        runCatching { ListeningTracker.migrateLegacyFile(platform) }
        val again = runCatching { CoreRequests.listenAgain(deviceZoneOffsetsJson(), FROM_HISTORY, 0).songs.map { it.toFullTrack() } }
            .onFailure { Log.w(TAG, "no history to choose from", it) }.getOrDefault(emptyList())
        val repo = SpotifyRepository.instance?.takeIf { it.hasSavedSession() }
        val liked = mutableListOf<FullTrack>()
        if (repo != null) runCatching {
            while (liked.size < FROM_LIKES) {
                val page = repo.getSavedTracks(50, liked.size)
                liked += page.items
                if (page.items.isEmpty() || page.nextOffset == null) break
            }
        }.onFailure { Log.w(TAG, "the likes could not be read", it) }
        val favorites = withContext(Dispatchers.Main) { ytm.allFavorites }.asReversed().take(FROM_LIKES).map { it.toFullTrack() }
        return (again + liked + favorites)
            .filter { t -> TrackRef.isSpotify(t.id) || TrackRef.isYtm(t.id) }
            .filterNot { UserAlternatives.isUserSet(platform.filesDir, it.id) }
            .distinctBy { it.id }
    }

    /** True when there was nothing left to do; false when it had to stop and should try again soon. */
    private suspend fun fill(platform: AppPlatform, ytm: YtMusicRepository, lyrics: LyricsChain): Boolean {
        val cap = platform.prefs().getInt(CAP_MB, DEFAULT_CAP_MB).toLong() shl 20
        if (!mayFetch(platform)) return false
        _status.value = _status.value.copy(working = true, waiting = false)
        val dir = folder(platform).also { it.makeDirs() }
        val wanted = wanted(platform, ytm)
        val rank = wanted.withIndex().associate { (i, t) -> t.id!! to i }

        // What is on disk and nobody claims: a download the process died in the middle of.
        val files = withKept(platform) { map -> map.values.map { it.file }.toSet() } + INDEX
        dir.listChildren().filter { it.fileName !in files }.forEach { it.deleteFile() }

        makeRoom(platform, cap, rank, keep = Int.MAX_VALUE, need = 0)
        var failures = 0
        for ((i, track) in wanted.withIndex()) {
            if (fileFor(platform, track) != null) continue
            if (!mayFetch(platform)) return false
            // The average song so far says whether another fits; the real size is checked once it is here.
            val expected = withKept(platform) { map -> if (map.isEmpty()) 4L shl 20 else map.values.sumOf { it.bytes } / map.size }
            if (!makeRoom(platform, cap, rank, keep = i, need = expected)) break
            val got = try {
                fetch(platform, dir, track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not keep ${track.id}: ${e.message}")
                null
            }
            if (got == null) {
                if (++failures >= FAILURES_MAX) return false
                continue
            }
            failures = 0
            // Turned off while it was arriving: the folder was emptied, and this would come back to it.
            val stays = withKept(platform) { map -> enabled.also { if (it) map[got.id] = got } }
            if (!stays) {
                dir.child(got.file).deleteFile()
                return true
            }
            makeRoom(platform, cap, rank, keep = i, need = 0)
            save(platform)
            lyrics.bring(track)
            delay(BETWEEN_MS)
        }
        save(platform)
        return true
    }

    /**
     * Lets go of copies until [need] more bytes fit under [cap], the least likely first, and never one
     * that ranks ahead of [keep]. False when there is nothing left to let go of.
     */
    private fun makeRoom(platform: AppPlatform, cap: Long, rank: Map<String, Int>, keep: Int, need: Long): Boolean {
        val gone = withKept(platform) { map ->
            leastLikely(map.values.toList(), cap, rank, keep, need)?.also { out -> out.forEach { map.remove(it.id) } }
        } ?: return false
        gone.forEach { folder(platform).child(it.file).deleteFile() }
        return true
    }

    /** What to drop so that [need] fits, or null when dropping what may be dropped is not enough. */
    internal fun leastLikely(kept: List<Kept>, cap: Long, rank: Map<String, Int>, keep: Int, need: Long): List<Kept>? {
        var over = kept.sumOf { it.bytes } + need - cap
        if (over <= 0) return emptyList()
        val out = mutableListOf<Kept>()
        val order = kept.sortedWith(compareByDescending<Kept> { rank[it.id] ?: Int.MAX_VALUE }.thenBy { it.at })
        for (entry in order) {
            if (over <= 0) break
            val at = rank[entry.id] ?: Int.MAX_VALUE
            if (at <= keep && keep != Int.MAX_VALUE) break
            out += entry
            over -= entry.bytes
        }
        return if (over <= 0) out else null
    }

    private suspend fun fetch(platform: AppPlatform, dir: AppFile, track: FullTrack): Kept? {
        val id = track.id ?: return null
        // The resolvers match a Spotify track by its metadata, so they need it first (as QueuePlayer does).
        val artists = kotlinx.serialization.json.JsonArray(track.artists.map { kotlinx.serialization.json.JsonPrimitive(it.name) })
        NativeEngine.registerTrackMetadataNative(id, track.name, artists.toString(), track.durationMs, track.isrc)
        val (_, info) = AudioSourceRegistry.streamChain().resolveStreamUrl(track, TrackRef.youtubeVideoIdOf(id)).getOrThrow()
        val part = dir.child(safeFileName(id) + ".part")
        try {
            fetcher.fetchTo(info.uri, part, null) {}
            val target = dir.child(safeFileName(id) + "." + audioExtensionOf(part.readHeadBytes(16), info.mimeType.orEmpty()))
            if (target.fileExists()) target.deleteFile()
            val bytes = part.byteSize()
            if (!part.renameToFile(target)) return null
            Log.i(TAG, "kept $id (${bytes / 1024} KB) in ${target.fullPath}")
            return Kept(id, target.fileName, bytes, currentTimeMillis(), info.loudnessDb)
        } finally {
            if (part.fileExists()) part.deleteFile()
        }
    }
}