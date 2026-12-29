package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleArtist
import kotlin.test.Test
import kotlin.test.assertEquals

class SongVersionsTest {
    private fun song(name: String, by: String = "Oasis") = FullTrack(id = "$name $by", name = name, artists = listOf(SimpleArtist(name = by)))
    private val wonderwall = song("Wonderwall - Remastered")
    private fun kind(name: String, by: String = "Oasis") = SongVersions.kindOf(wonderwall, song(name, by))

    @Test
    fun eachRecordingIsWhatItsNameSays() {
        assertEquals("Wonderwall", SongVersions.plain("Wonderwall (Live at Knebworth)"))
        assertEquals("(Untitled)", SongVersions.plain("(Untitled)"), "nothing would be left")
        assertEquals(null, kind("Wonderwall"))
        assertEquals(null, kind("Wonderwall (2014 Remaster) [Radio Edit]"))
        assertEquals(SongVersions.Kind.LIVE, kind("Wonderwall - Live at Knebworth"))
        assertEquals(SongVersions.Kind.UNPLUGGED, kind("Wonderwall (Acoustic)"))
        assertEquals(SongVersions.Kind.REMIX, kind("Wonderwall - Nightcore"))
        assertEquals(SongVersions.Kind.INSTRUMENTAL, kind("Wonderwall (Karaoke Version)", "Sing King"))
        assertEquals(SongVersions.Kind.OTHERS, kind("Wonderwall", "Ryan Adams"))
        assertEquals(null, kind("Live and Let Die", "Oasis"), "a word of the name itself says nothing")
    }
}
