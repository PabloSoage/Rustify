package com.varuna.rustify.studio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StepCounterTest {
    /** Bumps at [steps] a minute, one foot harder than the other, over a hand that shakes; read at [rate] a second. */
    private fun walk(steps: Double, rate: Double = 50.0, limp: Double = 0.75, seconds: Int = 12): Float? {
        val random = Random(1)
        val counter = StepCounter()
        var last: Float? = null
        for (i in 0 until (seconds * rate).toInt()) {
            val t = i / rate
            val step = t * steps / 60
            val since = step - step.toInt()
            val bump = exp(-since * 6) * sin(since * 3 * PI) * (if (step.toInt() % 2 == 0) 1.0 else limp)
            counter.add((1 + 0.6 * bump + random.nextDouble(-0.08, 0.08)).toFloat(), (t * 1000).toLong())?.let { last = it }
        }
        return last
    }

    @Test
    fun `walking and running are told by their steps and not by their strides`() {
        for (steps in listOf(95.0, 112.0, 130.0, 160.0, 178.0, 195.0)) {
            val told = assertNotNull(walk(steps), "$steps")
            assertTrue(abs(told - steps) < 3, "$steps was told as $told")
        }
    }

    @Test
    fun `a sensor with its own pace gives the same steps`() {
        val told = assertNotNull(walk(165.0, rate = 62.5))
        assertTrue(abs(told - 165) < 3, "$told")
    }

    @Test
    fun `a phone on a table takes no steps`() {
        val counter = StepCounter()
        val random = Random(2)
        for (i in 0 until 1_000) assertNull(counter.add((1 + random.nextDouble(-0.02, 0.02)).toFloat(), i * 20L))
    }
}
