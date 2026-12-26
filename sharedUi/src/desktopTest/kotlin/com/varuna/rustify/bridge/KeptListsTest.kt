package com.varuna.rustify.bridge

import com.varuna.rustify.bridge.KeptLists.Kind.ALBUM
import com.varuna.rustify.bridge.KeptLists.Kind.PLAYLIST
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class KeptListsTest {
    private val folder = Files.createTempDirectory("kept").toFile()

    @AfterTest
    fun clean() { folder.deleteRecursively() }

    private fun songs(vararg ids: String) = ids.map { FullTrack(id = it, name = it) }

    @Test
    fun aListComesBackAsItWasAndAnotherKindIsAnotherList() {
        val kept = KeptLists(folder)
        kept.write(PLAYLIST, "abc", songs("1", "2", "1"))
        assertEquals(songs("1", "2", "1"), kept.read(PLAYLIST, "abc"))
        assertEquals(emptyList(), kept.read(ALBUM, "abc"))
        kept.clear()
        assertEquals(emptyList(), kept.read(PLAYLIST, "abc"))
    }

    @Test
    fun theOldestGoAndTheOneJustWrittenStays() {
        val kept = KeptLists(folder, max = 2)
        listOf("a", "b", "c").forEachIndexed { i, id ->
            kept.write(PLAYLIST, id, songs(id))
            folder.resolve("playlist_$id.json").setLastModified(1_000_000L * (i + 1))
        }
        assertEquals(emptyList(), kept.read(PLAYLIST, "a"))
        assertEquals(songs("c"), kept.read(PLAYLIST, "c"))
    }

    @Test
    fun anIdIsNeverAPathNorABrokenFileAnError() {
        val kept = KeptLists(folder)
        kept.write(PLAYLIST, "../out", songs("1"))
        assertEquals(emptyList(), folder.listFiles().orEmpty().toList())
        folder.resolve("playlist_abc.json").writeText("[{")
        assertEquals(emptyList(), kept.read(PLAYLIST, "abc"))
    }
}
