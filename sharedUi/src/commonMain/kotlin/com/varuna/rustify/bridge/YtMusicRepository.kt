package com.varuna.rustify.bridge


import androidx.compose.runtime.mutableStateListOf
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.LatestWrite
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked
import com.varuna.rustify.util.optInt
import com.varuna.rustify.util.optLong
import com.varuna.rustify.util.optString
import com.varuna.rustify.util.parseArray
import com.varuna.rustify.util.parseObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import com.varuna.rustify.platform.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * YouTube Music repository. Persists saved YTM favorites, playlists, albums and artists locally in
 * `filesDir/ytm_library.json`. Live data resolution (search, browsing) is performed via JNI through
 * [NativeEngine].
 */
/**
 * The [YtmTrack] a "ytm:" track came from, for YouTube Music's own playlists; null for any other
 * kind. The inverse of [YtmTrack.toFullTrack], over [TrackRef] rather than the prefix.
 */
fun ytmTrackOf(track: FullTrack): YtmTrack? {
    val ref = TrackRef.parse(track.id) as? TrackRef.Ytm ?: return null
    return YtmTrack(
        videoId = ref.videoId,
        title = track.name,
        artists = track.artists.map { YtmArtistRef(it.id, it.name) },
        durationSec = track.durationMs / 1000,
        thumbnailUrl = track.album?.images?.firstOrNull()?.url.orEmpty(),
        isExplicit = track.explicit
    )
}

/**
 * The song a YouTube Music link names. The link carries only its id, so the rest is asked for; with no
 * answer within a few seconds (the core's limit) it plays all the same, under the service's name.
 */
suspend fun ytmLinkedTrack(videoId: String): FullTrack {
    val found = try {
        CoreRequests.ytmTrack(videoId)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    return found?.takeIf { it.title.isNotBlank() }?.toFullTrack() ?: FullTrack(
        id = "ytm:$videoId", name = "YouTube Music",
        externalUri = "https://music.youtube.com/watch?v=$videoId",
        explicit = false, durationMs = 0, isrc = "",
        artists = emptyList(), album = null
    )
}

class YtMusicRepository(private val filesDir: AppFile) {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val libFile get() = filesDir.child("ytm_library.json")

    // The library state is SHARED across all instances (the app creates several and the Android Auto
    // service creates its own). If each had its own list, a favorite added in the app would not show
    // up in the car (each instance would load its own JSON snapshot and never notice). By sharing the
    // lists, any instance sees changes instantly.
    val favorites  = State.favorites
    val playlists  = State.playlists
    val savedAlbums  = State.savedAlbums
    val savedArtists = State.savedArtists

    init {
        State.lock.locked {
            if (!State.loaded) { State.loaded = true; scope.launch { loadLibrary() } }
        }
    }

    companion object {
        private object State {
            val favorites  = mutableStateListOf<YtmTrack>()
            val playlists  = mutableStateListOf<YtmLocalPlaylist>()
            val savedAlbums  = mutableStateListOf<YtmAlbumSlim>()
            val savedArtists = mutableStateListOf<YtmArtistRef>()
            val home = androidx.compose.runtime.mutableStateOf<YtmHome?>(null)
            val homeLoadingState = androidx.compose.runtime.mutableStateOf(false)
            val homeErrorState = androidx.compose.runtime.mutableStateOf(false)
            val lock = Lock()
            var file: LatestWrite? = null
            @Volatile var homeFetchedAt = 0L
            @Volatile var homeLoading = false
            @Volatile var loaded = false
        }

        const val HOME_FILE = "ytm_home_v2.json"

        /** Forces the next [ensureHome] to reload (e.g. after YTM account sign-in/sign-out). */
        fun invalidateHomeCache(clear: Boolean = false) {
            State.homeFetchedAt = 0L
            State.homeErrorState.value = false
            if (clear) State.home.value = null
        }
    }

    fun reloadLibrary() { scope.launch { loadLibrary(); LibraryChanges.notifyChanged() } }

    private suspend fun loadLibrary() = withContext(Dispatchers.IO) {
        runCatching {
            val json = parseObject(libFile.readTextOrNull() ?: return@withContext)
            withContext(Dispatchers.Main) {
                favorites.clear(); favorites.addAll(wireList<YtmTrack>(json["favorites"]))
                playlists.clear(); playlists.addAll(wireList<YtmLocalPlaylist>(json["playlists"]))
                savedAlbums.clear(); savedAlbums.addAll(wireList<YtmAlbumSlim>(json["savedAlbums"]))
                savedArtists.clear(); savedArtists.addAll(wireList<YtmArtistRef>(json["savedArtists"]))
            }
        }
    }

    /** One for every instance, as the lists are. */
    private fun saveLibrary() {
        State.lock.locked {
            State.file ?: LatestWrite(scope, "the YouTube Music library") { libFile.writeTextAtomically(libraryJson()) }.also { State.file = it }
        }.save()
    }

    fun isFavorite(videoId: String) = favorites.any { it.videoId == videoId } || YtmAccountSession.likes(videoId)

    // The device's and, with an account connected, the account's: each song once, oldest like first,
    // as the device's own list is.
    val allFavorites: List<YtmTrack>
        get() {
            val account = YtmAccountSession.library.tracks
            if (account.isEmpty()) return favorites.toList()
            val here = favorites.mapTo(HashSet()) { it.videoId }
            return account.asReversed().filter { it.videoId !in here } + favorites
        }
    val allAlbums: List<YtmAlbumSlim>
        get() = (savedAlbums + YtmAccountSession.library.albums).distinctBy { it.browseId }
    val allArtists: List<YtmArtistRef>
        get() = (savedArtists + YtmAccountSession.library.artists.map { YtmArtistRef(it.id, it.name) }).distinctBy { it.id }

    /** Likes or unlikes [track] here, and in the account when one is connected. */
    fun toggleFavorite(track: YtmTrack) {
        val liked = !isFavorite(track.videoId)
        if (liked) favorites.add(track) else favorites.removeAll { it.videoId == track.videoId }
        YtmAccountSession.setLiked(track, liked)
        saveLibrary()
        LibraryChanges.notifyChanged()
    }

    /** Adds what is not there yet, in one write; answers how much that was. */
    fun keep(tracks: List<YtmTrack>, albums: List<YtmAlbumSlim>, artists: List<YtmArtistRef>): Int {
        val newTracks = tracks.asReversed().filter { t -> favorites.none { it.videoId == t.videoId } }
        val newAlbums = albums.filterNot { isAlbumSaved(it.browseId) }
        val newArtists = artists.filterNot { isArtistSaved(it.id) }
        favorites.addAll(newTracks)
        savedAlbums.addAll(newAlbums)
        savedArtists.addAll(newArtists)
        saveLibrary()
        LibraryChanges.notifyChanged()
        return newTracks.size + newAlbums.size + newArtists.size
    }

    // Kotlin's Uuid prints as java.util.UUID did: 36 lowercase characters, version 4.
    @OptIn(ExperimentalUuidApi::class)
    fun createPlaylist(name: String): YtmLocalPlaylist {
        val pl = YtmLocalPlaylist(localId = "ytmpl:${Uuid.random()}", name = name, items = emptyList(), createdAt = currentTimeMillis(), updatedAt = currentTimeMillis())
        playlists.add(pl)
        saveLibrary()
        LibraryChanges.notifyChanged()
        return pl
    }

    /** Adds what the playlist does not have yet, in one write; answers how many songs that was. */
    fun addAllToPlaylist(localId: String, tracks: List<YtmTrack>): Int {
        val i = playlists.indexOfFirst { it.localId == localId }.takeIf { it >= 0 } ?: return 0
        val had = playlists[i].items.mapTo(HashSet()) { it.videoId }
        val new = tracks.filter { had.add(it.videoId) }
        if (new.isEmpty()) return 0
        playlists[i] = playlists[i].copy(items = playlists[i].items + new, updatedAt = currentTimeMillis())
        saveLibrary()
        LibraryChanges.notifyChanged()
        return new.size
    }

    fun addToPlaylist(localId: String, track: YtmTrack): Boolean = addAllToPlaylist(localId, listOf(track)) > 0

    fun deletePlaylist(localId: String) { playlists.removeAll { it.localId == localId }; saveLibrary(); LibraryChanges.notifyChanged() }

    fun isAlbumSaved(browseId: String) = savedAlbums.any { it.browseId == browseId }
    fun toggleSavedAlbum(album: YtmAlbumSlim) {
        val idx = savedAlbums.indexOfFirst { it.browseId == album.browseId }
        if (idx >= 0) savedAlbums.removeAt(idx) else savedAlbums.add(album)
        saveLibrary()
        LibraryChanges.notifyChanged()
    }

    fun isArtistSaved(channelId: String) = savedArtists.any { it.id == channelId }
    fun toggleSavedArtist(artist: YtmArtistRef) {
        val idx = savedArtists.indexOfFirst { it.id == artist.id }
        if (idx >= 0) savedArtists.removeAt(idx) else savedArtists.add(artist)
        saveLibrary()
        LibraryChanges.notifyChanged()
    }

    // All native calls are wrapped in try/catch: a malformed / non-JSON payload from the
    // JNI layer must degrade to an empty result (never crash the UI).
    private val emptyResults = YtmSearchResults(emptyList(), emptyList(), emptyList(), emptyList())

    suspend fun search(query: String): YtmSearchResults = withContext(Dispatchers.IO) {
        runCatching {
            decodeWire<YtmSearchResults>(NativeEngine.searchYtMusic(query))
        }.getOrDefault(emptyResults)
    }

    /** Search via the YouTube scraper (general YouTube, includes unofficial/covers). */
    suspend fun searchScraper(query: String): YtmSearchResults = withContext(Dispatchers.IO) {
        runCatching {
            val raw = NativeEngine.searchYouTube(query)
            // The scraper returns a plain JSON array: [{id, title, author, duration_sec, thumbnail_url}]
            val data = parseArray(raw)
            val tracks = data.map { element ->
                val o = element as JsonObject
                YtmTrack(
                    videoId = o["id"].optString(),
                    title = o["title"].optString(),
                    artists = listOf(YtmArtistRef("", o["author"].optString())),
                    albumId = null,
                    durationSec = o["duration_sec"].optInt(),
                    thumbnailUrl = maximiseThumbnail(o["thumbnail_url"].optString())
                )
            }
            YtmSearchResults(tracks, emptyList(), emptyList(), emptyList())
        }.getOrDefault(emptyResults)
    }

    suspend fun getAlbum(browseId: String): YtmAlbum? = withContext(Dispatchers.IO) {
        runCatching {
            val json = NativeEngine.getYtmAlbum(browseId)
            if (json == "null" || json.isBlank()) null else decodeWire<YtmAlbum>(json)
        }.getOrNull()
    }

    suspend fun getArtist(channelId: String): YtmArtist? = withContext(Dispatchers.IO) {
        runCatching {
            val json = NativeEngine.getYtmArtist(channelId)
            if (json == "null" || json.isBlank()) null else decodeWire<YtmArtist>(json)
        }.getOrNull()
    }

    suspend fun getPlaylist(playlistId: String): YtmPlaylist? = withContext(Dispatchers.IO) {
        // One of the account's may be private: only the account can read it.
        if (YtmAccountSession.playlist(playlistId) != null) YtmAccountSession.songsOf(playlistId)?.let { return@withContext it }
        runCatching {
            val json = NativeEngine.getYtmPlaylist(playlistId)
            if (json == "null" || json.isBlank()) null else decodeWire<YtmPlaylist>(json)
        }.getOrNull()
    }

    // ── Home (5.8) ─────────────────────────────────────────────────────────────────────────────────
    //
    // YouTube Music's own home, as the core reads it (`ytmusic::ytm_home`): mood chips, quick picks
    // from what you played, charts, new releases. It replaced a dozen searches run from here, one per
    // row. The last one is kept on disk and shown at once; a stale one is refreshed behind it.
    private val homeFile get() = filesDir.child(HOME_FILE)
    private val homeTtlMs = 3 * 60 * 60 * 1000L // 3 h: the quick picks follow what you play

    /** The home being shown, or null before the first one arrives. */
    val home: YtmHome? get() = State.home.value
    val isHomeLoading: Boolean get() = State.homeLoadingState.value
    val homeLoadFailed: Boolean get() = State.homeErrorState.value

    /**
     * Shows the cached home at once and fetches a new one when there is none, it is older than the
     * TTL, or [force]. [seeds] are recent video ids, newest first, for the quick picks.
     */
    suspend fun ensureHome(seeds: List<String>, force: Boolean = false) = withContext(Dispatchers.IO) {
        if (State.home.value == null) loadHomeCache()
        val fresh = currentTimeMillis() - State.homeFetchedAt < homeTtlMs
        if (!force && State.home.value != null && fresh) return@withContext
        if (State.homeLoading) return@withContext
        State.homeLoading = true
        withContext(Dispatchers.Main) {
            State.homeLoadingState.value = true
            if (force) State.homeErrorState.value = false
        }
        try {
            val seedsJson = RustifyJson.encodeToString(ListSerializer(String.serializer()), seeds.distinct().take(3))
            val json = NativeEngine.getYtmHome(seedsJson)
            val fetched = runCatching { decodeWire<YtmHome>(json) }.getOrNull()
            // An empty answer (offline, every request timed out) does not replace a home that has shelves.
            if (fetched != null && fetched.shelves.isNotEmpty()) {
                val now = currentTimeMillis()
                withContext(Dispatchers.Main) {
                    State.home.value = fetched
                    State.homeErrorState.value = false
                }
                State.homeFetchedAt = now
                runCatching {
                    homeFile.writeTextAtomically(
                        buildJsonObject { put("fetchedAt", now); put("home", RustifyJson.parseToJsonElement(json)) }.toString()
                    )
                }
            } else {
                withContext(Dispatchers.Main) { State.homeErrorState.value = true }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            withContext(Dispatchers.Main) { State.homeErrorState.value = true }
        } finally {
            State.homeLoading = false
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { State.homeLoadingState.value = false }
        }
    }

    private suspend fun loadHomeCache() = withContext(Dispatchers.IO) {
        runCatching {
            val json = parseObject(homeFile.readTextOrNull() ?: return@withContext)
            val cached = decodeWire<YtmHome>(json["home"].toString())
            withContext(Dispatchers.Main) { if (State.home.value == null) State.home.value = cached }
            State.homeFetchedAt = json["fetchedAt"].optLong(0L)
        }
    }

    /** A mood or genre opened from its chip; null when YouTube Music did not answer. */
    suspend fun genre(id: String): YtmGenre? = withContext(Dispatchers.IO) {
        runCatching {
            val json = NativeEngine.getYtmGenre(id)
            if (json == "null" || json.isBlank()) null else decodeWire<YtmGenre>(json)
        }.getOrNull()
    }

    /** Serialize the whole local library to JSON (for export). */
    fun exportJson(): String = libraryJson()

    /** `ytm_library.json`: what [saveLibrary] writes and [exportJson] hands out. */
    private fun libraryJson(): String = buildJsonObject {
        put("version", 1)
        put("favorites",   wire(favorites.toList()))
        put("playlists",   wire(playlists.toList()))
        put("savedAlbums", wire(savedAlbums.toList()))
        put("savedArtists",wire(savedArtists.toList()))
    }.toString()

    // The library's lists in their wire form, as the org.json helpers built them: through the
    // generated encoder and decoder, element for element.
    private inline fun <reified T> wire(values: List<T>): JsonElement = RustifyJson.parseToJsonElement(encodeWireString(values))

    private inline fun <reified T> wireList(element: JsonElement?): List<T> =
        if (element is JsonArray) decodeWire(element.toString()) else emptyList()
}
