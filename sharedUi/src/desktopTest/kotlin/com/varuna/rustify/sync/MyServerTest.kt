package com.varuna.rustify.sync

import com.varuna.rustify.bridge.SessionAsk
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.player.Ears
import com.varuna.rustify.player.FarEars
import com.varuna.rustify.studio.AbxPair
import com.varuna.rustify.studio.Taken
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One's own server: the invitations, its copy, and who hears the songs when it does not answer. */
class MyServerTest {
    @AfterTest
    fun forget() = MyServer.answered()

    @Test
    fun aLinkInvitesOnlyWhereASessionMayGo() {
        MyServer.invite("at=http%3A%2F%2F192.168.1.4%3A8484&code=AB12CD34")
        assertEquals(MyServer.Invitation("http://192.168.1.4:8484", "AB12CD34"), MyServer.invited.value)
        MyServer.answered()
        for (no in listOf("at=http%3A%2F%2Fexample.org&code=AB", "at=http%3A%2F%2F192.168.1.4%2Fpath&code=AB", "code=AB", "")) {
            MyServer.invite(no)
            assertNull(MyServer.invited.value, no)
        }
    }

    /** server/src/vault.rs, as far as a copy goes. */
    private class Vault : MyServer.Door {
        var file: String? = null
        private fun tag() = file?.let { "\"${it.hashCode()}\"" }.orEmpty()
        override suspend fun ask(method: String, path: String, body: String?, from: String?): MyServer.Answer = when {
            path != "/api/vault/a.json" -> MyServer.Answer(404, "", null)
            method == "GET" -> file?.let { MyServer.Answer(200, it, tag()) } ?: MyServer.Answer(404, "", null)
            method == "PUT" && from != tag() -> MyServer.Answer(412, "", null)
            method == "PUT" -> { file = body; MyServer.Answer(204, "", tag()) }
            else -> { file = null; MyServer.Answer(204, "", null) }
        }
    }

    @Test
    fun whatAnotherDeviceWroteMeanwhileIsNotLost() = runBlocking<Unit> {
        val vault = Vault()
        val (one, two) = ServerCopy(vault) to ServerCopy(vault)
        assertNull(one.findBackupFileId("", "a.json"))
        assertNull(two.findBackupFileId("", "a.json"))
        one.uploadText("", "a.json", "one", null)
        assertFailsWith<CopyMoved> { two.uploadText("", "a.json", "two", null) }
        assertEquals("one", vault.file)
        assertEquals("one", two.downloadText("", two.findBackupFileId("", "a.json")!!))
        two.uploadText("", "a.json", "both", "a.json")
        assertEquals("both", vault.file)
    }

    private class Near : Ears {
        val taken = mutableListOf<String>()
        override suspend fun listen(trackId: String, url: String): SongInsight? = null
        override suspend fun takeVoice(dir: String, trackId: String, url: String, parts: Boolean) { taken += trackId }
        override suspend fun session(ask: SessionAsk, url: String) = Unit
        override suspend fun abx(dir: String, url: String, atMs: Long, take: Taken): AbxPair = error("not asked")
        // Nobody is where it would be sent.
        override suspend fun <T> readable(trackId: String, url: String, block: suspend (String) -> T): T = error("unreachable")
    }

    @Test
    fun whatTheServerCannotThisDeviceDoes() = runBlocking<Unit> {
        val near = Near()
        var now = 0L
        val ears = FarEars(near, { MyServer.Place("http://127.0.0.1:1", "s") }, { now })
        assertTrue(ears.elsewhere("a"))
        ears.takeVoice("", "a", "x", parts = false)
        assertEquals(listOf("a"), near.taken)
        assertFalse(ears.elsewhere("a"))
        assertFalse(ears.another("a"), "it has been tried here")
        assertTrue(ears.another("b"), "it failed there: now here")
        assertFalse(ears.another("b"))
        ears.takeVoice("", "c", "x", parts = false)
        ears.takeVoice("", "d", "x", parts = false)
        assertFalse(ears.elsewhere("e"), "three in a row: it is left alone")
        now += 11 * 60_000
        assertTrue(ears.elsewhere("e"))
    }

    @Test
    fun withoutAServerNothingChanges() = runBlocking<Unit> {
        val near = Near()
        val ears = FarEars(near, { null })
        assertFalse(ears.elsewhere("a"))
        ears.takeVoice("", "a", "x", parts = true)
        assertEquals(listOf("a"), near.taken)
    }
}
