package com.varuna.rustify.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals

class ListeningCalendarTest {
    @Test
    fun daysShineAgainstTheOthersAndNoneStaysDark() {
        val heard = listOf(5L, 10L, 20L, 200L)
        assertEquals(listOf(0, 1, 2, 3, 4), listOf(0L, 5L, 10L, 20L, 200L).map { step(it, heard) })
        assertEquals(1, step(30, listOf(30)))
    }
}
