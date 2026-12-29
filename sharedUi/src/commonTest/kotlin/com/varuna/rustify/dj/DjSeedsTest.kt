package com.varuna.rustify.dj

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DjSeedsTest {
    @Test
    fun `a kind of music is told from a name`() {
        listOf("classic rock", "80s Pop", "Spanish indie", "lo-fi", "drum and bass", "R&B hits, soul").forEach { assertTrue(DjGenres.isOne(it), it) }
        listOf("Pop Smoke", "Queen", "Soul Asylum", "Modern English", "The Jazz Messengers", "hits", "").forEach { assertFalse(DjGenres.isOne(it), it) }
    }

    @Test
    fun `every seed is heard from`() {
        val session = DjEngine.inTurns(listOf(List(40) { "a$it" }, listOf("b0"), emptyList(), List(5) { "c$it" }))
        assertEquals(listOf("a0", "a1", "a2", "b0", "c0", "c1", "c2", "a3"), session.take(8))
        assertEquals(46, session.toSet().size)
        assertTrue(DjEngine.inTurns(emptyList<List<Int>>()).isEmpty())
    }
}
