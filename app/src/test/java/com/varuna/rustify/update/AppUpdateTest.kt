package com.varuna.rustify.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    @Test
    fun targetsOfficialMainRepository() {
        assertEquals("PabloSoage/Rustify", AppUpdate.FULL_REPO)
        assertTrue(VerifiedDownload.isTrusted("https://github.com/PabloSoage/Rustify/releases/download/v6.2.0/Rustify-6.2.0-android-arm64-v8a.apk", AppUpdate.FULL_REPO))
        assertFalse(VerifiedDownload.isTrusted("https://github.com/OtherUser/Rustify/releases/download/v6.2.0/a.apk", AppUpdate.FULL_REPO))
    }

    @Test
    fun comparesSemanticAndPrereleaseVersionsCorrectly() {
        assertTrue(AppUpdate.isNewer("v6.1.2-beta", "6.1.1b"))
        assertTrue(AppUpdate.isNewer("v6.1.1", "6.1.1b"))
        assertFalse(AppUpdate.isNewer("v6.1.1-beta", "6.1.1"))
        assertFalse(AppUpdate.isNewer("v5.9.2", "6.1.1b"))
        assertFalse(AppUpdate.isNewer("nightly", "6.1.1b"))
    }

    @Test
    fun selectsMatchingAbiApkAndNeverPicksWearApk() {
        val assets = listOf(
            JSONObject(mapOf("name" to "Rustify-6.2.0-wear-os.apk")),
            JSONObject(mapOf("name" to "Rustify-6.2.0-android-armeabi-v7a.apk")),
            JSONObject(mapOf("name" to "Rustify-6.2.0-android-arm64-v8a.apk")),
            JSONObject(mapOf("name" to "Rustify-6.2.0-windows-x86_64.msi")),
        )
        assertEquals(
            "Rustify-6.2.0-android-arm64-v8a.apk",
            AppUpdate.matchApkAsset(assets, listOf("arm64-v8a", "armeabi-v7a"))?.optString("name"),
        )
        assertEquals(
            "Rustify-6.2.0-android-armeabi-v7a.apk",
            AppUpdate.matchApkAsset(assets, listOf("armeabi-v7a"))?.optString("name"),
        )
        // Device ABI missing and only Wear APK left -> must return null rather than picking watch APK.
        val wearOnly = listOf(JSONObject(mapOf("name" to "Rustify-6.2.0-wear-os.apk")))
        assertNull(AppUpdate.matchApkAsset(wearOnly, listOf("arm64-v8a")))
    }
}
