package com.varuna.rustify.player

import com.varuna.rustify.player.WorkTimer.Moment
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkTimerTest {
    @Test
    fun workAndRestFollowEachOther() {
        val plan = WorkTimer.Plan(workMs = 100, restMs = 20)
        assertEquals(Moment(true, 100), plan.at(0))
        assertEquals(Moment(true, 1), plan.at(99))
        assertEquals(Moment(false, 20), plan.at(100))
        assertEquals(Moment(false, 1), plan.at(119))
        assertEquals(Moment(true, 100), plan.at(120))
        assertEquals(Moment(false, 15), plan.at(1_305), "asleep for ten rounds")
        assertEquals(Moment(true, 100), plan.at(-5), "a clock set back")
    }
}
