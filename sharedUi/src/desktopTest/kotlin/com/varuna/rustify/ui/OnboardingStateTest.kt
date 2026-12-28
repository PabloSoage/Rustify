// sharedUi/src/desktopTest/kotlin/com/varuna/rustify/ui/OnboardingStateTest.kt
package com.varuna.rustify.ui

import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.ui.screens.OnboardingState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class InMemoryPrefs : KeyValueStore {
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

class OnboardingStateTest {
    @Test
    fun showsOnFreshInstallWhenNoProviderIsConnected() {
        val prefs = InMemoryPrefs()
        assertTrue(OnboardingState.shouldShow(prefs, hasSpotifySession = false, hasYtmSession = false))
    }

    @Test
    fun skipsWhenSpotifyOrYtmAlreadyConnectedAndPersists() {
        val spPrefs = InMemoryPrefs()
        assertFalse(OnboardingState.shouldShow(spPrefs, hasSpotifySession = true, hasYtmSession = false))
        assertTrue(spPrefs.getBoolean(OnboardingState.KEY_COMPLETED, false))

        val ytmPrefs = InMemoryPrefs()
        assertFalse(OnboardingState.shouldShow(ytmPrefs, hasSpotifySession = false, hasYtmSession = true))
        assertTrue(ytmPrefs.getBoolean(OnboardingState.KEY_COMPLETED, false))

        val bothPrefs = InMemoryPrefs()
        assertFalse(OnboardingState.shouldShow(bothPrefs, hasSpotifySession = true, hasYtmSession = true))
    }

    @Test
    fun staysDismissedAfterSkipEvenWithoutAccounts() {
        val prefs = InMemoryPrefs()
        assertTrue(OnboardingState.shouldShow(prefs, hasSpotifySession = false, hasYtmSession = false))
        OnboardingState.markCompleted(prefs)
        assertFalse(OnboardingState.shouldShow(prefs, hasSpotifySession = false, hasYtmSession = false))
    }
}
