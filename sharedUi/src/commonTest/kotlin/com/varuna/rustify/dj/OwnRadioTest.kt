package com.varuna.rustify.dj

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.platform.MemoryStore
import com.varuna.rustify.player.Blocklist
import com.varuna.rustify.player.WhySong
import kotlin.test.Test
import kotlin.test.assertEquals

class OwnRadioTest {
    private fun song(id: String, by: String, name: String = id) = FullTrack(id = id, name = name, artists = listOf(SimpleArtist(name = by)))

    @Test
    fun as_much_of_the_new_as_was_asked() {
        val songs = (0 until 40).map { song("$it", if (it % 2 == 0) "Known" else "Nobody") }
        fun fresh(newness: Int, of: List<FullTrack> = songs) = OwnRadio.share(of, newness, 20) { it.artists[0].name == "Known" }.let { it.size to it.count { t -> t.artists[0].name == "Nobody" } }
        assertEquals(20 to 0, fresh(0))
        assertEquals(20 to 8, fresh(40))
        assertEquals(20 to 20, fresh(100))
        // Nothing known: the new fills it all, whatever was asked.
        assertEquals(20 to 20, fresh(0, songs.filter { it.artists[0].name == "Nobody" }))
        assertEquals(20 to 0, fresh(100, songs.filter { it.artists[0].name == "Known" }))
    }

    @Test
    fun a_song_under_two_ids_is_one() {
        assertEquals(listOf("a", "c"), OwnRadio.oncePerSong(listOf(song("a", "X", "One"), song("ytm:b", "x", "One (Remastered)"), song("c", "Y", "One"))).map { it.id })
    }

    @Test
    fun radios_are_kept_by_what_they_are_made_of() {
        val prefs = MemoryStore()
        val jazz = OwnRadio(listOf(OwnRadio.Seed("jazz")))
        OwnRadio.keep(prefs, jazz)
        OwnRadio.keep(prefs, OwnRadio(listOf(OwnRadio.Seed("rock"))))
        OwnRadio.keep(prefs, jazz.copy(newness = 90))
        assertEquals(listOf("jazz" to 90, "rock" to 40), OwnRadio.kept(prefs).map { it.name to it.newness })
        OwnRadio.forget(prefs, jazz.copy(newness = 90))
        assertEquals(listOf("rock"), OwnRadio.kept(prefs).map { it.name })
    }

    @Test
    fun less_of_an_artist_is_for_what_is_chosen_and_only_for_a_while() {
        val day = 86_400_000L
        val fewer = Blocklist.Lists(fewer = listOf(Blocklist.Entry("somebody", "Somebody", until = 10 * day)))
        val songs = listOf(song("a", "Somebody"), song("b", "Else"))
        assertEquals(listOf("b"), fewer.choose(songs, now = 9 * day).map { it.id })
        assertEquals(listOf("a", "b"), fewer.choose(songs, now = 11 * day).map { it.id })
        assertEquals(false, fewer.blocks(songs[0]))
    }

    @Test
    fun the_oldest_reasons_go_first() {
        fun why(n: Int) = "$n" to WhySong.Reason(WhySong.Kind.AFTER, "$n")
        val had = WhySong.join(emptyMap(), (1..3).map(::why), most = 3)
        assertEquals(listOf("3", "1", "4"), WhySong.join(had, listOf(why(1), why(4)), most = 3).keys.toList())
    }
}
