// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/RoomPlayer.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.jam.JamPlayer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Any [PlayerController] as a Jam sees it. */
class RoomPlayer(player: () -> PlayerController) : JamPlayer {
    private val player by lazy(player)

    private fun AudioPlayerState.told() = JamPlayer.Now(queue, player.currentQueuePosition(this), isPlaying, positionMs)

    override val now get() = player.state.value.told()
    override val changes: Flow<JamPlayer.Now> get() = player.state.map { it.told() }
    override var ask: ((String, Int?) -> Boolean)?
        get() = player.askRoom
        set(value) { player.askRoom = value }

    override fun play() = player.play()
    override fun pause() = player.pause()
    override fun next() = player.skipToNext()
    override fun previous() = player.skipToPrevious()
    override fun jumpTo(index: Int) {
        player.state.value.queue.getOrNull(index)?.id?.let { player.playSpecificTrackInQueue(it, queueIndex = index) }
    }
    override fun seek(positionMs: Long) = player.seekTo(positionMs)
    override fun playAll(tracks: List<FullTrack>, index: Int, positionMs: Long) = player.loadPlaylist(tracks, index, startPositionMs = positionMs)
    override fun add(tracks: List<FullTrack>) = player.enqueueAll(tracks)
}
