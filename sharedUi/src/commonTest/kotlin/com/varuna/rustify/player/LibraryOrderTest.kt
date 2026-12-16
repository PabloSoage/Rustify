package com.varuna.rustify.player

import com.varuna.rustify.platform.MemoryStore
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryOrderTest {
    private val spotifyOrder = listOf("c", "a", "b", "d")

    @Test
    fun recentPutsWhatPlayedFirstAndKeepsSpotifysOrderForTheRest() {
        val played = mapOf("b" to 200L, "d" to 100L)
        assertEquals(listOf("b", "d", "c", "a"), LibraryOrder.sort(spotifyOrder, LibraryOrder.RECENT, { it }) { played[it] })
    }

    @Test
    fun addedIsSpotifysOrder() {
        assertEquals(spotifyOrder, LibraryOrder.sort(spotifyOrder, LibraryOrder.ADDED, { it }) { null })
    }

    @Test
    fun alphabeticalIgnoresCaseAndAccents() {
        val names = listOf("Zoo", "Ádele", "beta", "Alpha")
        assertEquals(listOf("Ádele", "Alpha", "beta", "Zoo"), LibraryOrder.sort(names, LibraryOrder.ALPHABETICAL, { it }) { null })
    }

    @Test
    fun theLastTouchIsKeptAndTheChoiceRemembered() {
        val prefs = MemoryStore()
        RecentContexts.touch(prefs, "playlist:x", now = 1)
        RecentContexts.touch(prefs, "album:y", now = 2)
        RecentContexts.touch(prefs, "playlist:x", now = 3)
        assertEquals(mapOf("playlist:x" to 3L, "album:y" to 2L), RecentContexts.read(prefs))
        assertEquals(LibraryOrder.RECENT, LibraryOrder.read(prefs))
        LibraryOrder.write(prefs, LibraryOrder.ALPHABETICAL)
        assertEquals(LibraryOrder.ALPHABETICAL, LibraryOrder.read(prefs))
    }
}
