package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleAlbum
import com.varuna.rustify.bridge.SimpleArtist
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FairShuffleTest {
    private fun song(id: String, artist: String, name: String = id, album: String = "a") =
        FullTrack(id = id, name = name, artists = listOf(SimpleArtist(name = artist)), album = SimpleAlbum(id = album, name = album))

    @Test
    fun nobody_plays_twice_in_a_row_while_there_is_another() {
        val songs = List(10) { "x$it" } + List(6) { "y$it" } + List(6) { "z$it" }
        repeat(50) { seed ->
            val out = FairShuffle.arrange(songs, { it.take(1) }, random = Random(seed))
            assertEquals(songs.toSet(), out.toSet())
            assertEquals(songs.size, out.size)
            assertTrue(out.zipWithNext().count { (a, b) -> a[0] == b[0] } <= 1, "$out")
        }
    }

    @Test
    fun what_was_heard_waits_for_the_rest() {
        val out = FairShuffle.arrange((1..20).toList(), { "$it" }, { it <= 5 }, Random(1))
        assertEquals((1..5).toSet(), out.takeLast(5).toSet())
    }

    @Test
    fun the_movements_of_a_work_go_together_and_in_order() {
        val fifth = listOf("I. Allegro con brio", "II. Andante con moto", "III. Scherzo", "IV. Allegro").mapIndexed { i, m -> song("s$i", "LvB", "Symphony No. 5 in C Minor, Op. 67: $m") }
        val others = List(8) { song("o$it", "o$it", "Song $it: the rest") }
        assertNull(Works.of(others[0]))
        val groups = Works.group((fifth.reversed() + others).shuffled(Random(3)), null).rest
        assertEquals(9, groups.size)
        assertEquals(fifth, groups.single { it.size > 1 })
        // With the second playing, the third and the fourth come next.
        val playing = Works.group(fifth - fifth[1] + others, fifth[1])
        assertEquals(listOf(fifth[2], fifth[3]), playing.next)
        assertEquals(9, playing.rest.size)
    }
}
