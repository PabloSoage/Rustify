package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleArtist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlocklistMoreTest {
    private val song = FullTrack(id = "a", name = "A", artists = listOf(SimpleArtist(id = "x", name = "X")))

    @Test
    fun a_song_that_rests_comes_back_by_itself() {
        val lists = Blocklist.Lists(resting = listOf(Blocklist.Entry("a", "A", until = 1_000)))
        assertTrue(lists.rests("a", now = 999))
        assertFalse(lists.rests("a", now = 1_000))
        assertFalse(lists.rests("b", now = 0))
    }

    @Test
    fun explicit_and_listed_artists_are_out_only_when_asked() {
        assertFalse(Blocklist.Lists().blocks(song.copy(explicit = true)))
        assertTrue(Blocklist.Lists(noExplicit = true).blocks(song.copy(explicit = true)))
        assertFalse(Blocklist.Lists(noExplicit = true).blocks(song))
        assertTrue(Blocklist.Lists(ai = setOf("x")).blocks(song))
        assertFalse(Blocklist.Lists(ai = setOf("y")).blocks(song))
    }

    @Test
    fun when_it_comes_back_is_kept() {
        val kept = listOf(Blocklist.Entry("a", "A", "X", 1_800_000_000_000), Blocklist.Entry("b", "B"))
        assertEquals(kept, Blocklist.decode(Blocklist.encode(kept)))
    }

    @Test
    fun a_name_with_commas_does_not_hide_its_id() {
        val csv = "artist,id\r\nAtomship,4PbKVheWA7ToOxOrqqzjol\r\n\"One, Two\",32PcXsAFr3ArYaHSYr8qGh\r\nbroken,short\r\n"
        assertEquals(setOf("4PbKVheWA7ToOxOrqqzjol", "32PcXsAFr3ArYaHSYr8qGh"), AiArtists.parse(csv))
    }
}
