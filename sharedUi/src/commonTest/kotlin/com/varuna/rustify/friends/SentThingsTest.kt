// sharedUi/src/commonTest/kotlin/com/varuna/rustify/friends/SentThingsTest.kt
package com.varuna.rustify.friends

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleAlbum
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.effectiveCoverUrl
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class SentThingsTest {
    private fun track(id: String, cover: String) = FullTrack(
        id = id, name = "Cometas", durationMs = 200_000, artists = listOf(SimpleArtist("", "Alguien", "", null)),
        album = SimpleAlbum("", "", "", null, null, listOf(SpotifyImage(cover))),
    )

    @Test
    fun `a song arrives as it was sent`() {
        val sent = track("4uLU6hMCjMI75M1A2tKUQC", "https://i.scdn.co/image/ab67")
        val got = SentThings.songOf(SentThings.song(sent))!!
        assertEquals(sent.id, got.id)
        assertEquals("Cometas", got.name)
        assertEquals("Alguien", got.artists.first().name)
        assertEquals("https://i.scdn.co/image/ab67", got.effectiveCoverUrl())
        assertEquals("ytm:dQw4w9WgXcQ", SentThings.songOf(SentThings.song(track("ytm:dQw4w9WgXcQ", "")))!!.id)
    }

    @Test
    fun `where a file is stays here`() {
        val sent = SentThings.song(track("local:file:///home/ana/secreto/cometas.mp3", "file:///home/ana/cover.jpg"))
        assertFalse(sent.toString().contains("ana"))
        assertEquals("", SentThings.songOf(sent)!!.id)
    }

    @Test
    fun `nothing a stranger writes is an address to go to`() {
        fun song(id: String, cover: String) = SentThings.songOf(buildJsonObject {
            put("type", "song"); put("title", "x"); put("id", id); put("cover", cover)
        })!!
        for (id in listOf("local:/etc/passwd", "radio:http://192.168.1.1/", "episode:https://example.com/a.mp3", "ytm:../../x", "4uLU6hMCjMI75M1A2tKUQ/")) {
            assertEquals("", song(id, "").id, id)
        }
        for (cover in listOf("http://i.scdn.co/a", "https://example.com/i.scdn.co/a", "https://i.scdn.co.example.com/a", "https://i.scdn.co@example.com/a", "file:///a")) {
            assertNull(song("", cover).effectiveCoverUrl(), cover)
        }
    }

    @Test
    fun `an invitation to a Jam is a code and nothing else`() {
        assertEquals("ABCDEFGH2345", SentThings.jamOf(SentThings.jam("abcd-efgh-2345")))
        assertNull(SentThings.jamOf(SentThings.jam("abcd")))
        assertNull(SentThings.jamOf(null))
        assertNull(SentThings.songOf(SentThings.jam("abcd-efgh-2345")))
    }
}
