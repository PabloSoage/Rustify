package com.varuna.rustify.bridge

import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked

/**
 * What was liked, saved or followed here and Spotify does not know yet, in the order it was done.
 *
 * The heart changes when it is tapped; what takes time, or a connection, is telling Spotify. It is kept until Spotify
 * has it, across restarts, so a song liked on the underground is still liked at home.
 */
class PendingLibrary(kept: String?, private val keep: (String?) -> Unit) {
    enum class Kind(val mark: String, val atOnce: Int) { TRACK("t", 50), ALBUM("a", 50), ARTIST("r", 50), PLAYLIST("p", 1) }

    /** Things of one kind that go the same way: one request. */
    data class Batch(val kind: Kind, val on: Boolean, val ids: List<String>)

    private data class Change(val kind: Kind, val id: String, val on: Boolean)

    private val lock = Lock()
    private val changes = ArrayList<Change>()

    init {
        kept?.split(' ')?.forEach { word ->
            val kind = Kind.entries.firstOrNull { word.startsWith(it.mark) } ?: return@forEach
            val on = when (word.getOrNull(1)) { '+' -> true; '-' -> false; else -> return@forEach }
            word.drop(2).takeIf { it.isNotEmpty() }?.let { changes += Change(kind, it, on) }
        }
    }

    /** The last thing said about something is what counts. */
    fun note(kind: Kind, id: String, on: Boolean) = lock.locked {
        changes.removeAll { it.kind == kind && it.id == id }
        changes += Change(kind, id, on)
        write()
    }

    fun has(kind: Kind): Boolean = lock.locked { changes.any { it.kind == kind } }

    /** The oldest changes that can go together, at most [most] of them; null when there is nothing to tell. */
    fun next(most: Int = Int.MAX_VALUE): Batch? = lock.locked {
        val first = changes.firstOrNull() ?: return@locked null
        val same = changes.takeWhile { it.kind == first.kind && it.on == first.on }
        Batch(first.kind, first.on, same.take(minOf(most, first.kind.atOnce)).map { it.id })
    }

    /** [batch] is settled. What was changed again while it was being told stays. */
    fun settled(batch: Batch) = lock.locked {
        changes.removeAll { it.kind == batch.kind && it.on == batch.on && it.id in batch.ids }
        write()
    }

    fun clear() = lock.locked { changes.clear(); write() }

    private fun write() =
        keep(changes.joinToString(" ") { it.kind.mark + (if (it.on) "+" else "-") + it.id }.ifEmpty { null })
}
