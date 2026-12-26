// sharedUi/src/commonMain/kotlin/com/varuna/rustify/devices/DeviceModels.kt
package com.varuna.rustify.devices

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.jam.JamRoom
import com.varuna.rustify.player.PlaybackContext
import kotlinx.serialization.Serializable

/** What a device says of itself to the person's others; the core only seals it (`devices.rs`). */
@Serializable
data class DeviceStatus(
    val id: String = "",
    val name: String = "",
    /** [com.varuna.rustify.ui.AppPlatform.Kind], by name, for its icon. */
    val kind: String = "",
    val playing: Boolean = false,
    val track: FullTrack? = null,
    val index: Int = 0,
    val queueSize: Int = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    /** Its clock when [positionMs] was read. */
    val atMs: Long = 0,
    val room: Room? = null,
) {
    /** The Jam it is in; [shared] when it is the one these devices made for themselves. */
    @Serializable
    data class Room(val code: String = "", val host: Boolean = false, val shared: Boolean = false)

    fun positionAt(nowMs: Long): Long {
        val now = whereNow(positionMs, atMs, playing, nowMs)
        return if (durationMs > 0) now.coerceAtMost(durationMs) else now
    }
}

/** What is playing, whole, to go on elsewhere. Never a URL: each device finds its own audio. */
@Serializable
data class HandedSession(
    val tracks: List<FullTrack> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0,
    val atMs: Long = 0,
    val playing: Boolean = false,
    val contextId: String? = null,
    val contextLabel: String = "",
    val contextSubtitle: String = "",
    val contextImage: String = "",
) {
    fun context(): PlaybackContext? = contextId?.let { PlaybackContext(it, contextLabel, contextSubtitle, contextImage) }
    fun startAt(nowMs: Long): Long = whereNow(positionMs, atMs, playing, nowMs)

    companion object {
        /** As much of a long queue as goes with the song: some behind it, most of it ahead. */
        private const val BEHIND = 50
        private const val AHEAD = 450

        /**
         * The session of [queue] at [index], or null when the song playing is a file of this device,
         * which another one does not have. Such files elsewhere in the queue stay behind.
         */
        fun of(queue: List<FullTrack>, index: Int, positionMs: Long, playing: Boolean, atMs: Long, context: PlaybackContext?): HandedSession? {
            val current = queue.getOrNull(index)?.takeIf(::travels) ?: return null
            val from = (index - BEHIND).coerceAtLeast(0)
            val before = queue.subList(from, index).filter(::travels)
            val after = queue.subList(index + 1, (index + 1 + AHEAD).coerceAtMost(queue.size)).filter(::travels)
            return HandedSession(
                tracks = before + current + after,
                index = before.size,
                positionMs = positionMs,
                atMs = atMs,
                playing = playing,
                contextId = context?.id,
                contextLabel = context?.label.orEmpty(),
                contextSubtitle = context?.subtitle.orEmpty(),
                contextImage = context?.imageUrl.orEmpty(),
            )
        }

        private fun travels(track: FullTrack): Boolean = when (TrackRef.parse(track.id)) {
            is TrackRef.Spotify, is TrackRef.Ytm, is TrackRef.Radio, is TrackRef.Episode -> true
            is TrackRef.Local, is TrackRef.SpotifyLocal, null -> false
        }
    }
}

/** Two devices' clocks agree to about a second; anything wild is a clock that does not. */
private fun whereNow(positionMs: Long, atMs: Long, playing: Boolean, nowMs: Long): Long {
    val since = nowMs - atMs
    return if (playing && since in 0..6 * 3_600_000L) positionMs + since else positionMs
}

/** Who carries on the devices' own Jam; pure, so every device works out the same answer by itself. */
internal object RoomKeeping {
    enum class Move { NOTHING, TAKE_OVER, STEP_DOWN }

    fun move(me: DeviceStatus, others: Collection<DeviceStatus>): Move {
        val mine = me.room?.takeIf { it.shared } ?: return Move.NOTHING
        val inIt = others.filter { it.room?.shared == true && JamRoom.sameCode(it.room.code, mine.code) }
        val hosts = inIt.filter { it.room?.host == true }
        return when {
            // Two at once (one came back, or both took over): the first by id stays.
            mine.host -> if (hosts.any { it.id < me.id }) Move.STEP_DOWN else Move.NOTHING
            hosts.isNotEmpty() -> Move.NOTHING
            // Whoever is still playing first: a paused one would stop the room for everybody.
            else -> {
                val next = (inIt + me).sortedWith(compareBy({ !it.playing }, { it.id })).first()
                if (next.id == me.id) Move.TAKE_OVER else Move.NOTHING
            }
        }
    }
}
