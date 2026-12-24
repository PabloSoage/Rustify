package com.varuna.rustify.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyPageTest {
    @Test
    fun `Spotify's own pages are`() {
        assertTrue(isSpotify("https://open.spotify.com/"))
        assertTrue(isSpotify("https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F"))
        assertTrue(isSpotify("https://SPOTIFY.com"))
    }

    @Test
    fun `a page that only names Spotify is not`() {
        assertFalse(isSpotify("https://evil.example/open.spotify.com/"))
        assertFalse(isSpotify("https://open.spotify.com.evil.example/"))
        assertFalse(isSpotify("https://notspotify.com/"))
        assertFalse(isSpotify("https://open.spotify.com@evil.example/"))
        assertFalse(isSpotify("https://evil.example/?u=https://open.spotify.com/"))
        assertFalse(isSpotify("http://open.spotify.com/"))
        assertFalse(isSpotify("javascript:alert(1)"))
        assertFalse(isSpotify(""))
    }
}
