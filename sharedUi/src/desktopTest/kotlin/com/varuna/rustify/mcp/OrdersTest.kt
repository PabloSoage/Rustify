package com.varuna.rustify.mcp

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.ui.HomeAssistant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.jsonPrimitive

class OrdersTest {
    @Test
    fun aPlaylistIsTheOneNamedBeforeOneThatOnlyHasTheWord() {
        val all = listOf("My running mix", "Running hard", "running")
        assertEquals("running", Orders.best(" Running ", all) { it })
        assertEquals("Running hard", Orders.best("running h", all) { it })
        assertEquals("My running mix", Orders.best("mix", all) { it })
        assertNull(Orders.best("jazz", all) { it })
    }

    @Test
    fun aBrokerIsAHostWithOrWithoutTheRest() {
        assertEquals("mqtt://192.168.1.4:1883", HomeAssistant.address(" 192.168.1.4 ")?.address)
        assertEquals("mqtt://ha.local:1884", HomeAssistant.address("ha.local:1884")?.address)
        assertEquals("mqtts://b.example:8883", HomeAssistant.address("mqtts://b.example/")?.address)
        assertEquals(9000 to "fe80::1", HomeAssistant.address("[fe80::1]:9000")?.let { it.port to it.host })
        for (no in listOf("", "http://x", "x:99999", "x:", "me@x", "a b")) assertNull(HomeAssistant.address(no), no)
    }

    @Test
    fun theHouseGetsNoAddressOfThisDevice() {
        val track = FullTrack(id = "local:file:///a.mp3", name = "T", artists = listOf(SimpleArtist("a", "A", "", emptyList())), externalUri = "file:///covers/1.jpg")
        val said = HomeAssistant.state(AudioPlayerState(currentTrack = track, isPlaying = true, positionMs = 61_000), 0.4f)
        assertEquals("", said["cover"]!!.jsonPrimitive.content)
        assertEquals("61", said["position"]!!.jsonPrimitive.content)
        assertEquals("40", said["volume"]!!.jsonPrimitive.content)
        assertNull(HomeAssistant.state(AudioPlayerState(), null)["volume"])
    }

    @Test
    fun whatIsNamedIsPlayedAndNotWhatTheServiceGuesses() {
        val found = listOf(
            Named.Found(Named.Kind.TRACK, "other", "J'étais pas là", "Bigflo & Oli"),
            Named.Found(Named.Kind.TRACK, "one", "One More Time", "Daft Punk"),
            Named.Found(Named.Kind.TRACK, "cover", "Daft Punk", "Pentatonix"),
            Named.Found(Named.Kind.TRACK, "yellow", "Yellow - Live", "Coldplay"),
            Named.Found(Named.Kind.ALBUM, "discovery", "Discovery", "Daft Punk"),
            Named.Found(Named.Kind.ARTIST, "daft", "Daft Punk"),
            Named.Found(Named.Kind.TRACK, "idol", "アイドル", "YOASOBI"),
            Named.Found(Named.Kind.ARTIST, "rosalia", "ROSALÍA"),
        )
        val said = mapOf(
            "Discovery de Daft Punk" to "discovery", "daft punk" to "daft", "one more time by daft punk" to "one", "One More Time" to "one",
            "yellow" to "yellow", "yoasobi アイドル" to "idol", "アイドル" to "idol", "rosalia" to "rosalia", "something else entirely" to null,
        )
        for ((words, id) in said) assertEquals(id, Named.pick(words, found)?.id, words)
        val band = Named.Found(Named.Kind.ARTIST, "band", "One More Time")
        assertEquals("one", Named.pick("one more time", listOf(band, found[1]))?.id)
        val own = Named.Found(Named.Kind.TRACK, "own", "Iron Maiden", "Iron Maiden")
        assertEquals("maiden", Named.pick("iron maiden", listOf(own, Named.Found(Named.Kind.ARTIST, "maiden", "Iron Maiden")))?.id)
    }
}
