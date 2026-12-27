package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalAlbumsTest {
    private fun song(name: String, album: String, by: String? = null, place: Int? = null, artist: String = by ?: "x") = FullTrack(
        id = "local:$album/$by/$name", name = name, artists = listOf(SimpleArtist("", artist)),
        album = SimpleAlbum("local_album:$album", album, artists = listOfNotNull(by?.let { SimpleArtist("", it) })), albumPlace = place,
    )

    @Test
    fun `an album is played in the order of its discs and tracks`() {
        val songs = listOf(song("A", "x", place = 2001), song("B", "x", place = 1010), song("C", "x", place = 1002), song("Aa", "x"))
        assertEquals(listOf("C", "B", "A", "Aa"), LocalAlbums.inOrder(songs).map { it.name })
    }

    @Test
    fun `two albums with one title are two and a compilation is one`() {
        val hits = listOf(song("One", "Greatest Hits", "Queen"), song("Two", "Greatest Hits", "ABBA"), song("Three", "Greatest Hits", "queen"))
        val mixed = listOf(song("Four", "Mix", "Various", artist = "a"), song("Five", "Mix", "Various", artist = "b"))
        val known = LocalAlbums.settled(hits + mixed)
        assertEquals(listOf(2, 1, 2).sorted(), LocalAlbums.all(known).map { it.size }.sorted())
        assertEquals("local_album:Mix", known.last().album?.id)
        assertEquals(listOf("One", "Three"), LocalAlbums.songs(known, "local_album:Greatest Hits (queen)").map { it.name })
        // What was kept from before still opens something.
        assertEquals(3, LocalAlbums.songs(known, "local_album:Greatest Hits").size)
        assertEquals(known, LocalAlbums.settled(known))
    }

    @Test
    fun `tags are read as people write them`() {
        assertEquals(1003, LocalAlbums.placeOf(null, LocalAlbums.number("3/12")))
        assertEquals(2003, LocalAlbums.placeOf(2, LocalAlbums.number(" 03 ")))
        assertNull(LocalAlbums.placeOf(1, LocalAlbums.number("A1")))
        assertEquals("01. Song", LocalAlbums.titleOf("01. Song.mp3"))
    }

    @Test
    fun `the date of a new ID3 tag is read`() {
        fun frame(id: String, text: ByteArray) =
            id.encodeToByteArray() + byteArrayOf(0, 0, 0, (text.size + 1).toByte(), 0, 0, 3) + text
        fun tag(version: Int, vararg frames: ByteArray) =
            "ID3".encodeToByteArray() + byteArrayOf(version.toByte(), 0, 0, 0, 0, 1, 0) + frames.fold(ByteArray(0)) { all, one -> all + one } + ByteArray(20)
        val title = frame("TIT2", "Song".encodeToByteArray())
        assertEquals(1991, LocalAlbums.yearInId3(tag(4, title, frame("TDRC", "1991-05-02".encodeToByteArray()))))
        assertEquals(1991, LocalAlbums.yearInId3(tag(4, frame("TDRC", byteArrayOf(-1, -2, 49, 0, 57, 0, 57, 0, 49, 0)))))
        assertNull(LocalAlbums.yearInId3(tag(4, title)))
        assertNull(LocalAlbums.yearInId3(tag(3, frame("TDRC", "1991".encodeToByteArray()))))
        assertNull(LocalAlbums.yearInId3(tag(4, frame("TDRC", "1991".encodeToByteArray())).copyOf(22)))
        assertNull(LocalAlbums.yearInId3("OggS".encodeToByteArray()))
    }

    @Test
    fun `whose album it is`() {
        assertEquals("Queen", LocalAlbums.artistOf(listOf(song("One", "x", "Queen", artist = "Freddie"))))
        assertNull(LocalAlbums.artistOf(listOf(song("One", "x", artist = "a"), song("Two", "x", artist = "b"))))
    }
}
