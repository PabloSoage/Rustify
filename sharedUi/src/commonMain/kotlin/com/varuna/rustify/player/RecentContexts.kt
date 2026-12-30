package com.varuna.rustify.player

import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.util.parseObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * When each context (a playlist, an album) last started playing in Rustify, for the library's
 * «Recent» order (docs `31` §13.2).
 *
 * Not the "pick up where you left off" sessions: those keep twelve and drop what was finished, and
 * a list played to the end is still one you played. Spotify's own «Recent» only counts Spotify.
 */
object RecentContexts {
    private const val KEY = "recent_contexts"
    private const val FINISHED = "finished_contexts"
    const val MAX = 500

    fun touch(prefs: KeyValueStore, contextId: String, now: Long = currentTimeMillis()) = note(prefs, KEY, contextId, now)

    /** Its last song has just been heard to the end. */
    fun finish(prefs: KeyValueStore, contextId: String, now: Long = currentTimeMillis()) = note(prefs, FINISHED, contextId, now)

    private fun note(prefs: KeyValueStore, key: String, contextId: String, now: Long) {
        if (contextId.isBlank()) return
        val updated = (read(prefs, key) + (contextId to now)).entries
            .sortedByDescending { it.value }
            .take(MAX)
            .associate { it.key to it.value }
        prefs.putString(key, JsonObject(updated.mapValues { JsonPrimitive(it.value) }).toString())
    }

    /** Context id → when it last started, in ms. */
    fun read(prefs: KeyValueStore): Map<String, Long> = read(prefs, KEY)

    /** Context id → when it was last heard to the end, in ms. */
    fun finished(prefs: KeyValueStore): Map<String, Long> = read(prefs, FINISHED)

    private fun read(prefs: KeyValueStore, key: String): Map<String, Long> {
        val raw = prefs.getString(key) ?: return emptyMap()
        val obj = runCatching { parseObject(raw) }.getOrNull() ?: return emptyMap()
        return obj.mapNotNull { (k, v) -> runCatching { v.jsonPrimitive.longOrNull }.getOrNull()?.let { k to it } }.toMap()
    }
}

/** How the library's playlists and albums are listed. */
enum class LibraryOrder(val wire: String) {
    /** Last played in Rustify first; never played after, in Spotify's order. The default. */
    RECENT("recent"),
    /** As Spotify sends them: the most recently added first. */
    ADDED("added"),
    ALPHABETICAL("alpha"),
    /** By who made it. */
    CREATOR("creator"),
    /** An album's date, the newest first. */
    RELEASED("released"),
    /** The playlist whose songs changed last goes first. */
    UPDATED("updated"),
    /** By hand ([com.varuna.rustify.bridge.LibraryShape.own]). */
    OWN("own");

    companion object {
        private const val KEY = "library_order"

        fun read(prefs: KeyValueStore): LibraryOrder = entries.firstOrNull { it.wire == prefs.getString(KEY) } ?: RECENT

        fun write(prefs: KeyValueStore, order: LibraryOrder) = prefs.putString(KEY, order.wire)

        /** [items] in [order]; stable, so ties keep Spotify's order. */
        fun <T> sort(
            items: List<T>,
            order: LibraryOrder,
            name: (T) -> String,
            creator: (T) -> String = { "" },
            released: (T) -> String? = { null },
            updated: (T) -> Long? = { null },
            lastPlayed: (T) -> Long?,
        ): List<T> = when (order) {
            // One's own is put in order by whoever has it.
            ADDED, OWN -> items
            CREATOR -> items.sortedWith(compareBy({ creator(it).isBlank() }, { sortKey(creator(it)) }, { sortKey(name(it)) }))
            RELEASED -> items.sortedByDescending { released(it).orEmpty() }
            UPDATED -> items.sortedByDescending { updated(it) ?: 0 }
            ALPHABETICAL -> items.sortedBy { sortKey(name(it)) }
            RECENT -> {
                val (played, never) = items.partition { lastPlayed(it) != null }
                played.sortedByDescending { lastPlayed(it) } + never
            }
        }

        init { check(ACCENTED.length == PLAIN.length) }
        private const val ACCENTED = "áàäâãåāăąçćčďéèëêēėęěíìïîīįñńňóòöôõøōőŕřśšşťúùüûūůűųýÿźżž"
        private const val PLAIN    = "aaaaaaaaacccdeeeeeeeeiiiiiinnnoooooooorrssstuuuuuuuuyyzzz"

        /** For ordering by name: case and the common Latin accents do not count («Ádele» sorts with «adele»). */
        fun sortKey(name: String): String = buildString(name.length) {
            for (c in name.trim().lowercase()) {
                val i = ACCENTED.indexOf(c)
                append(if (i >= 0) PLAIN[i] else c)
            }
        }
    }
}
