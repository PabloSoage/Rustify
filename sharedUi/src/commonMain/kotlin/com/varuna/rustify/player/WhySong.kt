// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/WhySong.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.platform.IO
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** Why each song that Rustify chose is there: written down by whoever chooses, read in the song's menu. */
object WhySong {
    enum class Kind {
        /** The radio after a queue: [Reason.of] is the song it follows. */
        AFTER,
        /** One's own radio: [Reason.of] is the seed. */
        RADIO,
        DJ, YOURS, NEW,
        /** Among the songs of a playlist that was shuffled: [Reason.of] is its name. */
        LIST,
    }

    @Serializable
    data class Reason(val kind: Kind, val of: String = "")

    private const val FILE = "why_songs.json"
    /** Several days of radios. */
    private const val MOST = 1_500
    private val shape = MapSerializer(String.serializer(), Reason.serializer())

    private val _reasons = MutableStateFlow<Map<String, Reason>>(emptyMap())
    val reasons: StateFlow<Map<String, Reason>> = _reasons.asStateFlow()

    suspend fun load(platform: AppPlatform) {
        val kept = withContext(Dispatchers.IO) { platform.cacheDir.child(FILE).readTextOrNull() } ?: return
        runCatching { RustifyJson.decodeFromString(shape, kept) }.onSuccess { read -> _reasons.update { read + it } }
    }

    suspend fun note(platform: AppPlatform, songs: List<FullTrack>, reason: (FullTrack) -> Reason) {
        // Said again, it goes last: what is old goes first.
        _reasons.update { had -> join(had, songs.mapNotNull { t -> t.id?.let { it to reason(t) } }) }
        withContext(Dispatchers.IO) {
            runCatching { platform.cacheDir.child(FILE).writeTextAtomically(RustifyJson.encodeToString(shape, _reasons.value)) }.onFailure { Log.w("WhySong", "not kept", it) }
        }
    }

    internal fun join(had: Map<String, Reason>, new: List<Pair<String, Reason>>, most: Int = MOST): Map<String, Reason> {
        val all = (had - new.mapTo(HashSet()) { it.first }).toList() + new
        return all.takeLast(most).toMap()
    }
}
