package com.varuna.rustify.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import org.jetbrains.compose.resources.decodeToImageBitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginPictureTest {
    /** As the core's `plugin::bmp` writes them: from the top, blue first. */
    @Test
    fun aPicture_isReadTheRightWayUp() {
        val pixels = byteArrayOf(0, 0, -1, -1, 0, -1, 0, -1, -1, 0, 0, -1, 0, 0, 0, -1)
        val head = ByteBuffer.allocate(54).order(ByteOrder.LITTLE_ENDIAN).put('B'.code.toByte()).put('M'.code.toByte())
        for (n in listOf(54 + 16, 0, 54, 40, 2, -2, 1 or (32 shl 16), 0, 16, 0, 0, 0, 0)) head.putInt(n)
        val map = (head.array() + pixels).decodeToImageBitmap().toPixelMap()
        assertEquals(listOf(Color.Red, Color.Green, Color.Blue, Color.Black), listOf(map[0, 0], map[1, 0], map[0, 1], map[1, 1]))
    }
}
