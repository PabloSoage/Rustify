package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SingingTest {
    /** Silence for a second, sung from 1 to 2, a breath, and sung from 3 to 5. */
    private val singing = Singing(100, List(60) { if (it in 10 until 20 || it in 30 until 50) 200 else 2 })

    @Test
    fun wordsAreTimedByWhenTheVoiceSounds() {
        val timed = LyricsResult(listOf(LyricLine(0, "one two three"), LyricLine(5_500, "end"))).timedBy(singing)
        val words = timed.synced[0].words
        assertEquals(listOf(0 to 3, 4 to 7, 8 to 13), words.map { it.from to it.to })
        assertEquals(1_000, words[0].startMs)
        assertTrue(words[1].startMs in 1_500..3_200)
        assertEquals(5_000, words.last().endMs)
        assertTrue(words.zipWithNext().all { (a, b) -> a.startMs < b.startMs && a.endMs <= b.startMs + 100 })
    }

    @Test
    fun aLineNobodySingsKeepsItsOwnTime() {
        val quiet = LyricsResult(listOf(LyricLine(5_200, "la la"), LyricLine(5_900, "x"))).timedBy(singing)
        assertEquals(emptyList(), quiet.synced[0].words)
        val given = LyricLine(0, "la", listOf(LyricWord(0, 10, 0, 2)))
        assertEquals(given, LyricsResult(listOf(given)).timedBy(singing).synced[0])
        assertEquals(LyricsResult(plain = "la"), LyricsResult(plain = "la").timedBy(singing))
    }

    @Test
    fun scriptsWithoutSpacesGoLetterByLetter() {
        val words = LyricsResult(listOf(LyricLine(0, "君の name"))).timedBy(singing).synced[0].words
        assertEquals(listOf(0 to 1, 1 to 2, 3 to 7), words.map { it.from to it.to })
    }
}
