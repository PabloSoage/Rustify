package com.varuna.rustify.watch

import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.metrics.PlayEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest

/**
 * The songs kept on the watch, by the lists they were asked for with: a song of two lists is one file, and it goes when
 * the last of them does.
 */
class WatchMusic(private val dir: File) {
    @Serializable
    data class KeptList(val id: String, val title: String, val songs: List<PlayEvent>)

    /** [file] is null until it has arrived; [no], why the phone could not send it. */
    @Serializable
    data class KeptSong(val file: String? = null, val bytes: Long = 0, val cover: Boolean = false, val lyrics: Boolean = false, val no: String? = null)

    @Serializable
    data class Kept(val lists: List<KeptList> = emptyList(), val songs: Map<String, KeptSong> = emptyMap()) {
        fun has(id: String) = songs[id]?.file != null
        fun here(list: KeptList) = list.songs.filter { has(it.trackId) }
        val bytes: Long get() = songs.values.sumOf { it.bytes }

        /** What is still to come, in the order asked. */
        val missing: List<PlayEvent>
            get() = lists.flatMap { it.songs }.distinctBy { it.trackId }.filter { songs[it.trackId].let { s -> s?.file == null && s?.no == null } }
    }

    private val index = File(dir, "index.json")
    private val _kept = MutableStateFlow(read())
    val kept: StateFlow<Kept> = _kept.asStateFlow()

    private fun read(): Kept {
        dir.mkdirs()
        val was = runCatching { RustifyJson.decodeFromString(Kept.serializer(), index.readText()) }.getOrDefault(Kept())
        // A file that is gone is asked for again.
        return was.copy(songs = was.songs.filterValues { it.file == null || File(dir, it.file).length() == it.bytes })
    }

    @Synchronized
    private fun change(to: Kept) {
        val named = to.lists.flatMap { it.songs }.mapTo(HashSet()) { it.trackId }
        val next = to.copy(songs = to.songs.filterKeys { it in named })
        val part = File(dir, "index.part")
        part.writeText(RustifyJson.encodeToString(Kept.serializer(), next))
        if (!part.renameTo(index)) { index.delete(); part.renameTo(index) }
        _kept.value = next
        // What no list names any more, and what was left halfway.
        val stay = next.songs.keys.mapTo(HashSet()) { nameOf(it) }
        dir.listFiles()?.forEach { if (it != index && it.nameWithoutExtension !in stay && !it.name.endsWith(".part")) it.delete() }
    }

    /** Keeps the list, or its new songs when it was kept already. Those the phone could not send are asked for again. */
    @Synchronized
    fun keep(list: KeptList) {
        val now = _kept.value
        val again = list.songs.mapTo(HashSet()) { it.trackId }
        val songs = now.songs.filterNot { (id, s) -> id in again && s.file == null }
        change(now.copy(lists = now.lists.filter { it.id != list.id } + list, songs = songs))
    }

    @Synchronized
    fun drop(listId: String) = change(_kept.value.let { it.copy(lists = it.lists.filter { l -> l.id != listId }) })

    /** Where a song's audio is written while it arrives. */
    fun part(id: String) = File(dir, nameOf(id) + ".part")

    /** The audio that was being written is whole. */
    @Synchronized
    fun arrived(head: WatchSongHead, cover: ByteArray?) {
        val id = head.song.trackId
        val part = part(id)
        // Its list was dropped while it came, or it did not come whole.
        if (part.length() == 0L || part.length() != head.bytes || _kept.value.lists.none { l -> l.songs.any { it.trackId == id } }) { part.delete(); return }
        val name = nameOf(id)
        val file = File(dir, "$name.${head.type.filter(Char::isLetterOrDigit).ifEmpty { "audio" }}")
        file.delete()
        if (!part.renameTo(file)) return
        cover?.let { File(dir, "$name.jpg").writeBytes(it) }
        head.lyrics?.let { File(dir, "$name.json").writeText(RustifyJson.encodeToString(LyricsResult.serializer(), it)) }
        val song = KeptSong(file.name, file.length(), cover != null, head.lyrics != null)
        change(_kept.value.let { it.copy(songs = it.songs + (id to song)) })
    }

    @Synchronized
    fun refused(no: WatchNoSong) {
        part(no.id).delete()
        change(_kept.value.let { it.copy(songs = it.songs + (no.id to KeptSong(no = no.why))) })
    }

    fun fileOf(id: String): File? = _kept.value.songs[id]?.file?.let { File(dir, it) }
    fun coverOf(id: String): File? = File(dir, nameOf(id) + ".jpg").takeIf { _kept.value.songs[id]?.cover == true }
    fun lyricsOf(id: String): LyricsResult? =
        runCatching { RustifyJson.decodeFromString(LyricsResult.serializer(), File(dir, nameOf(id) + ".json").readText()) }.getOrNull()

    /** An id has characters a file name cannot. */
    private fun nameOf(id: String): String =
        MessageDigest.getInstance("SHA-256").digest(id.encodeToByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
