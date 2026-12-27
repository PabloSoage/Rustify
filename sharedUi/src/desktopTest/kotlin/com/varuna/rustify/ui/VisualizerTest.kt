package com.varuna.rustify.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.ui.screens.Look
import com.varuna.rustify.ui.screens.halo
import com.varuna.rustify.ui.screens.tunnel
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the visualiser reads of a song, and what the core answers of one nobody has heard. */
class VisualizerTest {
    private val look = Look(
        SongInsight(
            durationMs = 10_000, beats = (0L..19L).map { it * 500 }, bar = 1, wave = List(10) { it * 25 },
            chords = listOf(listOf(0, 0), listOf(5_000, 7), listOf(8_000, 24)),
        )
    )

    @Test
    fun `the beat pushes and the first of the bar more`() {
        assertEquals(1f, look.push(500))
        assertEquals(0.6f, look.push(1_000))
        assertTrue(look.push(900) < 0.15f)
    }

    @Test
    fun `loudness and colour have no steps`() {
        var before = look.level(0)
        for (ms in 0L..10_000L step 20) {
            val now = look.level(ms)
            assertTrue(now - before in 0f..0.01f, "a step at $ms")
            before = now
        }
        assertEquals(look.colour(4_999), look.colour(5_000))
        assertNotEquals(look.colour(4_999), look.colour(5_330))
        // Before anything is known there is still something to draw.
        Look(SongInsight()).run { assertEquals(0f, push(1_000)); level(1_000); colour(1_000) }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `both pictures draw at every moment`() {
        val song = SongInsight(
            durationMs = 200_000, beats = (0L..399L).map { it * 500 }, wave = List(240) { (abs(sin(it / 17f)) * 180 + 60).toInt() },
            chords = (0L..99L).map { listOf(it * 2_000, listOf(9L + 12, 5, 0, 7)[(it % 4).toInt()]) },
        )
        for ((name, draw) in listOf<Pair<String, DrawScope.(Look, Long) -> Unit>>("halo" to { l, ms -> halo(l, ms) }, "tunnel" to { l, ms -> tunnel(l, ms) })) {
            for (ms in listOf(0L, 61_020L, 199_999L, 260_000L)) {
                val scene = ImageComposeScene(720, 720, Density(1.6f)) {
                    Canvas(Modifier.background(Color.Black).fillMaxSize()) { draw(Look(song), ms) }
                }
                val png = scene.render(0).encodeToData(EncodedImageFormat.PNG)!!.bytes
                scene.close()
                if (ms == 61_020L) File("build/visualizer-$name.png").writeBytes(png)
            }
        }
    }

    @Test
    fun `a song nobody has heard has no answer, and flows in its place`() = runBlocking {
        assertNull(CoreRequests.songInsight("nobody:heard"))
        assertNull(CoreRequests.songMix("nobody:heard", "nobody:either"))
        val flow = CoreRequests.songsFlow(listOf("nobody:heard", "nobody:either"))
        assertEquals(listOf(0, 1) to 0, flow.order to flow.heard)
    }
}
