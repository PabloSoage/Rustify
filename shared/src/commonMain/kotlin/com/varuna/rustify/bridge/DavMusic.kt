// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/DavMusic.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

/**
 * One's music in a WebDAV folder (Nextcloud, a NAS): part of the local library, read and played by the core
 * (`core_engine/src/dav.rs`). Its songs are `local:dav:` and their path from that folder, so a new address or password
 * leaves lists and favourites as they are.
 */
object DavMusic {
    const val ADDRESS = "dav_address"
    const val USER = "dav_user"
    /** Among `SETTINGS_SECRETS`. */
    const val PASSWORD = "dav_password"
    const val SCHEME = "dav:"

    /** What the folder view calls it, next to this device's own folders. */
    const val FOLDER = "WebDAV"

    @Serializable
    data class Door(val base: String, val user: String = "", val password: String = "")

    @Serializable
    data class Song(val path: String, val stamp: String = "", val tags: LocalTags? = null)

    /** Set where the app starts: whoever opens a song has only its id. */
    @Volatile
    var prefs: KeyValueStore? = null

    fun door(from: KeyValueStore? = prefs): Door? {
        val base = from?.getString(ADDRESS).orEmpty().ifBlank { return null }
        return Door(base, from?.getString(USER).orEmpty(), from?.getString(PASSWORD).orEmpty())
    }

    fun keep(to: KeyValueStore, door: Door?) {
        to.putString(ADDRESS, door?.base)
        to.putString(USER, door?.user)
        to.putString(PASSWORD, door?.password)
    }

    /** `cloud.example/dav` is taken as https; null when it is no address of the web. */
    fun address(typed: String): String? {
        val text = typed.trim().trimEnd('/')
        val whole = if ("://" in text) text else "https://$text"
        val rest = whole.substringAfter("://")
        val host = rest.substringBefore('/')
        return whole.takeIf { (it.startsWith("https://") || it.startsWith("http://")) && host.substringBefore(':').isNotEmpty() && !host.endsWith(':') && ' ' !in rest && '@' !in host }
    }

    fun idOf(path: String): String = TrackRef.PREFIX_LOCAL + SCHEME + path
    fun isHere(uri: String?): Boolean = uri?.startsWith(SCHEME) == true

    /** The address a player opens for a `local:` song's [uri]: of this device's own server for one of the folder's, [uri] itself for a file. */
    suspend fun playable(uri: String): String? {
        if (!isHere(uri)) return uri
        val door = door() ?: return null
        if (!LocalStreamServer.ensureStarted()) return null
        return try {
            CoreRequests.davOpen(door, uri.removePrefix(SCHEME))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("DavMusic", "could not open a song", e)
            null
        }
    }
}
