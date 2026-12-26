package com.varuna.rustify.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals

class ChooseLineTest {
    @Test
    fun linesAreChosenInARow() {
        assertEquals(3..5, chooseLine(3..4, 5))
        assertEquals(2..4, chooseLine(3..4, 2))
        assertEquals(9..9, chooseLine(3..4, 9), "far away starts over")
        assertEquals(4..4, chooseLine(3..4, 3), "an end leaves")
        assertEquals(3..3, chooseLine(3..4, 4))
        assertEquals(3..3, chooseLine(3..3, 3), "never none")
    }

    @Test
    fun aCardDoesNotHoldTheWholeSong() = assertEquals(6..6, chooseLine(0..5, 6))
}
