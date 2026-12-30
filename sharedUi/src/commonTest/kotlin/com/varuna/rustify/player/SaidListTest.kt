package com.varuna.rustify.player

import com.varuna.rustify.bridge.KeptBySelf
import com.varuna.rustify.bridge.ListEdited
import com.varuna.rustify.bridge.ListEdits
import com.varuna.rustify.bridge.SmartPlaylist
import com.varuna.rustify.bridge.SmartPlaylists
import com.varuna.rustify.bridge.SimpleAlbum
import com.varuna.rustify.bridge.TrackStubs
import kotlin.test.Test
import kotlin.test.assertEquals

class SaidListTest {
    private fun song(id: String, name: String = id) = TrackStubs.of(id, name, "Somebody")
    private fun event(id: String) = song(id).toSong()!!

    @Test
    fun aSongThatStaysIsTheOneItWas() {
        val before = listOf(song("a", "first"), song("x").copy(id = null), song("b"), song("a", "second"))
        val after = SaidList.songsOf(before, ListEdited(songs = listOf(event("a"), event("a"), event("c"))))
        // What has no id cannot be asked about, and is not lost for it.
        assertEquals(listOf("first", "x", "second", "c"), after.map { it.name })
    }

    @Test
    fun whatIsNewGoesOnTopOrInItsPlace() {
        val had = SmartPlaylist("p", said = listOf("jazz"), songs = listOf(event("a"), event("b")))
        val made = listOf(event("b"), event("c"))
        assertEquals(listOf("b", "c"), SmartPlaylists.joined(had, made).map { it.trackId })
        assertEquals(listOf("c", "a", "b"), SmartPlaylists.joined(had.copy(keep = KeptBySelf(onTop = true)), made).map { it.trackId })
        assertEquals(had.songs, SmartPlaylists.joined(had, emptyList()))
    }

    @Test
    fun theDecadesAreThoseOfTheRecords() {
        fun of(id: String, date: String?) = song(id).copy(album = SimpleAlbum("", "", "", date, null, emptyList(), emptyList(), null))
        val found = ListEdits.decades(listOf(of("a", "1994-03-01"), of("b", "2004"), of("c", "1999"), of("d", null)))
        assertEquals(listOf("2000–09" to listOf("b"), "1990–99" to listOf("a", "c")), found.map { it.kind to it.ids })
        assertEquals(emptyList(), ListEdits.decades(listOf(of("a", "1994"), of("b", "1991"))))
    }
}
