package com.varuna.rustify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.ui.screens.TrackSeekBar
import com.varuna.rustify.ui.screens.factsOf
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The seek bar with and without a waveform: it draws, and a tap goes where it lands. */
@OptIn(ExperimentalComposeUiApi::class)
class TrackSeekBarTest {
    private val insight = SongInsight(
        durationMs = 200_000, bpm = 123.6f, key = 21, beats = (0L..400L).map { it * 500 },
        wave = List(240) { (abs(sin(it / 9f)) * 200 + 40).toInt() }, chords = listOf(listOf(0, 21), listOf(90_000, 5)),
    )

    private fun soughtBy(insight: SongInsight?): Long {
        var sought = -1L
        val scene = ImageComposeScene(600, 160, Density(1.5f)) {
            Column(Modifier.background(Color(0xFF121212)).fillMaxSize()) { TrackSeekBar(60_000, 200_000, insight) { sought = it } }
        }
        repeat(3) { scene.render(it * 16_000_000L) }
        val at = Offset(300f, 30f)
        scene.sendPointerEvent(PointerEventType.Press, at)
        scene.render(64_000_000)
        scene.sendPointerEvent(PointerEventType.Release, at)
        val picture = scene.render(80_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes
        File("build/seekbar-${insight != null}.png").writeBytes(picture)
        scene.close()
        return sought
    }

    @Test
    fun `a tap in the middle goes to the middle`() {
        assertTrue(soughtBy(null) in 95_000..105_000, "without a waveform")
        assertTrue(soughtBy(insight) in 95_000..105_000, "with one")
    }

    @Test
    fun `the facts are what is known`() {
        assertEquals("8A · Am · 124 BPM", factsOf(insight))
        assertEquals("", factsOf(SongInsight()))
    }
}
