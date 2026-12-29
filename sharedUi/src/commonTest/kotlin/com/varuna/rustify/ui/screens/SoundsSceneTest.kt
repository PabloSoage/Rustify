package com.varuna.rustify.ui.screens

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.varuna.rustify.bridge.MapRegion
import com.varuna.rustify.bridge.MapSong
import com.varuna.rustify.bridge.SoundsMap
import com.varuna.rustify.metrics.PlayEvent
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SoundsSceneTest {
    /** A hundred songs in rows of ten, those on the left one region and the rest another; each goes with the next eight. */
    private val map = SoundsMap(
        songs = (0 until 100).map { i ->
            val at = listOf(0.05f + i % 10 * 0.1f, 0.05f + i / 10 * 0.1f)
            MapSong(PlayEvent(trackId = "$i"), at, at + 0.2f, listOf(0.1f, 0.1f), if (i % 10 < 5) 0 else 1, near = (1..8).map { (i + it) % 100 }, mixes = listOf((i + 1) % 100))
        },
        regions = listOf(MapRegion(listOf(0.25f, 0.5f), listOf(0.25f, 0.5f, 0.2f), songs = 50), MapRegion(listOf(0.75f, 0.5f), listOf(0.75f, 0.5f, 0.2f), songs = 50)),
        gap = listOf(0.1f, 0.1f),
    )

    private fun scene() = SoundsScene(map).also { it.size = IntSize(400, 800) }

    @Test
    fun what_is_drawn_somewhere_is_what_one_touches_there() {
        val scene = scene()
        val out = FloatArray(4)
        repeat(100) { i ->
            scene.put(i, out)
            assertEquals(i, scene.songAt(Offset(out[SoundsScene.X], out[SoundsScene.Y]), 5f))
            val (x, y) = scene.placeOf(Offset(out[SoundsScene.X], out[SoundsScene.Y]))
            assertTrue(abs(x - map.songs[i].x) < 1e-3f && abs(y - map.songs[i].y) < 1e-3f)
        }
        assertNull(scene.songAt(Offset(200f, 10f), 5f))
    }

    @Test
    fun getting_closer_keeps_what_is_under_the_finger_and_never_leaves_the_map() {
        val scene = scene()
        val finger = Offset(250f, 420f)
        val before = scene.placeOf(finger)
        scene.move(Offset.Zero, 2f, finger, widest = 300f)
        val after = scene.placeOf(finger)
        assertTrue(abs(before.first - after.first) < 1e-3f && abs(before.second - after.second) < 1e-3f)
        repeat(50) { scene.move(Offset(300f, 300f), 1f, finger, widest = 300f) }
        assertTrue(scene.eye.x >= 0.25f - 1e-3f, "${scene.eye}")
        repeat(20) { scene.move(Offset.Zero, 0.5f, finger, widest = 300f) }
        assertEquals(MapEye(), scene.eye)
    }

    @Test
    fun a_region_fills_the_window() {
        val scene = scene()
        val eye = scene.eyeOn(1, deep = false, widest = 300f)
        assertEquals(0.75f to 0.5f, eye.x to eye.y)
        // Its furthest song is half a map away, so that a little more than all of it is seen.
        assertTrue(eye.scale in 1.3f..2f, "$eye")
        assertEquals(1f, scene.eyeOn(null, deep = true, widest = 300f).scale)
    }

    @Test
    fun a_song_gathers_its_own_and_none_twice() {
        val gathered = Constellation.of(map, 0)
        assertEquals((0..8).toList(), gathered.songs.take(9))
        assertEquals(gathered.songs.size, gathered.songs.toSet().size)
        assertTrue(gathered.songs.size > 12)
        gathered.songs.forEachIndexed { place, song -> assertEquals(place, gathered.slot[song]) }
        assertEquals(listOf(1), gathered.lines.filter { it.first && it.mixes }.map { it.to })
        assertTrue(gathered.places.all { abs(it) <= 1f })
    }
}
