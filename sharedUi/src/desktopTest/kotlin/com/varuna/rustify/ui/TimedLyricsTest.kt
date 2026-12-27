package com.varuna.rustify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.varuna.rustify.bridge.parseLrcText
import com.varuna.rustify.ui.screens.SyncedLine
import org.jetbrains.skia.EncodedImageFormat
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test
import javax.imageio.ImageIO

/** The line being sung is drawn bright as far as it has been sung, and dim after. */
@OptIn(ExperimentalComposeUiApi::class)
class TimedLyricsTest {
    private val lines = parseLrcText("[00:10.00]<00:10.00>HHHH <00:11.00>HHHH <00:12.00>HHHH <00:13.00>HHHH<00:14.00>")

    /** The brightest pixel of each half of the line at [ms]. */
    private fun halves(ms: Long): Pair<Int, Int> {
        val scene = ImageComposeScene(600, 80, Density(1f)) {
            Column(Modifier.background(Color.Black).fillMaxWidth()) {
                SyncedLine(lines.single(), isActive = true, positionMs = ms, playing = false, large = true, modifier = Modifier.fillMaxWidth().padding(8.dp))
            }
        }
        scene.render(0)
        val png = scene.render(16_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes
        val image = ImageIO.read(png.inputStream())
        scene.close()
        fun brightest(columns: IntRange) = columns.maxOf { x -> (0 until image.height).maxOf { y -> image.getRGB(x, y) and 0xFF } }
        return brightest(0 until 290) to brightest(310 until 600)
    }

    @Test
    fun `only what has been sung is bright`() {
        val (before, after) = halves(12_000)
        assertEquals(255, before)
        assertTrue(after in 60..150, "the second half should still be dim: $after")
        assertEquals(255 to 255, halves(14_500))
        assertTrue(halves(9_000).first in 60..150)
    }
}
