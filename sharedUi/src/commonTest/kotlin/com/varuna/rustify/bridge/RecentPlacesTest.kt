package com.varuna.rustify.bridge

import com.varuna.rustify.player.PlaybackContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RecentPlacesTest {
    private val song = TrackStubs.of("4uLU6hMCjMI75M1A2tKUQC", "Long Way Down", "Juno Vale")

    private fun of(context: PlaybackContext?, track: FullTrack = song) = RecentPlaces.of(track, context)?.let { it.kind to it.id }

    @Test
    fun a_song_from_a_list_is_the_list() {
        assertEquals("playlist" to "abc", of(PlaybackContext("playlist:abc", "Morning")))
        assertEquals("album" to "abc", of(PlaybackContext("album:abc", "Harbor")))
        assertEquals("radio" to "abc", of(PlaybackContext("radio:abc", "Radio")))
        assertEquals("liked" to "", of(PlaybackContext(PlaybackContext.LIKED_SONGS_ID, "Liked")))
    }

    @Test
    fun a_song_from_nowhere_is_itself() {
        assertEquals("track" to song.id!!, of(null))
        assertEquals("track" to song.id!!, of(PlaybackContext("something:new", "?")))
        assertNull(of(null, song.copy(id = null)))
    }
}
