package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlaybackStateFileTest {
    @get:Rule val folder = TemporaryFolder()
    private val songs by lazy { File(folder.root, "playback_state.json") }

    private fun track(id: String) = FullTrack(id = id, name = "Song $id")
    private val queue = listOf(track("a"), track("b"), track("c"))
    private val from = PlaybackContext("playlist:1", "Mine", "Playlist", "https://x/y.jpg")

    @Test
    fun whatIsWrittenComesBack() {
        val shuffled = listOf(queue[2], queue[0], queue[1])
        val st = AudioPlayerState(currentTrack = queue[0], queue = shuffled, originalQueue = queue, positionMs = 42, durationMs = 99, isShuffle = true)
        PlaybackStateFile(folder.root).write(st, listOf(queue[1]), from)
        val back = PlaybackStateFile(folder.root).read()!!
        assertEquals(queue[0], back.track)
        assertEquals(shuffled, back.queue)
        assertEquals(queue, back.originalQueue)
        assertEquals(listOf(queue[1]), back.userQueue)
        assertEquals(from, back.context)
        assertEquals(listOf(42L, 99L, true, false), listOf(back.positionMs, back.durationMs, back.isShuffle, back.isRepeat))
        assertSame("one of each song in memory", back.queue[1], back.originalQueue[0])
    }

    @Test
    fun aSongThatGoesOnDoesNotWriteTheSongsAgain() {
        val file = PlaybackStateFile(folder.root)
        val st = AudioPlayerState(currentTrack = queue[0], queue = queue, originalQueue = queue)
        file.write(st, emptyList(), from)
        songs.setLastModified(1_000_000)
        file.write(st.copy(positionMs = 5_000), emptyList(), from)
        file.write(st.copy(currentTrack = queue[1], positionMs = 7), emptyList(), from)
        assertEquals("the songs' file was left alone", 1_000_000, songs.lastModified())
        val back = PlaybackStateFile(folder.root).read()!!
        assertEquals(queue[1], back.track)
        assertEquals(7L, back.positionMs)
        assertSame(back.queue, back.originalQueue)

        file.write(st.copy(queue = queue + track("d")), emptyList(), from)
        assertEquals(4, PlaybackStateFile(folder.root).read()!!.queue.size)
    }

    @Test
    fun aSongOutsideTheQueueIsKeptToo() {
        PlaybackStateFile(folder.root).write(AudioPlayerState(currentTrack = track("z"), queue = queue, positionMs = 3), emptyList(), null)
        val back = PlaybackStateFile(folder.root).read()!!
        assertEquals(track("z"), back.track)
        assertNull(back.context)
    }

    @Test
    fun whatOlderVersionsWroteIsRead() {
        songs.writeText(
            """{"currentTrack":{"id":"b","name":"Song b"},"queue":[{"id":"a","name":"Song a"},{"id":"b","name":"Song b"}],"originalQueue":[],""" +
                """"userQueue":[],"context":{"id":"","label":""},"positionMs":12,"durationMs":34,"isShuffle":false,"isRepeat":true,"wasPlaying":true,"schemaVersion":2,"lastSavedTimestamp":1}""",
        )
        // Left by something else: these songs do not have it.
        File(folder.root, "playback_place.json").writeText("""{"trackId":"zz","positionMs":77}""")
        val back = PlaybackStateFile(folder.root).read()!!
        assertEquals("b", back.track?.id)
        assertEquals(12L, back.positionMs)
        assertEquals(true, back.isRepeat)
        assertNull(back.context)
    }
}
