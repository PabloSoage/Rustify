package com.varuna.rustify.ui

import com.varuna.rustify.bridge.FileTreeMusicScanner
import com.varuna.rustify.bridge.LocalScanRequest
import kotlinx.coroutines.runBlocking
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DroppedMusicTest {
    private fun given(vararg data: Pair<DataFlavor, Any>) = object : Transferable {
        override fun getTransferDataFlavors() = data.map { it.first }.toTypedArray()
        override fun isDataFlavorSupported(flavor: DataFlavor) = data.any { it.first == flavor }
        override fun getTransferData(flavor: DataFlavor) = data.first { it.first == flavor }.second
    }

    @Test
    fun `files, a link from a browser, and what is neither`() {
        val song = File("a.mp3")
        assertEquals(listOf(song), Dropped.of(given(DataFlavor.javaFileListFlavor to listOf(song)))?.files)
        // A browser brings a shortcut's file beside the address.
        val link = Dropped.of(given(DataFlavor.stringFlavor to "https://open.spotify.com/track/x\nA song", DataFlavor.javaFileListFlavor to listOf(File("A song.url"))))
        assertEquals("https://open.spotify.com/track/x", link?.link)
        assertEquals(emptyList(), link?.files)
        // Linux's file managers give the address of the file as text as well.
        assertEquals(listOf(song), Dropped.of(given(DataFlavor.stringFlavor to "file:///a.mp3", DataFlavor.javaFileListFlavor to listOf(song)))?.files)
        assertNull(Dropped.of(given(DataFlavor.stringFlavor to "some words")))
    }

    @Test
    fun `songs come in the order given, and a folder's by name`() = runBlocking {
        val root = File("build/tmp/dropped").also { it.deleteRecursively() }
        val names = listOf("album/02 b.mp3", "album/01 a.MP3", "album/cover.jpg", "album/disc 2/01 c.flac", "z.ogg", "notes.txt")
        names.forEach { File(root, it).also { f -> f.parentFile.mkdirs() }.writeText("x") }
        val request = LocalScanRequest(emptySet(), emptyMap(), emptySet(), ";", false, File(root, "covers").also { it.mkdirs() }, true)
        val songs = FileTreeMusicScanner({ null }).songsIn(listOf(File(root, "z.ogg"), File(root, "album"), File(root, "notes.txt"), File(root, "z.ogg")), request)
        assertEquals(listOf("z", "01 a", "02 b", "01 c"), songs.map { it.name.substringBeforeLast('.') })
    }
}
