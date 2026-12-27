package com.varuna.rustify.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

class ReverbTest {
    private val rate = 48_000

    private fun level(x: FloatArray, fromS: Double): Double {
        val at = (fromS * rate * 2).toInt()
        return sqrt((at until at + rate / 5).sumOf { x[it].toDouble() * x[it] } / (rate / 5))
    }

    private fun burst(seconds: Int): FloatArray {
        val random = Random(1)
        return FloatArray(rate * 2 * seconds) { if (it < rate) random.nextFloat() - 0.5f else 0f }
    }

    @Test
    fun `it lasts and it dies`() {
        val x = burst(6)
        Reverb(rate).process(x, 1f)
        assertTrue(level(x, 0.6) > 0.01)
        assertTrue(level(x, 2.0) < level(x, 0.6) / 2)
        assertTrue(level(x, 5.5) < 1e-4)
        assertTrue(x.all { abs(it) < 1.5f })
    }

    @Test
    fun `none is the song as it is`() {
        val x = burst(1)
        val before = x.copyOf()
        Reverb(rate).process(x, 0f)
        assertEquals(before.toList(), x.toList())
    }
}
