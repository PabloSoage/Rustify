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
import kotlinx.coroutines.NonCancellable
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
    /** Counts connections and disconnections: an answer to an earlier one is dropped. */
    private var sessionEpoch = 0L
    private var startupJob: Job? = null
    private var keepAliveJob: Job? = null
    private val silentRefreshLock = Mutex()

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
            success = keepSignedIn(cookie, expectedEpoch, renew = known)
            if (success) YtMusicRepository.invalidateHomeCache()
            withContext(Dispatchers.Main) { if (success && expectedEpoch == sessionEpoch) startKeepAlive(expectedEpoch) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without the message: it could quote what was pasted.
            val kind = classifyError(e)
            Log.w(TAG, "sign-in failed: $kind")
            // Or the window would sign the same refused account in by itself the next time.
            if (!known && kind == ErrorKind.AUTH) forgetProfile()
            withContext(Dispatchers.Main) {
                if (expectedEpoch != sessionEpoch) return@withContext
                problem = when {
                    kind != ErrorKind.AUTH -> Problem.NETWORK
                    known -> Problem.EXPIRED
                    else -> Problem.REFUSED
                }
            }
        } finally {
            // Also when whoever asked has left the screen, or it would say "checking" until the next start.
            withContext(NonCancellable + Dispatchers.Main) {
                if (expectedEpoch == sessionEpoch) busy = false
            }
        }
        if (success) {
            scope.launch { refresh() }
        }
        return success
    }

    /**
     * Signs [cookie] into the core and keeps it as Google left it, with its short-lived parts renewed. One that Google no
     * longer knows is asked for again, with [renew], to the sign-in window's own profile, without showing it. False when
     * the account was changed meanwhile.
     */
    private suspend fun keepSignedIn(cookie: String, epoch: Long, renew: Boolean): Boolean {
        var used = cookie
        val who = try {
            CoreRequests.ytmSignIn(cookie)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!renew || classifyError(e) != ErrorKind.AUTH) throw e
            used = renewed(epoch) ?: throw e
            CoreRequests.ytmSignIn(used)
        }
        return withContext(Dispatchers.Main) {
            if (epoch != sessionEpoch) return@withContext false
            account = who.copy(refreshedCookie = null)
            platform?.prefs()?.putString(COOKIE, who.refreshedCookie?.takeIf { it.isNotBlank() } ?: used)
            true
        }
    }

    private suspend fun renewed(epoch: Long): String? = silentRefreshLock.withLock {
        if (epoch != sessionEpoch) return@withLock null
        silentCookieRefresher?.invoke()?.takeIf { it.isNotBlank() }
    }

    /** Waits for a renewal under way, which has the profile open. */
    private suspend fun forgetProfile() = silentRefreshLock.withLock {
        withContext(Dispatchers.IO) { runCatching { clearLoginProfile?.invoke() } }
    }

    private suspend fun signInAgain(epoch: Long): Boolean {
        val cookie = platform?.prefs()?.getString(COOKIE)?.takeIf { it.isNotBlank() } ?: return false
        return keepSignedIn(cookie, epoch, renew = true)
    }

    /** Google's short-lived cookies last hours: they are renewed while the app stays open. */
    private fun startKeepAlive(epoch: Long) {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (true) {
                delay(KEEP_ALIVE_INTERVAL_MS)
                if (epoch != sessionEpoch || !isConnected) return@launch
                try {
                    if (!signInAgain(epoch)) return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "the session was not renewed: ${classifyError(e)}")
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
        }
        withContext(Dispatchers.IO) {
            cacheFile()?.writeTextAtomically("{}")
            // Home keeps a shelf of what the account played.
            platform?.filesDir?.child(YtMusicRepository.HOME_FILE)?.writeTextAtomically("{}")
        }
        forgetProfile()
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
                if (classifyError(e) != ErrorKind.AUTH || !signInAgain(epoch)) throw e
                CoreRequests.ytmLibrary()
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
            if (syncedOk) LibraryChanges.notifyChanged()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                if (epoch == sessionEpoch) failed(e)
            }
        } finally {
            // Also when whoever asked has left the screen, or it would say "checking" until the next start.
            withContext(NonCancellable + Dispatchers.Main) {
                if (epoch == sessionEpoch) busy = false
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
