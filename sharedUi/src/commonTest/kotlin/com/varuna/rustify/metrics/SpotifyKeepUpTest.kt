package com.varuna.rustify.metrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpotifyKeepUpTest {
    private val day = 24L * 3_600_000
    private val now = 1_000L * day

    private fun play(id: String, daysAgo: Int, completed: Boolean = true, source: String = "spotify", artist: String = "ar1", origin: String? = null) =
        PlayEvent(trackId = id, artistIds = listOf(artist), startedAt = now - daysAgo * day, counted = true, completed = completed, source = source, origin = origin)

    @Test
    fun thePlaylistIsTheMostPlayedOfFourWeeks() {
        val events = List(3) { play("a", 1) } + List(5) { play("b", 2) } + play("c", 3) + List(9) { play("old", 40) }
        assertEquals(listOf("b", "a", "c"), SpotifyKeepUp.plan(events, now).playlist)
    }

    @Test
    fun likesNeedFiveFullPlaysInThirtyDays() {
        val events = List(5) { play("full", 1) } + List(4) { play("four", 1) } + List(5) { play("skipped", 1, completed = false) }
        assertEquals(listOf("full"), SpotifyKeepUp.plan(events, now).like)
    }

    @Test
    fun followNeedsFifteenPlaysOfTheArtist() {
        val events = List(15) { play("t$it", 1, artist = "big") } + List(14) { play("u$it", 1, artist = "small") }
        assertEquals(listOf("big"), SpotifyKeepUp.plan(events, now).follow)
    }

    @Test
    fun whatSpotifyAlreadyCountedAndWhatIsNotSpotifyIsLeftOut() {
        val events = List(6) { play("web", 1, source = SpotifyKeepUp.HEARD_ON_SPOTIFY) } +
            List(6) { play("imported", 1, origin = "spotify-extended") } +
            List(6) { play("ytm:abc", 1, source = "ytm") }
        val plan = SpotifyKeepUp.plan(events, now)
        assertTrue(plan.playlist.isEmpty() && plan.like.isEmpty(), plan.toString())
    }
}
