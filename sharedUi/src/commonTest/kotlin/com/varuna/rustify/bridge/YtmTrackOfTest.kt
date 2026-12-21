package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YtmTrackOfTest {
    private val ytm = YtmTrack(
        videoId = "dQw4w9WgXcQ",
        title = "A song",
        artists = listOf(YtmArtistRef("UC123", "An artist")),
        durationSec = 213,
        thumbnailUrl = "https://example.com/cover.jpg",
        isExplicit = true
    )

    @Test
    fun aYtmTrackComesBackAsItWas() {
        val back = ytmTrackOf(ytm.toFullTrack())!!
        assertEquals(ytm.videoId, back.videoId)
        assertEquals(ytm.title, back.title)
        assertEquals(ytm.artists, back.artists)
        assertEquals(ytm.durationSec, back.durationSec)
        assertEquals(true, back.isExplicit)
    }

    @Test
    fun otherKindsAreNotYtm() {
        assertNull(ytmTrackOf(FullTrack(id = "spotify:track:4uLU6hMCjMI75M1A2tKUQC", name = "x")))
        assertNull(ytmTrackOf(FullTrack(id = "local:content://media/1", name = "x")))
        assertNull(ytmTrackOf(FullTrack(id = null, name = "x")))
    }
}
