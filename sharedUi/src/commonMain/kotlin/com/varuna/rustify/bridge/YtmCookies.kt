// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/YtmCookies.kt
package com.varuna.rustify.bridge

/**
 * The cookies of a finished sign-in to YouTube Music, as one `Cookie` header.
 *
 * The core signs each request with `SAPISID`, or `__Secure-3PAPISID`, which is the same value under the
 * name browsers keep in a third-party context. Some accounts come back to music.youtube.com signed in with
 * neither on youtube.com, only on google.com, and the sign-in used to wait there for ever.
 * `rustify-login` (`desktopApp/login/src/main.rs`) and the core's `youtube::account::normalise` do the same.
 */
object YtmCookies {
    private val KEYS = listOf("SAPISID", "__Secure-3PAPISID")
    private val SESSION = listOf("LOGIN_INFO", "SID", "__Secure-3PSID", "__Secure-1PSID")

    /** [site] (youtube.com's), completed from [google]'s when only the key is missing; null while not signed in. */
    fun whole(site: String, google: String?): String? {
        val names = pairs(site)
        if (KEYS.any { it in names }) return site
        if (SESSION.none { it in names }) return null
        val theirs = pairs(google.orEmpty())
        val key = KEYS.firstNotNullOfOrNull { theirs[it] } ?: return null
        return "$site; __Secure-3PAPISID=$key"
    }

    private fun pairs(header: String): Map<String, String> = header.split(';').mapNotNull { pair ->
        val name = pair.substringBefore('=', "").trim()
        val value = pair.substringAfter('=', "").trim()
        if (name.isEmpty() || value.isEmpty()) null else name to value
    }.toMap()
}
