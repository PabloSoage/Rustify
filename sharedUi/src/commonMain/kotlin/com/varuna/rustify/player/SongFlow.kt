package com.varuna.rustify.player

import com.varuna.rustify.bridge.CoreRequests

/** What comes next, put in the order in which the songs follow each other best: by key, tempo and energy. */
object SongFlow {
    /** How many of the songs ahead could be placed, and how many there are. The rest, not listened to yet, go last. */
    data class Result(val placed: Int, val ahead: Int)

    suspend fun order(player: PlayerController): Result? {
        val st = player.state.value
        val at = player.currentQueuePosition(st)
        val current = st.queue.getOrNull(at) ?: return null
        val ahead = st.queue.drop(at + 1)
        if (ahead.size < 2) return null
        val flow = SongInsights.asked("songsFlow") {
            CoreRequests.songsFlow((listOf(current) + ahead).map { it.id.orEmpty() })
        } ?: return null
        val order = flow.order.filter { it in 1..ahead.size }.map { ahead[it - 1] }
        // The song playing is one of those heard, if it was: it says where to start and is not moved.
        val placed = flow.heard - if (SongInsights.of(current.id.orEmpty()) != null) 1 else 0
        // They changed the queue while it was being thought about.
        val now = player.state.value
        if (order.size != ahead.size || now.queue != st.queue || player.currentQueuePosition(now) != at) return null
        if (placed > 1) player.replaceAutoQueueAfterCurrent(order)
        return Result(placed, ahead.size)
    }
}
