package com.varuna.rustify.bridge

import com.varuna.rustify.platform.KeyValueStore
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Over the real core: what is kept is what comes back, and a song is found by a line of it. */
class KeptLyricsTest {
    private val id = "ytm:kept" + System.nanoTime().toString().takeLast(7)
    private val lyrics = LyricsResult(
        listOf(LyricLine(1_000, "Zarzas moradas del camino", listOf(LyricWord(1_000, 1_400, 0, 6))), LyricLine(4_000, "vuelven a florecer $id")),
        plain = null, providerId = LrcLibProvider.id,
    )

    private val dir = File.createTempFile("rustify", "lyrics").apply { delete(); mkdirs() }

    @BeforeTest
    fun aStorage() { runBlocking { NativeEngine.initCacheDir(dir.path) } }

    @AfterTest
    fun gone() { dir.deleteRecursively() }

    @Test
    fun `what is kept comes back and is found by a line`() = runBlocking {
        assertNull(KeptLyrics.of(id))
        KeptLyrics.keep(id, "Zarzas", "Nadie", lyrics)
        assertEquals(lyrics, KeptLyrics.of(id))
        val found = KeptLyrics.find("moradas del camino vuelven", 50).single { it.trackId == id }
        assertEquals(SaidLine(id, "Zarzas", "Nadie", "Zarzas moradas del camino"), found)
        assertEquals(emptyList(), KeptLyrics.find("camino"))
    }

    @Test
    fun `a song without a connection has the lyrics of the last time`() = runBlocking {
        KeptLyrics.keep(id, "Zarzas", "Nadie", lyrics)
        // No provider switched on: nothing can be asked for.
        val chain = LyricsChain(NoProviders)
        assertEquals(lyrics, chain.getLyrics(id, "Nadie", "Zarzas", 200))
        // They are another recording's: lines after its end.
        assertEquals(lyrics, LyricsChain(NoProviders).getLyrics(id, "Nadie", "Zarzas", 1), "still better than nothing")
    }

    @Test
    fun `lyrics timed by hand win and are not lost to a provider's`() = runBlocking {
        val store = Remembered()
        LyricsSettings.save(store, LyricsProviders.ALL.map { LyricsSettings.ProviderEntry(it.id, false) })
        val mine = LyricTiming.of("one\ntwo").tap(1_000).tap(2_000).result()
        val chain = LyricsChain(store)
        KeptLyrics.keep(id, "Zarzas", "Nadie", lyrics)
        chain.saveMine(id, "Zarzas", "Nadie", mine)
        // As after a restart, and with another's kept in the song's place.
        KeptLyrics.keep(id, "Zarzas", "Nadie", lyrics)
        val again = LyricsChain(store)
        assertEquals(listOf(LyricsChain.MINE), again.providersFor(id))
        assertEquals(mine, again.getLyrics(id, "Nadie", "Zarzas", 200))
        again.dropMine(id)
        assertEquals(emptyList(), again.providersFor(id))
        assertNull(again.chosen(id))
    }

    @Test
    fun `a taste that is not one is said to be none`() = runBlocking {
        assertNull(CoreRequests.tasteBlend("hello there"))
        assertTrue(CoreRequests.tasteWrite("Ana").text.startsWith("rustify-taste-1:"))
        assertEquals(emptyList(), CoreRequests.songGoesWith("nobody:heard", 5))
    }

    private class Remembered : KeyValueStore {
        private val all = mutableMapOf<String, Any>()
        override fun getString(key: String): String? = all[key] as? String
        override fun putString(key: String, value: String?) { if (value == null) all.remove(key) else all[key] = value }
        override fun getBoolean(key: String, default: Boolean) = all[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { all[key] = value }
        override fun getLong(key: String, default: Long) = all[key] as? Long ?: default
        override fun putLong(key: String, value: Long) { all[key] = value }
        override fun remove(key: String) { all.remove(key) }
        override fun contains(key: String) = key in all
    }

    private object NoProviders : KeyValueStore {
        override fun getString(key: String): String? =
            if (key == "lyrics_provider_order") LyricsProviders.ALL.joinToString(",") { "${it.id}:0" } else null
        override fun putString(key: String, value: String?) = Unit
        override fun getBoolean(key: String, default: Boolean) = default
        override fun putBoolean(key: String, value: Boolean) = Unit
        override fun getLong(key: String, default: Long) = default
        override fun putLong(key: String, value: Long) = Unit
        override fun remove(key: String) = Unit
        override fun contains(key: String) = false
    }
}
