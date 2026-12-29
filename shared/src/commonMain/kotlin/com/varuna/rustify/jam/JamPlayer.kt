// shared/src/commonMain/kotlin/com/varuna/rustify/jam/JamPlayer.kt
package com.varuna.rustify.jam

import com.varuna.rustify.bridge.FullTrack
import kotlinx.coroutines.flow.Flow

/** What a room needs of whatever plays here. */
interface JamPlayer {
    class Now(val queue: List<FullTrack>, val index: Int, val playing: Boolean, val positionMs: Long)

    val now: Now

    /** [now], at least each time the queue, the song or play and pause change. */
    val changes: Flow<Now>

    /** Asked before the listener's own "next", "previous" and "jumpTo" (with its row); true when the room took it. */
    var ask: ((String, Int?) -> Boolean)?

    fun play()
    fun pause()
    fun next()
    fun previous()
    fun jumpTo(index: Int)
    fun seek(positionMs: Long)
    fun playAll(tracks: List<FullTrack>, index: Int, positionMs: Long)
    fun add(tracks: List<FullTrack>)
}
