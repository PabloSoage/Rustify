package com.varuna.rustify.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SkipOnceTest {
    private val parts = listOf(listOf(0L, 8_000L), listOf(100_000L, 110_000L), listOf(190_000L, 200_000L))

    @Test
    fun eachPartIsSkippedOnceSoGoingBackPlaysIt() {
        val skip = SkipOnce(parts)
        assertEquals(8_000, skip.at(200, 200_000))
        assertNull(skip.at(8_100, 200_000))
        assertNull(skip.at(2_000, 200_000), "gone back to on purpose")
        assertEquals(110_000, skip.at(100_300, 200_000))
        assertNull(skip.at(99_000, 200_000))
        assertNull(skip.at(100_300, 200_000))
    }

    @Test
    fun aPartUpToTheEndEndsTheSong() = assertEquals(199_750, SkipOnce(parts).at(190_200, 200_000))

    @Test
    fun aSongOnRepeatSkipsEveryTime() {
        val skip = SkipOnce(parts)
        assertEquals(8_000, skip.at(100, 200_000))
        assertEquals(199_750, skip.at(190_100, 200_000))
        skip.at(199_800, 200_000)
        assertEquals(8_000, skip.at(300, 200_000))
    }

    @Test
    fun theLastHalfSecondOfAPartIsNotWorthAJump() = assertNull(SkipOnce(parts).at(7_600, 200_000))
}
