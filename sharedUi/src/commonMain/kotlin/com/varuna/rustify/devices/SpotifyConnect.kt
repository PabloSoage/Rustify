package com.varuna.rustify.devices

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.PlaybackContext
import com.varuna.rustify.player.PlayerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import kotlin.math.abs
import kotlin.random.Random

@Serializable
data class ConnectDevice(
    val id: String = "",
    val name: String = "",
    val kind: String = "",
    /** Null where it cannot be changed. */
    val volume: Float? = null,
    val active: Boolean = false,
    val me: Boolean = false,
    val canPlay: Boolean = false,
)

@Serializable
data class ConnectPlaying(
    val uri: String = "",
    val context: String = "",
    val title: String = "",
    val artist: String = "",
    val image: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val paused: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: String = "off",
    val next: List<String> = emptyList(),
)

@Serializable
data class ConnectView(val devices: List<ConnectDevice> = emptyList(), val playing: ConnectPlaying? = null)

@Serializable
data class ConnectOrder(
    val what: String = "",
    val context: String = "",
    val uri: String = "",
    val index: Int? = null,
    val tracks: List<String> = emptyList(),
    val positionMs: Long = 0,
    val paused: Boolean = false,
    val shuffle: Boolean? = null,
    val repeat: String? = null,
    val volume: Float = 0f,
)

/** The core's half ([CoreRequests]), and a made up one in the tests. */
interface ConnectCore {
    suspend fun join(config: JsonObject)
    suspend fun poll(timeoutMs: Int): List<JsonObject>
    suspend fun publish(mine: JsonObject)
    suspend fun send(to: String, body: JsonObject)
    suspend fun leave()
}

object NativeConnectCore : ConnectCore {
    override suspend fun join(config: JsonObject) = CoreRequests.connectJoin(config)
    override suspend fun poll(timeoutMs: Int) = CoreRequests.connectPoll(timeoutMs)
    override suspend fun publish(mine: JsonObject) = CoreRequests.connectPublish(mine)
    override suspend fun send(to: String, body: JsonObject) = CoreRequests.connectSend(to, body)
    override suspend fun leave() = CoreRequests.connectLeave()
}

/** Where an order's songs come from: Spotify's lists, by their ids. */
interface ConnectSongs {
    suspend fun song(id: String): FullTrack?
    /** The whole of an album, a playlist, an artist's best or the liked songs, and what it is; null for what it does not know. */
    suspend fun list(uri: String): Pair<PlaybackContext, List<FullTrack>>?
}

/**
 * Spotify Connect: the devices where the account is, driven from here, and this one driven from them. What is played here
 * comes from Rustify's sources, as any other song.
 *
 * Off until it is turned on. Who only looks is connected while the list is open and no longer. This device takes the account's
 * playback only when it is asked to, never because a song was started in it.
 */
class SpotifyConnect(
    private val scope: CoroutineScope,
    private val core: ConnectCore,
    private val prefs: KeyValueStore,
    private val player: PlayerController,
    private val songs: ConnectSongs,
    private val name: String,
    private val kind: String,
) {
    data class Ui(
        val on: Boolean = false,
        val receive: Boolean = false,
        val connected: Boolean = false,
        val view: ConnectView = ConnectView(),
        /** When [view] came, to know where its song is by now. */
        val at: Long = 0,
        val failed: Boolean = false,
    )

    private val _ui = MutableStateFlow(Ui(on = prefs.getBoolean(ON, false), receive = prefs.getBoolean(RECEIVE, false)))
    val ui: StateFlow<Ui> = _ui

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var watchers = 0
    private var filling: Job? = null

    /** The account's playback is this device's. */
    private var mine = false
    /** And the others were seen to know. */
    private var known = false
    private var said: Said? = null

    private data class Said(val song: String?, val playing: Boolean, val shuffle: Boolean, val repeat: Boolean, val length: Int, val position: Long, val at: Long)

    private fun id(): String = prefs.getString(ID) ?: Random.nextBytes(20).toHexString().also { prefs.putString(ID, it) }

    fun start() {
        scope.launch { run() }
        scope.launch { while (isActive) { listen() } }
        scope.launch { player.state.collect { tell(it) } }
    }

    fun setOn(on: Boolean) {
        prefs.putBoolean(ON, on)
        _ui.update { it.copy(on = on) }
        wake.trySend(Unit)
    }

    fun setReceive(on: Boolean) {
        prefs.putBoolean(RECEIVE, on)
        _ui.update { it.copy(receive = on) }
        wake.trySend(Unit)
    }

    /** The list of devices is on the screen, or no longer. */
    fun watch(on: Boolean) {
        watchers += if (on) 1 else -1
        wake.trySend(Unit)
    }

    private suspend fun run() {
        var joined: Boolean? = null
        while (scope.isActive) {
            val now = _ui.value
            // As what: one of the devices, somebody who looks, or neither.
            val wanted = if (!now.on) null else if (now.receive) true else false.takeIf { watchers > 0 }
            if (wanted != joined) {
                quietly {
                    if (joined != null) core.leave()
                    joined = null
                    mine = false
                    _ui.update { it.copy(connected = false, view = ConnectView(), failed = false) }
                    if (wanted != null) core.join(buildJsonObject {
                        put("name", name)
                        put("id", id())
                        put("kind", kind)
                        put("receive", wanted)
                    })
                    joined = wanted
                }
            }
            if (wanted == joined) wake.receive() else delay(5_000)
        }
    }

    private suspend fun listen() {
        val now = _ui.value
        if (!now.on || !now.receive && watchers == 0) return delay(300)
        val began = currentTimeMillis()
        val news = quietly { core.poll(20_000) }.orEmpty()
        for (one in news) quietly { hear(one) }
        // Nothing to wait on yet, or the core refused: not asked again and again.
        if (news.isEmpty() && currentTimeMillis() - began < 200) delay(300)
    }

    internal suspend fun hear(news: JsonObject) {
        when ((news["event"] as? JsonPrimitive)?.contentOrNull) {
            "open" -> _ui.update { it.copy(connected = true, failed = false) }
            "closed" -> _ui.update { it.copy(connected = false, failed = true) }
            "changed" -> look(RustifyJson.decodeFromJsonElement(news["view"] ?: return))
            "asked" -> obey(RustifyJson.decodeFromJsonElement(news["order"] ?: return))
        }
    }

    private fun look(view: ConnectView) {
        _ui.update { it.copy(view = view, at = currentTimeMillis()) }
        if (!mine) return
        val active = view.devices.firstOrNull { it.active }
        if (active?.me == true) known = true
        // Another one took it: only once the others had seen it here, for what they say first is still from before.
        else if (active != null && known) {
            mine = false
            said = null
            player.pause()
        }
    }

    internal suspend fun obey(order: ConnectOrder) {
        when (order.what) {
            "play" -> play(order)
            "pause" -> player.pause()
            "resume" -> player.play()
            "next" -> player.skipToNext()
            "previous" -> player.skipToPrevious()
            "seek" -> player.seekTo(order.positionMs)
            "options" -> options(order)
            "add" -> songs.song(order.uri.substringAfterLast(':'))?.let(player::enqueue)
            "queue" -> player.replaceAutoQueueAfterCurrent(order.tracks.mapNotNull { quietly { songs.song(it.substringAfterLast(':')) } })
            "volume" -> player.setVolume(order.volume)
        }
    }

    /** The song at once, and what goes after it when it is known. */
    private suspend fun play(order: ConnectOrder) {
        filling?.cancel()
        val asked = order.uri.ifEmpty { order.index?.let(order.tracks::getOrNull).orEmpty() }
            .ifEmpty { if (order.context.isEmpty()) order.tracks.firstOrNull().orEmpty() else "" }
        val first = if (asked.isEmpty()) null else songs.song(asked.substringAfterLast(':'))
        if (first == null) {
            // A whole list, from its beginning or its place.
            val (context, all) = songs.list(order.context) ?: return
            if (all.isEmpty()) return
            begin(all, (order.index ?: 0).coerceIn(all.indices), context, order)
            return
        }
        begin(listOf(first), 0, null, order)
        filling = scope.launch {
            quietly {
                val all = songs.list(order.context)?.second?.takeIf { list -> list.any { it.id == first.id } }
                    ?: order.tracks.mapNotNull { uri -> if (uri == asked) first else quietly { songs.song(uri.substringAfterLast(':')) } }.takeIf { first in it }
                    ?: return@quietly
                player.replaceQueuePreservingCurrent(all, first.id)
                options(order)
            }
        }
    }

    private suspend fun begin(tracks: List<FullTrack>, index: Int, context: PlaybackContext?, order: ConnectOrder) {
        mine = true
        known = false
        said = null
        player.loadPlaylist(tracks, index, context = context, startPositionMs = order.positionMs)
        if (order.paused) player.pause(immediate = true)
        if (tracks.size > 1) options(order)
        tell(player.state.value)
    }

    /** Rustify's button goes from in order to shuffled to the same song again: pressed until it is as asked. */
    private fun options(order: ConnectOrder) {
        repeat(3) {
            val now = player.state.value
            val same = order.repeat == "one"
            val shuffled = order.shuffle ?: now.isShuffle
            if (order.repeat != null && now.isRepeat != same || !same && now.isShuffle != shuffled) player.cyclePlaybackMode() else return
        }
    }

    /** To the others, what plays here: when it changes, or it jumps. */
    private suspend fun tell(state: AudioPlayerState) {
        if (!mine) return
        val at = currentTimeMillis()
        val now = Said(state.currentTrack?.id, state.isPlaying, state.isShuffle, state.isRepeat, state.queue.size, state.positionMs, at)
        val before = said
        val moved = if (before?.playing == true) before.position + (at - before.at) else before?.position ?: 0
        if (before != null && now.copy(position = 0, at = 0) == before.copy(position = 0, at = 0) && abs(now.position - moved) < 2_500) return
        said = now
        quietly { core.publish(told(state)) }
    }

    private fun told(state: AudioPlayerState) = buildJsonObject {
        val here = player.currentQueuePosition(state)
        put("active", true)
        put("uri", uriOf(state.currentTrack).orEmpty())
        put("positionMs", state.positionMs)
        put("durationMs", state.durationMs.takeIf { it > 0 } ?: state.currentTrack?.durationMs?.toLong() ?: 0L)
        put("paused", !state.isPlaying && !state.isBuffering)
        put("shuffle", state.isShuffle)
        put("repeat", if (state.isRepeat) "one" else "off")
        put("volume", player.volume?.value ?: 1f)
        putJsonArray("previous") { state.queue.take(here.coerceAtLeast(0)).takeLast(TOLD).forEach { t -> uriOf(t)?.let { add(it) } } }
        putJsonArray("next") { state.queue.drop(here + 1).take(TOLD).forEach { t -> uriOf(t)?.let { add(it) } } }
    }

    // ---- Driving the others ------------------------------------------------------------------------

    fun control(id: String, what: String, value: JsonPrimitive? = null) = ask(id) {
        put("what", what)
        if (value != null) put("value", value)
    }

    /** What plays somewhere else goes on in [id]. */
    fun passTo(id: String) = control(id, "transfer")

    /** What plays here goes on in [id]. */
    fun sendTo(id: String) {
        val state = player.state.value
        val uri = uriOf(state.currentTrack) ?: return
        ask(id, then = { mine = false; player.pause() }) {
            put("what", "play")
            put("context", uri)
            put("value", uri)
            put("positionMs", state.positionMs)
        }
    }

    /** What plays there goes on here. */
    fun bringHere() {
        val now = _ui.value
        val playing = now.view.playing ?: return
        val from = now.view.devices.firstOrNull { it.active && !it.me }
        scope.launch {
            quietly {
                play(ConnectOrder("play", playing.context, playing.uri, null, listOf(playing.uri) + playing.next, positionOf(now), shuffle = playing.shuffle, repeat = playing.repeat))
                // Without this device in Spotify's list, nobody is told that it is the one that plays.
                if (!now.receive) mine = false
                if (from != null) core.send(from.id, buildJsonObject { put("what", "pause") })
            }
        }
    }

    private fun ask(id: String, then: () -> Unit = {}, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        scope.launch {
            val done = quietly { core.send(id, buildJsonObject(body)); true } == true
            _ui.update { it.copy(failed = !done) }
            if (done) then()
        }
    }

    private suspend fun <T> quietly(what: suspend () -> T): T? = try {
        what()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Connect", e.message ?: e.toString())
        null
    }

    companion object {
        const val ON = "spotify_connect"
        const val RECEIVE = "spotify_connect_receive"
        private const val ID = "spotify_connect_id"
        private const val TOLD = 50

        /** The app's, once it has begun. */
        val here = MutableStateFlow<SpotifyConnect?>(null)

        fun positionOf(ui: Ui, now: Long = currentTimeMillis()): Long {
            val p = ui.view.playing ?: return 0
            val at = if (p.paused) p.positionMs else p.positionMs + (now - ui.at).coerceAtLeast(0)
            return if (p.durationMs > 0) at.coerceAtMost(p.durationMs) else at
        }

        private fun uriOf(track: FullTrack?): String? = (TrackRef.parse(track?.id) as? TrackRef.Spotify)?.let { "spotify:track:${it.id}" }
    }
}
