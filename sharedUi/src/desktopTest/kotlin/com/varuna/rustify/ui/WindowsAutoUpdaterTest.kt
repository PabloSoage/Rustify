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
        assertTrue(WindowsAutoUpdater.canAutoInstall(File("Rustify-6.2.0-windows-x86_64-setup.exe"), "Windows 11", "C:\\Rustify\\Rustify.exe", null))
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

    @Test
    fun portableSwapScriptPreservesUserDataAndIncludesRollback() {
        val script = WindowsAutoUpdater.buildPortableSwapScript(
            pid = 4242L,
            portableRoot = File("C:\\Apps\\Rustify"),
            payloadDir = File("C:\\Apps\\Rustify.update-staging\\Rustify"),
            stagingDir = File("C:\\Apps\\Rustify.update-staging"),
            launcher = "C:\\Apps\\Rustify\\Rustify.exe",
            errorFile = File("C:\\Temp\\last_update_error.txt"),
        )
        assertTrue(script.contains("Move-Item -LiteralPath \$root -Destination \$backup"))
        assertTrue(script.contains("Join-Path \$backup 'data'"))
        assertTrue(script.contains("Move-Item -LiteralPath \$backup -Destination \$root"))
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
