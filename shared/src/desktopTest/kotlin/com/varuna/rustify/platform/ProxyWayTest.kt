package com.varuna.rustify.platform

import com.varuna.rustify.platform.ProxyChoice.Kind
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

/** Java's own part of the proxy, against a small one that asks for "me" and "p@ss" and answers every request itself. */
class ProxyWayTest {
    private val asked = LinkedBlockingQueue<String>()
    private val server = ServerSocket(0)
    private val prefs = MemoryStore()

    private fun serve(talk: (Socket) -> Unit) = thread(isDaemon = true) {
        while (true) {
            val s = runCatching { server.accept() }.getOrNull() ?: break
            thread(isDaemon = true) { runCatching { s.use(talk) } }
        }
    }

    private fun Socket.head(): String {
        val out = StringBuilder()
        while (!out.endsWith("\r\n\r\n")) out.append(getInputStream().read().also { check(it >= 0) }.toChar())
        return out.toString()
    }

    private fun Socket.answer(text: String, status: String = "200 OK", more: String = "") =
        getOutputStream().write("HTTP/1.1 $status\r\ncontent-length: ${text.length}\r\nconnection: close\r\n$more\r\n$text".toByteArray())

    private fun choose(kind: Kind, password: String = "p@ss") {
        ProxyWay.install()
        NetworkProxy.choose(prefs, ProxyChoice.of(kind, "127.0.0.1:${server.localPort}", "me", password)!!)
    }

    @AfterTest fun straightAgain() { NetworkProxy.choose(prefs, ProxyChoice()); server.close() }

    private fun bothWays(address: String): List<String> = runBlocking {
        val client = httpClient()
        try { listOf(client.get(address).bodyAsText(), URI(address).toURL().openStream().readBytes().decodeToString()) } finally { client.close() }
    }

    @Test
    fun socks_by_name_and_with_its_password() {
        serve { s ->
            val from = DataInputStream(s.getInputStream()); val to = s.getOutputStream()
            from.readByte(); from.readNBytes(from.readUnsignedByte()); to.write(byteArrayOf(5, 2))
            from.readByte()
            val who = List(2) { from.readNBytes(from.readUnsignedByte()).decodeToString() }
            val right = who == listOf("me", "p@ss")
            to.write(byteArrayOf(1, if (right) 0 else 1))
            if (!right) return@serve
            from.readNBytes(3)
            check(from.readByte().toInt() == 3) { "the name, and not an address" }
            asked += from.readNBytes(from.readUnsignedByte()).decodeToString() + ":" + from.readUnsignedShort()
            to.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            s.head(); s.answer("hello")
        }
        choose(Kind.SOCKS5)
        assertEquals(listOf("hello", "hello"), bothWays("http://song.invalid/a"))
        repeat(2) { assertEquals("song.invalid:80", asked.poll(5, TimeUnit.SECONDS)) }
        choose(Kind.SOCKS5, "other")
        assertFails { bothWays("http://song.invalid/a") }
    }

    @Test
    fun http_with_its_password() {
        serve { s ->
            val head = s.head()
            if (head.contains("Proxy-Authorization: Basic bWU6cEBzcw==", ignoreCase = true)) { asked += head.lineSequence().first(); s.answer("hello") }
            else s.answer("", "407 Proxy Authentication Required", "Proxy-Authenticate: Basic realm=\"x\"\r\n")
        }
        choose(Kind.HTTP)
        assertEquals(listOf("hello", "hello"), bothWays("http://song.invalid/a"))
        repeat(2) { assertEquals("GET http://song.invalid/a HTTP/1.1", asked.poll(5, TimeUnit.SECONDS)) }
    }

    /** What Android's own connection is changed for: it is asked everything the player and the voices ask. */
    @Test
    fun a_connection_that_never_goes_round_the_proxy() {
        serve { s ->
            val head = s.head()
            if (!head.contains("Proxy-Authorization: Basic bWU6cEBzcw==", ignoreCase = true)) return@serve s.answer("", "407 Proxy Authentication Required", "Proxy-Authenticate: Basic realm=\"x\"\r\n")
            val body = Regex("content-length: (\\d+)", RegexOption.IGNORE_CASE).find(head)?.let { s.getInputStream().readNBytes(it.groupValues[1].toInt()).decodeToString() }
            when {
                "/gone" in head -> s.answer("sorry", "404 Not Found")
                "/moved" in head -> s.answer("", "302 Found", "Location: http://song.invalid/there\r\n")
                else -> s.answer(head.substringBefore(' ') + " " + body + " " + ("range: bytes=5-" in head.lowercase()), more = "X-Kind: song\r\n")
            }
        }
        choose(Kind.HTTP)
        fun to(path: String) = ProxiedConnection(URI("http://song.invalid/$path").toURL())
        to("a").run {
            setRequestProperty("Range", "bytes=5-")
            connect()
            assertEquals(200, responseCode)
            assertEquals("song", getHeaderField("x-kind"))
            assertEquals(listOf("song"), headerFields["X-Kind"])
            assertEquals("GET null true", inputStream.readBytes().decodeToString())
            disconnect()
        }
        to("a").run {
            doOutput = true
            outputStream.use { it.write("words".toByteArray()) }
            assertEquals("POST words false", inputStream.readBytes().decodeToString())
        }
        to("gone").run {
            assertEquals(404, responseCode)
            assertFails { inputStream }
            assertEquals("sorry", errorStream?.readBytes()?.decodeToString())
        }
        to("moved").run {
            instanceFollowRedirects = false
            assertEquals("302 http://song.invalid/there", "$responseCode ${getHeaderField("Location")}")
        }
        to("moved").run { assertEquals("GET null false", inputStream.readBytes().decodeToString()); assertEquals("/there", url.path) }
        server.close()
        assertFails { to("a").responseCode }
    }

    @Test
    fun the_house_goes_straight() {
        val house = ServerSocket(0)
        thread(isDaemon = true) { while (true) runCatching { house.accept().use { it.head(); it.answer("home") } }.getOrElse { break } }
        for (kind in listOf(Kind.SOCKS5, Kind.HTTP)) {
            choose(kind)
            assertEquals(listOf("home", "home"), bothWays("http://127.0.0.1:${house.localPort}/"))
        }
        assertNull(asked.poll())
        house.close()
    }

    @Test
    fun it_is_kept_with_its_password_apart() {
        choose(Kind.SOCKS5)
        assertEquals(NetworkProxy.now.value, NetworkProxy.kept(prefs))
        assertEquals(false, "p@ss" in prefs.getString("network_proxy")!!)
    }
}
