package com.varuna.rustify.bridge

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcParserTest {
    @Test
    fun `plain lines keep working`() {
        assertEquals(
            listOf(LyricLine(12_340, "hello"), LyricLine(65_000, "world")),
            parseLrcText("[ar:Someone]\n[00:12.34] hello\n[01:05.000]world\nnot a line")
        )
    }

    @Test
    fun `a repeated chorus with several stamps becomes several lines`() {
        assertEquals(
            listOf(LyricLine(12_000, "chorus"), LyricLine(20_000, "verse"), LyricLine(90_000, "chorus")),
            parseLrcText("[00:12.00][01:30.00]chorus\n[00:20]verse")
        )
    }

    @Test
    fun `per-word stamps time the words and are not shown`() {
        val line = parseLrcText("[0:11.22] <00:11.22> hello <00:12.85> i am <00:13.23> lyric").single()
        assertEquals("hello i am lyric", line.text)
        assertEquals(listOf("hello", "i am", "lyric"), line.words.map { line.text.substring(it.from, it.to) })
        assertEquals(listOf(11_220L, 12_850L, 13_230L), line.words.map { it.startMs })
        assertEquals(listOf(12_850L, 13_230L, 13_830L), line.words.map { it.endMs })
    }

    @Test
    fun `syllables join without a space, and a closing stamp ends the last one`() {
        val line = parseLrcText("[00:01.00]Hel[00:01.50]lo [00:02.00]you[00:02.40]").single()
        assertEquals("Hello you", line.text)
        assertEquals(listOf("Hel", "lo", "you"), line.words.map { line.text.substring(it.from, it.to) })
        assertEquals(2_400L, line.words.last().endMs)
    }

    @Test
    fun `a repeated line repeats its words, and the last word stops at the next line`() {
        val lines = parseLrcText("[00:10.00][00:20.00]<00:10.00>one <00:10.50>two\n[00:10.80]three")
        assertEquals(listOf(10_000L, 10_800L, 20_000L), lines.map { it.timeMs })
        assertEquals(listOf(10_500L to 10_800L, 20_500L to 21_100L), listOf(lines[0], lines[2]).map { it.words.last().startMs to it.words.last().endMs })
    }

    @Test
    fun `what has been sung grows through the words`() {
        val line = LyricLine(1_000, "one two", listOf(LyricWord(1_000, 2_000, 0, 3), LyricWord(3_000, 4_000, 4, 7)))
        assertEquals(listOf(0f, 1.5f, 3f, 5.5f, 7f), listOf(0L, 1_500L, 2_500L, 3_500L, 9_000L).map { line.sungUntil(it) })
        assertEquals(listOf(0f, 3f), listOf(0L, 1_000L).map { LyricLine(1_000, "one").sungUntil(it) })
    }
}
