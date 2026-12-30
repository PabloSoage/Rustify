package com.varuna.rustify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import com.varuna.rustify.bridge.KanjiSaid
import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.ui.screens.SyncedLine
import org.jetbrains.skia.EncodedImageFormat
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The reading is over its kanji, inside the line, and nowhere else. */
@OptIn(ExperimentalComposeUiApi::class)
class FuriganaTest {
    private fun drawn(readings: List<KanjiSaid>, width: Int = 700): BufferedImage {
        val scene = ImageComposeScene(width, 260, Density(1f)) {
            Column(Modifier.background(Color.Black).fillMaxWidth()) {
                SyncedLine(LyricLine(0, "ありがとう世界、東京へ行くさくら"), true, 0, false, large = true, modifier = Modifier.fillMaxWidth(), readings = readings)
            }
        }
        scene.render(0)
        val png = scene.render(16_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes
        scene.close()
        return ImageIO.read(png.inputStream())
    }

    private val said = listOf(KanjiSaid(5, 2, "せかい"), KanjiSaid(8, 2, "とうきょう"), KanjiSaid(11, 1, "い"))

    @Test
    fun `the reading is over the kanji and only there`() {
        val image = drawn(said)
        System.getenv("RUSTIFY_SHOW")?.let { ImageIO.write(image, "png", File(it, "furigana.png")); ImageIO.write(drawn(said, 300), "png", File(it, "furigana2.png")) }
        fun lit(x: IntRange, y: IntRange) = x.sumOf { i -> y.count { j -> image.getRGB(i, j) and 0xFF > 90 } }
        // The line is 58 tall and its letters are at the foot; it is centred, 16 letters of 30.
        val start = (700 - 16 * 30) / 2
        assertTrue(lit(start + 5 * 30 until start + 7 * 30, 0..24) > 30, "over 世界")
        assertEquals(0, lit(0 until start + 4 * 30, 0..20), "over the kana")
    }
}
