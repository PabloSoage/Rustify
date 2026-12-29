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
}
