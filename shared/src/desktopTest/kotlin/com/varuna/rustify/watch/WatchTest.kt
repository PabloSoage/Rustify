package com.varuna.rustify.watch

import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.metrics.PlayEvent
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchTest {
    private val dir: File = Files.createTempDirectory("watch").toFile()

    @AfterTest
    fun clean() { dir.deleteRecursively() }

    private fun song(id: String) = PlayEvent(trackId = id, trackName = "Song $id", artistNames = listOf("Björk"), durationMs = 200_000)
    private val audio = ByteArray(300_000) { (it * 31).toByte() }
    private val words = LyricsResult(listOf(LyricLine(1_000, "Hola")))

    private fun sent(id: String, bytes: ByteArray = audio): ByteArray = ByteArrayOutputStream().also {
        WatchWords.writeSong(it, WatchSongHead(song(id), "m4a", bytes.size.toLong(), lyrics = words), byteArrayOf(1, 2, 3), bytes.inputStream())
    }.toByteArray()

    private fun WatchMusic.receive(id: String) = WatchWords.readSong(sent(id).inputStream(), { part(it.song.trackId) }).let { (head, cover) -> arrived(head, cover) }

    @Test
    fun a_thousand_songs_fit_in_a_message() {
        val shelf = WatchShelf("cat_liked", songs = (0 until 1000).map { song("7ouMYWpwJ422jRcDASZB$it").copy(imageUrl = "https://i.scdn.co/image/${it * 7919}") })
        val packed = WatchWords.pack(shelf)
        assertTrue(packed.size < WatchWords.MESSAGE_MAX, "${packed.size} bytes")
        assertEquals(shelf, WatchWords.unpack<WatchShelf>(packed))
        assertNull(WatchWords.unpack<WatchShelf>(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun a_song_arrives_whole_or_not_at_all() {
        val part = File(dir, "a.part")
        val (head, cover) = WatchWords.readSong(sent("a").inputStream(), { part })
        assertEquals(words, head.lyrics)
        assertContentEquals(byteArrayOf(1, 2, 3), cover)
        assertContentEquals(audio, part.readBytes())
        assertFailsWith<IOException> { WatchWords.readSong(sent("a").copyOf(200_000).inputStream(), { part }) }
        assertFailsWith<IOException> { WatchWords.readSong(ByteArray(50).inputStream(), { part }) }
    }

    @Test
    fun a_song_of_two_lists_goes_with_the_last() {
        val music = WatchMusic(dir)
        music.keep(WatchMusic.KeptList("1", "Run", listOf(song("a"), song("b"))))
        music.keep(WatchMusic.KeptList("2", "Walk", listOf(song("b"), song("c"))))
        assertEquals(listOf("a", "b", "c"), music.kept.value.missing.map { it.trackId })
        listOf("a", "b").forEach { music.receive(it) }
        assertEquals(listOf("c"), music.kept.value.missing.map { it.trackId })
        assertContentEquals(audio, music.fileOf("b")!!.readBytes())

        val again = WatchMusic(dir)
        assertEquals(music.kept.value, again.kept.value)
        again.drop("1")
        assertNull(again.fileOf("a"))
        assertTrue(again.fileOf("b")!!.isFile)
        assertEquals(words, again.lyricsOf("b"))
        again.drop("2")
        assertEquals(listOf("index.json"), dir.list()!!.toList())
    }

    @Test
    fun one_the_phone_cannot_send_is_asked_again_with_its_list() {
        val music = WatchMusic(dir)
        val list = WatchMusic.KeptList("1", "Run", listOf(song("a")))
        music.keep(list)
        music.refused(WatchNoSong("a", "no source"))
        assertTrue(music.kept.value.missing.isEmpty())
        music.keep(list)
        assertEquals(1, music.kept.value.missing.size)
    }

    @Test
    fun one_that_comes_after_its_list_went_is_not_kept() {
        val music = WatchMusic(dir)
        music.keep(WatchMusic.KeptList("1", "Run", listOf(song("a"))))
        music.drop("1")
        music.receive("a")
        assertFalse(music.kept.value.has("a"))
        assertEquals(listOf("index.json"), dir.list()!!.toList())
    }

    @Test
    fun the_watch_is_told_only_what_it_cannot_know() {
        val told = WatchNow("a", playing = true, positionMs = 10_000, durationMs = 200_000)
        assertFalse(told.copy(positionMs = 15_100).differsFrom(told, 5_000))
        assertTrue(told.copy(positionMs = 60_000).differsFrom(told, 5_000))
        assertTrue(told.copy(positionMs = 15_000, liked = true).differsFrom(told, 5_000))
        assertTrue(told.copy(playing = false, positionMs = 10_000).differsFrom(told, 0))
        assertTrue(told.differsFrom(null, 0))
    }
}
