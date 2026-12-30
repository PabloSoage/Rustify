package com.varuna.rustify.dj

import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongPart
import com.varuna.rustify.bridge.SongPartKind
import com.varuna.rustify.platform.MemoryStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiscoverTest {
    @Test
    fun `the clip is the chorus and is always whole`() {
        val heard = SongInsight(parts = listOf(SongPart(0, SongPartKind.INTRO), SongPart(62_000, SongPartKind.CHORUS)))
        assertEquals(62_000, Discover.startOf(200_000, heard))
        assertEquals(70_000, Discover.startOf(200_000, null))
        assertEquals(48_000, Discover.startOf(80_000, heard))
        assertEquals(0, Discover.startOf(20_000, null))
    }

    @Test
    fun `it starts from songs that can have a radio`() {
        val seeds = Discover.seeds(listOf("local:content://x" to "mine", "ytm:abcdefghijk" to "one", "ytm:abcdefghijk" to "one"))
        assertEquals(listOf("ytm:abcdefghijk"), seeds.map { it.song })
    }

    @Test
    fun `what was shown is remembered once and not for ever`() {
        val prefs = MemoryStore()
        repeat(700) { Discover.saw(prefs, "s$it") }
        Discover.saw(prefs, "s650")
        val kept = prefs.getString("discover_seen").orEmpty().split(' ')
        assertEquals(600, kept.size)
        assertEquals("s650", kept.last())
        assertTrue("s0" !in kept)
    }
}
