// shared/src/commonTest/kotlin/com/varuna/rustify/update/UpdateVersionTest.kt
package com.varuna.rustify.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateVersionTest {
    @Test
    fun parsesSemanticAndPrereleaseVersions() {
        val stable = UpdateVersion.parse("v6.1.1")!!
        assertEquals(6, stable.major)
        assertEquals(1, stable.minor)
        assertEquals(1, stable.patch)
        assertFalse(stable.isPrerelease)

        val beta = UpdateVersion.parse("v6.1.1-beta.2")!!
        assertEquals("beta", beta.prereleaseLabel)
        assertEquals(2, beta.prereleaseNumber)
        assertTrue(beta.isPrerelease)

        assertEquals(UpdateVersion.Parsed(5, 1, 0), UpdateVersion.parse("5.1"))
        assertNull(UpdateVersion.parse("nightly"))
        assertNull(UpdateVersion.parse(""))
    }

    @Test
    fun ordersStableAbovePrereleaseAndPreventsDowngrades() {
        assertTrue(UpdateVersion.isNewer("v6.1.1", "6.1.1b"))
        assertTrue(UpdateVersion.isNewer("v6.1.1", "v6.1.1-beta"))
        assertTrue(UpdateVersion.isNewer("v6.1.1-rc.1", "v6.1.1-beta.2"))
        assertTrue(UpdateVersion.isNewer("v6.1.1-beta.2", "v6.1.1-beta.1"))
        assertTrue(UpdateVersion.isNewer("v2.12.10-beta", "2.12.9"))
        assertFalse(UpdateVersion.isNewer("v6.1.1-beta", "6.1.1"))
        // What is installed says "6.1.2b" and its release is tagged "v6.1.2-beta".
        assertFalse(UpdateVersion.isNewer("v6.1.2-beta", "6.1.2b"))
        assertFalse(UpdateVersion.isNewer("6.1.2b", "v6.1.2-beta"))
        assertFalse(UpdateVersion.isNewer("v5.9.2", "6.1.1"))
        assertFalse(UpdateVersion.isNewer("v6.1.1", "6.1.1"))
        assertFalse(UpdateVersion.isNewer("nightly", "6.1.1"))
        assertFalse(UpdateVersion.isNewer("v6.1.1", ""))
    }

    @Test
    fun derivesMonotonicAndroidVersionCodes() {
        assertTrue(UpdateVersion.versionCodeOf("6.1.2b") > UpdateVersion.versionCodeOf("6.1.1b"))
        assertTrue(UpdateVersion.versionCodeOf("6.2.0") > UpdateVersion.versionCodeOf("6.1.9"))
        assertEquals(60101, UpdateVersion.versionCodeOf("6.1.1b"))
    }
}
