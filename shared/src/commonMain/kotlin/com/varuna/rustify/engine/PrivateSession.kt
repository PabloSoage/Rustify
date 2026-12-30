// shared/src/commonMain/kotlin/com/varuna/rustify/engine/PrivateSession.kt
package com.varuna.rustify.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Listening nobody is told about: not the history, nor what is made from it, nor Last.fm, ListenBrainz, Discord or friends.
 * It is not kept: closing Rustify ends it, so that nobody loses months of history to a switch they forgot.
 */
object PrivateSession {
    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    fun set(on: Boolean) {
        _on.value = on
    }
}
