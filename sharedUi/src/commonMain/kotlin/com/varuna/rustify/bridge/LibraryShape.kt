package com.varuna.rustify.bridge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import kotlinx.serialization.Serializable

enum class LibraryLook { LIST, COMPACT, GRID }

/** What the library can be cut down to. Those of one [group] add up, those of different ones narrow each other. */
enum class LibraryFilter(val group: Int) {
    MINE(0), SPOTIFYS(0), FOLDERS(1), MIXED(2), DOWNLOADED(3), UNPLAYED(4), UNDERWAY(4), FINISHED(4);

    companion object {
        fun passes(on: Set<LibraryFilter>, isSo: (LibraryFilter) -> Boolean): Boolean = on.groupBy { it.group }.values.all { it.any(isSo) }
    }
}

/** How one has the library's playlists and albums. */
@Serializable
data class LibraryShape(
    val look: LibraryLook = LibraryLook.LIST,
    /** The filters on offer, in one's order. */
    val offered: List<LibraryFilter> = LibraryFilter.entries,
    val on: Set<LibraryFilter> = emptySet(),
    /** The ones that are on stay on for the next time. */
    val remembers: Boolean = false,
    /** What is pinned goes before the rest. */
    val pinnedFirst: Boolean = true,
    /** One's own order, by id. */
    val own: List<String> = emptyList(),
) {
    /** The one at [from] of those [shown] goes to [to]; the ones out of sight stay where they were. */
    fun moved(shown: List<String>, from: Int, to: Int): LibraryShape {
        if (from !in shown.indices || to !in shown.indices) return this
        val next = shown.toMutableList().apply { add(to, removeAt(from)) }.iterator()
        val inSight = shown.toSet()
        return copy(own = (own + (shown - own.toSet())).map { if (it in inSight) next.next() else it })
    }

    /** [items] in one's own order; what was never moved, after. */
    fun <T> ordered(items: List<T>, id: (T) -> String): List<T> {
        val place = own.withIndex().associate { it.value to it.index }
        return items.sortedBy { place[id(it)] ?: Int.MAX_VALUE }
    }
}

/** The [LibraryShape] there is, kept with the settings and so in their copies; and the folder that is open. */
object Shelves {
    private const val KEY = "library_shape"
    private var prefs: KeyValueStore? = null

    var shape by mutableStateOf(LibraryShape())
        private set
    var inside by mutableStateOf<String?>(null)

    fun load(from: KeyValueStore) {
        if (prefs != null) return
        prefs = from
        val kept = runCatching { from.getString(KEY)?.let { RustifyJson.decodeFromString(LibraryShape.serializer(), it) } }
            .onFailure { Log.w("Shelves", "not read", it) }.getOrNull() ?: return
        shape = if (kept.remembers) kept else kept.copy(on = emptySet())
    }

    fun change(by: (LibraryShape) -> LibraryShape) {
        shape = by(shape)
        prefs?.putString(KEY, RustifyJson.encodeToString(LibraryShape.serializer(), shape))
    }
}
