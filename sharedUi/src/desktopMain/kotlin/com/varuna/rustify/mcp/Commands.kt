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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * [Orders] from a command line (`rustify pause`, `rustify-tui play some song`) to the Rustify that is running, window or
 * terminal, over [SingleInstance]'s channel.
 */
object Commands {
    /** The exit code when [args] are an order; null when they are not and the app should open. */
    fun fromCommandLine(args: List<String>): Int? {
        val order = args.filter { it != "--json" }
        if (order.firstOrNull() !in Orders.NAMES) return null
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
            val said = withContext(Dispatchers.Main) { Orders.run(args.filter { it != "--json" }) }
            if (json) said.toString() else words(said)
        } catch (e: McpToolError) {
            FAILED + e.message
        } catch (e: IllegalArgumentException) {
            FAILED + (e.message ?: "?")
        }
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
