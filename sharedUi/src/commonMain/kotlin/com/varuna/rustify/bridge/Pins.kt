package com.varuna.rustify.bridge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import kotlinx.serialization.builtins.ListSerializer

/** The albums, artists and playlists somebody put at the top of Home, the last one first. Kept with the settings, and so in their copies. */
object Pins {
    private const val KEY = "home_pins"
    private const val MOST = 12
    private val shape = ListSerializer(ListenAgain.Shortcut.serializer())

    var list by mutableStateOf<List<ListenAgain.Shortcut>>(emptyList())
        private set

    fun load(prefs: KeyValueStore) {
        list = runCatching { prefs.getString(KEY)?.let { RustifyJson.decodeFromString(shape, it) } }
            .onFailure { Log.w("Pins", "not read", it) }.getOrNull().orEmpty()
    }

    fun has(pin: ListenAgain.Shortcut): Boolean = list.any { it.sameAs(pin) }

    fun toggle(prefs: KeyValueStore, pin: ListenAgain.Shortcut) {
        // A page can be opened before Home ever was: a link, a shortcut.
        load(prefs)
        list = if (has(pin)) list.filterNot { it.sameAs(pin) } else (listOf(pin) + list).take(MOST)
        prefs.putString(KEY, RustifyJson.encodeToString(shape, list))
    }
}

/** What a page can be opened for: the rest of the pins are the app's own. */
val ListenAgain.Shortcut.isPage: Boolean get() = kind == "album" || kind == "artist" || kind == "playlist"

/** One place, whatever its name or cover were when it was kept. */
fun ListenAgain.Shortcut.sameAs(other: ListenAgain.Shortcut): Boolean = kind == other.kind && id == other.id && youtubeMusic == other.youtubeMusic
