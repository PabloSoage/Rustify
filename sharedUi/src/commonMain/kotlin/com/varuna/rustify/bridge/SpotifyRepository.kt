@file:Suppress("SpellCheckingInspection")

package com.varuna.rustify.bridge

import kotlinx.coroutines.cancelAndJoin
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileExists
import com.varuna.rustify.ui.fullPath
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.LatestWrite
import com.varuna.rustify.util.LockedMap
import com.varuna.rustify.util.optString
import com.varuna.rustify.util.parseArray
import com.varuna.rustify.util.parseObject
import com.varuna.rustify.util.retrying
import kotlinx.coroutines.Dispatchers
import com.varuna.rustify.platform.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

// SpotifyEngineException lives in the shared module (bridge/SpotifyEngineException.kt) since 5.x:
// util/Retry.kt classifies it and moved there with it. Same package, so nothing here imports it.

/**
 * High-level abstraction layer over the Rust Spotify engine.
 * Handles:
 * - Calling NativeEngine functions on Dispatchers.IO
 * - Parsing JSON responses into Kotlin data classes
 * - Detecting error responses from the engine and throwing SpotifyEngineException
 * - Persisting the sp_dc cookie in SharedPreferences for session restoration
 * - Auto-restoring sessions on app startup
 *
 * Usage:
 *   val repo = SpotifyRepository(platform, scanner)
 *   val result = repo.login(spDcCookie)
 *   val tracks = repo.getSavedTracks(20, 0)
 */
@Suppress("unused", "MemberVisibilityCanBePrivate")
class SpotifyRepository(platform: AppPlatform, scanner: LocalMusicScanner) : LocalLibrary(platform, scanner) {
    companion object {
        private const val PREFS_NAME = "rustify_spotify_prefs"
        private const val KEY_SP_DC = "sp_dc_cookie"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_EXPIRATION = "expiration_timestamp"
        private const val KEY_PENDING = "pending_library"

        /** Between tries at telling Spotify what waits: a minute, then twice as long each time, up to this. */
        private const val LONGEST_WAIT_MS = 15 * 60_000L

        /**
         * How much life a stored token needs before [ensureSession] will trust it without
         * refreshing. Deliberately longer than the engine's own 30 s refusal margin, so this side is
         * never the more optimistic of the two.
         */
        private const val SESSION_MARGIN_MS = 60_000L

        /** How long the start's other work waits for Home at most: with no connection it must still run. */
        private const val HOME_FIRST_MS = 8_000L

        @Volatile
        // internal (not private): the Android Auto MediaLibrarySession (RustifyForegroundService)
        // reads the live repo to build its browsable tree.
        var instance: SpotifyRepository? = null

        // Local music bridge: temporary storage for local album/artist tracks
        // Used to pass local track data to AlbumScreen/ArtistScreen without API calls
        val localAlbumTracks = mutableMapOf<String, List<FullTrack>>()
        val localArtistTracks = mutableMapOf<String, List<FullTrack>>()
        // App-lifetime cache of already-loaded Spotify Album/Artist data, so the screen does not have to
        // reload (spinner) when it is recreated after opening/closing the miniplayer.
        val albumTracksCache: MutableMap<String, List<FullTrack>> = LockedMap()
        val artistTopTracksCache: MutableMap<String, List<FullTrack>> = LockedMap()
        val artistAlbumsCache: MutableMap<String, List<SimpleAlbum>> = LockedMap()
        // Cache of resolved tracks for a local playlist (same pattern as localAlbumTracks). Accessed from
        // the main thread (UI: PlaylistScreen/LibraryScreen) and from IO, so every call holds a lock
        // to avoid races when reading/writing/clearing the map concurrently.
        val localPlaylistTracksCache: MutableMap<String, List<FullTrack>> = LockedMap()
    }

    private val prefs = platform.prefs(PREFS_NAME)
    private val likedTrackIds = mutableStateMapOf<String, Boolean>()

    private val pending = PendingLibrary(prefs.getString(KEY_PENDING)) { prefs.putString(KEY_PENDING, it) }
    private val telling = Mutex()
    private var tryAgain: kotlinx.coroutines.Job? = null

    /** Home's sections as they last loaded, for a start with no network. Personal: cleared on logout. */
    private val homeCacheFile = platform.filesDir.child("home_browse_cache.json")

    val likedTracks = androidx.compose.runtime.mutableStateListOf<FullTrack>()
    var isSyncingLikedTracks by mutableStateOf(false)
        private set

    // Spotify playlist tracks cached at the repository level (like likedTracks): they survive screen
    // recreation (e.g. opening/closing the miniplayer) and ALL pages are loaded in the background. So
    // returning to a playlist neither re-waits on the spinner nor "jumps" to track 50 because the rest
    // had not loaded yet.
    private val spotifyPlaylistTracks = mutableStateMapOf<String, androidx.compose.runtime.snapshots.SnapshotStateList<FullTrack>>()
    /** The ones read whole from Spotify in this run; the rest are what was kept, and are read again. */
    private val playlistsRead = mutableSetOf<String>()
    private val keptLists = KeptLists(platform.filesDir.child("kept_lists"))
    private val spotifyPlaylistJobs = mutableMapOf<String, kotlinx.coroutines.Job>()
    // Observable (Compose) so the spinner turns off by itself once loading finishes.
    private val spotifyPlaylistLoading = mutableStateMapOf<String, Boolean>()

    /** Live (observable) list of a Spotify playlist's tracks; filled in the background. */
    fun playlistTracksLive(id: String): androidx.compose.runtime.snapshots.SnapshotStateList<FullTrack> =
        spotifyPlaylistTracks.getOrPut(id) { androidx.compose.runtime.mutableStateListOf() }

    /** Whether this playlist is currently loading (to choose spinner vs "no songs"). */
    fun isPlaylistLoading(id: String): Boolean = spotifyPlaylistLoading[id] == true

    /**
     * Loads ALL pages of a Spotify playlist in the background (100 per page) into
     * [playlistTracksLive]. What was kept of it is shown meanwhile, and stays when Spotify cannot be
     * reached. Idempotent once read whole, unless [force] is set.
     */
    fun loadFullPlaylist(id: String, force: Boolean = false) {
        if (PlaylistRef.isLocal(id)) return
        val before = spotifyPlaylistJobs[id]?.takeIf { it.isActive }
        if (!force && (before != null || id in playlistsRead)) return
        val list = playlistTracksLive(id)
        spotifyPlaylistLoading[id] = true
        spotifyPlaylistJobs[id] = repositoryScope.launch {
            // One under way may have read pages from before the change that asks for this one.
            before?.cancelAndJoin()
            spotifyPlaylistLoading[id] = true
            try {
                if (list.isEmpty()) list.addAll(withContext(Dispatchers.IO) { keptLists.read(KeptLists.Kind.PLAYLIST, id) })
                val growing = list.isEmpty()
                val read = ArrayList<FullTrack>()
                while (true) {
                    val resp = getPlaylistTracks(id, limit = 100, offset = read.size)
                    if (resp.items.isEmpty()) break
                    read.addAll(resp.items)
                    if (growing) list.addAll(resp.items)
                    if (!resp.hasMore) break
                }
                if (list.toList() != read) {
                    list.clear()
                    list.addAll(read)
                }
                playlistsRead.add(id)
                withContext(Dispatchers.IO) { keptLists.write(KeptLists.Kind.PLAYLIST, id, read) }
                ListHistory.note(platform.filesDir, id, read)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep whatever was loaded; the spinner turns off anyway in finally.
            } finally {
                spotifyPlaylistLoading[id] = false
            }
        }
    }

    // An artist's "all tracks": their whole discography (albums + singles), in release order (most
    // recent first), deduplicated by name+artist. Live list + background loading.
    private val artistAllTracks = mutableStateMapOf<String, androidx.compose.runtime.snapshots.SnapshotStateList<FullTrack>>()
    private val artistAllJobs = mutableMapOf<String, kotlinx.coroutines.Job>()
    private val artistAllLoading = mutableStateMapOf<String, Boolean>()

    fun artistAllTracksLive(id: String): androidx.compose.runtime.snapshots.SnapshotStateList<FullTrack> =
        artistAllTracks.getOrPut(id) { androidx.compose.runtime.mutableStateListOf() }

    fun isArtistAllLoading(id: String): Boolean = artistAllLoading[id] == true

    fun loadArtistAllTracks(id: String, force: Boolean = false) {
        if (artistAllJobs[id]?.isActive == true) return
        val list = artistAllTracksLive(id)
        if (list.isNotEmpty() && !force) return
        artistAllLoading[id] = true
        artistAllJobs[id] = repositoryScope.launch {
            try {
                if (force) list.clear()
                // 1) All of the artist's albums/singles (paginated).
                val albums = ArrayList<SimpleAlbum>()
                var offset = 0
                while (true) {
                    val resp = getArtistAlbums(id, limit = 50, offset = offset)
                    if (resp.items.isEmpty()) break
                    albums.addAll(resp.items)
                    offset += resp.items.size
                    if (!resp.hasMore) break
                }
                // 2) Release order (most recent first).
                val ordered = albums.sortedByDescending { it.releaseDate ?: "" }
                // 3) Tracks of each album in order, deduplicated by name+artist, enriched with the
                //    album cover so artwork shows up in the list.
                val seen = HashSet<String>()
                for (al in ordered) {
                    val tr = runCatching { getAlbumTracks(al.id, limit = 50, offset = 0).items }.getOrDefault(emptyList())
                    for (t in tr) {
                        val key = (t.name + "|" + t.artists.joinToString { it.name }).lowercase()
                        if (seen.add(key)) list.add(if (t.album == null) t.copy(album = al) else t)
                    }
                }
            } catch (_: Exception) {
            } finally {
                artistAllLoading[id] = false
            }
        }
    }

    val savedPlaylists = androidx.compose.runtime.mutableStateListOf<SimplePlaylist>()
    var isSyncingPlaylists by mutableStateOf(false)
        private set

    val savedAlbums = androidx.compose.runtime.mutableStateListOf<FullAlbum>()
    var isSyncingAlbums by mutableStateOf(false)
        private set

    val followedArtists = androidx.compose.runtime.mutableStateListOf<FullArtist>()
    var isSyncingArtists by mutableStateOf(false)
        private set

    private fun getLikedTracksCacheFile(): AppFile {
        return platform.filesDir.child("spotify_liked_tracks_cache.json")
    }

    /** Thousands of songs: it was written whole on the main thread at every tap on a heart. */
    private val likedTracksFile = LatestWrite(repositoryScope, "liked songs") {
        // Before the list is all in memory, what is there is its first page.
        likedTracksLoad?.join()
        getLikedTracksCacheFile().writeTextAtomically(LocalLibrary.encodeTracks(likedTracks.toList()))
    }
    private var likedTracksLoad: kotlinx.coroutines.Job? = null

    private fun loadLikedTracksFromCache() {
        val file = getLikedTracksCacheFile()
        if (!file.fileExists()) return
        likedTracksLoad = repositoryScope.launch(Dispatchers.IO) {
            try {
                val jsonStr = file.readTextOrNull() ?: return@launch
                val array = parseArray(jsonStr)

                // Fast path for first 50 items
                val initialBatchSize = kotlin.math.min(50, array.size)
                val initialTracks = mutableListOf<FullTrack>()
                for (i in 0 until initialBatchSize) {
                    initialTracks.add(decodeTrack(array[i]))
                }
                
                withContext(Dispatchers.Main) {
                    likedTracks.clear()
                    likedTracks.addAll(initialTracks)
                    initialTracks.forEach { track ->
                        track.id?.let { likedTrackIds[it] = true }
                    }
                }
                
                // Lazy load the rest in batches
                if (array.size > initialBatchSize) {
                    var currentIdx = initialBatchSize
                    while (currentIdx < array.size) {
                        val batchSize = kotlin.math.min(200, array.size - currentIdx)
                        val batchTracks = mutableListOf<FullTrack>()
                        for (i in 0 until batchSize) {
                            batchTracks.add(decodeTrack(array[currentIdx + i]))
                        }
                        
                        withContext(Dispatchers.Main) {
                            likedTracks.addAll(batchTracks)
                            batchTracks.forEach { track ->
                                track.id?.let { likedTrackIds[it] = true }
                            }
                        }
                        currentIdx += batchSize
                        delay(10.milliseconds) // Yield UI thread
                    }
                }
            } catch (e: Exception) {
                Log.w("SpotifyRepository", "the kept liked songs", e)
            }
        }
    }

    /**
     * Every liked song, for something that decides about the whole list (resuming it).
     *
     * Not [likedTracks]: that is filled in batches after start-up, so early on it holds the first 50.
     * The cache file has them all; with no cache, the list is synced first.
     */
    suspend fun getAllLikedTracks(): List<FullTrack> = withContext(Dispatchers.IO) {
        val cached = getLikedTracksCacheFile().takeIf { it.fileExists() }?.readTextOrNull()
            ?.let { runCatching { LocalLibrary.decodeTracks(it) }.getOrNull() }
        if (!cached.isNullOrEmpty()) return@withContext cached
        if (likedTracks.isEmpty() && isAuthenticated()) syncLikedTracks()
        withContext(Dispatchers.Main) { likedTracks.toList() }
    }

    private fun saveLikedTracksToCache() { likedTracksFile.save() }

    private var backgroundSync: kotlinx.coroutines.Job? = null

    /** Done once Home has asked for its sections, whatever came back. */
    private val homeAsked = kotlinx.coroutines.CompletableDeferred<Unit>()

    /**
     * What a start leaves for later: Home is what one waits for, and the library's pages and the web
     * player's scripts used to go out with it, over the same connection and processor. Without a session
     * there is no Home to wait for.
     */
    private suspend fun afterHome() {
        if (hasSavedSession()) kotlinx.coroutines.withTimeoutOrNull(HOME_FIRST_MS) { homeAsked.await() }
    }

    /** One full pass at a time: a second request while one runs would only repeat its pages. */
    fun triggerBackgroundSync() {
        if (backgroundSync?.isActive == true) return
        backgroundSync = repositoryScope.launch {
            afterHome()
            if (isAuthenticated()) {
                syncLikedTracks()
                syncPlaylists()
                syncAlbums()
                syncArtists()
            }
        }
    }

    suspend fun syncLikedTracks() {
        if (isSyncingLikedTracks) return
        withContext(Dispatchers.Main) {
            isSyncingLikedTracks = true
        }
        try {
            withContext(Dispatchers.IO) {
                if (waits(PendingLibrary.Kind.TRACK)) return@withContext
                val response = getSavedTracks(limit = 50, offset = 0)
                if (likedTracks.isEmpty()) {
                    fetchAllSavedTracks()
                    return@withContext
                }

                val cachedFirstTrackId = likedTracks.firstOrNull()?.id
                val newFirstTrackId = response.items.firstOrNull()?.id

                if (cachedFirstTrackId == newFirstTrackId) {
                    if (response.total == likedTracks.size) {
                        return@withContext
                    } else {
                        fetchAllSavedTracks()
                        return@withContext
                    }
                }

                val newTracks = mutableListOf<FullTrack>()
                var currentOffset = 0
                var hasMore = true
                var foundMatchInCache = false

                while (hasMore) {
                    val page = getSavedTracks(limit = 50, offset = currentOffset)
                    if (page.items.isEmpty()) {
                        break
                    }

                    for (item in page.items) {
                        if (item.id == cachedFirstTrackId) {
                            foundMatchInCache = true
                            break
                        }
                        newTracks.add(item)
                    }

                    if (foundMatchInCache) {
                        break
                    }

                    if (page.hasMore) {
                        currentOffset += page.items.size
                    } else {
                        hasMore = false
                    }
                }

                if (foundMatchInCache) {
                    withContext(Dispatchers.Main) {
                        likedTracks.addAll(0, newTracks)
                        newTracks.forEach { track ->
                            track.id?.let { likedTrackIds[it] = true }
                        }
                    }
                    // Something was taken out, or moved up, somewhere else: only the whole list says what.
                    if (likedTracks.size == response.total) saveLikedTracksToCache() else fetchAllSavedTracks()
                } else {
                    fetchAllSavedTracks()
                }
            }
        } catch (e: Exception) {
            Log.w("SpotifyRepository", "the liked songs could not be read", e)
        } finally {
            withContext(Dispatchers.Main) {
                isSyncingLikedTracks = false
            }
        }
    }

    private suspend fun fetchAllSavedTracks() = withContext(Dispatchers.IO) {
        val firstPage = getSavedTracks(limit = 50, offset = 0)
        val allTracks = mutableListOf<FullTrack>()
        allTracks.addAll(firstPage.items)

        withContext(Dispatchers.Main) {
            likedTracks.clear()
            likedTracks.addAll(allTracks)
            likedTrackIds.clear()
            allTracks.forEach { track ->
                track.id?.let { likedTrackIds[it] = true }
            }
        }

        val total = firstPage.total
        if (total > 50) {
            val offsets = (50 until total step 50).toList()
            val chunks = offsets.chunked(5) // Fetch in batches of 5 parallel requests to avoid 429
            for (chunk in chunks) {
                val pages = coroutineScope {
                    chunk.map { offset ->
                        async { getSavedTracks(limit = 50, offset = offset) }
                    }.awaitAll()
                }
                for (page in pages) {
                    allTracks.addAll(page.items)
                }

                // Update UI progressively
                withContext(Dispatchers.Main) {
                    likedTracks.clear()
                    likedTracks.addAll(allTracks)
                    allTracks.forEach { track ->
                        track.id?.let { likedTrackIds[it] = true }
                    }
                }
            }
        }
        saveLikedTracksToCache()
    }

    private suspend fun <T> loadLibraryItemsFromCache(
        cacheFile: AppFile,
        stateList: androidx.compose.runtime.snapshots.SnapshotStateList<T>,
        serializer: KSerializer<T>
    ) = withContext(Dispatchers.IO) {
        val text = cacheFile.readTextOrNull() ?: return@withContext
        try {
            val array = parseArray(text)
            val items = mutableListOf<T>()
            for (element in array) {
                items.add(RustifyJson.decodeFromString(serializer, element.jsonObjectOrThrow().toString()))
            }
            withContext(Dispatchers.Main) {
                stateList.clear()
                stateList.addAll(items)
            }
        } catch (e: Exception) { Log.w("SpotifyRepository", "a kept list", e) }
    }

    private suspend fun <T> syncLibraryItems(
        fetchItems: suspend (limit: Int, offset: Int) -> PaginatedResponse<T>,
        stateList: androidx.compose.runtime.snapshots.SnapshotStateList<T>,
        cacheFile: AppFile,
        serializer: KSerializer<T>,
        setSyncingFlag: (Boolean) -> Unit
    ) {
        setSyncingFlag(true)
        try {
            withContext(Dispatchers.IO) {
                val allItems = mutableListOf<T>()
                var offset = 0
                val limit = 50
                while (true) {
                    val page = fetchItems(limit, offset)
                    allItems.addAll(page.items)
                    val newOffset = page.nextOffset
                    if (page.hasMore && newOffset != null) {
                        // Use server-provided nextOffset to avoid infinite loop when
                        // client-side filtering discards items (e.g. PlaylistResponseWrapper filter)
                        if (newOffset <= offset) break  // safety: offset didn't advance
                        offset = newOffset
                    } else {
                        break
                    }
                }

                // Only replace cached data after a successful API call (VPN resilience).
                withContext(Dispatchers.Main) {
                    stateList.clear()
                    stateList.addAll(allItems)
                }

                cacheFile.writeTextAtomically(RustifyJson.encodeToString(ListSerializer(serializer), allItems))
            }
        } catch (e: Exception) {
            // API failed — keep existing cached data, don't clear the list.
            Log.w("SpotifyRepository", "Sync failed, keeping cached data: ${e.message}")
        } finally {
            withContext(Dispatchers.Main) { setSyncingFlag(false) }
        }
    }

    private suspend fun listsInFolders(): List<SimplePlaylist> = try {
        val folders = retrying(onAuthError = { ensureSession() }) { decodeCheckedWire<List<SavedFolder>>(NativeEngine.libraryFolders()) }
        withContext(Dispatchers.Main) {
            ListWays.load(platform.prefs())
            ListWays.fromSpotify(folders)
        }
        folders.flatMap { it.playlists }.distinctBy { it.id }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("SpotifyRepository", "folders not read, the ones there were stay: ${e.message}")
        val there = ListWays.folders.filter { it.spotify }.flatMapTo(HashSet()) { it.lists + it.left }
        savedPlaylists.filter { it.id in there }
    }

    suspend fun syncPlaylists() {
        if (isSyncingPlaylists || waits(PendingLibrary.Kind.PLAYLIST)) return
        syncLibraryItems(
            fetchItems = { limit, offset ->
                val page = getSavedPlaylists(limit, offset)
                // Those in a folder of Spotify's are in none of its pages.
                if (page.hasMore) page else page.copy(items = page.items + listsInFolders())
            },
            stateList = savedPlaylists,
            cacheFile = platform.filesDir.child("spotify_saved_playlists_cache.json"),
            serializer = SimplePlaylist.serializer(),
            setSyncingFlag = { isSyncingPlaylists = it }
        )
    }

    suspend fun syncAlbums() {
        if (isSyncingAlbums || waits(PendingLibrary.Kind.ALBUM)) return
        syncLibraryItems(
            fetchItems = { limit, offset -> getSavedAlbums(limit, offset) },
            stateList = savedAlbums,
            cacheFile = platform.filesDir.child("spotify_saved_albums_cache.json"),
            serializer = FullAlbum.serializer(),
            setSyncingFlag = { isSyncingAlbums = it }
        )
    }

    suspend fun syncArtists() {
        if (isSyncingArtists || waits(PendingLibrary.Kind.ARTIST)) return
        syncLibraryItems(
            fetchItems = { limit, offset -> getFollowedArtists(limit, offset) },
            stateList = followedArtists,
            cacheFile = platform.filesDir.child("spotify_followed_artists_cache.json"),
            serializer = FullArtist.serializer(),
            setSyncingFlag = { isSyncingArtists = it }
        )
    }

    fun likedIds(): List<String> = likedTrackIds.filterValues { it }.keys.toList()

    fun isTrackLiked(id: String): Boolean = likedTrackIds[id] == true

    init {
        instance = this

        val cacheDirPath = platform.filesDir.fullPath

        // Load cache and trigger background sync
        repositoryScope.launch {
            // Pointing the Spotify client at its cache directory reads the stored GQL hashes off
            // disk, synchronously, inside the JNI call. This is a repository constructed from a
            // composable, so until 3.1 that file read happened on the main thread on every launch.
            NativeEngine.initSpotifyCacheDir(cacheDirPath)
            // After it: with the hashes on disk read, it only checks that they are still the current ones.
            launch {
                afterHome()
                NativeEngine.warmupSpotifyHashesNative()
            }

            withContext(Dispatchers.IO) {
                loadLikedTracksFromCache()
                loadLocalLibrary()
                loadLibraryItemsFromCache(platform.filesDir.child("spotify_saved_playlists_cache.json"), savedPlaylists, SimplePlaylist.serializer())
                loadLibraryItemsFromCache(platform.filesDir.child("spotify_saved_albums_cache.json"), savedAlbums, FullAlbum.serializer())
                loadLibraryItemsFromCache(platform.filesDir.child("spotify_followed_artists_cache.json"), followedArtists, FullArtist.serializer())
            }
            if (isAuthenticated()) {
                triggerBackgroundSync()
                backgroundSync?.join()
            }
            scanLocalMusic()
        }
    }

    // =========================================================================
    // INTERNAL HELPERS
    // =========================================================================

    /**
     * Decode an engine answer into [T], refusing a failure envelope on the way.
     *
     * A failure is `{"success": false, "error": "...", "kind": "..."}` and becomes a
     * [SpotifyEngineException] rather than a parse of nonsense. The `kind` travels with it: dropping
     * it here was the whole reason the retry policy had to reconstruct the shape of the failure by
     * matching substrings of the message.
     *
     * One parse, and the payload is then built by the generated decoder instead of being walked
     * field by field — see `SpotifyModels.kt`. An array answer is not an envelope and never throws
     * here, which is what the old `checkForErrorArray` existed to say.
     */
    private inline fun <reified T> decodeChecked(json: String): T {
        val element = RustifyJson.parseToJsonElement(json)
        val obj = element as? JsonObject
        if (obj != null && obj["success"]?.jsonPrimitive?.booleanOrNull == false) {
            throw SpotifyEngineException(
                obj["error"]?.jsonPrimitive?.contentOrNull ?: "Unknown engine error",
                obj["kind"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            )
        }
        return RustifyJson.decodeFromJsonElement(element)
    }

    // =========================================================================
    // AUTHENTICATION
    // =========================================================================

    /**
     * Login with a sp_dc cookie intercepted from the WebView.
     * Persists the cookie for future session restoration.
     */
    suspend fun login(spDcCookie: String): LoginResult = withContext(Dispatchers.IO) {
        val json = NativeEngine.loginSpotify(spDcCookie)
        val result = decodeWire<LoginResult>(json)
        if (result.success) {
            prefs.putString(KEY_SP_DC, spDcCookie)
            prefs.putString(KEY_ACCESS_TOKEN, result.accessToken)
            prefs.putLong(KEY_EXPIRATION, result.expiration ?: 0L)
            triggerBackgroundSync()
        }
        result
    }

    /**
     * Logout: clears Rust state and persisted cookie/tokens. Preserves developer settings.
     */
    suspend fun logout() = withContext(Dispatchers.IO) {
        NativeEngine.logoutSpotifyNative()
        prefs.remove(KEY_SP_DC)
        prefs.remove(KEY_ACCESS_TOKEN)
        prefs.remove(KEY_EXPIRATION)
        // Home is personal; the next account must not start on the previous one's.
        homeCacheFile.deleteFile()
        keptLists.clear()
        tryAgain?.cancel()
        pending.clear()
    }

    /**
     * Check if user is currently authenticated with a valid token.
     */
    fun isAuthenticated(): Boolean = NativeEngine.isSpotifyAuthenticatedNative()

    /**
     * Recover a hot Spotify session in-memory (token expired mid-session).
     * Re-runs the native restore flow without wiping credentials on transient network errors.
     * Safe to call from any coroutine; returns true if the session is (now) valid.
     *
     * The margin is the point. [isAuthenticated] asks the engine whether the token has expired, but
     * the engine refuses to *hand one out* for the last thirty seconds before it does — deliberately,
     * so a request that is valid when it is built is still valid when it lands. Those two rules
     * disagree for half a minute in every hour, and in that window the old short-circuit answered
     * "already fine" to a call that had just been refused for being too old, so all three retries
     * went back to the same wall. Checking a full minute of remaining life means this side is never
     * more optimistic than the engine is.
     */
    suspend fun ensureSession(): Boolean = withContext(Dispatchers.IO) {
        val expiration = prefs.getLong(KEY_EXPIRATION, 0L)
        if (NativeEngine.isSpotifyAuthenticatedNative() &&
            currentTimeMillis() + SESSION_MARGIN_MS < expiration
        ) return@withContext true
        val savedCookie = prefs.getString(KEY_SP_DC) ?: ""
        if (savedCookie.isEmpty()) return@withContext false
        // A renewal, not a sign-in: the library did not change because the token aged.
        val result = restoreSession(syncLibrary = false) ?: return@withContext false
        result.success
    }

    /**
     * Attempt to restore a previous session from the saved sp_dc cookie.
     * Call this on app startup to auto-login.
     * @return LoginResult if a saved cookie exists, null if no saved session.
     *
     * [syncLibrary] is false when [ensureSession] calls this to renew an expired token. That
     * happens about once an hour, from any request, the sync's own included, and each time it used
     * to fetch every page of likes, playlists, albums and artists again.
     */
    suspend fun restoreSession(syncLibrary: Boolean = true): LoginResult? = withContext(Dispatchers.IO) {
        val savedCookie = prefs.getString(KEY_SP_DC) ?: ""
        val cachedToken = prefs.getString(KEY_ACCESS_TOKEN) ?: ""
        val cachedExp = prefs.getLong(KEY_EXPIRATION, 0L)
        
        if (savedCookie.isEmpty()) {
            return@withContext null
        }
        
        val json = try {
            NativeEngine.restoreSpotifySession(savedCookie, cachedToken, cachedExp)
        } catch (e: Exception) {
            Log.w("SpotifyRepository", "restoreSession native threw: ${e.message}")
            return@withContext LoginResult(success = false, user = null, error = e.message,
                accessToken = null, expiration = null)
        }
        val result = decodeWire<LoginResult>(json)
        if (result.success) {
            prefs.putString(KEY_ACCESS_TOKEN, result.accessToken)
            prefs.putLong(KEY_EXPIRATION, result.expiration ?: 0L)
            if (syncLibrary) triggerBackgroundSync()
        } else {
            // Only wipe credentials when the failure is NOT a transient network problem.
            // A network blip — or a rate limit — while restoring must not log the user out.
            //
            // This asks the engine what kind of failure it was rather than fabricating an exception
            // in order to read its message back. Worth being exact about, because the answer decides
            // whether the user's credentials are deleted: a reworded message used to be able to turn
            // "the wifi dropped" into "log them out".
            val errKind = com.varuna.rustify.util.errorKindOf(result.kind, result.error)
            if (errKind != com.varuna.rustify.util.ErrorKind.TRANSIENT &&
                errKind != com.varuna.rustify.util.ErrorKind.RATE_LIMITED
            ) {
                prefs.remove(KEY_SP_DC)
                prefs.remove(KEY_ACCESS_TOKEN)
                prefs.remove(KEY_EXPIRATION)
            }
        }
        result
    }

    /**
     * Refresh the access token.
     */
    suspend fun refreshToken(): OperationResult = withContext(Dispatchers.IO) {
        val json = NativeEngine.refreshSpotifyToken()
        decodeWire<OperationResult>(json)
    }

    /** The saved sp_dc cookie, for handing the session to the person's own server (ServerLink); null signed out. */
    fun linkableCookie(): String? = prefs.getString(KEY_SP_DC)?.takeIf { it.isNotBlank() }

    /**
     * Check if there's a saved session available (sp_dc cookie).
     */
    fun hasSavedSession(): Boolean = 
        prefs.getString(KEY_SP_DC) != null

    // =========================================================================
    // USER / LIBRARY
    // =========================================================================

    /**
     * Get the current authenticated user's profile.
     * @throws SpotifyEngineException on API errors (rate limit, auth, etc.)
     */
    suspend fun getMe(): SpotifyUser = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyMe()
            decodeChecked<SpotifyUser>(json)
        }
    }

    /** The account's last plays anywhere, into the listening history (`SpotifyPlays`). */
    suspend fun importRecentPlays(): com.varuna.rustify.metrics.PlayImportReport = withContext(Dispatchers.IO) {
        ensureSession()
        retrying(onAuthError = { ensureSession() }) { CoreRequests.spotifyRecentPlays() }
    }

    /**
     * Get the user's saved/liked tracks.
     * Returns FullTrack directly (GraphQL + REST batch approach).
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getSavedTracks(limit: Int = 20, offset: Int = 0): PaginatedResponse<FullTrack> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifySavedTracks(limit, offset)
            val paginated = decodeChecked<PaginatedResponse<FullTrack>>(json)
            withContext(Dispatchers.Main) {
                paginated.items.forEach { track ->
                    track.id?.let { id ->
                        likedTrackIds[id] = true
                    }
                }
            }
            paginated
        }
    }

    /** Likes a track, or takes the like back. It shows at once; Spotify is told now or when it can be. */
    suspend fun toggleLikeTrack(track: FullTrack): OperationResult {
        val id = track.id ?: return OperationResult(false, "Track ID is missing")
        return setLiked(listOf(track), !isTrackLiked(id))
    }

    /** The same for several at once: one request for every fifty. */
    suspend fun setLiked(tracks: List<FullTrack>, liked: Boolean): OperationResult = withContext(Dispatchers.IO) {
        likedTracksLoad?.join()
        withContext(Dispatchers.Main) {
            // "2026-11-04T10:20:30Z", whole seconds in UTC, as Spotify writes it: Instant prints no fraction when there is none.
            val now = Instant.fromEpochSeconds(currentTimeMillis().floorDiv(1000L)).toString()
            for (track in tracks) {
                val id = (TrackRef.parse(track.id) as? TrackRef.Spotify)?.id ?: continue
                if (isTrackLiked(id) == liked) continue
                likedTrackIds[id] = liked
                likedTracks.removeAll { it.id == id }
                if (liked) likedTracks.add(0, track.copy(addedAt = now))
                pending.note(PendingLibrary.Kind.TRACK, id, liked)
            }
            saveLikedTracksToCache()
            LibraryChanges.notifyChanged()
        }
        tellSpotify()
    }

    // --- Telling Spotify -----------------------------------------------------------------------

    /** Whether something of [kind] is still untold after trying: what Spotify answers now would undo it here. */
    private suspend fun waits(kind: PendingLibrary.Kind): Boolean {
        if (pending.has(kind)) tellSpotify()
        return pending.has(kind)
    }

    /**
     * Sends what waits, oldest first. No connection or no session is not a failure: it stays, and is tried again. Only a
     * plain refusal is, and then the change is undone here too.
     */
    private suspend fun tellSpotify(): OperationResult = telling.withLock {
        var refused: OperationResult? = null
        var most = Int.MAX_VALUE
        while (true) {
            val batch = pending.next(most) ?: break
            val said = tell(batch)
            when {
                said.success -> pending.settled(batch)
                said.kind != "permanent" -> { tryAgainLater(); break }
                // One of them is at fault, not all: one by one from here.
                batch.ids.size > 1 -> most = 1
                else -> { pending.settled(batch); undo(batch); refused = said }
            }
        }
        refused ?: OperationResult(success = true)
    }

    private suspend fun tell(batch: PendingLibrary.Batch): OperationResult = when (batch.kind) {
        PendingLibrary.Kind.TRACK -> if (batch.on) saveTracks(batch.ids) else unsaveTracks(batch.ids)
        PendingLibrary.Kind.ALBUM -> if (batch.on) saveAlbums(batch.ids) else unsaveAlbums(batch.ids)
        PendingLibrary.Kind.ARTIST -> if (batch.on) followArtists(batch.ids) else unfollowArtists(batch.ids)
        PendingLibrary.Kind.PLAYLIST -> if (batch.on) followPlaylist(batch.ids.first()) else unfollowPlaylist(batch.ids.first())
    }

    /** What was added goes; what was taken out comes back with the next sync, which reads the whole list. */
    private suspend fun undo(batch: PendingLibrary.Batch) = withContext(Dispatchers.Main) {
        when (batch.kind) {
            PendingLibrary.Kind.TRACK -> {
                batch.ids.forEach { likedTrackIds[it] = !batch.on }
                if (batch.on) likedTracks.removeAll { it.id in batch.ids }
                saveLikedTracksToCache()
            }
            PendingLibrary.Kind.ALBUM -> if (batch.on) savedAlbums.removeAll { it.id in batch.ids }
            PendingLibrary.Kind.ARTIST -> if (batch.on) followedArtists.removeAll { it.id in batch.ids }
            PendingLibrary.Kind.PLAYLIST -> if (batch.on) savedPlaylists.removeAll { it.id in batch.ids }
        }
        LibraryChanges.notifyChanged()
    }

    /** With no account there is nobody to tell: it waits for the sign-in, whose sync tells it. */
    private fun tryAgainLater() {
        if (tryAgain?.isActive == true || !hasSavedSession()) return
        tryAgain = repositoryScope.launch {
            var wait = 60_000L
            while (pending.next() != null && hasSavedSession()) {
                delay(wait.milliseconds)
                tellSpotify()
                wait = (wait * 2).coerceAtMost(LONGEST_WAIT_MS)
            }
        }
    }

    // --- Library follow/save toggles (reactive over the cached state lists) --------------------

    fun isAlbumSaved(id: String): Boolean = savedAlbums.any { it.id == id }
    fun isArtistFollowed(id: String): Boolean = followedArtists.any { it.id == id }
    fun isPlaylistFollowed(id: String): Boolean = savedPlaylists.any { it.id == id }

    /** Saves an album or takes it out: here at once, on Spotify when it can be told. */
    suspend fun toggleSaveAlbum(album: FullAlbum): OperationResult =
        toggleIn(savedAlbums, album, PendingLibrary.Kind.ALBUM, albumsFile) { it.id }

    suspend fun toggleFollowArtist(artist: FullArtist): OperationResult =
        toggleIn(followedArtists, artist, PendingLibrary.Kind.ARTIST, artistsFile) { it.id }

    suspend fun toggleFollowPlaylist(playlist: SimplePlaylist): OperationResult =
        toggleIn(savedPlaylists, playlist, PendingLibrary.Kind.PLAYLIST, playlistsFile) { it.id }

    private suspend fun <T> toggleIn(
        list: MutableList<T>, item: T, kind: PendingLibrary.Kind, file: LatestWrite, idOf: (T) -> String,
    ): OperationResult = withContext(Dispatchers.IO) {
        val id = idOf(item)
        withContext(Dispatchers.Main) {
            val had = list.removeAll { idOf(it) == id }
            if (!had) list.add(0, item)
            pending.note(kind, id, !had)
            file.save()
            LibraryChanges.notifyChanged()
        }
        tellSpotify()
    }

    private val albumsFile = libraryFile("saved albums", "spotify_saved_albums_cache.json", savedAlbums, FullAlbum.serializer())
    private val artistsFile = libraryFile("followed artists", "spotify_followed_artists_cache.json", followedArtists, FullArtist.serializer())
    private val playlistsFile = libraryFile("saved playlists", "spotify_saved_playlists_cache.json", savedPlaylists, SimplePlaylist.serializer())

    private fun <T> libraryFile(name: String, file: String, list: List<T>, serializer: KSerializer<T>) = LatestWrite(repositoryScope, name) {
        platform.filesDir.child(file).writeTextAtomically(RustifyJson.encodeToString(ListSerializer(serializer), list.toList()))
    }

    /**
     * Toggle like/unlike status for a track by ID (fallback).
     */
    suspend fun toggleLikeTrack(id: String): OperationResult = withContext(Dispatchers.IO) {
        val skeleton = FullTrack(
            id = id,
            name = "",
            externalUri = "",
            explicit = false,
            durationMs = 0,
            isrc = "",
            artists = emptyList(),
            album = null
        )
        toggleLikeTrack(skeleton)
    }

    /**
     * Get the user's saved albums.
     * Returns FullAlbum directly (GraphQL + REST batch approach).
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getSavedAlbums(limit: Int = 20, offset: Int = 0): PaginatedResponse<FullAlbum> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifySavedAlbums(limit, offset)
            decodeChecked<PaginatedResponse<FullAlbum>>(json)
        }
    }

    /**
     * Get the user's saved/created playlists.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getSavedPlaylists(limit: Int = 20, offset: Int = 0): PaginatedResponse<SimplePlaylist> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifySavedPlaylists(limit, offset)
            decodeChecked<PaginatedResponse<SimplePlaylist>>(json)
        }
    }

    /**
     * Get the artists the user follows.
     * Uses offset-based pagination (GraphQL libraryV3).
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getFollowedArtists(limit: Int = 20, offset: Int = 0): PaginatedResponse<FullArtist> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyFollowedArtists(limit, offset)
            decodeChecked<PaginatedResponse<FullArtist>>(json)
        }
    }

    // =========================================================================
    // ALBUMS
    // =========================================================================

    /**
     * Get full album details.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getAlbum(id: String): FullAlbum = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyAlbum(id)
            decodeChecked<FullAlbum>(json)
        }
    }

    /**
     * Get tracks within an album.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getAlbumTracks(id: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<FullTrack> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyAlbumTracks(id, limit, offset)
            decodeChecked<PaginatedResponse<FullTrack>>(json)
        }
    }

    /** Every track on an album, however many pages that takes. See [allPages]. */
    suspend fun getAllAlbumTracks(id: String): List<FullTrack> =
        allPages { limit, offset -> getAlbumTracks(id, limit, offset) }.also { keepAlbum(id, it) }

    /** An album's songs as they were kept, all of them, or none. */
    suspend fun keptAlbumTracks(id: String): List<FullTrack> = withContext(Dispatchers.IO) { keptLists.read(KeptLists.Kind.ALBUM, id) }

    /** Keeps [tracks], which must be the whole album. */
    suspend fun keepAlbum(id: String, tracks: List<FullTrack>) = withContext(Dispatchers.IO) {
        if (tracks.isNotEmpty()) keptLists.write(KeptLists.Kind.ALBUM, id, tracks)
    }

    /** [getAllPlaylistTracks], or what was kept of it when Spotify cannot be reached: to play, never to edit it. */
    suspend fun playlistToPlay(id: String): List<FullTrack> = orKept(KeptLists.Kind.PLAYLIST, id) { getAllPlaylistTracks(id) }

    /** The same for an album. */
    suspend fun albumToPlay(id: String): List<FullTrack> = orKept(KeptLists.Kind.ALBUM, id) { getAllAlbumTracks(id) }

    private suspend fun orKept(kind: KeptLists.Kind, id: String, read: suspend () -> List<FullTrack>): List<FullTrack> = try {
        read()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        withContext(Dispatchers.IO) { keptLists.read(kind, id) }.ifEmpty { throw e }
    }

    /** Every track in a playlist, however many pages that takes. See [allPages]. */
    suspend fun getAllPlaylistTracks(id: String): List<FullTrack> =
        allPages { limit, offset -> getPlaylistTracks(id, limit, offset) }.also { all ->
            withContext(Dispatchers.IO) { keptLists.write(KeptLists.Kind.PLAYLIST, id, all) }
        }

    /**
     * Every page of a paginated track endpoint, not just the first.
     *
     * This is the answer to a whole family of the same bug: a screen holds "the tracks it has
     * scrolled to", and everything downstream reads that as "the album". Two of those shipped —
     * resuming a long playlist landed on track 1 because the track it wanted was never fetched, and
     * "add all to a playlist" on a 142-track list added the 50 that happened to be on screen and
     * reported success. The second one is worse than it sounds: the other 92 are not missing, they
     * are *silently* missing, and undoing it means deleting 50 songs by hand.
     *
     * Bounded at 1 000 tracks. That bound is a real limit and not a formality, so anything relying
     * on it should say so rather than claim completeness.
     */
    private suspend fun allPages(
        page: suspend (limit: Int, offset: Int) -> PaginatedResponse<FullTrack>
    ): List<FullTrack> {
        val pageSize = 50
        val maxPages = 20
        val all = mutableListOf<FullTrack>()
        var offset = 0
        repeat(maxPages) {
            val response = page(pageSize, offset)
            all.addAll(response.items)
            val next = response.nextOffset
            if (!response.hasMore || next == null || response.items.isEmpty()) return all
            offset = next
        }
        return all
    }

    /**
     * Get newly released albums.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getNewReleases(limit: Int = 20, offset: Int = 0): PaginatedResponse<SimpleAlbum> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyNewReleases(limit, offset)
            decodeChecked<PaginatedResponse<SimpleAlbum>>(json)
        }
    }

    /**
     * Save albums to the user's library.
     */
    suspend fun saveAlbums(ids: List<String>): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.saveSpotifyAlbums(idsJson(ids)) }
    }

    /**
     * Remove albums from the user's library.
     */
    suspend fun unsaveAlbums(ids: List<String>): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.unsaveSpotifyAlbums(idsJson(ids)) }
    }

    // =========================================================================
    // ARTISTS
    // =========================================================================

    /**
     * Get full artist details.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getArtist(id: String): FullArtist = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyArtist(id)
            decodeChecked<FullArtist>(json)
        }
    }

    /**
     * Get an artist's top tracks.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getArtistTopTracks(id: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<FullTrack> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyArtistTopTracks(id, limit, offset)
            decodeChecked<PaginatedResponse<FullTrack>>(json)
        }
    }

    /**
     * Get albums by an artist.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getArtistAlbums(id: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<SimpleAlbum> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyArtistAlbums(id, limit, offset)
            decodeChecked<PaginatedResponse<SimpleAlbum>>(json)
        }
    }

    /**
     * Get artists related to a given artist.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getRelatedArtists(id: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<FullArtist> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyRelatedArtists(id, limit, offset)
            decodeChecked<PaginatedResponse<FullArtist>>(json)
        }
    }

    /**
     * Follow artists.
     */
    suspend fun followArtists(ids: List<String>): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.followSpotifyArtists(idsJson(ids)) }
    }

    /**
     * Unfollow artists.
     */
    suspend fun unfollowArtists(ids: List<String>): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.unfollowSpotifyArtists(idsJson(ids)) }
    }

    // =========================================================================
    // PLAYLISTS
    // =========================================================================

    /**
     * Get full playlist details.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getPlaylist(id: String): FullPlaylist = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyPlaylist(id)
            decodeChecked<FullPlaylist>(json)
        }
    }

    /**
     * Get tracks within a playlist.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getPlaylistTracks(id: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<FullTrack> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyPlaylistTracks(id, limit, offset)
            decodeChecked<PaginatedResponse<FullTrack>>(json)
        }
    }

    /**
     * Create a new playlist.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun createPlaylist(userId: String, name: String, description: String = "", public: Boolean = false): FullPlaylist = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.createSpotifyPlaylist(userId, name, description, public)
            decodeChecked<FullPlaylist>(json)
        }
    }

    /**
     * Runs a native call that answers with an `OperationResult`, refreshing the session and retrying
     * when it fails for a recoverable reason.
     *
     * These endpoints report failure in their payload instead of throwing, so they slipped past
     * [retrying] entirely — which is how "add to playlist" could come back `401 Missing/invalid/
     * expired access token` and simply stay failed, with a session that one refresh would have
     * fixed. Turning the failed result into a throw puts it back under the same policy every read
     * already follows, and the result is rebuilt for the caller at the end.
     *
     * **Every write goes through here.** When this was written only three of the twelve were moved
     * onto it, and the other nine — the heart button, saving an album, following an artist or a
     * playlist — kept the exact bug it was built to fix. The symptom is specific and was reported
     * from a phone: leave the app open for an hour and liking a song stops working *silently*,
     * everywhere at once (notification, miniplayer, track screen), until the app is restarted. It
     * silently is the operative word: a read that fails this way throws and something shows an
     * error, whereas these answer `success = false` and the caller simply does nothing.
     *
     * The only write that must **not** come through here is [refreshToken], which is the recovery
     * itself.
     */
    // `suspend () -> String` since 3.1: the native write calls are suspending now, which is the
    // point of point N — a JNI call blocks its thread, so reaching one has to be something the
    // compiler can see.
    private suspend fun writeOperation(call: suspend () -> String): OperationResult =
        runCatching {
            retrying(onAuthError = { ensureSession() }) {
                val res = decodeWire<OperationResult>(call())
                if (!res.success) {
                    throw SpotifyEngineException(res.error ?: "operation failed", res.kind)
                }
                res
            }
        }.getOrElse { OperationResult(success = false, error = it.message, kind = (it as? SpotifyEngineException)?.kind) }

    /**
     * Update an existing playlist.
     */
    suspend fun updatePlaylist(id: String, name: String = "", description: String = ""): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.updateSpotifyPlaylist(id, name, description) }
    }

    /**
     * Add tracks to a playlist.
     */
    suspend fun addTracksToPlaylist(playlistId: String, trackIds: List<String>, position: Int = -1): OperationResult = withContext(Dispatchers.IO) {
        writeOperation {
            NativeEngine.addTracksToPlaylist(playlistId, idsJson(trackIds), position)
        }
    }

    /**
     * Add many tracks to a playlist (e.g. "add whole album/playlist to a playlist").
     *
     * The Rust `add_tracks_to_playlist` sends every uri in a single POST, but the Spotify REST
     * endpoint accepts at most 100 uris per call. So we chunk [trackIds] into batches of 100 and
     * call [addTracksToPlaylist] per chunk, accumulating how many were successfully added.
     *
     * @return number of tracks added.
     * @throws SpotifyEngineException if a chunk fails (the UI reports the partial count via the message).
     */
    suspend fun addAllTracksToPlaylist(playlistId: String, trackIds: List<String>): Int = withContext(Dispatchers.IO) {
        var added = 0
        // Filter out blanks / local tracks (no valid Spotify uri).
        val validIds = trackIds.filter { it.isNotBlank() && !TrackRef.isLocal(it) }
        for (chunk in validIds.chunked(100)) {
            val res = addTracksToPlaylist(playlistId, chunk)
            if (res.success) {
                added += chunk.size
            } else {
                // Surface partial progress in the error so the UI can inform the user.
                throw SpotifyEngineException(
                    res.error ?: "add_tracks_to_playlist failed after $added tracks",
                    res.kind
                )
            }
        }
        added
    }

    /**
     * Remove tracks from a playlist.
     */
    suspend fun removeTracksFromPlaylist(playlistId: String, trackIds: List<String>): OperationResult = withContext(Dispatchers.IO) {
        writeOperation {
            NativeEngine.removeTracksFromPlaylist(playlistId, idsJson(trackIds))
        }
    }

    /**
     * Leaves one's own playlist with [target], by the ids of its songs: what is missing is added, what is not there is taken out and
     * the rest is moved, as few entries as can be. Each entry goes by its own name, so a song that is in it twice is two.
     */
    suspend fun rewritePlaylist(id: String, target: List<String>): OperationResult = withContext(Dispatchers.IO) {
        if (PlaylistRef.isLocal(id)) {
            withContext(Dispatchers.Main) { setLocalPlaylist(id, target) }
            return@withContext OperationResult(success = true)
        }
        var now = getAllPlaylistTracks(id)
        val (_, missing) = ListEdits.matched(now, target)
        // Added before anything is taken out: if this stops halfway, no song is lost.
        if (missing.isNotEmpty()) {
            runCatching { addAllTracksToPlaylist(id, missing) }
                .onFailure { return@withContext OperationResult(success = false, error = it.message, kind = (it as? SpotifyEngineException)?.kind) }
            now = getAllPlaylistTracks(id)
        }
        val (entries, stillMissing) = ListEdits.matched(now, target)
        if (stillMissing.isNotEmpty() || now.any { it.inList?.uid == null }) return@withContext OperationResult(success = false, error = "the playlist changed meanwhile")
        val wanted = entries.toHashSet()
        val (stay, go) = now.mapNotNull { it.inList?.uid }.partition { it in wanted }
        for (some in go.chunked(100)) writeOperation { NativeEngine.removePlaylistItems(id, some) }.let { if (!it.success) return@withContext it }
        for (move in ListEdits.moves(stay, entries)) {
            // In pieces, each before the one that went ahead of it.
            var before = move.before
            for (some in move.uids.chunked(100).reversed()) {
                writeOperation { NativeEngine.movePlaylistItems(id, some, before ?: "bottom") }.let { if (!it.success) return@withContext it }
                before = some.first()
            }
        }
        OperationResult(success = true)
    }

    /** The songs a playlist had the last time it was read here; null when it never was. */
    suspend fun songsKnownIn(id: String): Set<String>? = ListHistory.of(platform.filesDir, id).versions.lastOrNull()?.ids?.toSet()

    /** Those entries of it and no other, whatever songs they are. */
    suspend fun removeEntries(id: String, uids: List<String>): OperationResult = withContext(Dispatchers.IO) { writeOperation { NativeEngine.removePlaylistItems(id, uids) } }

    /** Who may do what with it: "BLOCKED", "VIEWER", "CONTRIBUTOR"; null when Spotify does not say. */
    suspend fun playlistAccess(id: String): String? = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) { decodeCheckedWire<String?>(NativeEngine.playlistAccess(id)) }
    }

    suspend fun setPlaylistAccess(id: String, access: String): OperationResult = withContext(Dispatchers.IO) { writeOperation { NativeEngine.setPlaylistAccess(id, access) } }

    /** A link that lets whoever opens it add songs, for a week. */
    suspend fun playlistInvitation(id: String): String = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) { decodeCheckedWire<String>(NativeEngine.playlistInvitation(id)) }
    }

    suspend fun acceptPlaylistInvitation(id: String, token: String): OperationResult = withContext(Dispatchers.IO) { writeOperation { NativeEngine.acceptPlaylistInvitation(id, token) } }

    suspend fun playlistMembers(id: String): List<ListMember> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) { decodeCheckedWire<List<ListMember>>(NativeEngine.playlistMembers(id)) }
    }

    /** Also how one leaves somebody else's. */
    suspend fun removePlaylistMember(id: String, userId: String): OperationResult = withContext(Dispatchers.IO) { writeOperation { NativeEngine.removePlaylistMember(id, userId) } }

    /**
     * Another playlist with the same songs, that says which one it was copied from. Answers its id.
     */
    suspend fun copyPlaylist(id: String, name: String, newName: String): String {
        val songs = if (PlaylistRef.isLocal(id)) localPlaylistTracks(id) else getAllPlaylistTracks(id)
        val made = if (PlaylistRef.isLocal(id)) createLocalPlaylist(newName).id.also { setLocalPlaylist(it, songs.mapNotNull { t -> t.id }) }
        else createPlaylist(getMe().id, newName).id.also { addAllTracksToPlaylist(it, songs.mapNotNull { t -> t.id }) }
        ListWays.change(made) { it.copy(from = ListSource(id, name)) }
        return made
    }

    /**
     * Follow/save a playlist.
     */
    suspend fun followPlaylist(id: String): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.followPlaylist(id) }
    }

    /**
     * Unfollow/unsave a playlist.
     */
    suspend fun unfollowPlaylist(id: String): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.unfollowPlaylist(id) }
    }

    // =========================================================================
    // TRACKS
    // =========================================================================

    /**
     * Get full track details.
     *
     * The auth retry is not optional here: this is what a shared `open.spotify.com/track/…` link
     * lands on, and opening a link is exactly the case where the app has been closed for days and
     * the access token is long dead. Without it the expired token went out as-is and the raw
     * `API error 401: Missing/invalid/expired access token` was rendered on the track screen —
     * which reads as "the link expired", when the link is a plain URL that carries no token at all.
     *
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getTrack(id: String): FullTrack = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyTrack(id)
            decodeChecked<FullTrack>(json)
        }
    }

    /**
     * Save tracks to the user's library — the heart button.
     */
    suspend fun saveTracks(ids: List<String>): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.saveSpotifyTracks(idsJson(ids)) }
    }

    /**
     * Remove tracks from the user's library.
     */
    suspend fun unsaveTracks(ids: List<String>): OperationResult = withContext(Dispatchers.IO) {
        writeOperation { NativeEngine.unsaveSpotifyTracks(idsJson(ids)) }
    }

    /**
     * The Spotify Canvas for a track — the short looping mp4 shown behind the cover art.
     *
     * `null` means "this track has no canvas", which is the common answer and not a problem. A
     * failure is a different thing and is **not** flattened into `null` here: it throws, so a caller
     * that cares can tell the two apart. The track screen still shows no tab either way — there is
     * nothing useful to offer — but it now logs, because the two used to be indistinguishable and
     * that is why "the canvas tab stopped appearing" had no evidence behind it.
     *
     * The retry is the point: the canvas endpoint needs the **user** token (an app token cannot ask
     * for it), so it is one of the calls that simply stops working when the session ages out. It was
     * reaching the engine raw.
     *
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getTrackCanvas(trackId: String): String? = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = parseObject(NativeEngine.getSpotifyCanvas(trackId))
            // The bridge answers `{"url":…}` on success and an OperationResult on failure, so a
            // missing "url" key is the failure shape rather than "no canvas".
            val url = json["url"]
                ?: throw SpotifyEngineException(
                    json["error"].optString("canvas lookup failed"),
                    json["kind"].optString().takeIf { it.isNotBlank() }
                )
            if (url is JsonNull) null else url.optString().takeIf { it.isNotBlank() }
        }
    }

    /**
     * Get track radio (list of tracks from a matching radio playlist).
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getTrackRadio(trackId: String): List<FullTrack> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.getSpotifyTrackRadio(trackId)
            decodeChecked<List<FullTrack>>(json)
        }
    }

    /** An artist's biography, listeners, top cities and upcoming concerts. No account needed. */
    suspend fun getArtistAbout(artistId: String): ArtistAbout = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            decodeChecked<ArtistAbout>(NativeEngine.getArtistAbout(artistId))
        }
    }

    /** Who wrote, played and produced a track. Public catalogue: no account needed. */
    suspend fun getTrackCredits(trackId: String): TrackCredits = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            decodeChecked<TrackCredits>(NativeEngine.getTrackCredits(trackId))
        }
    }

    /**
     * Tracks that would fit [playlistId] — Spotify's "Recommended" block under a playlist. [skip] is
     * what is already in it and what was already offered; the service leaves those out itself.
     */
    suspend fun extendPlaylist(playlistId: String, skip: List<String>, count: Int = 10): List<FullTrack> =
        withContext(Dispatchers.IO) {
            val skipJson = RustifyJson.encodeToString(skip)
            retrying(onAuthError = { ensureSession() }) {
                decodeChecked<List<FullTrack>>(NativeEngine.extendPlaylist(playlistId, skipJson, count))
            }
        }

    // =========================================================================
    // SEARCH
    // =========================================================================

    /**
     * Search all types (tracks, albums, artists, playlists).
     * @throws SpotifyEngineException on API errors
     */
    suspend fun searchAll(query: String, limit: Int = 20): NormalizedSearchResults = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.searchSpotify(query, "all", limit, 0)
            decodeChecked<NormalizedSearchResults>(json)
        }
    }

    /**
     * Search for tracks only.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun searchTracks(query: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<FullTrack> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.searchSpotify(query, "tracks", limit, offset)
            decodeChecked<PaginatedResponse<FullTrack>>(json)
        }
    }

    /**
     * Search for albums only.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun searchAlbums(query: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<SimpleAlbum> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.searchSpotify(query, "albums", limit, offset)
            decodeChecked<PaginatedResponse<SimpleAlbum>>(json)
        }
    }

    /**
     * Search for artists only.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun searchArtists(query: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<FullArtist> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.searchSpotify(query, "artists", limit, offset)
            decodeChecked<PaginatedResponse<FullArtist>>(json)
        }
    }

    /**
     * Search for playlists only.
     * @throws SpotifyEngineException on API errors
     */
    suspend fun searchPlaylists(query: String, limit: Int = 20, offset: Int = 0): PaginatedResponse<SimplePlaylist> = withContext(Dispatchers.IO) {
        retrying(onAuthError = { ensureSession() }) {
            val json = NativeEngine.searchSpotify(query, "playlists", limit, offset)
            decodeChecked<PaginatedResponse<SimplePlaylist>>(json)
        }
    }

    // =========================================================================
    // BROWSE
    // =========================================================================

    /**
     * Get browse/home sections (featured playlists + new releases).
     * @throws SpotifyEngineException on API errors
     */
    suspend fun getBrowseSections(limit: Int = 20): List<BrowseSection> = withContext(Dispatchers.IO) {
        try {
            retrying(onAuthError = { ensureSession() }) {
                val json = NativeEngine.getSpotifyBrowse(limit)
                decodeChecked<List<BrowseSection>>(json).also { sections ->
                    // Kept for the next start without network: Home used to be a spinner and then an
                    // error with nothing else on screen until a connection came back.
                    if (sections.isNotEmpty()) runCatching { homeCacheFile.writeTextAtomically(json) }
                }
            }
        } finally {
            homeAsked.complete(Unit)
        }
    }

    /** Home as it was the last time it loaded, or null when it never has. Reads disk only. */
    suspend fun cachedBrowseSections(): List<BrowseSection>? = withContext(Dispatchers.IO) {
        runCatching {
            homeCacheFile.readTextOrNull()?.let { decodeChecked<List<BrowseSection>>(it) }
        }.getOrNull()
    }

    /**
     * Find a local music track that matches the given Spotify track.
     *
     * The rule — ISRC, then folded title, then duration, then artist — is
     * `core_engine/src/matcher/local.rs`, and it is asked rather than repeated here. What comes back
     * is an id, which is then located in the list this side already holds.
     */
    /** The ids a write bridge takes, as the JSON array `JSONArray(ids)` printed. */
    private fun idsJson(ids: List<String>): String = RustifyJson.encodeToString(ids)
}
