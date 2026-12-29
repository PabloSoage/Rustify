// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/player/SpotifyWindow.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.engine.EngineCommand
import com.varuna.rustify.engine.EngineEvent
import com.varuna.rustify.engine.PlayerBackend
import com.varuna.rustify.engine.StreamResolver
import com.varuna.rustify.platform.AppDirs
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.LoginHelper
import java.io.File
import java.io.IOException
import java.io.Writer
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the page of the player's window says it is doing (`player.js`). */
@Serializable
internal data class PageState(
    val event: String = "",
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val title: String? = null,
    val trackId: String? = null,
    val signedIn: Boolean = false,
    val canPlay: Boolean = false,
    val url: String? = null,
    val error: String? = null,
)

/** One song asked of the page, followed until it ends or is given up on: pure, so that it is tested without a page. */
internal class PageSong(private val id: String, private val lengthMs: Long) {
    enum class Turn { WAIT, STARTED, GOES_ON, ENDED, REFUSED }

    var started = false
        private set
    private var lastMs = 0L

    /** [waitedMs] is how long ago it was asked for. */
    fun on(page: PageState, waitedMs: Long): Turn {
        val itself = if (page.trackId != null) page.trackId == id else page.durationMs > 0 && abs(page.durationMs - lengthMs) < SAME_LENGTH_MS
        if (!started) {
            if (itself && page.playing) {
                started = true
                lastMs = page.positionMs
                return Turn.STARTED
            }
            return when {
                // Something else sounds with a name of its own: the page chose another song.
                page.playing && page.trackId != null && !itself && waitedMs > OTHER_SONG_MS -> Turn.REFUSED
                // Something else that is no song goes before it, and has its own length.
                page.playing && page.trackId == null -> if (waitedMs > BEFORE_IT_MS) Turn.REFUSED else Turn.WAIT
                waitedMs > PATIENCE_MS -> Turn.REFUSED
                else -> Turn.WAIT
            }
        }
        val wasAtItsEnd = lengthMs > 0 && lastMs > lengthMs - LAST_MOMENT_MS
        if (!itself || wasAtItsEnd && (!page.playing || page.positionMs < lastMs)) return Turn.ENDED
        lastMs = page.positionMs
        return Turn.GOES_ON
    }

    /** Moved by hand: near the end is no longer the end. */
    fun movedTo(ms: Long) {
        lastMs = ms
    }

    companion object {
        const val SAME_LENGTH_MS = 4_000L
        const val LAST_MOMENT_MS = 2_500L
        const val OTHER_SONG_MS = 6_000L
        const val PATIENCE_MS = 20_000L
        const val BEFORE_IT_MS = 120_000L
    }
}

/**
 * Spotify's own web player as where its songs sound (`rustify-login --player`, player.rs), with the queue and the
 * controls still the app's. The engine plays everything else, and any song the page does not: the switch is
 * `web_player_backend`, the phone's.
 */
class SpotifyWindow(
    private val core: PlayerBackend,
    private val scope: CoroutineScope,
    private val settings: KeyValueStore,
) : PlayerBackend by core {
    private val json = Json { ignoreUnknownKeys = true }
    private val own = Channel<EngineEvent>(Channel.UNLIMITED)

    /** Songs handed out as the page's, with their length. */
    private val songs = ConcurrentHashMap<String, FullTrack>()

    /** What the page would not play, this session. */
    private val refused = ConcurrentHashMap.newKeySet<String>()
    private var others: StreamResolver.Sources? = null

    private class Loaded(val token: Long, val id: String, val song: PageSong, val command: EngineCommand.Load, val at: Long = System.currentTimeMillis())

    private var loaded: Loaded? = null
    private var watch: Job? = null
    private var volume = 1f
    private var process: Process? = null
    private var input: Writer? = null
    private var page = PageState()

    /** Whether the page has an account; null before it said. */
    val signedIn = MutableStateFlow<Boolean?>(null)

    val available: Boolean get() = LoginHelper.locate() != null

    /** Whether Spotify's songs go to the page now. */
    var enabled: Boolean
        get() = settings.getBoolean(KEY, false) && available
        set(on) {
            settings.putBoolean(KEY, on)
            refused.clear()
            if (on) show() else close()
        }

    /** [chain], with the page before it for the songs that are Spotify's. */
    fun before(chain: StreamResolver.Sources): StreamResolver.Sources {
        others = chain
        return object : StreamResolver.Sources {
            override suspend fun resolve(track: FullTrack, hint: String?): StreamResolver.Stream? {
                val id = (TrackRef.parse(track.id.orEmpty()) as? TrackRef.Spotify)?.id
                if (id == null || !hint.isNullOrBlank() || !enabled || signedIn.value == false || id in refused) return chain.resolve(track, hint)
                songs[id] = track
                return StreamResolver.Stream(url = SCHEME + id)
            }
        }
    }

    override fun events(): Flow<EngineEvent> =
        // What the engine says while the page plays is about nothing anybody hears.
        merge(core.events().filter { loaded == null || it is EngineEvent.Heard }, own.receiveAsFlow())

    override fun send(command: EngineCommand) {
        when (command) {
            is EngineCommand.Load -> {
                val id = command.uri.removePrefix(SCHEME).takeIf { command.uri.startsWith(SCHEME) }
                if (id == null) {
                    leave()
                    core.send(command)
                } else {
                    open(command, id)
                }
            }
            // The page has one song at a time, and the engine is not to go on from one it does not have.
            is EngineCommand.Preload -> if (loaded == null && !command.uri.startsWith(SCHEME)) core.send(command)
            is EngineCommand.SetVolume -> {
                volume = command.volume
                core.send(command)
                if (loaded?.song?.started == true) say("volume") { put("to", volume) }
            }
            EngineCommand.Play -> if (loaded != null) say("play") else core.send(command)
            EngineCommand.Pause -> if (loaded != null) say("pause") else core.send(command)
            is EngineCommand.Seek -> loaded?.let {
                it.song.movedTo(command.positionMs)
                say("seek") { put("ms", command.positionMs) }
                own.trySend(EngineEvent.Position(it.token, command.positionMs))
            } ?: core.send(command)
            EngineCommand.Stop -> {
                leave()
                core.send(command)
            }
            else -> core.send(command)
        }
    }

    private fun open(command: EngineCommand.Load, id: String) {
        core.send(EngineCommand.Stop)
        val song = PageSong(id, songs[id]?.durationMs?.toLong() ?: 0L)
        val now = Loaded(command.token, id, song, command)
        loaded = now
        own.trySend(EngineEvent.Loading(command.token))
        if (!start()) return elsewhere(now)
        // Only the song asked for is heard.
        say("volume") { put("to", 0) }
        say("open") { put("uri", SCHEME + id) }
        watch?.cancel()
        watch = scope.launch {
            // The page says nothing while nothing changes, and a page that never answers says nothing at all.
            while (loaded === now && !song.started) {
                delay(1_000)
                if (loaded === now && !song.started) follow(page)
            }
        }
    }

    private fun follow(state: PageState) {
        val now = loaded ?: return
        when (now.song.on(state, System.currentTimeMillis() - now.at)) {
            PageSong.Turn.WAIT -> Unit
            PageSong.Turn.STARTED -> {
                own.trySend(EngineEvent.Ready(now.token, state.durationMs))
                if (now.command.startMs > 0) {
                    now.song.movedTo(now.command.startMs)
                    say("seek") { put("ms", now.command.startMs) }
                }
                if (!now.command.play) say("pause")
                say("volume") { put("to", volume) }
                own.trySend(EngineEvent.State(now.command.play))
            }
            PageSong.Turn.GOES_ON -> {
                own.trySend(EngineEvent.State(state.playing))
                own.trySend(EngineEvent.Position(now.token, state.positionMs))
            }
            PageSong.Turn.ENDED -> {
                leave()
                own.trySend(EngineEvent.Ended(now.token))
            }
            PageSong.Turn.REFUSED -> {
                Log.w(TAG, "the page did not play ${now.id}: playing it from the other sources")
                refused += now.id
                elsewhere(now)
            }
        }
    }

    /** The song from the sources there were before the page, under the same token. */
    private fun elsewhere(from: Loaded) {
        leave()
        scope.launch {
            val stream = songs[from.id]?.let { others?.resolve(it, null) }
            if (stream?.plays == true) core.send(from.command.copy(uri = stream.url))
            else own.trySend(EngineEvent.Error(from.token, code = "unsupported", kind = "permanent", message = stream?.error ?: "Spotify's web player did not play it"))
        }
    }

    private fun leave() {
        watch?.cancel()
        if (loaded != null) say("pause")
        loaded = null
    }

    /** Opens the window: to sign in, or just to look at it. */
    fun show() {
        if (start()) say("show")
    }

    fun close() {
        loaded?.let(::elsewhere)
        runCatching { input?.close() }
        input = null
        process = null
        signedIn.value = null
    }

    private fun say(what: String, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) {
        val line: JsonObject = buildJsonObject {
            put("do", what)
            more()
        }
        try {
            input?.run {
                write("$line\n")
                flush()
            }
        } catch (e: IOException) {
            Log.w(TAG, "the player's window is gone", e)
            input = null
            process = null
        }
    }

    private fun start(): Boolean {
        if (process?.isAlive == true && input != null) return true
        val helper = LoginHelper.locate() ?: return false
        return try {
            val p = ProcessBuilder(
                listOf(
                    LoginHelper.runnable(helper).absolutePath, "--player", "--hidden",
                    "--title", "Rustify — Spotify", "--data", File(AppDirs.data, "web-player").absolutePath,
                ) + LoginHelper.proxy(),
            ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            process = p
            input = p.outputStream.bufferedWriter(Charsets.UTF_8)
            page = PageState()
            thread(isDaemon = true, name = "rustify-web-player") {
                runCatching {
                    p.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        val state = runCatching { json.decodeFromString(PageState.serializer(), line) }.getOrNull() ?: return@forEachLine
                        scope.launch { heard(p, state) }
                    }
                }
                scope.launch { if (process === p) close() }
            }
            true
        } catch (e: IOException) {
            Log.w(TAG, "could not start the player's window", e)
            false
        }
    }

    private fun heard(from: Process, state: PageState) {
        if (from !== process) return
        when {
            state.error != null -> Log.w(TAG, "the player's window failed: ${state.error}")
            state.event == "link" -> state.url?.takeIf { it.startsWith("https://") }?.let { url ->
                runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
            }
            state.event == "state" -> {
                page = state
                if (state.canPlay && signedIn.value != state.signedIn) {
                    signedIn.value = state.signedIn
                    // Nothing sounds there without an account, and it is asked for there.
                    if (!state.signedIn) say("show")
                }
                follow(state)
            }
        }
    }

    companion object {
        const val KEY = "web_player_backend"
        const val SCHEME = "spotify:track:"
        private const val TAG = "SpotifyWindow"

        /** The one of the running app, for its settings. */
        var current: SpotifyWindow? = null
    }
}
