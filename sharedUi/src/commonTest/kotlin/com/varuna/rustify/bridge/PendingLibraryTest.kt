package com.varuna.rustify.bridge

import com.varuna.rustify.bridge.PendingLibrary.Batch
import com.varuna.rustify.bridge.PendingLibrary.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PendingLibraryTest {
    private var kept: String? = null
    private fun open() = PendingLibrary(kept) { kept = it }

    @Test
    fun `changes survive a restart and go in order`() {
        open().apply {
            note(Kind.TRACK, "one", true)
            note(Kind.TRACK, "two", true)
            note(Kind.TRACK, "three", false)
            note(Kind.ALBUM, "four", true)
        }
        val again = open()
        assertEquals(Batch(Kind.TRACK, true, listOf("one", "two")), again.next())
        again.settled(again.next()!!)
        assertEquals(Batch(Kind.TRACK, false, listOf("three")), again.next())
        again.settled(again.next()!!)
        assertFalse(again.has(Kind.TRACK))
        assertTrue(again.has(Kind.ALBUM))
        again.settled(again.next()!!)
        assertNull(again.next())
        assertNull(kept)
    }

    @Test
    fun `a change of mind while it is being sent is not lost`() {
        val p = open()
        p.note(Kind.TRACK, "one", true)
        val sent = p.next()!!
        p.note(Kind.TRACK, "one", false)
        p.settled(sent)
        assertEquals(Batch(Kind.TRACK, false, listOf("one")), p.next())
    }

    @Test
    fun `no more than Spotify takes at once and playlists one by one`() {
        val p = open()
        repeat(60) { p.note(Kind.TRACK, "t$it", true) }
        assertEquals(50, p.next()!!.ids.size)
        assertEquals(1, p.next(1)!!.ids.size)
        p.clear()
        p.note(Kind.PLAYLIST, "a", true)
        p.note(Kind.PLAYLIST, "b", true)
        assertEquals(listOf("a"), p.next()!!.ids)
    }

    @Test
    fun `what cannot be read is left out`() {
        kept = "t+one x+two t?three t+ "
        assertEquals(Batch(Kind.TRACK, true, listOf("one")), open().next())
    }
}
