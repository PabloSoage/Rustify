package com.varuna.rustify.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SoftCoverTest {
    @Test
    fun `one colour stays as it is up to the edges`() {
        val same = IntArray(16 * 16) { 0xFF336699.toInt() }
        assertTrue(soften(same, 16, 2f).all { it == 0xFF336699.toInt() })
    }

    @Test
    fun `an edge turns into a slope the same both ways`() {
        val side = 16
        fun red(p: Int) = p shr 16 and 0xFF
        val across = soften(IntArray(side * side) { if (it % side < side / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, side, 2f)
        val down = soften(IntArray(side * side) { if (it / side < side / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, side, 2f)
        val slope = (0 until side).map { red(across[5 * side + it]) }
        assertEquals(slope.sorted(), slope)
        assertTrue(slope.first() < 5 && slope.last() > 250 && slope[7] in 90..127 && slope[8] in 128..165, "$slope")
        assertEquals(slope, (0 until side).map { red(down[it * side + 5]) })
    }
}
