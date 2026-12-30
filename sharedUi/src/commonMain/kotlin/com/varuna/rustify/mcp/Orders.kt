// sharedUi/src/commonMain/kotlin/com/varuna/rustify/mcp/Orders.kt
package com.varuna.rustify.mcp

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.util.LinkTarget
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Orders in words (`pause`, `play some song`) to the Rustify that is running: from a command line, Home Assistant,
 * Tasker or the iPhone's Shortcuts. Each is one of the agents' [McpTools], so there is no second way of doing it.
 */
object Orders {
    /** What takes them, once it can. */
    @Volatile var host: McpHost? = null
        set(value) { field = value; tools = value?.let(::McpTools) }
    @Volatile private var tools: McpTools? = null

    val HELP = """
        play [words or link]   the song, album or artist named, or what was paused
        playlist <name>        one of yours
        pause, toggle, next, previous, mode
        seek <m:ss | +seconds | -seconds>
        volume <0-100>
        status                 what is playing
        queue                  what comes next
        add <words>            to the end of the queue
        search <words>
        download [words]       what is named, or the song playing
        like, unlike           the song playing
        lyrics
        sleep <minutes>        0 to take it off
        Any of them with --json answers as JSON.
    """.trimIndent()

    val NAMES = setOf(
        "play", "playlist", "pause", "toggle", "next", "previous", "prev", "mode", "seek", "volume", "status", "queue", "add", "search", "download", "like", "unlike", "lyrics", "sleep",
    )

    /** Runs [order] and gives what the tool said; fails with [McpToolError] and its reason. On the main thread. */
    suspend fun run(order: List<String>): JsonElement {
        val rest = order.drop(1).joinToString(" ").trim()
        return when (order.firstOrNull()) {
            "play" -> when {
                rest.isEmpty() -> press("play")
                "://" in rest -> call("open_link") { put("url", rest) }
                else -> playNamed(rest)
            }
            "playlist" -> playlist(rest)
            "pause", "toggle", "next" -> press(order.first())
            "previous", "prev" -> press("previous")
            "mode" -> press("cycle_mode")
            "seek" -> call("seek") { put("position_ms", position(rest)) }
            "volume" -> {
                val level = rest.removeSuffix("%").trim().toIntOrNull() ?: throw McpToolError("volume <0-100>")
                call("set_volume") { put("level", level.coerceIn(0, 100) / 100.0) }
            }
            "status" -> call("get_playback")
            "queue" -> call("get_queue")
            "add" -> first(rest, "enqueue_tracks")
            "search" -> call("search") { put("query", rest.ifEmpty { throw McpToolError("search <words>") }) }
            "download" -> if (rest.isNotEmpty()) first(rest, "download_tracks") else {
                val id = host?.player?.state?.value?.currentTrack?.id ?: throw McpToolError("Which song?")
                call("download_tracks") { putJsonArray("track_ids") { add(JsonPrimitive(id)) } }
            }
            "like", "unlike" -> call("set_liked") { put("liked", order.first() == "like") }
            "lyrics" -> call("get_lyrics")
            "sleep" -> call("set_sleep_timer") { put("minutes", rest.toIntOrNull() ?: throw McpToolError("sleep <minutes>")) }
            else -> throw McpToolError(HELP)
        }
    }

    /** [words] said aloud to an assistant, which may take Rustify a while to be up for. */
    fun said(words: String) {
        CoroutineScope(Dispatchers.Main).launch {
            try {
                withTimeoutOrNull(20_000) { while (host?.repository() == null) delay(200) }
                run(listOf("play", words))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Orders", "what was said could not be done: ${e.message}")
            }
        }
    }

    /** What a tag said ([com.varuna.rustify.ui.TagWriter]), which may be what opened Rustify. */
    fun tagged(link: String) {
        val target = LinkTarget.schemeTarget(link) ?: return
        CoroutineScope(Dispatchers.Main).launch {
            try {
                withTimeoutOrNull(20_000) { while (host?.repository() == null) delay(200) }
                play(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Orders", "a tag could not be played: ${e.message}")
            }
        }
    }

    /** What a [target] holds, playing. */
    internal suspend fun play(target: LinkTarget) {
        val now = host ?: return
        val repo = now.repository()
        suspend fun whole(kind: String, source: String) =
            call("play_collection") { put("kind", kind); put("id", target.id); put("source", source) }
        when (target) {
            is LinkTarget.SpotifyTrack -> repo?.getTrack(target.id)?.let(now.player::loadAndPlay)
            is LinkTarget.SpotifyArtist -> repo?.getArtistTopTracks(target.id)?.items?.let { now.player.loadPlaylist(it) }
            is LinkTarget.SpotifyAlbum -> whole("album", "spotify")
            is LinkTarget.SpotifyPlaylist -> whole("playlist", "spotify")
            is LinkTarget.YtmTrack -> now.player.loadAndPlay(CoreRequests.ytmTrack(target.id).toFullTrack())
            is LinkTarget.YtmAlbum -> whole("album", "youtube_music")
            is LinkTarget.YtmPlaylist -> whole("playlist", "youtube_music")
            is LinkTarget.YtmArtist -> YtMusicRepository(now.filesDir).getArtist(target.id)?.topTracks?.let { now.player.loadPlaylist(it.map { t -> t.toFullTrack() }) }
        }
    }

    private suspend fun press(button: String) = call("control") { put("action", button) }

    private suspend fun playlist(name: String): JsonElement {
        if (name.isEmpty()) throw McpToolError("Which playlist?")
        val lists = ((call("list_playlists") { put("limit", 50) } as JsonObject)["playlists"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val it = best(name, lists) { list -> list.said("name") } ?: throw McpToolError("No playlist called “$name”")
        return call("play_collection") { put("kind", "playlist"); put("id", it.said("id")) }
    }

    /** The one called [name], or else the only sensible near one: that it starts with it, or has it. */
    internal fun <T> best(name: String, all: List<T>, called: (T) -> String): T? {
        val wanted = name.trim().lowercase()
        return all.firstOrNull { called(it).trim().lowercase() == wanted }
            ?: all.firstOrNull { called(it).trim().lowercase().startsWith(wanted) }
            ?: all.firstOrNull { wanted in called(it).lowercase() }
    }

    /** [said] is a song, an album or an artist: whichever is called that, and else the first song the service has for it. */
    private suspend fun playNamed(said: String): JsonElement {
        suspend fun found(kind: Named.Kind, key: String, limit: Int): List<Named.Found> = try {
            val all = (call("search") { put("query", said); put("kind", key); put("limit", limit) } as JsonObject)[key] as? JsonArray
            all.orEmpty().mapNotNull { it as? JsonObject }.map { Named.Found(kind, it.said("id"), it.said("name"), it.said("artists")) }.filter { it.id.isNotEmpty() }
        } catch (e: McpToolError) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (kind == Named.Kind.TRACK) throw e
            emptyList()
        }
        val all = coroutineScope {
            listOf(Named.Kind.ARTIST to "artists", Named.Kind.TRACK to "tracks", Named.Kind.ALBUM to "albums")
                .map { (kind, key) -> async { found(kind, key, if (kind == Named.Kind.TRACK) 10 else 5) } }.awaitAll().flatten()
        }
        val it = Named.pick(said, all) ?: all.firstOrNull { it.kind == Named.Kind.TRACK } ?: throw McpToolError("Nothing found for “$said”")
        val ytm = host?.repository()?.hasSavedSession() != true
        when (it.kind) {
            Named.Kind.TRACK -> return call("play_tracks") { putJsonArray("track_ids") { add(JsonPrimitive(it.id)) } }
            Named.Kind.ALBUM -> play(if (ytm) LinkTarget.YtmAlbum(it.id) else LinkTarget.SpotifyAlbum(it.id))
            Named.Kind.ARTIST -> play(if (ytm) LinkTarget.YtmArtist(it.id) else LinkTarget.SpotifyArtist(it.id))
        }
        return call("get_playback")
    }

    private suspend fun first(query: String, then: String): JsonElement {
        if (query.isEmpty()) throw McpToolError("Which song?")
        val found = call("search") { put("query", query); put("limit", 1) } as JsonObject
        val id = ((found["tracks"] as? JsonArray)?.firstOrNull() as? JsonObject)?.said("id")?.ifEmpty { null } ?: throw McpToolError("Nothing found for “$query”")
        return call(then) { putJsonArray("track_ids") { add(JsonPrimitive(id)) } }
    }

    private suspend fun call(name: String, args: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonElement {
        val all = tools ?: throw McpToolError("Rustify is still starting")
        return all.all.first { it.name == name }.run(buildJsonObject(args))
    }

    /** `1:23`, `83`, `+10` or `-10` as milliseconds from the start. */
    private fun position(text: String): Long {
        val now = host?.player?.state?.value?.positionMs ?: 0
        val sign = text.firstOrNull().takeIf { it == '+' || it == '-' }
        val parts = text.trimStart('+', '-').split(':').map { it.toLongOrNull() ?: throw McpToolError("seek <m:ss | +seconds | -seconds>") }
        val ms = parts.fold(0L) { total, part -> total * 60 + part } * 1000
        return when (sign) { '+' -> now + ms; '-' -> now - ms; else -> ms }.coerceAtLeast(0)
    }

    private fun JsonObject.said(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
}

/** The phone's app as what orders act on; the computer's and the terminal's have their own, which set the volume too. */
internal class AppHost(override val player: PlayerController, platform: AppPlatform) : McpHost {
    override val filesDir: AppFile = platform.filesDir
    override fun repository() = SpotifyRepository.instance
    override val volume: Float? = null
    override fun setVolume(level: Float) = false

    /** Played rather than shown: whoever sent it is not looking. */
    override fun openLink(url: String): Boolean {
        val target = LinkTarget.parse(url) ?: return false
        CoroutineScope(Dispatchers.Main).launch {
            try {
                Orders.play(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Orders", "a link could not be played", e)
            }
        }
        return true
    }
}
