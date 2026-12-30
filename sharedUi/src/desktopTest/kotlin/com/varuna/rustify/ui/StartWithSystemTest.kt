package com.varuna.rustify.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StartWithSystemTest {
    private val home = File("build/tmp/start").also { it.deleteRecursively(); it.mkdirs() }.absoluteFile
    private fun system(os: String) = StartWithSystem(os, home, { null }) { null }

    @Test
    fun `it is on until it is turned off on every system`() {
        for (os in listOf("Mac OS X", "Linux")) {
            val start = system(os)
            assertFalse(start.now().on, os)
            assertTrue(start.set("/opt/Rustify & co/rustify", on = true, hidden = true))
            assertTrue(start.now().let { it.on && it.hidden }, os)
            assertTrue(start.set("/opt/rustify", on = true, hidden = false))
            assertTrue(start.now().let { it.on && !it.hidden }, os)
            assertTrue(start.set("/opt/rustify", on = false, hidden = false))
            assertFalse(start.now().on, os)
        }
    }

    @Test
    fun `a path that would have to be escaped is refused`() {
        assertNull(system("Linux").contents("/opt/\$(rm)/rustify", false))
        assertTrue("&amp; co" in system("Mac OS X").contents("/opt/a & co", false)!!)
    }

    @Test
    fun `windows is told in a file, and asked back`() {
        val asked = mutableListOf<List<String>>()
        var said: Pair<Int, String> = 0 to """    Rustify    REG_SZ    "C:\Program Files\Rustify\Rustify.exe" --hidden"""
        val start = StartWithSystem("Windows 11", home, { null }) { asked += it; said }
        assertEquals(StartWithSystem.Now(on = true, hidden = true), start.now())
        said = 1 to "ERROR"
        assertEquals(StartWithSystem.Now(on = false, hidden = false), start.now())
        assertEquals("query", asked.last()[1])
        val written = start.contents("C:\\Mí música\\Rustify.exe", true)!!
        assertTrue("\"Rustify\"=\"\\\"C:\\\\Mí música\\\\Rustify.exe\\\" --hidden\"\r\n" in written, written)
        assertTrue("\"Rustify\"=-" in start.contents("C:\\r.exe", false, on = false)!!)
    }

    /** The registry for real, only on a computer that is thrown away afterwards. */
    @Test
    fun `windows keeps it and lets go of it`() {
        if (!System.getProperty("os.name").startsWith("Windows") || System.getenv("GITHUB_ACTIONS") == null) return
        val start = StartWithSystem.here()
        assertTrue(start.set("C:\\Mí música\\Rustify.exe", on = true, hidden = true))
        assertEquals(StartWithSystem.Now(on = true, hidden = true), start.now())
        assertTrue(start.set("C:\\r.exe", on = false, hidden = false))
        assertFalse(start.now().on)
    }
}
