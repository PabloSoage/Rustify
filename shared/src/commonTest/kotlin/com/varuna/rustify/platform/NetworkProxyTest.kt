package com.varuna.rustify.platform

import com.varuna.rustify.platform.ProxyChoice.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkProxyTest {
    @Test
    fun anAddressIsAHostAndAPort() {
        assertEquals(ProxyChoice(Kind.SOCKS5, "127.0.0.1", 1080), ProxyChoice.of(Kind.SOCKS5, " 127.0.0.1:1080 "))
        assertEquals("[fd00::1]:80", ProxyChoice.of(Kind.HTTP, "http://[fd00::1]:80/")?.address)
        for (bad in listOf("", "proxy.example", "proxy.example:", "proxy.example:99999", ":1080", "a b:1", "me@host:1")) assertNull(ProxyChoice.of(Kind.HTTP, bad), bad)
    }

    @Test
    fun theUrlCarriesAnyPassword() {
        val choice = ProxyChoice(Kind.SOCKS5, "host", 1, "me", "p@s:s/ñ")
        assertEquals("socks5://me:p%40s%3As%2F%C3%B1@host:1", choice.url())
        assertEquals("socks5h://host:1", choice.url(byName = true, secrets = false))
        assertEquals(choice, ProxyChoice.parse(choice.url()))
        assertEquals("", choice.copy(kind = Kind.NONE).url())
        assertNull(ProxyChoice.parse("ftp://host:1"))
    }

    @Test
    fun whatIsAtHome() {
        for (near in listOf("localhost", "nas", "music.local", "192.168.1.4", "10.0.0.2", "172.20.0.1", "127.0.0.1", "[::1]", "fd00::1", "169.254.1.1")) assertTrue(NetworkProxy.atHome(near), near)
        for (far in listOf("open.spotify.com", "8.8.8.8", "172.32.0.1", "2606:4700::1111", "local.example")) assertFalse(NetworkProxy.atHome(far), far)
    }
}
