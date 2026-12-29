package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DavMusicTest {
    @Test
    fun aSongIsLocalAndHasItsPlaceAmongTheFolders() {
        val id = DavMusic.idOf("/Sigur Rós/a #1?.flac")
        assertTrue(TrackRef.isLocal(id))
        assertEquals("WebDAV/Sigur Rós/a #1?.flac", M3u.pathOf(id))
        val both = LocalFolders.level(listOf(id, "local:file:///home/me/b.mp3"), M3u::pathOf, "")
        assertTrue(both.folders.any { it.path == DavMusic.FOLDER && it.trackCount == 1 })
    }

    @Test
    fun anAddressIsOfTheWebAndCarriesNoPassword() {
        assertEquals("https://cloud.example/dav", DavMusic.address(" cloud.example/dav/ "))
        assertEquals("http://192.168.1.4:5005/music", DavMusic.address("http://192.168.1.4:5005/music"))
        for (no in listOf("ftp://nas/x", "https://", "https://me:pass@nas/x", "a nas/x")) assertNull(DavMusic.address(no), no)
    }

    @Test
    fun aSongIsTheSameWhereverItsTagsWereRead() {
        val tags = LocalTags(title = "T", artists = listOf("A; B"), album = "L", trackNumber = 3, year = 1999, durationMs = 1000)
        val track = LocalAlbums.track("local:dav:/x.mp3", "x.mp3", tags, "s", "", ";")
        assertEquals(listOf("A", "B"), track.artists.map { it.name })
        assertEquals("1999", track.album?.releaseDate)
        assertEquals("x", LocalAlbums.track("i", "x.mp3", LocalTags(), "s", "", ";").name)
    }
}
