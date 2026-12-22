// sharedUi/src/desktopTest/kotlin/com/varuna/rustify/mcp/McpTest.kt
package com.varuna.rustify.mcp

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.PlayerController
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

class McpTest {
    private val a = FullTrack(id = "a", name = "Around the World", artists = listOf(SimpleArtist(name = "Daft Punk")), durationMs = 429_000)
    private val b = FullTrack(id = "b", name = "Aerodynamic", artists = listOf(SimpleArtist(name = "Daft Punk")), durationMs = 207_000)

    /** A player that records what it was asked, over a state the test sets. */
    private class FakePlayer {
        val state = MutableStateFlow(AudioPlayerState())
        val lyrics = MutableStateFlow<LyricsResult?>(null)
        val calls = mutableListOf<String>()
        val controller: PlayerController = Proxy.newProxyInstance(
            PlayerController::class.java.classLoader,
            arrayOf(PlayerController::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getState" -> state
                "getPreloadedLyrics" -> lyrics
                "getPreloadedLyricsTrackId" -> null
                "getSleepTimer" -> MutableStateFlow<Long?>(null)
                "getSleepTracks" -> MutableStateFlow(0)
                "currentQueuePosition" -> state.value.queue.indexOfFirst { it.id == state.value.currentTrack?.id }
                "toString" -> "FakePlayer"
                "hashCode" -> 0
                "equals" -> false
                else -> {
                    calls += method.name + (args?.joinToString(",", "(", ")") { describe(it) } ?: "()")
                    if (method.returnType == Boolean::class.javaPrimitiveType) false else null
                }
            }
        } as PlayerController

        private fun describe(arg: Any?): String = when (arg) {
            is FullTrack -> arg.id.orEmpty()
            is List<*> -> arg.joinToString("+", "[", "]") { describe(it) }
            else -> arg.toString()
        }
    }

    private class Host(override val player: PlayerController) : McpHost {
        var volumeSet: Float? = null
        val links = mutableListOf<String>()
        override val filesDir: File = kotlin.io.path.createTempDirectory("rustify-mcp-files").toFile()
        override fun repository(): SpotifyRepository? = null
        override fun openLink(url: String): Boolean = url.startsWith("https://open.spotify.com/").also { if (it) links += url }
        override val volume: Float = 0.5f
        override fun setVolume(level: Float): Boolean {
            volumeSet = level
            return true
        }
    }

    private val fake = FakePlayer()
    private val host = Host(fake.controller)
    private val server = rustifyMcpServer(host, "5.8.0")

    private fun rpc(id: Int, method: String, params: String = "{}"): JsonObject = runBlocking {
        val answer = server.handle("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""")
        Json.parseToJsonElement(answer!!).jsonObject
    }

    private fun call(tool: String, args: String = "{}"): JsonObject =
        rpc(9, "tools/call", """{"name":"$tool","arguments":$args}""")["result"]!!.jsonObject

    @Test
    fun initialize_answers_the_version_asked_when_supported_and_the_newest_otherwise() {
        val known = rpc(1, "initialize", """{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"t","version":"1"}}""")
        assertEquals("2025-03-26", known["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals("rustify", known["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val unknown = rpc(2, "initialize", """{"protocolVersion":"1999-01-01"}""")
        assertEquals(McpServer.SUPPORTED_VERSIONS.first(), unknown["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test
    fun notifications_get_no_answer_and_unknown_methods_an_error() = runBlocking {
        assertNull(server.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        val unknown = rpc(3, "resources/list")
        assertEquals(McpServer.METHOD_NOT_FOUND, unknown["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        val batch = Json.parseToJsonElement(server.handle("""[{"jsonrpc":"2.0","id":1,"method":"ping"}]""")!!).jsonObject
        assertEquals(McpServer.INVALID_REQUEST, batch["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        val garbage = Json.parseToJsonElement(server.handle("{not json")!!).jsonObject
        assertEquals(McpServer.PARSE_ERROR, garbage["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun every_tool_is_listed_with_an_object_schema() {
        val tools = rpc(4, "tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray
        val names = tools.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(names.toSet().size, names.size, "tool names are unique")
        assertTrue("get_playback" in names && "play_tracks" in names && "search" in names && "open_link" in names)
        tools.forEach { assertEquals("object", it.jsonObject["inputSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content) }
    }

    @Test
    fun get_playback_describes_the_state() {
        fake.state.value = AudioPlayerState(currentTrack = a, isPlaying = true, queue = listOf(a, b), positionMs = 1_000, durationMs = 429_000)
        val result = call("get_playback")
        assertFalse(result["isError"]!!.jsonPrimitive.boolean)
        val playback = result["structuredContent"]!!.jsonObject
        assertEquals("Around the World", playback["track"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("Daft Punk", playback["track"]!!.jsonObject["artists"]!!.jsonPrimitive.content)
        assertTrue(playback["playing"]!!.jsonPrimitive.boolean)
        assertEquals(2, playback["queue_length"]!!.jsonPrimitive.int)
        assertEquals(0, playback["queue_index"]!!.jsonPrimitive.int)
    }

    @Test
    fun control_presses_the_players_buttons_and_refuses_unknown_ones() {
        call("control", """{"action":"next"}""")
        call("control", """{"action":"pause"}""")
        assertEquals(listOf("skipToNext()", "pause(false)"), fake.calls)
        assertTrue(call("control", """{"action":"eject"}""")["isError"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun seek_is_clamped_to_the_track_and_needs_one() {
        assertTrue(call("seek", """{"position_ms":5}""")["isError"]!!.jsonPrimitive.boolean)
        fake.state.value = AudioPlayerState(currentTrack = a, durationMs = 10_000)
        call("seek", """{"position_ms":99999}""")
        assertEquals(listOf("seekTo(10000)"), fake.calls)
    }

    @Test
    fun tracks_seen_in_the_queue_can_be_played_by_id_and_unknown_ids_are_refused() {
        fake.state.value = AudioPlayerState(currentTrack = a, queue = listOf(a, b))
        call("get_queue")
        call("play_tracks", """{"track_ids":["b","a"],"start_index":1}""")
        assertEquals("loadPlaylist([b+a],1,false,null,0)", fake.calls.single())
        val refused = call("enqueue_tracks", """{"track_ids":["zzz"]}""")
        assertTrue(refused["isError"]!!.jsonPrimitive.boolean)
        assertTrue(refused["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("zzz"))
    }

    @Test
    fun queue_indices_outside_the_queue_are_refused() {
        fake.state.value = AudioPlayerState(currentTrack = a, queue = listOf(a, b))
        assertTrue(call("remove_from_queue", """{"index":2}""")["isError"]!!.jsonPrimitive.boolean)
        call("move_queue_item", """{"from":1,"to":0}""")
        assertEquals(listOf("moveQueueItem(1,0)"), fake.calls)
    }

    @Test
    fun an_endpoint_file_left_by_a_killed_app_starts_the_app_again() {
        val dir = kotlin.io.path.createTempDirectory("rustify-mcp-stale").toFile()
        try {
            // What a killed app leaves: a port nobody listens on (found against the real app).
            val dead = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
            File(dir, DesktopMcp.ENDPOINT_FILE).writeText("http://127.0.0.1:$dead/mcp\nstale\n")
            var launches = 0
            val bridge = StdioBridge(dir, launchApp = {
                launches++
                DesktopMcp.install(dir) { server }
                DesktopMcp.apply(true)
            }, waitForAppMs = 10_000)
            val answer = assertNotNull(bridge.relay("""{"jsonrpc":"2.0","id":3,"method":"ping"}"""))
            assertNotNull(Json.parseToJsonElement(answer).jsonObject["result"], answer)
            assertEquals(1, launches)
        } finally {
            DesktopMcp.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun the_sleep_timer_takes_its_range_and_refuses_the_rest() {
        call("set_sleep_timer", """{"minutes":30}""")
        call("set_sleep_timer", """{"end_of_track":true}""")
        // Seen against the real app: 99999 used to become a silent ten-hour timer.
        assertTrue(call("set_sleep_timer", """{"minutes":99999}""")["isError"]!!.jsonPrimitive.boolean)
        assertTrue(call("set_sleep_timer", """{"minutes":-1}""")["isError"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("setSleepTimer(30)", "setSleepTimer(${PlayerController.SLEEP_MINUTES_TRACK_END})"), fake.calls)
    }

    @Test
    fun volume_links_lyrics_and_the_repository_before_start_up() {
        call("set_volume", """{"level":1.7}""")
        assertEquals(1f, host.volumeSet)
        assertFalse(call("open_link", """{"url":"https://open.spotify.com/album/x"}""")["isError"]!!.jsonPrimitive.boolean)
        assertTrue(call("open_link", """{"url":"file:///etc/passwd"}""")["isError"]!!.jsonPrimitive.boolean)
        assertTrue(call("search", """{"query":"daft punk"}""")["isError"]!!.jsonPrimitive.boolean, "no repository yet")

        fake.state.value = AudioPlayerState(currentTrack = a, positionMs = 1_500)
        fake.lyrics.value = LyricsResult(listOf(LyricLine(0, "one"), LyricLine(1_000, "two"), LyricLine(2_000, "three")), null)
        val lyrics = call("get_lyrics")["structuredContent"]!!.jsonObject
        assertEquals(1, lyrics["current_line"]!!.jsonPrimitive.int)
        assertEquals(1_000, lyrics["synced"]!!.jsonArray[1].jsonObject["time_ms"]!!.jsonPrimitive.long)
    }

    // Written on the main thread, as in the app: the favourites are the screens' own state.
    private fun onMain(tool: String, args: String): JsonObject = runBlocking(kotlinx.coroutines.Dispatchers.Main) {
        val answer = server.handle("""{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""")
        Json.parseToJsonElement(answer!!).jsonObject["result"]!!.jsonObject
    }

    @Test
    fun youtube_music_likes_and_playlists_work_without_an_account() {
        val song = FullTrack(id = "ytm:dQw4w9WgXcQ", name = "Song", artists = listOf(SimpleArtist(name = "Someone")), durationMs = 200_000)
        fake.state.value = AudioPlayerState(currentTrack = song, queue = listOf(song, a))
        fun ok(result: JsonObject) = result.also { assertFalse(it["isError"]!!.jsonPrimitive.boolean, it.toString()) }["structuredContent"]!!.jsonObject

        ok(onMain("set_liked", """{"liked":true}"""))
        val liked = ok(onMain("list_liked_tracks", """{"source":"youtube_music"}"""))
        assertEquals("ytm:dQw4w9WgXcQ", liked["tracks"]!!.jsonArray.first().jsonObject["id"]!!.jsonPrimitive.content)
        ok(onMain("set_liked", """{"liked":true}"""))
        assertEquals(liked["total"], ok(onMain("list_liked_tracks", """{"source":"youtube_music"}"""))["total"], "liking twice is once")
        ok(onMain("set_liked", """{"liked":false}"""))

        val made = ok(onMain("add_to_playlist", """{"track_ids":["ytm:dQw4w9WgXcQ"],"new_playlist":"Agent"}"""))
        assertEquals(1, made["added"]!!.jsonPrimitive.int)
        val id = made["playlist_id"]!!.jsonPrimitive.content
        val again = ok(onMain("add_to_playlist", """{"track_ids":["ytm:dQw4w9WgXcQ"],"playlist_id":"$id"}"""))
        assertEquals(1, again["already_there"]!!.jsonPrimitive.int)
        ok(onMain("play_collection", """{"kind":"playlist","id":"$id"}"""))
        assertTrue(fake.calls.last().startsWith("loadPlaylist([ytm:dQw4w9WgXcQ]"), fake.calls.toString())

        // One service's tracks to a playlist, and never both ways of naming it.
        assertTrue(onMain("add_to_playlist", """{"track_ids":["ytm:dQw4w9WgXcQ","a"],"playlist_id":"$id"}""")["isError"]!!.jsonPrimitive.boolean)
        assertTrue(onMain("add_to_playlist", """{"track_ids":["a"]}""")["isError"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun the_endpoint_refuses_pages_and_foreign_hosts() {
        assertTrue(DesktopMcp.loopbackHost("127.0.0.1:39517", 39517))
        assertTrue(DesktopMcp.loopbackHost("localhost:39517", 39517))
        assertFalse(DesktopMcp.loopbackHost("evil.example:39517", 39517))
        assertFalse(DesktopMcp.loopbackHost(null, 39517))
        assertTrue(DesktopMcp.loopbackOrigin(null))
        assertTrue(DesktopMcp.loopbackOrigin("http://localhost:3000"))
        assertFalse(DesktopMcp.loopbackOrigin("https://evil.example"))
        assertFalse(DesktopMcp.loopbackOrigin("http://127.0.0.1.evil.example"))
    }

    @Test
    fun the_endpoint_and_the_stdio_bridge_end_to_end() {
        val dir = kotlin.io.path.createTempDirectory("rustify-mcp").toFile()
        try {
            DesktopMcp.install(dir) { server }
            DesktopMcp.apply(true)
            val endpoint = DesktopMcp.endpoint.value!!
            assertTrue(endpoint.url.startsWith("http://127.0.0.1:"))
            assertTrue(File(dir, DesktopMcp.ENDPOINT_FILE).readText().contains(endpoint.token))

            val bridge = StdioBridge(dir)
            fake.state.value = AudioPlayerState(currentTrack = b)
            // The tools run on Dispatchers.Main, which in a test is Swing's event thread.
            val answer = bridge.relay("""{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"get_playback"}}""")!!
            val result = assertNotNull(Json.parseToJsonElement(answer).jsonObject["result"], answer).jsonObject
            assertEquals("Aerodynamic", result["structuredContent"]!!.jsonObject["track"]!!.jsonObject["name"]!!.jsonPrimitive.content)
            assertNull(bridge.relay("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))

            // A wrong token is refused by the endpoint itself.
            File(dir, DesktopMcp.ENDPOINT_FILE).writeText("${endpoint.url}\nwrong\n")
            val refused = Json.parseToJsonElement(bridge.relay("""{"jsonrpc":"2.0","id":8,"method":"ping"}""")!!).jsonObject
            assertEquals(StdioBridge.SERVER_UNAVAILABLE, refused["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        } finally {
            DesktopMcp.stop()
            dir.deleteRecursively()
        }
        // Off: the file is gone and the bridge says where to turn it on.
        val off = Json.parseToJsonElement(StdioBridge(dir).relay("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")!!).jsonObject
        assertTrue(off["error"]!!.jsonObject["message"]!!.jsonPrimitive.content.contains("Settings"))
    }
}
