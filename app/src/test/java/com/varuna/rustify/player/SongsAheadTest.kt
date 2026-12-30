package com.varuna.rustify.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongsAheadTest {
    private class Net : SongsAhead.Host {
        val asked = ArrayList<String>()
        val answers = HashMap<String, CompletableDeferred<String?>>()
        val ended = HashSet<String>()
        val kept = HashSet<String>()
        val brought = ArrayList<Pair<String, String?>>()
        override suspend fun find(id: String): String? {
            asked += id
            return answers[id]?.await() ?: "url-$id"
        }
        override suspend fun needsNothing(id: String) = id in kept
        override fun ended(id: String) = id in ended
        override suspend fun found(id: String, url: String?) { brought += id to url }
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private fun ahead(net: Net) = SongsAhead(scope, net)

    @Test
    fun `a change of the queue keeps the songs that are still near`() {
        val net = Net()
        val ahead = ahead(net)
        ahead.follow(listOf("a", "b"), "now")
        ahead.follow(listOf("c", "a"), "now")
        assertEquals(listOf("a", "b", "c"), net.asked)
        assertEquals("url-a", ahead["a"])
        assertNull(ahead["b"])
    }

    @Test
    fun `a song played while it is looked for is looked for once`() {
        val net = Net().apply { answers["a"] = CompletableDeferred() }
        val ahead = ahead(net)
        ahead.follow(listOf("a"), "now")
        var got: String? = null
        scope.launch { ahead.wait("a"); got = ahead["a"] }
        // The queue moves on under it: "a" is the one playing now.
        ahead.follow(listOf("b"), "a")
        net.answers.getValue("a").complete("url-a")
        assertEquals("url-a", got)
        assertEquals(listOf("a", "b"), net.asked)
    }

    @Test
    fun `an address that has ended is asked for again`() {
        val net = Net()
        val ahead = ahead(net)
        ahead.follow(listOf("a"), "now")
        net.ended += "a"
        assertNull(ahead["a"])
        ahead.follow(listOf("a"), "now")
        assertEquals(listOf("a", "a"), net.asked)
    }

    @Test
    fun `what is on the device is not asked for`() {
        val net = Net().apply { kept += "a" }
        ahead(net).follow(listOf("a"), "now")
        assertTrue(net.asked.isEmpty())
        assertEquals(listOf("a" to null), net.brought)
    }
}
