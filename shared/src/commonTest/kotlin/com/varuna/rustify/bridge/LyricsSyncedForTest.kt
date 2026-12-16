package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LyricsSyncedForTest {
    private fun lines(vararg ms: Long) = LyricsResult(synced = ms.map { LyricLine(it, "x") }, plain = null)

    @Test
    fun plainTextIsNotSynced() {
        assertFalse(LyricsChain.syncedFor(LyricsResult(synced = emptyList(), plain = "a\nb"), 200))
    }

    @Test
    fun linesWithinTheSongAreSynced() {
        assertTrue(LyricsChain.syncedFor(lines(1_000, 150_000, 198_000), 200))
    }

    @Test
    fun aLineAfterTheSongEndsIsAnotherRecordingsTiming() {
        // A sped-up version runs 160 s; the original's last line comes at 3:20.
        assertFalse(LyricsChain.syncedFor(lines(1_000, 200_000), 160))
    }

    @Test
    fun anUnknownDurationTrustsTheTimings() {
        assertTrue(LyricsChain.syncedFor(lines(1_000, 999_000), 0))
    }
}
