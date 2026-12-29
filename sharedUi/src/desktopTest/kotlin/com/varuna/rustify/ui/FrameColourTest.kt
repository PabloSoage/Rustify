package com.varuna.rustify.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.test.Test
import kotlin.test.assertEquals

class FrameColourTest {
    @Test
    fun `the frame is halfway between the cover and the background`() {
        val pixels = listOf(0xFFFF0000.toInt(), 0xFFFF6400.toInt())
        assertEquals(0xFF801900.toInt(), half(pixels, Color.Black).toArgb())
        assertEquals(0xFF893009.toInt(), half(pixels, Color(0xFF122E12)).toArgb())
    }
}
