package com.varuna.rustify.watch

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import com.varuna.rustify.bridge.AndroidLocalMusicScanner
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsRepository
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackFavorites
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.player.BrowseTree
import com.varuna.rustify.player.AudioPlayerService
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.toSong
import com.varuna.rustify.ui.AndroidAppPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import java.util.concurrent.ConcurrentHashMap

/**
 * The phone's half of the watch app: it says what plays while a watch is looked at, does what the watch asks and shows it
 * the library, which is the tree Android Auto already browses.
 */
class WatchDesk(private val app: Context) : WatchEars {
    lateinit var wire: WatchWire
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Until when each watch is told, and what it was told last and when. */
    private class Watching(val until: Long, var told: WatchNow? = null, var at: Long = 0)
    private val watching = ConcurrentHashMap<String, Watching>()
    private var telling: Job? = null
    private val ytm by lazy { YtMusicRepository(AndroidAppPlatform(app).filesDir) }

    private val tracks = ListSerializer(PlayEvent.serializer())

    override fun heard(from: String, path: String, body: ByteArray) {
        when (path) {
            WatchPaths.HELLO -> hello(from, WatchWords.unpack(body) ?: WatchHello())
            WatchPaths.BYE -> watching.remove(from)
            WatchPaths.DO -> WatchWords.unpack<WatchCommand>(body)?.let { scope.launch { act(it) } }
            WatchPaths.SHELF -> WatchWords.unpack<WatchAsk>(body)?.let { scope.launch { wire.say(from, WatchPaths.SHELF, shelf(it)) } }
            WatchPaths.SONG -> WatchWords.unpack<PlayEvent>(body)?.let { WatchSongWorker.start(app, from, it) }
            WatchPaths.PLAYS -> WatchWords.unpack(tracks, body)?.let { scope.launch { keepPlays(from, it) } }
        }
    }

    private suspend fun player(): AudioPlayerService = withContext(Dispatchers.Main) {
        // The process may have been started for this alone: the core needs to know where its things are.
        if (AudioPlayerService.instance == null) NativeEngine.initCacheDir(app.filesDir.absolutePath)
        AudioPlayerService.getInstance(app)
    }

    // --- What plays ---

    private fun hello(from: String, hello: WatchHello) {
        watching[from] = Watching(SystemClock.elapsedRealtime() + WatchPaths.WATCHED_MS)
        scope.launch {
            val st = player().state.value
            tell(st)
            val track = st.currentTrack ?: return@launch
            if (hello.cover != track.id) sendCover(from, track)
            if (hello.lyrics != track.id) sendLyrics(from, track)
        }
        synchronized(this) {
            if (telling?.isActive != true) telling = scope.launch { follow() }
        }
    }

    /** Tells the watches while there is one looked at. */
    private suspend fun follow() {
        val state = player().state
        coroutineScope {
            val told = launch { state.collect(::tell) }
            val songs = launch {
                state.map { it.currentTrack }.distinctUntilChanged { a, b -> a?.id == b?.id }.collectLatest { track ->
                    if (track == null) return@collectLatest
                    watching.keys.forEach { sendCover(it, track); sendLyrics(it, track) }
                }
            }
            while (true) {
                delay(5_000)
                // The volume is not in the player's state: it is told with this.
                tell(state.value)
                val now = SystemClock.elapsedRealtime()
                watching.entries.removeIf { it.value.until < now }
                if (watching.isEmpty()) break
            }
            told.cancel()
            songs.cancel()
        }
    }

    private suspend fun tell(st: AudioPlayerState) {
        val at = SystemClock.elapsedRealtime()
        val now = nowOf(st)
        for ((to, w) in watching) {
            if (!now.differsFrom(w.told, at - w.at)) continue
            w.told = now
            w.at = at
            wire.say(to, WatchPaths.NOW, WatchWords.pack(now))
        }
    }

    private fun nowOf(st: AudioPlayerState): WatchNow {
        val track = st.currentTrack ?: return WatchNow(volume = volume())
        return WatchNow(
            id = track.id.orEmpty(), title = track.name, artist = track.artists.joinToString(", ") { it.name },
            playing = st.isPlaying, loading = st.isBuffering, positionMs = st.positionMs,
            durationMs = st.durationMs.takeIf { it > 0 } ?: track.durationMs.toLong(),
            liked = TrackFavorites.isSaved(AndroidAppPlatform(app).filesDir, track),
            shuffle = st.isShuffle, repeat = st.isRepeat, volume = volume(),
        )
    }

    private fun volume(): Int = app.getSystemService(AudioManager::class.java)?.let {
        100 * it.getStreamVolume(AudioManager.STREAM_MUSIC) / it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    } ?: 0

    private suspend fun sendCover(to: String, track: FullTrack) {
        val jpeg = WatchCover.of(app, track, WatchCover.SCREEN) ?: return
        wire.say(to, WatchPaths.COVER, WatchWords.packCover(track.id.orEmpty(), jpeg))
    }

    private suspend fun sendLyrics(to: String, track: FullTrack) {
        val id = track.id ?: return
        val player = player()
        // The player fetches them by itself as the song starts; it is waited for rather than asked twice.
        val lyrics = withTimeoutOrNull(LYRICS_WAIT_MS) { player.preloadedLyrics.first { it != null && player.preloadedLyricsTrackId == id } }
            ?: lyricsOf(app, track)
        wire.say(to, WatchPaths.LYRICS, WatchWords.pack(WatchLyrics(id, lyrics)))
    }

    // --- What the watch asks ---

    private suspend fun act(command: WatchCommand) {
        val player = player()
        if (command.what == WatchDo.PLAY_SHELF) return playShelf(player, command)
        withContext(Dispatchers.Main) {
            runCatching {
                when (command.what) {
                    WatchDo.PLAY -> player.play()
                    WatchDo.PAUSE -> player.pause()
                    WatchDo.NEXT -> player.skipToNext()
                    WatchDo.PREVIOUS -> player.skipToPrevious()
                    WatchDo.SEEK -> player.seekTo(command.value)
                    WatchDo.MODE -> player.cyclePlaybackMode()
                    WatchDo.LOUDER, WatchDo.QUIETER -> app.getSystemService(AudioManager::class.java)?.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        if (command.what == WatchDo.LOUDER) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0,
                    )
                    WatchDo.LIKE, WatchDo.PLAY_SHELF -> Unit
                }
            }.onFailure { Log.w(TAG, "${command.what} could not be done", it) }
        }
        if (command.what == WatchDo.LIKE) runCatching {
            TrackFavorites.toggle(AndroidAppPlatform(app).filesDir, player.state.value.currentTrack)
        }.onFailure { Log.w(TAG, "the like could not be changed", it) }
        tell(player.state.value)
    }

    private suspend fun playShelf(player: AudioPlayerService, command: WatchCommand) {
        val place = command.value.toInt()
        val songs = songsOf(command.id, whole = true)
        withContext(Dispatchers.Main) {
            runCatching {
                if (command.id == QUEUE) player.playSpecificTrackInQueue(songs[place].id!!, queueIndex = place)
                else player.loadPlaylist(songs, place)
            }.onFailure { Log.w(TAG, "that list could not be played", it) }
        }
    }

    private fun library(): SpotifyRepository =
        SpotifyRepository.instance ?: SpotifyRepository(AndroidAppPlatform(app), AndroidLocalMusicScanner(app))

    private suspend fun songsOf(shelf: String, whole: Boolean): List<FullTrack> {
        val repo = library()
        val all = runCatching {
            when {
                // The screens' list fills up in parts after the start.
                shelf == "cat_liked" -> repo.getAllLikedTracks()
                whole && shelf.startsWith("spl:") -> repo.getAllPlaylistTracks(shelf.removePrefix("spl:"))
                whole && shelf.startsWith("salb:") -> repo.getAllAlbumTracks(shelf.removePrefix("salb:"))
                else -> null
            }
        }.getOrNull()
        return (all ?: BrowseTree.children(AndroidAppPlatform(app), AudioPlayerService.getInstance(app), shelf, ytm).mapNotNull { it.track }).filter { it.id != null }
    }

    private suspend fun shelf(ask: WatchAsk): ByteArray {
        player()
        library()
        val folders = BrowseTree.children(AndroidAppPlatform(app), AudioPlayerService.getInstance(app), ask.shelf, ytm).filter { it.browsable }.map { WatchFolder(it.id, it.title, it.subtitle) }
        // Stations are only heard online, from the phone.
        var songs = if (folders.isEmpty()) songsOf(ask.shelf, ask.whole).filterNot { TrackRef.isRadio(it.id) }.mapNotNull { it.toSong() } else emptyList()
        while (true) {
            val packed = WatchWords.pack(WatchShelf(ask.shelf, ask.whole, folders.take(MOST_FOLDERS), songs))
            if (packed.size <= WatchWords.MESSAGE_MAX || songs.isEmpty()) return packed
            songs = songs.take(songs.size * 3 / 4)
        }
    }

    /** The core leaves out those it has already, so a watch that did not hear the answer can say them again. */
    private suspend fun keepPlays(from: String, plays: List<PlayEvent>) {
        NativeEngine.initCacheDir(app.filesDir.absolutePath)
        runCatching { ListeningTracker.importEvents(AndroidAppPlatform(app), RustifyJson.encodeToString(tracks, plays)) }
            .onSuccess { wire.say(from, WatchPaths.PLAYS, WatchWords.pack(plays.size)) }
            .onFailure { Log.w(TAG, "the watch's plays could not be kept", it) }
    }

    companion object {
        private const val TAG = "WatchDesk"
        private const val QUEUE = "sec_queue"
        private const val LYRICS_WAIT_MS = 12_000L
        private const val MOST_FOLDERS = 400

        suspend fun lyricsOf(app: Context, track: FullTrack) = runCatching {
            LyricsRepository.getLyrics(app, track.id.orEmpty(), track.artists.firstOrNull()?.name.orEmpty(), track.name, track.durationMs / 1000)
        }.getOrNull()
    }
}
