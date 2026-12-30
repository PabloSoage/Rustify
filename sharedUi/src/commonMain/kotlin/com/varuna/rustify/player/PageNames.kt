package com.varuna.rustify.player

import com.varuna.rustify.bridge.SpotifyImage

/**
 * The name and cover of the lists whose page was opened without them, as a link does: the page learns them from Spotify and says so
 * here, and what plays from it is not left without a name in "recent" and "where you left off".
 */
object PageNames {
    private val known = mutableMapOf<ContextRef, Pair<String, String>>()

    /** Called by the page, on the main thread. */
    fun tell(page: ContextRef, name: String?, images: List<SpotifyImage>?) {
        if (!name.isNullOrBlank()) known[page] = name to images?.firstOrNull()?.url.orEmpty()
    }

    fun context(page: ContextRef, name: String, images: List<SpotifyImage>): PlaybackContext {
        val (learnt, cover) = known[page] ?: ("" to "")
        return PlaybackContext(page.wire, name.ifBlank { learnt }, imageUrl = images.firstOrNull()?.url ?: cover)
    }
}
