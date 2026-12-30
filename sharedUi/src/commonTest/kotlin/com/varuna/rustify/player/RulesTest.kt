package com.varuna.rustify.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RulesTest {
    private val car = Rules.Rule("1", device = "Car", what = Something("https://open.spotify.com/playlist/a", name = "a"))
    private val now = 1_000_000_000L

    @Test
    fun getting_into_the_car_starts_it_once() {
        assertEquals(car, Rules.forDevice(listOf(car), "Car", now, playing = false))
        assertNull(Rules.forDevice(listOf(car), "Kitchen", now, playing = false))
        assertNull(Rules.forDevice(listOf(car.copy(on = false)), "Car", now, playing = false))
        // The engine starting drops the phone for a moment.
        assertNull(Rules.forDevice(listOf(car.copy(done = now - 60_000)), "Car", now, playing = false))
        assertEquals("1", Rules.forDevice(listOf(car.copy(done = now - Rules.AGAIN_MS)), "Car", now, playing = false)?.id)
    }

    @Test
    fun what_plays_already_wins_unless_the_rule_is_to_stop() {
        assertNull(Rules.forDevice(listOf(car), "Car", now, playing = true))
        val stop = car.copy(what = Something(pause = true))
        assertEquals(stop, Rules.forDevice(listOf(stop), "Car", now, playing = true))
    }

    @Test
    fun an_hour_long_gone_is_not_due() {
        val hour = Rules.Rule("2", next = now)
        assertEquals(listOf(hour), Rules.due(listOf(hour), now + 1_000))
        assertEquals(emptyList(), Rules.due(listOf(hour), now - 1_000))
        assertEquals(emptyList(), Rules.due(listOf(hour), now + 60 * 60_000))
        assertEquals(emptyList(), Rules.due(listOf(hour.copy(on = false)), now))
    }
}
