package com.varuna.rustify.player

import com.varuna.rustify.bridge.MapSong
import com.varuna.rustify.metrics.PlayEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MapPathsTest {
    private fun song(id: String, x: Float, y: Float) = MapSong(PlayEvent(trackId = id), listOf(x, y))

    private val grid = (0..20).flatMap { i -> (0..20).map { j -> song("$i.$j", i / 20f, j / 20f) } }

    @Test
    fun a_line_is_heard_in_its_order_and_no_song_twice() {
        val heard = MapPaths.along(grid, listOf(0f to 0.5f, 0.5f to 0.5f, 1f to 0.5f), 20)
        assertEquals(20, heard.size)
        assertEquals(20, heard.map { it.song.trackId }.toSet().size)
        assertTrue(heard.zipWithNext().all { (a, b) -> b.x >= a.x - 0.051f }, heard.joinToString { "${it.x}" })
        assertTrue(heard.all { it.y in 0.44f..0.56f })
    }

    @Test
    fun a_line_through_nothing_finds_nothing() {
        assertEquals(emptyList(), MapPaths.along(listOf(song("a", 0.9f, 0.9f)), listOf(0f to 0f, 0.5f to 0f), 10))
        assertEquals(emptyList(), MapPaths.along(emptyList(), listOf(0f to 0f, 1f to 1f), 10))
    }

    @Test
    fun a_line_that_does_not_move_is_a_place() {
        assertEquals(listOf("0.0"), MapPaths.along(grid, listOf(0f to 0f, 0f to 0f), 1).map { it.song.trackId })
        assertEquals("20.20", MapPaths.around(grid, 1f, 1f, 5).first().song.trackId)
    }
}
