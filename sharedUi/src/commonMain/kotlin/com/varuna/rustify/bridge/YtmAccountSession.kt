// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/YtmAccountSession.kt
package com.varuna.rustify.bridge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.ErrorKind
import com.varuna.rustify.util.classifyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The person's own YouTube Music account, when they connect one (docs serie-4.x/35): its library is
 * shown beside the one kept on this device, and what is liked or added to its playlists here is
 * written there too. The requests, and what the cookie touches, are the core's (`youtube/account.rs`).
 *
 * The cookie is the whole Google account: it lives in the system's secret store and nowhere else —
 * not in the Drive copy, not in a backup file. The account's library is not mixed into the device's
 * either; only [copyToAccount] and [copyToDevice] move songs between the two, when asked.
 *
 * Its state is read by the screens and written on the main thread.
 */
object YtmAccountSession {
    private const val TAG = "YtmAccount"
    private const val COOKIE = "ytm_account_cookie"
    private const val CACHE = "ytm_account.json"
    private const val FRESH_MS = 30 * 60_000L
    private const val KEEP_ALIVE_INTERVAL_MS = 4 * 60 * 60_000L
    private const val HISTORY_SYNC_MIN_INTERVAL_MS = 15 * 60_000L
    private const val HISTORY_SYNC_MAX_BACKOFF_MS = 60 * 60_000L

    enum class Problem { REFUSED, EXPIRED, NETWORK, NOT_SAVED }

    var account by mutableStateOf<YtmAccount?>(null)
        private set
    var library by mutableStateOf(YtmAccountLibrary())
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<Problem?>(null)
        private set

    val isConnected: Boolean get() = account != null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var platform: AppPlatform? = null
    private var silentCookieRefresher: (suspend () -> String?)? = null
    private var clearLoginProfile: (() -> Unit)? = null
    private var readAt = 0L
    private var sessionEpoch = 0L
    private var startupJob: Job? = null
    private var keepAliveJob: Job? = null
    private val historySyncLock = Mutex()
    private val silentRefreshLock = Mutex()
    private var lastHistorySyncAt = 0L
    private var historyNextAllowedAt = 0L
    private var historyBackoffMs = HISTORY_SYNC_MIN_INTERVAL_MS

    /** True when a non-blank cookie is already persisted in the platform's secret store. */
    fun hasSavedCookie(platform: AppPlatform): Boolean =
        !platform.prefs().getString(COOKIE).isNullOrBlank()

    /** Signs in again with the kept cookie: the core forgets it with the process. */
    fun start(
        platform: AppPlatform,
        refreshCookie: (suspend () -> String?)? = null,
        clearProfile: (() -> Unit)? = null,
    ) {
        if (refreshCookie != null) this.silentCookieRefresher = refreshCookie
        if (clearProfile != null) this.clearLoginProfile = clearProfile
        if (this.platform != null) return
        this.platform = platform
        val cookie = platform.prefs().getString(COOKIE)?.takeIf { it.isNotBlank() } ?: return
        val epoch = sessionEpoch
        startupJob = scope.launch {
            val cached = withContext(Dispatchers.IO) { cacheFile()?.readTextOrNull() }
                ?.let { runCatching { decodeWire<YtmAccountLibrary>(it) }.getOrNull() }
            if (epoch == sessionEpoch && cached != null) library = cached
            // Offline at start is the usual reason to fail, and passes.
            for (wait in listOf(0L, 15_000L, 60_000L, 300_000L)) {
                delay(wait)
                if (epoch != sessionEpoch || account != null) return@launch
                if (signInWith(cookie, known = true, expectedEpoch = epoch) || problem == Problem.EXPIRED) return@launch
            }
        }
    }

    private fun cacheFile() = platform?.filesDir?.child(CACHE)

    /** Connects with [cookie], as a sign-in page left it or as pasted. True when it worked. */
    suspend fun connect(cookie: String): Boolean {
        val epoch = withContext(Dispatchers.Main) {
            startupJob?.cancel()
            startupJob = null
            ++sessionEpoch
        }
        return signInWith(cookie, known = false, expectedEpoch = epoch)
    }

    private suspend fun signInWith(cookie: String, known: Boolean, expectedEpoch: Long): Boolean {
        val signedIn = withContext(Dispatchers.Main) {
            if (expectedEpoch != sessionEpoch) return@withContext false
            busy = true
            problem = null
            true
        }
        if (!signedIn) return false
        var success = false
        try {
            val who = CoreRequests.ytmSignIn(cookie)
            val persistedCookie = who.refreshedCookie?.takeIf { it.isNotBlank() } ?: cookie
            val cleanAccount = who.copy(refreshedCookie = null)
            withContext(Dispatchers.Main) {
                if (expectedEpoch != sessionEpoch) return@withContext
                account = cleanAccount
                platform?.prefs()?.putString(COOKIE, persistedCookie)
                YtMusicRepository.invalidateHomeCache()
                historyNextAllowedAt = 0L
                historyBackoffMs = HISTORY_SYNC_MIN_INTERVAL_MS
                startKeepAlive(expectedEpoch)
                success = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val kind = classifyError(e)
            // When Google rotates DBSC-bound cookies while the app was closed, silently renew them
            // through the persistent WebView profile before declaring the session expired.
            if (known && kind == ErrorKind.AUTH) {
                val renewed = trySilentRenew(expectedEpoch)
                if (renewed != null) {
                    val retried = runCatching { CoreRequests.ytmSignIn(renewed) }.getOrNull()
                    if (retried != null) {
                        val persistedCookie = retried.refreshedCookie?.takeIf { it.isNotBlank() } ?: renewed
                        val cleanAccount = retried.copy(refreshedCookie = null)
                        withContext(Dispatchers.Main) {
                            if (expectedEpoch != sessionEpoch) return@withContext
                            account = cleanAccount
                            platform?.prefs()?.putString(COOKIE, persistedCookie)
                            YtMusicRepository.invalidateHomeCache()
                            startKeepAlive(expectedEpoch)
                            success = true
                        }
                    }
                }
            }
            if (!success) {
                // Without the message: it could quote what was pasted.
                Log.w(TAG, "sign-in failed: $kind")
                withContext(Dispatchers.Main) {
                    if (expectedEpoch != sessionEpoch) return@withContext
                    problem = when {
                        kind != ErrorKind.AUTH -> Problem.NETWORK
                        known -> Problem.EXPIRED
                        else -> Problem.REFUSED
                    }
                }
            }
        } finally {
            withContext(Dispatchers.Main) {
                if (expectedEpoch == sessionEpoch) busy = false
            }
        }
        if (success) {
            scope.launch { refresh() }
        }
        return success
    }

    private suspend fun trySilentRenew(expectedEpoch: Long): String? = silentRefreshLock.withLock {
        if (expectedEpoch != sessionEpoch) return@withLock null
        val refresher = silentCookieRefresher ?: return@withLock null
        runCatching { refresher() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Renews an expired session silently via the persistent WebView profile and re-signs into core. */
    private suspend fun recoverExpiredSession(epoch: Long): Boolean {
        val renewed = trySilentRenew(epoch) ?: return false
        val who = runCatching { CoreRequests.ytmSignIn(renewed) }.getOrNull() ?: return false
        val toStore = who.refreshedCookie?.takeIf { it.isNotBlank() } ?: renewed
        return withContext(Dispatchers.Main) {
            if (epoch != sessionEpoch) return@withContext false
            account = who.copy(refreshedCookie = null)
            platform?.prefs()?.putString(COOKIE, toStore)
            problem = null
            true
        }
    }

    /** Quietly rotates short-lived Google session cookies while the app stays open. */
    private fun startKeepAlive(epoch: Long) {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (epoch == sessionEpoch && isConnected) {
                delay(KEEP_ALIVE_INTERVAL_MS)
                if (epoch != sessionEpoch || !isConnected) return@launch
                val currentCookie = platform?.prefs()?.getString(COOKIE)?.takeIf { it.isNotBlank() } ?: return@launch
                val result = runCatching { CoreRequests.ytmSignIn(currentCookie) }
                if (result.isSuccess) {
                    result.getOrNull()?.refreshedCookie?.takeIf { it.isNotBlank() }?.let { updated ->
                        if (epoch == sessionEpoch) platform?.prefs()?.putString(COOKIE, updated)
                    }
                } else {
                    val err = result.exceptionOrNull()
                    if (err is CancellationException) throw err
                    if (err is Exception && classifyError(err) == ErrorKind.AUTH) {
                        val renewed = trySilentRenew(epoch)
                        if (renewed != null) {
                            runCatching { CoreRequests.ytmSignIn(renewed) }.onSuccess { who ->
                                val toStore = who.refreshedCookie?.takeIf { it.isNotBlank() } ?: renewed
                                if (epoch == sessionEpoch) platform?.prefs()?.putString(COOKIE, toStore)
                            }
                        }
                    } else if (err != null) {
                        Log.w(TAG, "session keep-alive failed: ${classifyError(err)}")
                    }
                }
            }
        }
    }

    suspend fun disconnect() {
        withContext(Dispatchers.Main) {
            startupJob?.cancel()
            startupJob = null
            keepAliveJob?.cancel()
            keepAliveJob = null
            sessionEpoch++
            platform?.prefs()?.remove(COOKIE)
            account = null
            library = YtmAccountLibrary()
            problem = null
            busy = false
            readAt = 0
            lastHistorySyncAt = 0L
            historyNextAllowedAt = 0L
            historyBackoffMs = HISTORY_SYNC_MIN_INTERVAL_MS
        }
        withContext(Dispatchers.IO) {
            cacheFile()?.writeTextAtomically("{}")
            runCatching { clearLoginProfile?.invoke() }
        }
        runCatching { CoreRequests.ytmSignOut() }
        YtMusicRepository.invalidateHomeCache(clear = true)
        LibraryChanges.notifyChanged()
    }

    fun refreshIfOld() {
        if (isConnected && !busy && currentTimeMillis() - readAt > FRESH_MS) scope.launch { refresh() }
    }

    suspend fun refresh() {
        val epoch = withContext(Dispatchers.Main) {
            if (busy || !isConnected) return@withContext -1L
            busy = true
            sessionEpoch
        }
        if (epoch < 0L) return
        var syncedOk = false
        try {
            val read = try {
                CoreRequests.ytmLibrary()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (classifyError(e) == ErrorKind.AUTH && recoverExpiredSession(epoch)) {
                    CoreRequests.ytmLibrary()
                } else {
                    throw e
                }
            }
            withContext(Dispatchers.Main) {
                if (epoch != sessionEpoch) return@withContext
                // A part that did not answer this time is unknown, not empty: what was there stays.
                library = YtmAccountLibrary(
                    tracks = if ("tracks" in read.missing) library.tracks else read.tracks,
                    albums = if ("albums" in read.missing) library.albums else read.albums,
                    artists = if ("artists" in read.missing) library.artists else read.artists,
                    playlists = if ("playlists" in read.missing) library.playlists else read.playlists,
                    missing = read.missing,
                )
                problem = if (read.missing.isEmpty()) null else Problem.NETWORK
                readAt = currentTimeMillis()
                keep()
                syncedOk = true
            }
            if (syncedOk) {
                LibraryChanges.notifyChanged()
                scope.launch(Dispatchers.IO) { syncHistoryIfDue(epoch = epoch) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                if (epoch == sessionEpoch) failed(e)
            }
        } finally {
            withContext(Dispatchers.Main) {
                if (epoch == sessionEpoch) busy = false
            }
        }
    }

    /**
     * Syncs recent YouTube Music listening history with minimum-interval throttling, in-flight
     * serialization, and exponential backoff on rate limits / transient failures.
     */
    suspend fun syncHistoryIfDue(force: Boolean = false, epoch: Long = sessionEpoch) {
        if (!isConnected || epoch != sessionEpoch) return
        val now = currentTimeMillis()
        if (!force && (now - lastHistorySyncAt < HISTORY_SYNC_MIN_INTERVAL_MS || now < historyNextAllowedAt)) {
            return
        }
        historySyncLock.withLock {
            if (!isConnected || epoch != sessionEpoch) return
            val checkNow = currentTimeMillis()
            if (!force && (checkNow - lastHistorySyncAt < HISTORY_SYNC_MIN_INTERVAL_MS || checkNow < historyNextAllowedAt)) {
                return
            }
            try {
                CoreRequests.ytmSyncHistory()
                lastHistorySyncAt = currentTimeMillis()
                historyNextAllowedAt = lastHistorySyncAt + HISTORY_SYNC_MIN_INTERVAL_MS
                historyBackoffMs = HISTORY_SYNC_MIN_INTERVAL_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val kind = classifyError(e)
                Log.w(TAG, "history sync failed: $kind")
                when (kind) {
                    ErrorKind.AUTH -> withContext(Dispatchers.Main) {
                        if (epoch == sessionEpoch) problem = Problem.EXPIRED
                    }
                    ErrorKind.RATE_LIMITED, ErrorKind.TRANSIENT -> {
                        historyNextAllowedAt = currentTimeMillis() + historyBackoffMs
                        historyBackoffMs = (historyBackoffMs * 2).coerceAtMost(HISTORY_SYNC_MAX_BACKOFF_MS)
                    }
                    else -> {
                        historyNextAllowedAt = currentTimeMillis() + HISTORY_SYNC_MIN_INTERVAL_MS
                    }
                }
            }
        }
    }

    private fun keep() {
        val now = library
        scope.launch(Dispatchers.IO) { runCatching { cacheFile()?.writeTextAtomically(encodeWireString(now)) } }
    }

    private fun failed(e: Exception) {
        Log.w(TAG, "request failed: ${classifyError(e)}")
        problem = if (classifyError(e) == ErrorKind.AUTH) Problem.EXPIRED else Problem.NETWORK
    }

    fun likes(videoId: String): Boolean = library.tracks.any { it.videoId == videoId }

    fun playlist(id: String): YtmPlaylist? = library.playlists.firstOrNull { it.playlistId == id }

    /** Likes or unlikes [track] in the account; shown at once and put back if the site says no. */
    fun setLiked(track: YtmTrack, liked: Boolean) {
        if (!isConnected || likes(track.videoId) == liked) return
        fun show(on: Boolean) {
            val rest = library.tracks.filter { it.videoId != track.videoId }
            library = library.copy(tracks = if (on) listOf(track) + rest else rest)
        }
        show(liked)
        scope.launch {
            try {
                CoreRequests.ytmLike(track.videoId, liked)
                keep()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
                problem = if (problem == Problem.EXPIRED) problem else Problem.NOT_SAVED
                show(!liked)
                LibraryChanges.notifyChanged()
            }
        }
    }

    /** [addToPlaylist] for a screen that does not wait: [done] says whether it worked. */
    fun addLater(id: String, track: YtmTrack, done: (Boolean) -> Unit) {
        scope.launch {
            val ok = runCatching { addToPlaylist(id, listOf(track.videoId)) }
                .onFailure { if (it is CancellationException) throw it else Log.w(TAG, "playlist: ${classifyError(it)}") }.isSuccess
            done(ok)
        }
    }

    /** Throws when the site refuses; a song already there is skipped by it. */
    suspend fun addToPlaylist(id: String, videoIds: List<String>) = CoreRequests.ytmAddToPlaylist(id, videoIds)

    suspend fun songsOf(id: String): YtmPlaylist? =
        runCatching { CoreRequests.ytmPlaylist(id) }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    /** This device's likes and playlists, into the account. Answers how many songs went. */
    suspend fun copyToAccount(repo: YtMusicRepository): Int {
        busy = true
        var sent = 0
        try {
            val likes = repo.favorites.filterNot { likes(it.videoId) }
            likes.forEach { track ->
                CoreRequests.ytmLike(track.videoId, true)
                sent++
                // One a tap would send: hundreds at once look like anything but a person.
                delay(250)
            }
            val names = library.playlists.map { it.title }.toSet()
            repo.playlists.filter { it.items.isNotEmpty() && it.name !in names }.forEach { pl ->
                CoreRequests.ytmCreatePlaylist(pl.name, pl.items.map { it.videoId })
                sent += pl.items.size
                delay(500)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            if (problem == Problem.NETWORK) problem = Problem.NOT_SAVED
        } finally {
            busy = false
        }
        val kept = problem
        refresh()
        if (kept != null) problem = kept
        return sent
    }

    /** The account's likes, albums, artists and playlists, into this device's library (and so into its Drive copy). */
    suspend fun copyToDevice(repo: YtMusicRepository): Int {
        busy = true
        var got = 0
        try {
            val lib = library
            got += repo.keep(lib.tracks, lib.albums, lib.artists.map { YtmArtistRef(it.id, it.name) })
            val names = repo.playlists.map { it.name }.toSet()
            lib.playlists.filter { it.title !in names }.forEach { pl ->
                val songs = songsOf(pl.playlistId)?.tracks.orEmpty()
                if (songs.isNotEmpty()) {
                    val made = repo.createPlaylist(pl.title)
                    got += songs.count { repo.addToPlaylist(made.localId, it) }
                }
            }
        } finally {
            busy = false
        }
        return got
    }
}
