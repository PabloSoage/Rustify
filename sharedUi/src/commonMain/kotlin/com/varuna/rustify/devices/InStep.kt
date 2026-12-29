// sharedUi/src/commonMain/kotlin/com/varuna/rustify/devices/InStep.kt
package com.varuna.rustify.devices

import kotlin.math.abs

/**
 * Two of one's devices heard as one, in the next room or in the same one. The Jam puts them on the same song within
 * seconds; this takes them to hundredths. The clocks are compared by messages that go and come back, and where the other
 * one is comes with them; how long this one takes to sound after a jump is learned from the last one.
 *
 * Milliseconds all of it; the caller asks, tells and jumps.
 */
internal class InStep {
    /** What the one that leads answers to a question made at [askedAt] by the clock here. */
    data class Answer(val askedAt: Long, val at: Long, val track: String?, val positionMs: Long, val playing: Boolean)

    private class Reading(val offset: Long, val trip: Long, val at: Long)

    private val readings = ArrayDeque<Reading>()
    private var led: Answer? = null

    /** How late this device is after a jump: what it takes to have sound from there. */
    var slow = 0L
        private set
    private var jumped = false
    private var jumps = 0
    private var jumpsOf: String? = null

    fun heard(answer: Answer, nowMs: Long) {
        val trip = nowMs - answer.askedAt
        if (trip !in 0..5_000) return
        readings.addLast(Reading(answer.at - answer.askedAt - trip / 2, trip, nowMs))
        while (readings.size > 16 || readings.first().at < nowMs - 180_000) readings.removeFirst()
        led = answer
    }

    /** The other's clock less this one's: from the quickest trip, whose two ways can differ the least. */
    val offset: Long? get() = readings.minByOrNull { it.trip }?.offset

    /** How far ahead (or behind, negative) this device sounds, playing [track] at [positionMs] and sounding [lateMs] after it says so. */
    fun drift(track: String?, positionMs: Long, playing: Boolean, nowMs: Long, lateMs: Long): Long? {
        val led = led ?: return null
        val offset = offset ?: return null
        if (!playing || !led.playing || track == null || track != led.track || nowMs - led.askedAt > 60_000) return null
        return positionMs - lateMs - (led.positionMs + nowMs + offset - led.at)
    }

    /** Where to jump to for [drift] to go, or null when it is not worth a gap in the sound. */
    fun jump(track: String, drift: Long, positionMs: Long): Long? {
        if (track != jumpsOf) { jumpsOf = track; jumps = 0; jumped = false }
        if (jumped) {
            // What is left over after a jump is what the jump itself took.
            slow = (slow - (drift * 0.8).toLong()).coerceIn(0, 3_000)
            jumped = false
        }
        // The more it has been tried in a song, the more it must be worth.
        val enough = if (jumps < 3) CLOSE else FAR
        if (abs(drift) <= enough || jumps >= 8) return null
        jumps++
        jumped = true
        return (positionMs - drift + slow).coerceAtLeast(0)
    }

    companion object {
        /** Under this two rooms sound as one, and in the same room it is an echo of the walls. */
        const val CLOSE = 30L
        const val FAR = 80L
    }
}
