package com.varuna.rustify.player

import com.varuna.rustify.player.PageSong.Turn
import kotlin.test.Test
import kotlin.test.assertEquals

class PageSongTest {
    private fun page(id: String?, ms: Long, playing: Boolean = true, long: Long = 200_000) =
        PageState("state", playing, ms, long, "x", id, signedIn = true, canPlay = true)

    @Test
    fun aSongStartsGoesOnAndEnds() {
        val song = PageSong("a", 200_000)
        assertEquals(Turn.WAIT, song.on(page(null, 0, playing = false, long = 0), 1_000))
        assertEquals(Turn.STARTED, song.on(page("a", 100), 2_000))
        assertEquals(Turn.GOES_ON, song.on(page("a", 90_000, playing = false), 90_000))
        assertEquals(Turn.GOES_ON, song.on(page("a", 199_000), 200_000))
        assertEquals(Turn.ENDED, song.on(page("b", 0), 201_000))
    }

    @Test
    fun aPageWithoutNamesIsToldByTheLength() {
        val song = PageSong("a", 200_000)
        assertEquals(Turn.WAIT, song.on(page(null, 5_000, long = 30_000), 10_000))
        assertEquals(Turn.STARTED, song.on(page(null, 100), 40_000))
        song.on(page(null, 199_000), 240_000)
        assertEquals(Turn.ENDED, song.on(page(null, 0, playing = false), 241_000))
    }

    @Test
    fun aPageThatPlaysAnotherOrNothingIsGivenUp() {
        assertEquals(Turn.REFUSED, PageSong("a", 200_000).on(page("b", 1_000), 7_000))
        assertEquals(Turn.REFUSED, PageSong("a", 200_000).on(page(null, 0, playing = false, long = 0), 21_000))
    }

    @Test
    fun movingBackFromTheEndIsNotTheEnd() {
        val song = PageSong("a", 200_000)
        song.on(page("a", 199_000), 1_000)
        song.movedTo(10_000)
        assertEquals(Turn.GOES_ON, song.on(page("a", 10_000), 2_000))
    }
}
