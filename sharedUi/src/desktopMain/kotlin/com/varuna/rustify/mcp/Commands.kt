// sharedUi/src/desktopMain/kotlin/com/varuna/rustify/mcp/Commands.kt
package com.varuna.rustify.mcp

import com.varuna.rustify.platform.AppDirs
import com.varuna.rustify.ui.SingleInstance
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Orders from a command line (`rustify pause`, `rustify-tui play some song`) to the Rustify that is running, window or
 * terminal, over [SingleInstance]'s channel. Each is one of the agents' [McpTools], so there is no second way of doing it.
 */
object Commands {
    /** The one that is running, once it can take orders. */
    @Volatile var host: McpHost? = null
        set(value) { field = value; tools = value?.let(::McpTools) }
    private var tools: McpTools? = null

    val HELP = """
        play [words or link]   what is named, or what was paused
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

    private val NAMES = setOf(
        "play", "pause", "toggle", "next", "previous", "prev", "mode", "seek", "volume", "status", "queue", "add", "search", "download", "like", "unlike", "lyrics", "sleep",
    )

    /** The exit code when [args] are an order; null when they are not and the app should open. */
    fun fromCommandLine(args: List<String>): Int? {
        val order = args.filter { it != "--json" }
        if (order.firstOrNull() !in NAMES) return null
        val said = SingleInstance.ask(AppDirs.data, args)
        val out = PrintStream(FileOutputStream(if (said == null) FileDescriptor.err else FileDescriptor.out), true, Charsets.UTF_8)
        out.println(said?.removePrefix(FAILED) ?: "Rustify is not running.")
        return if (said == null) 2 else if (said.startsWith(FAILED)) 1 else 0
    }

    private const val FAILED = "\u0001"

    /** What the running Rustify says to an order. */
    fun answer(args: List<String>): String = runBlocking {
        val json = "--json" in args
        try {
            val said = withContext(Dispatchers.Main) { run(args.filter { it != "--json" }) }
            if (json) said.toString() else words(said)
        } catch (e: McpToolError) {
            FAILED + e.message
        } catch (e: IllegalArgumentException) {
            FAILED + (e.message ?: "?")
        }
    }

    private suspend fun run(order: List<String>): JsonElement {
        val rest = order.drop(1).joinToString(" ").trim()
        return when (order.firstOrNull()) {
            "play" -> when {
                rest.isEmpty() -> press("play")
                "://" in rest -> call("open_link") { put("url", rest) }
                else -> first(rest, "play_tracks")
            }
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

    private suspend fun press(button: String) = call("control") { put("action", button) }

    private suspend fun first(query: String, then: String): JsonElement {
        if (query.isEmpty()) throw McpToolError("Which song?")
        val found = call("search") { put("query", query); put("limit", 1) } as JsonObject
        val id = ((found["tracks"] as? JsonArray)?.firstOrNull() as? JsonObject)?.text("id") ?: throw McpToolError("Nothing found for “$query”")
        return call(then) { putJsonArray("track_ids") { add(JsonPrimitive(id)) } }
    }

    private suspend fun call(name: String, args: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonElement {
        val all = tools ?: throw McpToolError("Rustify is still starting")
        return all.all.first { it.name == name }.run(buildJsonObject(args))
    }

    private fun position(said: String): Long {
        val now = host!!.player.state.value.positionMs
        val relative = said.startsWith("+") || said.startsWith("-")
        val seconds = said.trimStart('+', '-').split(':').fold(0L) { all, part -> all * 60 + (part.toLongOrNull() ?: throw McpToolError("seek <m:ss | +seconds | -seconds>")) }
        return (if (!relative) seconds * 1000 else if (said[0] == '+') now + seconds * 1000 else now - seconds * 1000).coerceAtLeast(0)
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.longOrNull ?: 0

    private fun time(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
    private fun song(t: JsonObject) = listOfNotNull(t.text("name"), t.text("artists")).joinToString(" — ")

    /** [said] for a person; what has no shape of its own, as it is. */
    internal fun words(said: JsonElement): String {
        val o = said as? JsonObject ?: return said.toString()
        val songs = (o["tracks"] as? JsonArray)?.filterIsInstance<JsonObject>()
        val lines = (o["synced"] as? JsonArray)?.filterIsInstance<JsonObject>()
        return when {
            songs != null -> songs.mapIndexed { i, t ->
                "${if ("current_index" in o && t.number("index") == o.number("current_index")) "▶" else " "}${"%3d".format(i + 1)}  ${song(t)}  ${time(t.number("duration_ms"))}"
            }.joinToString("\n").ifEmpty { "—" }
            "playing" in o -> (o["track"] as? JsonObject)?.let { t ->
                "${if (o.text("playing") == "true") "▶" else "⏸"} ${song(t)}  ${time(o.number("position_ms"))} / ${time(o.number("duration_ms"))}"
            } ?: "—"
            lines != null -> lines.joinToString("\n") { it.text("text").orEmpty() }
            "plain" in o -> o.text("plain").orEmpty()
            else -> o.entries.joinToString("\n") { (key, value) -> "$key: ${(value as? JsonPrimitive)?.contentOrNull ?: value}" }
        }
    }
}
