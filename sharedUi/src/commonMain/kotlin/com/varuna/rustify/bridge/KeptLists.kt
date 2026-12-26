// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/KeptLists.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileName
import com.varuna.rustify.ui.listChildren
import com.varuna.rustify.ui.makeDirs
import com.varuna.rustify.ui.modifiedMillis
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import kotlinx.serialization.builtins.ListSerializer

/**
 * The songs of the playlists and albums opened, kept on disk to be seen with no network (issue #8).
 * Only whole lists are kept: a part of one would pass for all of it. Files, so off the main thread.
 */
class KeptLists(private val folder: AppFile, private val max: Int = 200) {
    enum class Kind { PLAYLIST, ALBUM }

    private val songs = ListSerializer(FullTrack.serializer())

    private fun file(kind: Kind, id: String): AppFile? =
        id.takeIf { it.isNotEmpty() && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' } }
            ?.let { folder.child("${kind.name.lowercase()}_$it.json") }

    fun read(kind: Kind, id: String): List<FullTrack> =
        runCatching { file(kind, id)?.readTextOrNull()?.let { RustifyJson.decodeFromString(songs, it) } }.getOrNull().orEmpty()

    /** An emptied playlist is kept as such; the oldest lists go once there are more than [max]. */
    fun write(kind: Kind, id: String, tracks: List<FullTrack>) {
        val file = file(kind, id) ?: return
        runCatching {
            folder.makeDirs()
            file.writeTextAtomically(RustifyJson.encodeToString(songs, tracks))
            val all = folder.listChildren()
            if (all.size > max) all.filter { it.fileName != file.fileName }.sortedBy { it.modifiedMillis() }.take(all.size - max).forEach { it.deleteFile() }
        }
    }

    fun clear() = folder.listChildren().forEach { it.deleteFile() }
}
