package com.varuna.rustify.ui.screens

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RecordSidesTest {
    @AfterTest
    fun putAway() { RecordSides.of = null }

    @Test
    fun aSideHasSoManySongsLeft() {
        assertEquals(null, RecordSides.left("a"), "no record on")
        RecordSides.of = listOf("a", "b", "c", "d", "e") to listOf(2, 2, 1)
        assertEquals(listOf<Int?>(2, 1, 2, 1, null), listOf("a", "b", "c", "d", "e").map(RecordSides::left), "after the last side there is nothing to turn")
        assertEquals(null, RecordSides.left("another"))
        assertEquals(null, RecordSides.left(null))
    }
}
