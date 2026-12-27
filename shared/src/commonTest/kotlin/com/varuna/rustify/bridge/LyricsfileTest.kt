package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LyricsfileTest {
    private fun LyricLine.pieces() = words.map { text.substring(it.from, it.to) }

    private val file = """
version: "1.0"
metadata:
  title: "A: song"
  duration_ms: 200040
lines:
- text: "I been tryna "
  start_ms: 27395
  end_ms: 28960
  words:
  - text: "I "
    start_ms: 27395
    end_ms: 27549
  - text: 'been '
    start_ms: 27549
    end_ms: 27740
  - text: try
    start_ms: 27740
    end_ms: 27900
  - text: "na "
    start_ms: 27900
    end_ms: 28077
- text: 'It''s "whole"'
  start_ms: 30189
  end_ms: 32529
plain: |
  - text: not a line
"""

    @Test
    fun `the words of each line are read with their times`() {
        val lines = parseLyricsfile(file)
        assertEquals(listOf("I been tryna", "It's \"whole\""), lines.map { it.text })
        assertEquals(listOf("I", "been", "try", "na"), lines[0].pieces())
        assertEquals(LyricWord(27_900, 28_077, 10, 12), lines[0].words.last())
        assertTrue(lines[1].words.isEmpty())
    }

    @Test
    fun `without timed words or in another shape there is nothing`() {
        assertTrue(parseLyricsfile("lines:\n- text: one\n  start_ms: 10").isEmpty())
        assertTrue(parseLyricsfile("not yaml at all").isEmpty())
        assertTrue(parseLyricsfile("").isEmpty())
    }

    @Test
    fun `escapes are read and words that do not make the line are not used`() {
        val odd = "lines:\n  - text: \"caf\\u00e9 \\\"x\\\"\"\n    start_ms: 5\n    words:\n      - text: \"other\"\n        start_ms: 5\n" +
            "  - text: ok\n    start_ms: 9\n    words:\n      - text: ok\n        start_ms: 9\n        end_ms: 12\n"
        val lines = parseLyricsfile(odd)
        assertEquals(listOf("café \"x\"", "ok"), lines.map { it.text })
        assertEquals(listOf(0, 1), lines.map { it.words.size })
    }

    @Test
    fun `timed words are taken only from the same recording`() {
        val ours = listOf(LyricLine(10_000, "One two"), LyricLine(14_000, "Three"))
        fun timed(at: Long) = listOf(LyricLine(at, "one, two", listOf(LyricWord(at, at + 400, 0, 4))))
        assertTrue(LrcLibProvider.sameTimes(ours, timed(10_300)))
        assertTrue(!LrcLibProvider.sameTimes(ours, timed(13_000)))
        assertTrue(!LrcLibProvider.sameTimes(ours, listOf(LyricLine(10_000, "another song"))))
    }
}
