package com.varuna.rustify.audio

import com.varuna.rustify.bridge.FullTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A stream the CDN refused is not asked for again (5.6.4: InnerTube resolved, googlevideo answered
 * 403, and every retry went back to InnerTube until the song failed; yt-dlp was never asked).
 */
class StreamRefusalsTest {

    private var clock = 1_000_000L
    private val refusals = StreamRefusals { clock }

    private class Fake(val id: String) : AudioSourceProvider {
        var asked = 0
        override val capabilities = AudioSourceCapabilities(
            id = id, displayNameRes = 0, canStream = true, canDownload = false,
            resolveTimeoutMs = 5_000, honoursYoutubeHint = true
        )
        override suspend fun resolveStreamUrl(track: FullTrack, hint: String?): Result<StreamInfo> {
            asked++
            return Result.success(StreamInfo(uri = "$id-url"))
        }
        override suspend fun downloadTo(track: FullTrack, dst: File, onProgress: (Int) -> Unit) =
            Result.failure<File>(UnsupportedOperationException())
    }

    @Test
    fun `a refused backend is skipped for that song and the next one answers`() = runBlocking {
        val innertube = Fake("innertube")
        val ytdlp = Fake("ytdlp")
        val chain = AudioSourceChain(listOf(innertube, ytdlp), hedgeAfterMs = 2_000, refusals = refusals)
        val song = FullTrack(id = "t1", name = "Song")
        assertEquals("innertube", chain.resolveStreamUrl(song).getOrThrow().first)

        refusals.report("t1", "innertube")
        assertEquals("ytdlp", chain.resolveStreamUrl(song).getOrThrow().first)
        assertEquals(1, innertube.asked)
        // Another song still goes to InnerTube: one refusal says nothing about the rest.
        assertEquals("innertube", chain.resolveStreamUrl(FullTrack(id = "t2", name = "Other")).getOrThrow().first)
    }

    @Test
    fun `refused on two songs, a backend is benched for every song, and playing clears it`() {
        refusals.report("t1", "innertube")
        clock += 60_000
        refusals.report("t2", "innertube")
        assertEquals(setOf("innertube"), refusals.excludedFor("t9"))

        clock += StreamRefusals.BENCH_MS
        assertTrue(refusals.excludedFor("t9").isEmpty())

        refusals.report("t3", "innertube")
        refusals.report("t4", "innertube")
        refusals.played("innertube")
        assertTrue(refusals.excludedFor("t9").isEmpty())
    }

    @Test
    fun `the same song refused twice does not bench the backend, and refusals far apart do not add up`() {
        refusals.report("t1", "innertube")
        refusals.report("t1", "innertube")
        assertTrue(refusals.excludedFor("t9").isEmpty())

        clock += StreamRefusals.WINDOW_MS + 1
        refusals.report("t2", "innertube")
        assertTrue(refusals.excludedFor("t9").isEmpty())
    }

    @Test
    fun `a backend gets one refresh per window, and playing gives it back`() {
        assertTrue(refusals.shouldRefresh("innertube"))
        assertTrue(!refusals.shouldRefresh("innertube"))
        assertTrue("another backend has its own", refusals.shouldRefresh("ytdlp"))

        clock += StreamRefusals.WINDOW_MS
        assertTrue(refusals.shouldRefresh("innertube"))

        refusals.played("innertube")
        assertTrue(refusals.shouldRefresh("innertube"))
    }

    @Test
    fun `a song's refusal wears off`() {
        refusals.report("t1", "innertube")
        clock += StreamRefusals.TRACK_TTL_MS
        assertTrue(refusals.excludedFor("t1").isEmpty())
    }

    @Test
    fun `with every backend refused, all of them are asked rather than none`() = runBlocking {
        val only = Fake("innertube")
        val chain = AudioSourceChain(listOf(only), refusals = refusals)
        refusals.report("t1", "innertube")
        assertEquals("innertube", chain.resolveStreamUrl(FullTrack(id = "t1", name = "Song")).getOrThrow().first)
    }
}
