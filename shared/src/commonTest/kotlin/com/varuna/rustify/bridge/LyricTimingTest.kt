package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricTimingTest {
    private val three = LyricTiming.of("one\n\n two \nthree\n")

    @Test
    fun eachTapTimesALine() {
        val t = three.tap(1_000).tap(2_000)
        assertEquals(listOf(1_000L, 2_000L, null), t.lines.map { it.timeMs })
        assertFalse(t.isDone)
        assertTrue(t.result().synced.isEmpty(), "half timed is text")
        val done = t.tap(3_000)
        assertTrue(done.isDone)
        assertEquals(done, done.tap(9_000), "there is nothing after the last")
        assertEquals(listOf("one", "two", "three"), done.result().synced.map { it.text })
    }

    @Test
    fun goingBackTakesTheLastOne() {
        val t = three.tap(1_000).tap(2_000).back()
        assertEquals(1, t.at)
        assertNull(t.lines[1].timeMs)
        assertEquals(0, three.back().at)
    }

    @Test
    fun theOrderIsNeverBroken() {
        val done = three.tap(1_000).tap(2_000).tap(3_000)
        assertEquals(listOf(2_500L, null, 3_000L), done.goTo(0).tap(2_500).lines.map { it.timeMs })
        assertEquals(1_000L, done.nudge(1, -5_000).lines[1].timeMs)
        assertEquals(2_100L, done.nudge(1, 100).lines[1].timeMs)
    }

    @Test
    fun aFileReadsBackAsItWas() {
        val lyrics = LyricsResult(listOf(LyricLine(1_230, "one"), LyricLine(3_661_990, "two")))
        assertEquals(lyrics.synced, parseLrcText(lyrics.toLrc("Song", "Someone")))
    }
}
