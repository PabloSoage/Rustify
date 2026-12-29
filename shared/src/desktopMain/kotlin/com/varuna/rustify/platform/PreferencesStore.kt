// shared/src/desktopMain/kotlin/com/varuna/rustify/platform/PreferencesStore.kt
package com.varuna.rustify.platform

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.merge
import java.util.prefs.PreferenceChangeListener
import java.util.prefs.Preferences

/**
 * [KeyValueStore] over `java.util.prefs`: the registry on Windows, `~/.java/.userPrefs` on Linux,
 * a plist on macOS. Preferences refuses a value over 8 KiB by throwing, and the app went down with a list of recent
 * searches that had grown past it (issue #11): what does not fit goes to a file of [long], and comes back when it does.
 */
class PreferencesStore(
    private val node: Preferences = Preferences.userRoot().node("com/varuna/rustify"),
    private val long: KeyValueStore,
) : KeyValueStore {
    override fun getString(key: String): String? = long.getString(key) ?: node.get(key, null)

    override fun putString(key: String, value: String?) {
        if (value == null) return remove(key)
        if (value.length > Preferences.MAX_VALUE_LENGTH || '\u0000' in value) {
            long.putString(key, value)
            node.remove(key)
        } else {
            node.put(key, value)
            // Read first, so it must not outlive the one that replaces it.
            if (long.contains(key)) long.remove(key)
        }
        node.flush()
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = node.getBoolean(key, default)

    override fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())

    override fun getLong(key: String, default: Long): Long = node.getLong(key, default)

    override fun putLong(key: String, value: Long) = putString(key, value.toString())

    override fun remove(key: String) {
        if (long.contains(key)) long.remove(key)
        node.remove(key)
        node.flush()
    }

    override fun contains(key: String): Boolean = long.contains(key) || node.get(key, null) != null

    // java.util.prefs tells listeners on its own event thread, after the write.
    override fun changes(key: String): Flow<Unit> = merge(
        long.changes(key),
        callbackFlow {
            val listener = PreferenceChangeListener { if (it.key == key) trySend(Unit) }
            node.addPreferenceChangeListener(listener)
            awaitClose { node.removePreferenceChangeListener(listener) }
        },
    )
}
