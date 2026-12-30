package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibraryShapeTest {
    @Test
    fun whatIsOutOfSightStaysWhereItWas() {
        val shape = LibraryShape(own = listOf("a", "x", "b", "c"))
        assertEquals(listOf("c", "x", "a", "b"), shape.moved(listOf("a", "b", "c"), 2, 0).own)
        assertEquals(listOf("a", "x", "b", "d", "c"), shape.moved(listOf("a", "b", "c", "d"), 3, 2).own)
        assertEquals(shape, shape.moved(listOf("a"), 0, 3))
    }

    @Test
    fun whatWasNeverMovedGoesAfter() {
        assertEquals(listOf("b", "a", "n", "m"), LibraryShape(own = listOf("b", "a")).ordered(listOf("n", "a", "m", "b")) { it })
    }

    @Test
    fun filtersOfOneKindAddUpAndOfDifferentOnesNarrow() {
        val list = setOf(LibraryFilter.MINE, LibraryFilter.UNDERWAY)
        fun passes(vararg on: LibraryFilter) = LibraryFilter.passes(on.toSet()) { it in list }
        assertTrue(passes())
        assertTrue(passes(LibraryFilter.MINE, LibraryFilter.SPOTIFYS))
        assertTrue(passes(LibraryFilter.MINE, LibraryFilter.UNDERWAY, LibraryFilter.FINISHED))
        assertFalse(passes(LibraryFilter.MINE, LibraryFilter.MIXED))
    }
}
