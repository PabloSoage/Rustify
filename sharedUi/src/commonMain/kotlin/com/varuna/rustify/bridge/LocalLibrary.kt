package com.varuna.rustify.bridge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.bridge.SpotifyRepository.Companion.localPlaylistTracksCache
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileName
import com.varuna.rustify.ui.listChildren
import com.varuna.rustify.ui.makeDirs
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.Volatile
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The music of this device: the songs the chosen folders hold, and the playlists and favourites made of them. The half of
 * [SpotifyRepository] that works with no account and no network.
 */
abstract class LocalLibrary(protected val platform: AppPlatform, private val scanner: LocalMusicScanner) {
    companion object {
        /** In `rustify_settings`: absolute folder paths the local scan skips. */
        const val LOCAL_EXCLUDED_FOLDERS = "local_excluded_folders"
        /** In `rustify_settings`: local files shorter than this many seconds are left out (0 = none). */
        const val LOCAL_MIN_DURATION_S = "local_min_duration_s"
        /** In `rustify_settings`: the artist separators the cached local tracks were split with. */
        private const val SEPARATORS_APPLIED = "local_artist_separators_applied"
        private const val TAGS_READING = "local_tags_reading"

        // `normalizeName` and `isLocalMatch` used to live here. They are now
        // `core_engine/src/matcher/local.rs`, reached through [LocalMatcher] — one rule about what
        // counts as the same recording, next to the accent fold it always needed and never had.

        /** [filesDir] is where the scan cache lives, read when no repository is alive (a cold start from the notification). */
        fun findLocalMatch(filesDir: AppFile, track: FullTrack): FullTrack? {
            // First try the in-memory localTracks from the repository instance
            val repo = SpotifyRepository.instance ?: return findLocalMatchFromDisk(filesDir, track)
            return repo.findLocalMatch(track)
        }

        @Volatile
        private var memoryCacheLocalTracks: List<FullTrack>? = null

        /** Whether one has given the library anywhere to look in. */
        fun isThere(prefs: com.varuna.rustify.platform.KeyValueStore): Boolean =
            prefs.getStringSet("local_music_directories", emptySet()).isNotEmpty() || DavMusic.door(prefs) != null

        private val trackList = ListSerializer(FullTrack.serializer())

        // The track caches as the org.json helpers read and wrote them: an array of the wire form,
        // every element through the generated decoder (one that is not a track fails the whole read).
        internal fun decodeTracks(json: String): List<FullTrack> = parseArray(json).map { decodeTrack(it) }

        internal fun decodeTrack(element: JsonElement): FullTrack =
            decodeWire(element.jsonObjectOrThrow().toString())

        internal fun JsonElement.jsonObjectOrThrow(): JsonObject =
            this as? JsonObject ?: throw IllegalArgumentException("not a track: $this")

        internal fun encodeTracks(tracks: List<FullTrack>): String = RustifyJson.encodeToString(trackList, tracks)

        /** The local library as last scanned, from its cache on disk; empty when there is none. */
        fun cachedLocalTracks(filesDir: AppFile): List<FullTrack> {
            if (memoryCacheLocalTracks == null) {
                try {
                    val jsonStr = filesDir.child("local_music_cache.json").readTextOrNull() ?: return emptyList()
                    memoryCacheLocalTracks = decodeTracks(jsonStr)
                } catch (e: Exception) {
                    return emptyList()
                }
            }
            return memoryCacheLocalTracks ?: emptyList()
        }

        /**
         * Hands the local library to the core's matcher now — the screen's list when it is loaded,
         * the scan's cache when not — for what describes a local song by its tags or looks one up
         * (a backup's places, `player::places`).
         */
        fun registerLocalLibrary(filesDir: AppFile) {
            val loaded = SpotifyRepository.instance?.localTracks?.toList().orEmpty()
            if (loaded.isNotEmpty()) LocalMatcher.ensureRegistered("repo", loaded)
            else LocalMatcher.ensureRegistered("disk", cachedLocalTracks(filesDir))
        }

        private fun findLocalMatchFromDisk(filesDir: AppFile, track: FullTrack): FullTrack? {
            val pool = cachedLocalTracks(filesDir).ifEmpty { return null }
            LocalMatcher.ensureRegistered("disk", pool)
            val id = LocalMatcher.matchId(track) ?: return null
            return pool.firstOrNull { it.id == id }
        }
    }

    init {
        DavMusic.prefs = platform.prefs()
    }

    protected val repositoryScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    val localTracks = androidx.compose.runtime.mutableStateListOf<FullTrack>()
    var isScanningLocalTracks by mutableStateOf(false)
        private set

    // Local playlists and favorites (JSON in filesDir, "local:..." ids).
    val localPlaylists = androidx.compose.runtime.mutableStateListOf<LocalPlaylist>()
    private val localFavoriteIds = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()

    private val tracksFile: AppFile get() = platform.filesDir.child("local_music_cache.json")

    // Local data files (playlists + favorites).
    private val playlistsFile: AppFile get() = platform.filesDir.child("local_playlists.json")

    private val favoritesFile: AppFile get() = platform.filesDir.child("local_favorites.json")

    private fun loadLocalUserData() {
        runCatching {
            val text = playlistsFile.readTextOrNull()
            if (text != null) {
                val list = decodeWire<List<LocalPlaylist>>(parseArray(text).toString())
                repositoryScope.launch(Dispatchers.Main) {
                    localPlaylists.clear()
                    localPlaylists.addAll(list)
                }
            }
        }
        runCatching {
            val text = favoritesFile.readTextOrNull()
            if (text != null) {
                val ids = parseArray(text).map { it.optStringOrNull() ?: error("not an id: $it") }
                repositoryScope.launch(Dispatchers.Main) {
                    ids.forEach { localFavoriteIds[it] = true }
                }
            }
        }
    }

    /** Reload local playlists + favorites from disk (e.g. after an import). */
    fun reloadLocalUserData() {
        repositoryScope.launch(Dispatchers.IO) {
            // SnapshotStateList/Map must be mutated on the main thread; only the I/O runs on IO.
            withContext(Dispatchers.Main) {
                localPlaylists.clear()
                localFavoriteIds.clear()
                localPlaylistTracksCache.clear()
            }
            loadLocalUserData()
        }
    }

    private val playlistsWrite = LatestWrite(repositoryScope, "local playlists") {
        playlistsFile.writeTextAtomically(encodeWireString(localPlaylists.toList()))
    }
    private val favoritesWrite = LatestWrite(repositoryScope, "local favourites") {
        favoritesFile.writeTextAtomically(encodeWireString(localFavoriteIds.toMap().filterValues { it }.keys.toList()))
    }

    private fun saveLocalPlaylists() {
        playlistsWrite.save()
        val byId = localTracks.associateBy { it.id }
        val now = localPlaylists.toList()
        repositoryScope.launch(Dispatchers.IO) { for (pl in now) ListHistory.note(platform.filesDir, pl.id, pl.trackIds.mapNotNull { byId[it] }) }
    }

    private fun saveLocalFavorites() { favoritesWrite.save() }

    /** What was kept from the last run, off the main thread. */
    protected fun loadLocalLibrary() {
        loadLocalTracksFromCache()
        loadLocalUserData()
    }

    /** Whether this local track is marked as a favorite. */
    fun isLocalFavorite(id: String): Boolean = localFavoriteIds[id] == true

    /** Marks/unmarks a local track as a favorite. No-op if it is not a "local:" id. */
    fun toggleLocalFavorite(id: String) {
        if (!TrackRef.isLocal(id)) return
        localFavoriteIds[id] = localFavoriteIds[id] != true
        saveLocalFavorites()
        LibraryChanges.notifyChanged()
    }

    /** Local tracks marked as favorites (live, with cover/duration). Ignores orphans. */
    fun localFavoriteTracks(): List<FullTrack> =
        localTracks.filter { it.id != null && localFavoriteIds[it.id] == true }

    // Kotlin's Uuid prints as java.util.UUID did: 36 lowercase characters, version 4.
    @OptIn(ExperimentalUuidApi::class)
    fun createLocalPlaylist(name: String): LocalPlaylist {
        val pl = LocalPlaylist(
            id = "localpl:${Uuid.random()}",
            name = name,
            trackIds = emptyList()
        )
        localPlaylists.add(pl)
        saveLocalPlaylists()
        LibraryChanges.notifyChanged()
        return pl
    }

    /**
     * True when the track was added. Local playlists resolve their ids against scanned local files
     * only (see localPlaylistTracks), so a non-"local:" id (Spotify/YTM) would be stored but never
     * render: it is refused, and the caller says so instead of "added". A YTM track belongs in
     * YtMusicRepository's playlists.
     */
    fun addToLocalPlaylist(playlistId: String, trackId: String): Boolean {
        if (!TrackRef.isLocal(trackId)) return false
        val i = localPlaylists.indexOfFirst { it.id == playlistId }.takeIf { it >= 0 } ?: return false
        val pl = localPlaylists[i]
        if (trackId in pl.trackIds) return false
        localPlaylists[i] = pl.copy(
            trackIds = pl.trackIds + trackId,
            updatedAt = currentTimeMillis()
        )
        localPlaylistTracksCache.remove(playlistId)
        saveLocalPlaylists()
        LibraryChanges.notifyChanged()
        return true
    }

    fun removeFromLocalPlaylist(playlistId: String, trackId: String) {
        val i = localPlaylists.indexOfFirst { it.id == playlistId }.takeIf { it >= 0 } ?: return
        val pl = localPlaylists[i]
        localPlaylists[i] = pl.copy(
            trackIds = pl.trackIds - trackId,
            updatedAt = currentTimeMillis()
        )
        localPlaylistTracksCache.remove(playlistId)
        saveLocalPlaylists()
        LibraryChanges.notifyChanged()
    }

    /** The songs of a playlist in another order. What [trackIds] leaves out, or is not in it any more, stays as it was: at the end, or out. */
    fun orderLocalPlaylist(playlistId: String, trackIds: List<String>) {
        val i = localPlaylists.indexOfFirst { it.id == playlistId }.takeIf { it >= 0 } ?: return
        val pl = localPlaylists[i]
        val had = pl.trackIds.toSet()
        val next = (trackIds.filter { it in had } + pl.trackIds).distinct()
        if (next == pl.trackIds) return
        localPlaylists[i] = pl.copy(trackIds = next, updatedAt = currentTimeMillis())
        localPlaylistTracksCache.remove(playlistId)
        saveLocalPlaylists()
        LibraryChanges.notifyChanged()
    }

    /** The songs of a playlist, all of them and in that order. */
    fun setLocalPlaylist(playlistId: String, trackIds: List<String>) {
        val i = localPlaylists.indexOfFirst { it.id == playlistId }.takeIf { it >= 0 } ?: return
        val next = trackIds.filter(TrackRef::isLocal).distinct()
        if (next == localPlaylists[i].trackIds) return
        localPlaylists[i] = localPlaylists[i].copy(trackIds = next, updatedAt = currentTimeMillis())
        localPlaylistTracksCache.remove(playlistId)
        saveLocalPlaylists()
        LibraryChanges.notifyChanged()
    }

    fun deleteLocalPlaylist(playlistId: String) {
        ListWays.forget(playlistId)
        repositoryScope.launch { ListHistory.forget(platform.filesDir, playlistId) }
        localPlaylists.removeAll { it.id == playlistId }
        localPlaylistTracksCache.remove(playlistId)
        saveLocalPlaylists()
        LibraryChanges.notifyChanged()
    }

    fun renameLocalPlaylist(playlistId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return
        val i = localPlaylists.indexOfFirst { it.id == playlistId }.takeIf { it >= 0 } ?: return
        val pl = localPlaylists[i]
        if (pl.name == trimmed) return
        localPlaylists[i] = pl.copy(name = trimmed, updatedAt = currentTimeMillis())
        saveLocalPlaylists()
        LibraryChanges.notifyChanged()
    }

    private fun known(t: FullTrack): M3u.Known? {
        val id = t.id ?: return null
        return M3u.Known(id, M3u.pathOf(id), t.artists.joinToString(", ") { it.name }, t.name)
    }

    /**
     * A new local playlist from an M3U/M3U8 file, its lines matched against the scanned library
     * (see [M3u.resolve]). Answers the playlist and how many lines found no track.
     */
    @OptIn(ExperimentalUuidApi::class)
    fun importM3u(name: String, text: String): Pair<LocalPlaylist, Int> {
        val resolved = M3u.resolve(M3u.parse(text), localTracks.mapNotNull { known(it) })
        val pl = LocalPlaylist(
            id = "localpl:${Uuid.random()}",
            name = name,
            trackIds = resolved.ids.distinct()
        )
        localPlaylists.add(pl)
        saveLocalPlaylists()
        LibraryChanges.notifyChanged()
        return pl to resolved.missing.size
    }

    /** Leaves [folder] (an absolute path) and everything below it out of the library, and rescans. */
    fun excludeLocalFolder(folder: String) {
        val prefs = platform.prefs()
        prefs.putStringSet(LOCAL_EXCLUDED_FOLDERS, prefs.getStringSet(LOCAL_EXCLUDED_FOLDERS, emptySet()) + folder)
        // Out of sight at once; the rescan makes it stick.
        localTracks.removeAll { t -> t.id?.let { M3u.pathOf(it) }?.let { LocalFolders.isUnder(it, folder) } == true }
        scanLocalMusic()
    }

    /** A local playlist as M3U8, or null when it does not exist. */
    fun exportM3u(playlistId: String): String? {
        val pl = localPlaylists.firstOrNull { it.id == playlistId } ?: return null
        val tracks = localPlaylistTracks(playlistId)
        val rows = tracks.mapNotNull { t -> known(t)?.let { it to (t.durationMs / 1000) } }
        return M3u.write(pl.name, rows.map { it.first }, rows.map { it.second })
    }

    /** Resolves "local:" ids to live FullTrack objects (with cover/duration). Ignores orphans. */
    fun localPlaylistTracks(playlistId: String): List<FullTrack> {
        val byId = localTracks.associateBy { it.id }
        return localPlaylists.firstOrNull { it.id == playlistId }
            ?.trackIds?.mapNotNull { byId[it] } ?: emptyList()
    }

    private fun loadLocalTracksFromCache() {
        try {
            val jsonStr = tracksFile.readTextOrNull() ?: return
            val initialTracks = decodeTracks(jsonStr)
            repositoryScope.launch(Dispatchers.Main) {
                localTracks.clear()
                localTracks.addAll(initialTracks)
            }
        } catch (e: Exception) {
            Log.w("LocalMusic", "the kept library", e)
        }
    }

    private fun saveLocalTracksToCache(tracks: List<FullTrack>) {
        memoryCacheLocalTracks = tracks
        try {
            tracksFile.writeTextAtomically(encodeTracks(tracks))
        } catch (e: Exception) {
            Log.w("LocalMusic", "the kept library", e)
        }
    }

    private var scanAgain = false

    /** What is known of how one's songs sound lets go of the files that are not there any more. */
    private suspend fun stillHere(tracks: List<FullTrack>) {
        com.varuna.rustify.player.SongInsights.asked("soundsHere") { CoreRequests.soundsHere(tracks.mapNotNull { it.id }) }
    }

    /** Reads the chosen folders. Main thread. */
    fun scanLocalMusic() {
        // Asked during a scan, another one follows it: what the first began with (the folders, what is left out) has changed.
        if (isScanningLocalTracks) { scanAgain = true; return }
        isScanningLocalTracks = true
        repositoryScope.launch(Dispatchers.IO) {
            try {
                val settingsPrefs = platform.prefs()
                val localMusicDirs = settingsPrefs.getStringSet("local_music_directories", emptySet())
                val dav = DavMusic.door(settingsPrefs)
                if (localMusicDirs.isEmpty() && dav == null) {
                    withContext(Dispatchers.Main) {
                        localTracks.clear()
                    }
                    saveLocalTracksToCache(emptyList())
                    stillHere(emptyList())
                    return@launch
                }

                // Folder view (4.10): folders the user excluded, and a floor for voice notes.
                val minDurationMs = settingsPrefs.getInt(LOCAL_MIN_DURATION_S, 0) * 1000L
                // A change of artist separators re-reads every file once: the cached track holds the
                // artists already split, not the tag they came from.
                val separators = settingsPrefs.getString(ArtistSeparators.PREF) ?: ArtistSeparators.DEFAULT
                val coversDir = platform.filesDir.child("covers").also { it.makeDirs() }
                // Covers are deduplicated per album (see the scanner). Resolution mode: full-res (default,
                // sharpest) vs downscaled 512px (smaller). Wipe & rebuild covers when the mode changes —
                // this also migrates away from the old per-track full-res scheme that bloated User Data.
                val coversFullRes = settingsPrefs.getBoolean("settings_local_covers_full_res", true)
                val coversMode = if (coversFullRes) "full" else "512"
                if (settingsPrefs.getString("covers_res_mode") != coversMode) {
                    coversDir.listChildren().forEach { runCatching { it.deleteFile() } }
                    settingsPrefs.putString("covers_res_mode", coversMode)
                }

                val started = kotlin.time.TimeSource.Monotonic.markNow()
                val request =
                    LocalScanRequest(
                        dirs = localMusicDirs,
                        existing = localTracks.associateBy { it.id },
                        excludedFolders = settingsPrefs.getStringSet(LOCAL_EXCLUDED_FOLDERS, emptySet()),
                        separators = separators,
                        resplit = settingsPrefs.getString(SEPARATORS_APPLIED) != separators ||
                            settingsPrefs.getInt(TAGS_READING, 0) != LocalAlbums.READING,
                        coversDir = coversDir,
                        coversFullRes = coversFullRes,
                    )
                // Side by side: one waits for the disk, the other for the network.
                val scanned = coroutineScope {
                    val there = async { dav?.let { DavMusicScanner.scan(it, request) ?: request.existing.values.filter { t -> DavMusic.isHere(TrackRef.localUriOf(t.id)) } } }
                    scanner.scan(request) + there.await().orEmpty()
                }
                Log.i("LocalMusic", "${scanned.size} local tracks read in ${started.elapsedNow().inWholeMilliseconds} ms")
                // A duration of 0 is unknown, not short: keep it.
                val newLocalTracks = LocalAlbums.settled(scanned.filter { it.durationMs <= 0 || it.durationMs >= minDurationMs })

                // Reclaim orphaned covers (albums/tracks no longer present in the library).
                runCatching {
                    val referenced = newLocalTracks.mapNotNull {
                        it.externalUri.removePrefix("file://").substringAfterLast('/').ifBlank { null }
                    }.toHashSet()
                    coversDir.listChildren().forEach { f -> if (f.fileName !in referenced) runCatching { f.deleteFile() } }
                }

                withContext(Dispatchers.Main) {
                    localTracks.clear()
                    localTracks.addAll(newLocalTracks)
                }
                saveLocalTracksToCache(newLocalTracks)
                // A folder that could not be read is not one whose songs are gone.
                if (newLocalTracks.isNotEmpty()) stillHere(newLocalTracks)
                settingsPrefs.putString(SEPARATORS_APPLIED, separators)
                settingsPrefs.putInt(TAGS_READING, LocalAlbums.READING)

            } catch (e: Exception) {
                Log.w("LocalMusic", "the kept library", e)
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    isScanningLocalTracks = false
                    if (scanAgain) { scanAgain = false; scanLocalMusic() }
                }
            }
        }
    }

    fun findLocalMatch(track: FullTrack): FullTrack? {
        val pool = localTracks.toList()
        LocalMatcher.ensureRegistered("repo", pool)
        val id = LocalMatcher.matchId(track) ?: return null
        return pool.firstOrNull { it.id == id }
    }
}
