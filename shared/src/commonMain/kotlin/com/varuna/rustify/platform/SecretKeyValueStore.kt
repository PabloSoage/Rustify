// shared/src/commonMain/kotlin/com/varuna/rustify/platform/SecretKeyValueStore.kt
package com.varuna.rustify.platform

import com.varuna.rustify.spotify.SpotifyLibrary
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked

/**
 * Where a phone keeps its secrets. On iOS the Keychain, implemented in Swift
 * (`iosApp/Sources/KeychainStore.swift`) and handed to `IosController` at launch: the Security
 * framework's calls take and answer `CFDictionary`, which is plain Swift and a page of bridging from
 * Kotlin. On Android `KeystoreSecrets`: values sealed with a key that never leaves the Keystore.
 *
 * None of these throw — a Swift implementation cannot throw into Kotlin. A failure reads as "not
 * there" ([secretFor]) or `false` ([storeSecret], [removeSecret]), and the caller falls back.
 */
interface SecretStorage {
    /** The value under [key]; null when there is none or it cannot be read. */
    fun secretFor(key: String): String?

    /** Stores [value] under [key], replacing what was there; true when it was stored. */
    fun storeSecret(key: String, value: String): Boolean

    /** True when [key] is gone afterwards, including when it was never there. */
    fun removeSecret(key: String): Boolean
}

/**
 * [under], asked once: every secret there is at the first question ([readAll]), and from memory after. A Keychain
 * question is a trip to another process, and the settings asked two dozen of them, most for what is not there.
 * While [readAll] cannot answer (null: the phone has not been unlocked yet), each is asked for as before.
 */
class RememberedSecrets(private val under: SecretStorage, private val readAll: () -> Map<String, String>?) : SecretStorage {
    private val lock = Lock()
    private var known: MutableMap<String, String>? = null

    private fun known(): MutableMap<String, String>? = known ?: readAll()?.toMutableMap()?.also { known = it }

    override fun secretFor(key: String): String? = lock.locked { known()?.let { return@locked it[key] } ?: under.secretFor(key) }

    override fun storeSecret(key: String, value: String): Boolean = lock.locked {
        if (known()?.get(key) == value) return@locked true
        under.storeSecret(key, value).also { if (it) known?.put(key, value) }
    }

    override fun removeSecret(key: String): Boolean = lock.locked { under.removeSecret(key).also { if (it) known?.remove(key) } }
}

/**
 * A [KeyValueStore] that keeps [secretKeys] in [secrets] and everything else in [plain]. The phones'
 * twin of the desktop's `SecureKeyValueStore`: callers ask it for a key like any other.
 *
 * A secret is in [plain] only when it was written there before [secrets] was used, or when [secrets]
 * refused a write; either way [plain] holds the newest copy. So on creation every such secret is moved
 * over and removed from [plain] — the first run after an update moves the session, and nobody signs in
 * again — and until a move succeeds, reads fall back to [plain].
 */
class SecretKeyValueStore(
    private val secretKeys: Set<String>,
    private val secrets: SecretStorage,
    private val plain: KeyValueStore,
) : KeyValueStore by plain {

    init {
        for (key in secretKeys) {
            val legacy = plain.getString(key) ?: continue
            if (secrets.storeSecret(key, legacy)) {
                plain.remove(key)
            } else {
                Log.w(TAG, "$key was refused; it stays in plain preferences for now")
            }
        }
    }

    override fun getString(key: String): String? {
        if (key !in secretKeys) return plain.getString(key)
        // Plain first: when it has one, it is because the newest write was refused.
        return plain.getString(key) ?: secrets.secretFor(key)
    }

    override fun putString(key: String, value: String?) {
        if (key !in secretKeys) return plain.putString(key, value)
        if (value == null) {
            remove(key)
        } else if (secrets.storeSecret(key, value)) {
            plain.remove(key)
        } else {
            Log.w(TAG, "$key was refused; kept in plain preferences")
            plain.putString(key, value)
        }
    }

    override fun remove(key: String) {
        if (key in secretKeys && !secrets.removeSecret(key)) Log.w(TAG, "could not remove $key")
        plain.remove(key)
    }

    override fun contains(key: String): Boolean =
        if (key in secretKeys) getString(key) != null else plain.contains(key)

    companion object {
        private const val TAG = "SecretKeyValueStore"

        /** In `rustify_spotify_prefs`: the cookie, which is the whole account, and its token. */
        val SPOTIFY_SECRETS: Set<String> = setOf(SpotifyLibrary.KEY_SP_DC, SpotifyLibrary.KEY_ACCESS_TOKEN)

        /**
         * In `rustify_settings`: what signs in to Drive, YouTube Music, Deezer, the user's own server,
         * Last.fm and ListenBrainz; what opens the Drive copy; and the keys of the services paid for by
         * use (the DJ's, the maps').
         */
        val SETTINGS_SECRETS: Set<String> = setOf(
            "drive_oauth_refresh", "drive_oauth_access", "drive_appauth_state",
            "drive_backup_key", "devices_key", "friends_key", "ytm_account_cookie",
            "dz_arl", "dz_arl_working", "subsonic_password",
            "lastfm_api_key", "lastfm_secret", "lastfm_session", "listenbrainz_token",
            "dj_api_key", "dj_custom_providers", "dj_voice_cloud_key",
            "travel_maptiler_key", "travel_geocoding_api_key",
            "setlistfm_api_key", "kids_pin", "my_server_session", "dav_password", "home_password",
            NetworkProxy.PASSWORD,
        )
    }
}
