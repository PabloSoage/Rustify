// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/ClearVoice.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.platform.KeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The programmes and books whose voice is brought forward: chosen once, for every episode of them. */
object ClearVoice {
    private const val KEY = "clear_voice_shows"

    private val _shows = MutableStateFlow<Set<String>>(emptySet())
    val shows: StateFlow<Set<String>> = _shows.asStateFlow()

    fun open(prefs: KeyValueStore) {
        _shows.value = prefs.getStringSet(KEY, emptySet())
    }

    /** The programme [track] is an episode of, or null when it is music. */
    fun showOf(track: FullTrack?): String? = track?.takeIf { TrackRef.isEpisode(it.id) }?.artists?.firstOrNull()?.name?.trim()?.ifEmpty { null }

    fun toggle(prefs: KeyValueStore, show: String) {
        val next = _shows.value.let { if (show in it) it - show else it + show }
        prefs.putStringSet(KEY, next)
        _shows.value = next
    }
}
