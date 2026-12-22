// sharedUi/src/commonTest/kotlin/com/varuna/rustify/bridge/SmartDownloadsTest.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.metrics.PlayEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SmartDownloadsTest {
    private fun kept(id: String, bytes: Long, at: Long = 0) = SmartDownloads.Kept(id = id, file = "$id.m4a", bytes = bytes, at = at)
    private val rank = mapOf("a" to 0, "b" to 1, "c" to 2)

    @Test
    fun nothing_goes_while_it_fits() {
        assertEquals(emptyList(), SmartDownloads.leastLikely(listOf(kept("a", 40), kept("b", 40)), 100, rank, keep = 2, need = 20))
    }

    @Test
    fun what_nobody_wants_any_more_goes_first_and_the_oldest_of_it() {
        val all = listOf(kept("b", 40), kept("old", 30, at = 1), kept("older", 30, at = 0))
        val gone = SmartDownloads.leastLikely(all, 100, rank, keep = 2, need = 20)
        assertEquals(listOf("older"), gone?.map { it.id })
    }

    @Test
    fun a_song_never_pushes_out_a_likelier_one() {
        val all = listOf(kept("a", 50), kept("b", 50))
        assertNull(SmartDownloads.leastLikely(all, 100, rank, keep = 2, need = 10))
        // The first of the list does take the place of the second.
        assertEquals(listOf("b"), SmartDownloads.leastLikely(all, 100, rank, keep = 0, need = 10)?.map { it.id })
    }

    @Test
    fun a_smaller_cap_lets_go_of_wanted_ones_too_the_last_first() {
        val all = listOf(kept("a", 50), kept("b", 50), kept("c", 50))
        assertEquals(listOf("c", "b"), SmartDownloads.leastLikely(all, 60, rank, keep = Int.MAX_VALUE, need = 0)?.map { it.id })
    }

    @Test
    fun a_play_becomes_the_track_it_was() {
        val t = PlayEvent(trackId = "ytm:dQw4w9WgXcQ", trackName = "S", artistIds = listOf("UC1"), artistNames = listOf("A", "B"), durationMs = 1000).toFullTrack()
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", t.externalUri)
        assertEquals(listOf("UC1" to "A", "" to "B"), t.artists.map { it.id to it.name })
        assertEquals("", PlayEvent(trackId = "local:file:///x.mp3").toFullTrack().externalUri)
    }
}