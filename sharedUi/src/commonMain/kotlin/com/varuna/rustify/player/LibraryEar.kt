package com.varuna.rustify.player

import com.varuna.rustify.bridge.DavMusic
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LocalLibrary
import com.varuna.rustify.bridge.SmartDownloads
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.platform.IO
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

/**
 * Listens to the songs that are on this device before they are played, for what is built over how one's music sounds:
 * asking for it, a session, the map. A song that would have to be fetched is not: that one, when it plays.
 */
object LibraryEar {
    /** [total] songs were not known when it began, [done] of them are by now or could not be read. */
    data class Progress(val done: Int = 0, val total: Int = 0, val running: Boolean = false)

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val one = Mutex()

    /** Each keeps a decoder open, and a phone gives an app only so many. */
    private const val MOST_AT_ONCE = 6
    private var job: Job? = null

    /** The songs on this device nobody has listened to, and where each is. */
    suspend fun missing(platform: AppPlatform): List<Pair<FullTrack, String>> = withContext(Dispatchers.IO) {
        val here = LinkedHashMap<String, Pair<FullTrack, String>>()
        LocalLibrary.cachedLocalTracks(platform.filesDir).forEach { track ->
            val id = track.id ?: return@forEach
            // Those in a folder elsewhere would all be fetched whole: each is heard when it plays.
            val url = TrackRef.localUriOf(id)?.takeUnless(DavMusic::isHere) ?: return@forEach
            if (SongInsights.worthIt(track)) here[id] = track to url
        }
        likes().forEach { track ->
            val id = track.id ?: return@forEach
            if (id in here || !SongInsights.worthIt(track)) return@forEach
            SmartDownloads.streamFor(platform, track)?.let { here[id] = track to it.url }
        }
        if (here.isEmpty()) return@withContext emptyList()
        val unheard = SongInsights.asked("soundsMissing") { CoreRequests.soundsMissing(here.keys.toList()) }.orEmpty()
        unheard.mapNotNull { here[it] }
    }

    /** One's likes, as far as they are loaded: a song never decoded here is taken to sound as its artist does. */
    fun likes(): List<FullTrack> = SpotifyRepository.instance?.likedTracks?.toList().orEmpty()

    fun likedSongs(): List<PlayEvent> = likes().mapNotNull { it.toSong() }

    /** Listens to all of them, as many at once as there are cores to spare; only one of these at a time. */
    suspend fun listen(platform: AppPlatform) {
        if (!one.tryLock()) return
        try {
            val songs = missing(platform)
            _progress.value = Progress(0, songs.size, running = songs.isNotEmpty())
            val turns = Semaphore((SongInsights.asked("coresToSpare") { CoreRequests.coresToSpare() } ?: 1).coerceIn(1, MOST_AT_ONCE))
            coroutineScope {
                for ((track, url) in songs) {
                    turns.acquire()
                    launch {
                        try {
                            // One that cannot be read is not tried again until the next time.
                            if (SongInsights.asked("songListen") { SongInsights.ears.listen(track.id!!, url) } != null) SongInsights.heard(track)
                            _progress.update { it.copy(done = it.done + 1) }
                        } finally {
                            turns.release()
                        }
                    }
                }
            }
        } finally {
            _progress.update { it.copy(running = false) }
            one.unlock()
        }
    }

    fun start(platform: AppPlatform) {
        if (job?.isActive == true) return
        job = scope.launch { listen(platform) }
    }

    fun stop() {
        job?.cancel()
    }
}
