package com.varuna.rustify.update

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VerifiedDownloadTest {
    @Test
    fun onlyGitHubOverHttpsAndPinnedRepo() {
        assertTrue(VerifiedDownload.isTrusted("https://github.com/PabloSoage/Rustify/releases/download/v1/a.apk", "PabloSoage/Rustify"))
        assertFalse(VerifiedDownload.isTrusted("https://github.com/SomeoneElse/Rustify/releases/download/v1/a.apk", "PabloSoage/Rustify"))
        assertFalse(VerifiedDownload.isTrusted("https://github.com/PabloSoage/Rustify/blob/main/a.apk", "PabloSoage/Rustify"))
        assertTrue(VerifiedDownload.isTrusted("https://release-assets.githubusercontent.com/x?sig=1", "PabloSoage/Rustify"))
        for (no in listOf(
            "http://github.com/a.apk",
            "https://github.com.evil.example/a.apk",
            "https://evil.example/github.com/a.apk",
            "https://github.com@evil.example/a.apk",
            "https://raw.githubusercontent.com/x/y/a.apk",
            "https://github.com:8443/a.apk",
            "file:///a.apk",
            "",
        )) assertFalse(VerifiedDownload.isTrusted(no, "PabloSoage/Rustify"), no)
    }

    @Test
    fun parsesSha256SumsManifest() {
        val h1 = "ab".repeat(32)
        val h2 = "cd".repeat(32)
        val sums = """
            # checksums
            $h1  Rustify-6.1.2-windows-x86_64.msi
            $h2 *out/Rustify-6.1.2-android-arm64-v8a.apk
        """.trimIndent()
        assertEquals(h1, VerifiedDownload.parseSha256Sums(sums, "Rustify-6.1.2-windows-x86_64.msi"))
        assertEquals(h2, VerifiedDownload.parseSha256Sums(sums, "Rustify-6.1.2-android-arm64-v8a.apk"))
        assertNull(VerifiedDownload.parseSha256Sums(sums, "missing.exe"))
    }

    @Test
    fun theDigestIsReadOnlyWhenItIsOne() {
        val hex = "ab".repeat(32)
        assertEquals(hex, VerifiedDownload.sha256Of("sha256:${hex.uppercase()}"))
        assertNull(VerifiedDownload.sha256Of(hex))
        assertNull(VerifiedDownload.sha256Of("sha256:abcd"))
        assertNull(VerifiedDownload.sha256Of("sha512:$hex"))
        assertNull(VerifiedDownload.sha256Of(null))
    }

    @Test
    fun aNameNeverPicksTheFolder() {
        assertEquals("x.apk", VerifiedDownload.safeName("../../files/x.apk", "u"))
        assertEquals("x.msi", VerifiedDownload.safeName("..\\..\\x.msi", "u"))
        assertEquals("u", VerifiedDownload.safeName("..", "u"))
        assertEquals("u", VerifiedDownload.safeName(null, "u"))
        assertEquals("Rustify-5.9.0-linux-x86_64.AppImage", VerifiedDownload.safeName("Rustify-5.9.0-linux-x86_64.AppImage", "u"))
    }

    @Test
    fun whatWentThroughIsWhatIsHashed() {
        val out = ByteArrayOutputStream()
        val progress = ArrayList<Float>()
        val hash = VerifiedDownload.copy("abc".byteInputStream(), out, 3) { progress += it }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash)
        assertEquals("abc", out.toString())
        assertEquals(1f, progress.last())
    }

    @Test
    fun anotherSitesFileIsRefusedAndNothingIsLeft() {
        val dir = Files.createTempDirectory("rustify-update").toFile()
        val target = dir.resolve("a.apk")
        assertFailsWith<VerifiedDownload.Refused> { VerifiedDownload.fetch("https://evil.example/a.apk", "00".repeat(32), 1, target) {} }
        assertEquals(0, dir.listFiles()!!.size)
        dir.delete()
    }
}
