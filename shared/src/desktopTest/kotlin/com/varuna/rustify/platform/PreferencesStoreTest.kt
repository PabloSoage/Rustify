package com.varuna.rustify.platform

import java.nio.file.Files
import java.util.prefs.Preferences
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreferencesStoreTest {
    private val node = Preferences.userRoot().node("com/varuna/rustify/test-${System.nanoTime()}")
    private val dir = Files.createTempDirectory("rustify-prefs").toFile()
    private val store = PreferencesStore(node, FileStore(dir))

    @AfterTest
    fun clean() {
        node.removeNode()
        dir.deleteRecursively()
    }

    @Test
    fun `a value past what the registry takes is kept and read back`() {
        val long = "x".repeat(Preferences.MAX_VALUE_LENGTH + 1)
        store.putString("recent", "short")
        store.putString("recent", long)
        assertEquals(long, store.getString("recent"))
        assertTrue(store.contains("recent"))
        assertEquals(long, PreferencesStore(node, FileStore(dir)).getString("recent"))
    }

    @Test
    fun `the last one written is the one read whatever its size`() {
        store.putString("recent", "y".repeat(20_000))
        store.putString("recent", "short")
        assertEquals("short", store.getString("recent"))
        store.putString("recent", "z".repeat(20_000))
        store.remove("recent")
        assertNull(store.getString("recent"))
        assertFalse(store.contains("recent"))
    }

    @Test
    fun `switches and numbers are read as they were`() {
        store.putBoolean("on", true)
        store.putLong("count", 7)
        assertTrue(store.getBoolean("on", false))
        assertEquals(7, store.getLong("count", 0))
    }
}
