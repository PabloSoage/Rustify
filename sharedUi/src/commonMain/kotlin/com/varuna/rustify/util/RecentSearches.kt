package com.varuna.rustify.util

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.engine.PrivateSession
import com.varuna.rustify.platform.KeyValueStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Something searched for: the words, or what was opened from the results, with its cover. */
@Serializable
data class Recent(
    val name: String,
    val kind: Kind = Kind.QUERY,
    val id: String = "",
    val by: String = "",
    val image: String = "",
    /** The song itself, to be played with nothing to look up. */
    val track: FullTrack? = null,
) {
    enum class Kind { QUERY, TRACK, ALBUM, PLAYLIST, ARTIST }

    fun same(other: Recent): Boolean =
        kind == other.kind && if (kind == Kind.QUERY) name.equals(other.name, ignoreCase = true) else id == other.id
}

/**
 * What the user searched lately, newest first (4.7), shown on the empty Search screen.
 *
 * A search is kept when it was meant: what was opened from the results, or the words when they were
 * submitted from the keyboard. The search-as-you-type debounce would otherwise store every
 * half-typed word.
 */
object RecentSearches {
    private const val KEY = "recent_searches"
    const val MAX = 20

    /** Until 5.10.1 the list was of words alone: those are still read. */
    fun parse(raw: String): List<Recent> = parseArray(raw).mapNotNull { item ->
        if (item is JsonPrimitive) item.optStringOrNull()?.let(::Recent)
        else runCatching { RustifyJson.decodeFromJsonElement(Recent.serializer(), item) }.getOrNull()
    }

    fun list(prefs: KeyValueStore): List<Recent> =
        prefs.getString(KEY)?.let { runCatching { parse(it) }.getOrNull() }.orEmpty()

    fun add(prefs: KeyValueStore, item: Recent): List<Recent> =
        if (PrivateSession.on.value) list(prefs) else save(prefs, push(list(prefs), item))

    fun remove(prefs: KeyValueStore, item: Recent): List<Recent> = save(prefs, list(prefs).filterNot { it.same(item) })

    fun clear(prefs: KeyValueStore): List<Recent> = save(prefs, emptyList())

    /** [item] goes first; an older copy of it is dropped; the list stays at [max]. */
    fun push(current: List<Recent>, item: Recent, max: Int = MAX): List<Recent> {
        val name = item.name.trim().replace(Regex("\\s+"), " ")
        if (name.isEmpty()) return current
        val clean = item.copy(name = name)
        return (listOf(clean) + current.filterNot { it.same(clean) }).take(max)
    }

    fun store(items: List<Recent>): String = JsonArray(items.map { RustifyJson.encodeToJsonElement(Recent.serializer(), it) }).toString()

    private fun save(prefs: KeyValueStore, items: List<Recent>): List<Recent> {
        prefs.putString(KEY, store(items))
        return items
    }
}
