package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.platform.MemoryStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ClearVoiceTest {
    private fun track(id: String, by: String) = FullTrack(id = id, name = "One", artists = listOf(SimpleArtist(name = by)))

    @Test
    fun it_is_chosen_for_a_whole_programme_and_never_for_music() {
        assertEquals("The Talk", ClearVoice.showOf(track("episode:https://a.example/1.mp3", " The Talk ")))
        assertNull(ClearVoice.showOf(track("ytm:abc", "The Talk")))
        val prefs = MemoryStore()
        ClearVoice.open(prefs)
        ClearVoice.toggle(prefs, "The Talk")
        ClearVoice.open(prefs)
        assertEquals(setOf("The Talk"), ClearVoice.shows.value)
        ClearVoice.toggle(prefs, "The Talk")
        ClearVoice.open(prefs)
        assertEquals(emptySet(), ClearVoice.shows.value)
    }
}
