package com.varuna.rustify.devices

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.platform.MemoryStore
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.PlaybackContext
import com.varuna.rustify.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

class SpotifyConnectTest {
    private val a = "3zOYmiNOuyDL0ClxJcEJ0T"
    private val b = "0000000000000000000001"
    private fun song(id: String) = FullTrack(id = id, name = id, durationMs = 200_000)

    private val did = mutableListOf<String>()
    private val state = MutableStateFlow(AudioPlayerState())
    private val player = Proxy.newProxyInstance(PlayerController::class.java.classLoader, arrayOf(PlayerController::class.java), InvocationHandler { proxy, method, args ->
        @Suppress("UNCHECKED_CAST")
        when (method.name) {
            "getState" -> state
            "getVolume" -> null
            "currentQueuePosition" -> 0
            "loadPlaylist" -> {
                val tracks = args[0] as List<FullTrack>
                did += "load ${tracks.size} from ${args[1]} at ${args[4]}"
                state.value = state.value.copy(currentTrack = tracks[args[1] as Int], queue = tracks, isPlaying = true, positionMs = args[4] as Long)
            }
            "replaceQueuePreservingCurrent" -> {
                did += "fill ${(args[0] as List<FullTrack>).size}"
                state.value = state.value.copy(queue = args[0] as List<FullTrack>)
            }
            "cyclePlaybackMode" -> state.value = state.value.let { if (it.isRepeat) it.copy(isRepeat = false) else if (it.isShuffle) it.copy(isShuffle = false, isRepeat = true) else it.copy(isShuffle = true) }
            "pause" -> { did += "pause"; state.value = state.value.copy(isPlaying = false) }
            else -> if (method.isDefault) return@InvocationHandler InvocationHandler.invokeDefault(proxy, method, *(args ?: emptyArray())) else did += method.name
        }.let { if (method.returnType == Void.TYPE) null else it }
    }) as PlayerController

    private val published = mutableListOf<JsonObject>()
    private val sent = mutableListOf<Pair<String, JsonObject>>()
    private val core = object : ConnectCore {
        override suspend fun join(config: JsonObject) { did += "join ${config["receive"]}" }
        override suspend fun poll(timeoutMs: Int): List<JsonObject> = awaitCancellation()
        override suspend fun publish(mine: JsonObject) { published += mine }
        override suspend fun send(to: String, body: JsonObject) { sent += to to body }
        override suspend fun leave() { did += "leave" }
    }
    private val songs = object : ConnectSongs {
        override suspend fun song(id: String): FullTrack = this@SpotifyConnectTest.song(id)
        override suspend fun list(uri: String): Pair<PlaybackContext, List<FullTrack>>? =
            if (uri == "spotify:album:x") PlaybackContext("album:x", "") to listOf(song(b), song(a)) else null
    }

    private fun with(what: suspend CoroutineScope.(SpotifyConnect) -> Unit) = runBlocking(Dispatchers.Default.limitedParallelism(1)) {
        val scope = CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val connect = SpotifyConnect(scope, core, MemoryStore(), player, songs, "Rustify", "COMPUTER")
        connect.start()
        what(connect)
        scope.cancel()
    }

    private suspend fun settle() = repeat(20) { yield() }

    private fun view(active: String) = RustifyJson.parseToJsonElement(
        """{"event":"changed","view":{"devices":[{"id":"me","me":true,"active":${active == "me"}},{"id":"phone","active":${active == "phone"}}],"playing":{"uri":"spotify:track:$a","context":"spotify:album:x","positionMs":5000,"durationMs":200000,"paused":true}}}""",
    ).jsonObject

    @Test
    fun it_plays_what_it_is_told_says_so_and_gives_it_up() = with { connect ->
        connect.obey(ConnectOrder("play", "spotify:album:x", "spotify:track:$a", positionMs = 4_000, shuffle = false, repeat = "one"))
        settle()
        assertEquals(listOf("load 1 from 0 at 4000", "fill 2"), did)
        assertEquals(true, state.value.isRepeat)
        assertEquals("\"spotify:track:$a\"", published.last()["uri"].toString())
        val told = published.size
        state.value = state.value.copy(positionMs = 4_100)
        settle()
        assertEquals(told, published.size, "the clock going on is no news")
        state.value = state.value.copy(positionMs = 90_000)
        settle()
        assertEquals(told + 1, published.size, "a jump is")

        // What the others say first is from before; only after they know is another one taking it.
        connect.hear(view("phone"))
        assertEquals(true, state.value.isPlaying)
        connect.hear(view("me"))
        connect.hear(view("phone"))
        assertEquals("pause", did.last())
        val after = published.size
        state.value = state.value.copy(isPlaying = true)
        settle()
        assertEquals(after, published.size, "what is started here afterwards is this device's own")
    }

    @Test
    fun a_whole_list_starts_at_its_place() = with { connect ->
        connect.obey(ConnectOrder("play", "spotify:album:x", index = 1, paused = true))
        settle()
        assertEquals(listOf("load 2 from 1 at 0", "pause"), did)
    }

    @Test
    fun the_music_is_brought_here_and_stops_there() = with { connect ->
        connect.hear(view("phone"))
        connect.bringHere()
        settle()
        assertEquals("load 1 from 0 at 5000", did.first())
        assertEquals("phone" to "\"pause\"", sent.single().let { it.first to it.second["what"].toString() })
        assertEquals(0, published.count { it["active"].toString() != "true" })
    }

    @Test
    fun nobody_connects_until_it_is_on_and_somebody_looks() = with { connect ->
        settle()
        assertEquals(emptyList(), did)
        connect.setOn(true)
        settle()
        assertEquals(emptyList(), did)
        connect.watch(true)
        settle()
        connect.setReceive(true)
        settle()
        connect.setOn(false)
        settle()
        assertEquals(listOf("join false", "leave", "join true", "leave"), did)
    }
}
