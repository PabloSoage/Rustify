package com.varuna.rustify.bridge

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SuitcaseTest {
    private fun song(n: Int) = FullTrack(id = "spotify:track:" + n.toString().padStart(22, '0'), name = "Song $n", durationMs = 240_000, artists = listOf(SimpleArtist("", "A$n", "", null)))

    @Test
    fun aThirdMoreThanAskedAndNoMore() = runBlocking<Unit> {
        val songs = Suitcase.choose(60, (1..100).map(::song)) { error("not needed") }
        assertEquals(20, songs.size)
    }

    @Test
    fun whatIsShortIsFilledWithMoreLikeIt() = runBlocking<Unit> {
        var next = 10
        val songs = Suitcase.choose(60, (1..6).map(::song)) { List(8) { song(next++) } }
        assertEquals(20, songs.size)
        assertEquals(20, songs.distinctBy { it.id }.size)
        assertTrue(songs.containsAll((1..6).map(::song)))
    }

    @Test
    fun nothingComesOfNothing() = runBlocking<Unit> { assertEquals(emptyList(), Suitcase.choose(60, emptyList()) { error("not needed") }) }

    @Test
    fun theSpaceGoesByWhatIsPacked() {
        val trip = Suitcase.Trip(packed = List(5) { Suitcase.Packed(song(it), "$it", 8_000_000) })
        assertEquals(120_000_000, Suitcase.estimate(60, 0, trip))
        assertTrue(Suitcase.estimate(60, 3) > Suitcase.estimate(60, 0))
    }
}
