package com.varuna.rustify.devices

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InStepTest {
    /** A leader and a follower with clocks three seconds apart, over a network that takes its time and not the same each way. */
    private fun play(seed: Int, slowJump: Long, late: Long): Pair<Long, Int> {
        val random = Random(seed)
        val follower = InStep()
        val ahead = 3_217L
        var now = 1_000_000L
        val leaderFrom = now - 60_000
        // The follower's position at `now` is `now - from`.
        var from = now - 58_700
        var jumps = 0
        repeat(40) { round ->
            val out = 25L + random.nextLong(40)
            val back = 25L + random.nextLong(40)
            val asked = now
            val at = now + out
            now = at + back
            follower.heard(InStep.Answer(asked, at + ahead, "song", at - leaderFrom, true), now)
            if (round >= 3) {
                val position = now - from
                val drift = follower.drift("song", position, true, now, late)!!
                follower.jump("song", drift, position)?.let { to ->
                    jumps++
                    now += slowJump + random.nextLong(10)
                    from = now - to
                }
            }
            now += 2_000
        }
        return (now - from - late) - (now - leaderFrom) to jumps
    }

    @Test
    fun theyEndUpTogetherInAFewJumps() {
        for (seed in 1..40) for (slow in listOf(20L, 180L, 700L)) {
            val (apart, jumps) = play(seed, slow, late = 0)
            assertTrue(abs(apart) <= 50, "$apart ms apart (seed $seed, $slow ms a jump)")
            assertTrue(jumps <= 5, "$jumps jumps")
        }
    }

    @Test
    fun aSpeakerThatSoundsLateIsSentAhead() {
        val (apart, _) = play(7, 100, late = 220)
        assertTrue(abs(apart) <= 50, "$apart")
    }

    @Test
    fun anotherSongOrSilenceIsNotDrift() {
        val one = InStep()
        assertNull(one.drift("a", 0, true, 0, 0))
        one.heard(InStep.Answer(1_000, 5_000, "a", 10_000, true), 1_040)
        assertNull(one.drift("b", 10_000, true, 1_100, 0))
        assertNull(one.drift("a", 10_000, false, 1_100, 0))
        assertNull(one.drift("a", 10_000, true, 90_000, 0))
    }
}
