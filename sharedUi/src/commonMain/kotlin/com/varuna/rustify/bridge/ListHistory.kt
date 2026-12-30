package com.varuna.rustify.bridge

import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.makeDirs
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** How a playlist was at [at]; [by] is who added what was new in it, where that is said, and [changes] how many changes went into it. */
@Serializable
data class ListVersion(val at: Long, val ids: List<String>, val by: List<String> = emptyList(), val changes: Int = 1)

/** Every version kept of a playlist, the last one last, and the names of its songs, present or gone. */
@Serializable
data class ListPast(val versions: List<ListVersion> = emptyList(), val names: Map<String, String> = emptyMap()) {
    /** What the version at [i] brought and took away, by the songs' names; and whether what stayed changed places. */
    fun change(i: Int): ListChange {
        val now = versions[i].ids
        val before = versions.getOrNull(i - 1)?.ids ?: return ListChange(emptyList(), emptyList(), false)
        val (added, removed) = less(now, before) to less(before, now)
        return ListChange(added.map(::name), removed.map(::name), less(now, added) != less(before, removed))
    }

    fun name(id: String): String = names[id] ?: id

    /** With [ids] as it is now. Null when it already was. */
    internal fun with(ids: List<String>, names: Map<String, String>, by: List<String>, now: Long): ListPast? {
        val last = versions.lastOrNull()
        if (last?.ids == ids) return null
        // Changes made one after another are one: taking ten songs out is not ten versions.
        val together = last != null && versions.size > 1 && now - last.at < TOGETHER_MS
        val next = ListVersion(now, ids, if (together) (last!!.by + by).distinct() else by, if (together) last!!.changes + 1 else 1)
        val all = ((if (together) versions.dropLast(1) else versions) + next).takeLast(MOST)
        val used = all.flatMapTo(HashSet()) { it.ids }
        return ListPast(all, (this.names + names).filterKeys { it in used })
    }

    companion object {
        private const val TOGETHER_MS = 10 * 60_000L
        private const val MOST = 60

        /** [a] without the songs of [b], each as many times as it is there. */
        private fun less(a: List<String>, b: List<String>): List<String> {
            val left = HashMap<String, Int>()
            b.forEach { left[it] = (left[it] ?: 0) + 1 }
            return a.filter { id -> (left[id] ?: 0).let { n -> if (n > 0) left[id] = n - 1; n == 0 } }
        }
    }
}

data class ListChange(val added: List<String>, val removed: List<String>, val moved: Boolean)

/** How each playlist has been, noted each time it is read or changed here: whoever changed it, there is a way back. */
object ListHistory {
    private const val FOLDER = "list_history"
    private val turn = Mutex()

    private fun file(dir: AppFile, id: String) = dir.child(FOLDER).child(id.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("") + ".json")

    suspend fun of(dir: AppFile, id: String): ListPast = withContext(Dispatchers.IO) { turn.withLock { read(dir, id) } }

    private fun read(dir: AppFile, id: String): ListPast =
        runCatching { file(dir, id).readTextOrNull()?.let { RustifyJson.decodeFromString(ListPast.serializer(), it) } }
            .onFailure { Log.w("ListHistory", "not read", it) }.getOrNull() ?: ListPast()

    suspend fun note(dir: AppFile, id: String, songs: List<FullTrack>) = withContext(Dispatchers.IO) {
        turn.withLock {
            val past = read(dir, id)
            val known = songs.filter { it.id != null }
            val had = past.versions.lastOrNull()?.ids.orEmpty().toSet()
            val by = if (had.isEmpty()) emptyList() else known.filter { it.id !in had }.mapNotNull { it.inList?.by }.distinct()
            val next = past.with(known.map { it.id!! }, known.associate { it.id!! to "${it.name} — ${it.artists.joinToString(", ") { a -> a.name }}" }, by, currentTimeMillis())
                ?: return@withLock
            runCatching {
                dir.child(FOLDER).makeDirs()
                file(dir, id).writeTextAtomically(RustifyJson.encodeToString(ListPast.serializer(), next))
            }.onFailure { Log.w("ListHistory", "not kept", it) }
        }
    }

    suspend fun forget(dir: AppFile, id: String) = withContext(Dispatchers.IO) { turn.withLock { file(dir, id).deleteFile() } }
}
