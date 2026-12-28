// sharedUi/src/desktopTest/kotlin/com/varuna/rustify/ui/WindowsAutoUpdaterTest.kt
package com.varuna.rustify.ui

import com.varuna.rustify.platform.KeyValueStore
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class TestPrefs : KeyValueStore {
    private val map = HashMap<String, Any>()
    override fun getString(key: String): String? = map[key] as? String
    override fun putString(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun getInt(key: String, default: Int): Int = map[key] as? Int ?: default
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun getLong(key: String, default: Long): Long = map[key] as? Long ?: default
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun getFloat(key: String, default: Float): Float = map[key] as? Float ?: default
    override fun putFloat(key: String, value: Float) { map[key] = value }
    override fun contains(key: String): Boolean = key in map
    override fun remove(key: String) { map.remove(key) }
}

class WindowsAutoUpdaterTest {
    @Test
    fun detectsSupportedWindowsPackagesOnlyWhenInstalledOrPortable() {
        assertTrue(WindowsAutoUpdater.canAutoInstall(File("Rustify-6.2.0-windows-x86_64.msi"), "Windows 11", "C:\\Rustify\\Rustify.exe", null))
        assertFalse(WindowsAutoUpdater.canAutoInstall(File("Rustify-6.2.0-windows-x86_64-setup.exe"), "Windows 11", "C:\\Rustify\\Rustify.exe", null))
        assertFalse(WindowsAutoUpdater.canAutoInstall(File("Rustify-6.2.0-windows-x86_64-portable.zip"), "Windows 11", "C:\\Rustify\\Rustify.exe", null))
        assertTrue(WindowsAutoUpdater.canAutoInstall(File("Rustify-6.2.0-windows-x86_64-portable.zip"), "Windows 11", "C:\\Rustify\\Rustify.exe", File("C:\\Rustify")))
        assertFalse(WindowsAutoUpdater.canAutoInstall(File("Rustify-6.2.0-windows-x86_64.msi"), "Linux", "/usr/bin/rustify", null))
        assertFalse(WindowsAutoUpdater.canAutoInstall(File("Rustify-6.2.0-windows-x86_64.msi"), "Windows 11", null, null))
    }

    @Test
    fun rejectsZipSlipEntriesAndExtractsValidZipCleanly() {
        val dir = Files.createTempDirectory("rustify-zip-test").toFile()
        try {
            val evilZip = File(dir, "evil.zip")
            ZipOutputStream(FileOutputStream(evilZip)).use { z ->
                z.putNextEntry(ZipEntry("../../outside.txt"))
                z.write("bad".toByteArray())
                z.closeEntry()
            }
            assertFailsWith<Exception> {
                WindowsAutoUpdater.extractZipSafely(evilZip, File(dir, "out-evil"))
            }

            val okZip = File(dir, "ok.zip")
            ZipOutputStream(FileOutputStream(okZip)).use { z ->
                z.putNextEntry(ZipEntry("Rustify/Rustify.exe"))
                z.write("ok".toByteArray())
                z.closeEntry()
            }
            val dest = File(dir, "out-ok")
            WindowsAutoUpdater.extractZipSafely(okZip, dest)
            val payload = WindowsAutoUpdater.resolvePortablePayloadDir(dest)
            assertTrue(File(payload, "Rustify.exe").isFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The script itself, on a folder with a space and an accent; the "program" opens and closes. */
    private fun swap(newHasProgram: Boolean, check: (root: File, backup: File, error: File) -> Unit) {
        val system = System.getenv("SystemRoot")?.takeIf { WindowsAutoUpdater.isWindows() } ?: return
        val dir = Files.createTempDirectory("rustify canción").toFile()
        try {
            val quiet = File(system, "System32\\rundll32.exe")
            val (root, staging) = File(dir, "Mi Rustify") to File(dir, "Mi Rustify.update-staging")
            val program = File(root, "Rustify.exe")
            for ((path, text) in listOf("version" to "old", "data/settings" to "mine", "cache/song" to "kept", "portable" to "")) {
                File(root, path).apply { parentFile.mkdirs() }.writeText(text)
            }
            quiet.copyTo(program)
            File(staging, "Rustify/version").apply { parentFile.mkdirs() }.writeText("new")
            if (newHasProgram) quiet.copyTo(File(staging, "Rustify/Rustify.exe"))
            val error = File(dir, "error.txt")
            val script = File(dir, "swap.ps1")
            // No process has this id: they are multiples of four.
            script.writeText("\uFEFF" + WindowsAutoUpdater.buildPortableSwapScript(3L, root, File(staging, "Rustify"), staging, program.path, error))
            val shell = File(system, "System32\\WindowsPowerShell\\v1.0\\powershell.exe").path
            val done = ProcessBuilder(shell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.path)
                .directory(dir).redirectErrorStream(true).start()
            val said = done.inputStream.bufferedReader().readText()
            assertEquals(0, done.waitFor(), said)
            assertFalse(staging.exists())
            check(root, File(dir, "Mi Rustify.backup"), error)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aPortableCopyChangesPlacesAndKeepsWhatIsThePersons() = swap(newHasProgram = true) { root, backup, error ->
        assertFalse(error.exists(), "said: ${error.takeIf { it.exists() }?.readText()}")
        assertEquals("new", File(root, "version").readText())
        assertEquals("mine", File(root, "data/settings").readText())
        assertEquals("kept", File(root, "cache/song").readText())
        assertTrue(File(root, "portable").isFile)
        assertFalse(backup.exists())
    }

    @Test
    fun aPortableUpdateThatFailsLeavesEverythingAsItWas() = swap(newHasProgram = false) { root, backup, error ->
        assertTrue(error.readText().contains("no program"))
        assertEquals("old", File(root, "version").readText())
        assertEquals("mine", File(root, "data/settings").readText())
        assertFalse(backup.exists())
    }

    @Test
    fun theInstallerIsNamedWithItsSpaces() {
        val msi = File("C:\\Users\\Ana Gómez\\Rustify.msi")
        val script = WindowsAutoUpdater.buildMsiScript(3L, msi, "C:\\R\\Rustify.exe", File("C:\\l o g.txt"), File("C:\\e.txt"))
        assertTrue(script.contains("/i \"${msi.absolutePath}\" /passive"), script)
    }

    @Test
    fun postUpdateOutcomeReportsSuccessOrFailureOnceAndClearsState() {
        val dir = Files.createTempDirectory("rustify-outcome-test").toFile()
        try {
            val prefs = TestPrefs()
            prefs.putString("update_pending_target_version", "v6.2.0")
            prefs.putString("update_pending_from_version", "6.1.1")
            val ok = WindowsAutoUpdater.consumePostUpdateOutcome("6.2.0", prefs, dir)
            val succeeded = assertIs<WindowsAutoUpdater.PostUpdateOutcome.Succeeded>(ok)
            assertEquals("6.1.1", succeeded.fromVersion)
            assertEquals("6.2.0", succeeded.toVersion)
            assertNull(WindowsAutoUpdater.consumePostUpdateOutcome("6.2.0", prefs, dir))

            prefs.putString("update_pending_target_version", "v6.2.0")
            prefs.putString("update_pending_from_version", "6.1.1")
            File(dir, "last_update_error.txt").writeText("Windows Installer exited with code 1603")
            val fail = WindowsAutoUpdater.consumePostUpdateOutcome("6.1.1", prefs, dir)
            val failed = assertIs<WindowsAutoUpdater.PostUpdateOutcome.Failed>(fail)
            assertTrue(failed.detail.contains("1603"))
            assertFalse(File(dir, "last_update_error.txt").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
