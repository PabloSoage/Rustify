// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/SmartPlaylists.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import kotlinx.serialization.builtins.ListSerializer

/** The playlists made of rules, kept with the settings so that they travel in the backup with them. */
object SmartPlaylists {
    private const val KEY = "smart_playlists"
    private val list = ListSerializer(SmartPlaylist.serializer())

    fun read(prefs: KeyValueStore): List<SmartPlaylist> {
        val text = prefs.getString(KEY) ?: return emptyList()
        return runCatching { RustifyJson.decodeFromString(list, text) }
            .onFailure { Log.w("SmartPlaylists", "could not be read", it) }.getOrDefault(emptyList())
    }

    /** Puts [playlist] in the place of the one called [replacing], or last. */
    fun save(prefs: KeyValueStore, playlist: SmartPlaylist, replacing: String?) {
        val all = read(prefs).toMutableList()
        val at = all.indexOfFirst { it.name == replacing }
        if (at >= 0) all[at] = playlist else all.add(playlist)
        write(prefs, all)
    }

    fun delete(prefs: KeyValueStore, name: String) = write(prefs, read(prefs).filter { it.name != name })

    private fun write(prefs: KeyValueStore, all: List<SmartPlaylist>) = prefs.putString(KEY, RustifyJson.encodeToString(list, all))
}
