package com.varuna.rustify.ui

import androidx.compose.ui.graphics.Color
import com.varuna.rustify.ui.theme.Look
import kotlin.test.Test
import kotlin.test.assertEquals

class LookTest {
    @Test
    fun aColourIsKeptAsItsName() {
        assertEquals("#ff1db954", Look.named(Look.GREEN))
        for (colour in Look.COLOURS) assertEquals(colour, Color(Look.named(colour).removePrefix("#").toLong(16)))
    }
}
