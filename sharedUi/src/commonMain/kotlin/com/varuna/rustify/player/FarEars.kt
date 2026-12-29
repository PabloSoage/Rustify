// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/FarEars.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.SessionAsk
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.studio.Taken
import com.varuna.rustify.sync.MyServer
import kotlin.coroutines.cancellation.CancellationException

/**
 * The person's own server hears the songs, and what it cannot, or while it does not answer, this device does with the ears it
 * has ([near]). Not over a connection that is paid for: the song itself is sent.
 */
class FarEars(
    private val near: Ears,
    private val place: () -> MyServer.Place?,
    private val now: () -> Long = ::currentTimeMillis,
) : Ears by near {
    constructor(near: Ears, prefs: KeyValueStore) : this(near, { if (MyServer.hears(prefs)) MyServer.place(prefs) else null })

    /** The songs whose voice it could not take out. */
    private val refused = mutableSetOf<String>()
    private var failed = 0
    private var restsUntil = 0L

    private fun there(): MyServer.Place? = if (SongInsights.metered() || now() < restsUntil) null else place()

    override suspend fun listen(trackId: String, url: String): SongInsight? {
        val place = there() ?: return near.listen(trackId, url)
        SongInsights.of(trackId)?.let { if (it.sound != null && it.meter != null) return it }
        return tried("farListen") { near.readable(trackId, url) { CoreRequests.farListen(place.address, place.session, trackId, it) } to true }
            ?.first ?: near.listen(trackId, url)
    }

    override suspend fun takeVoice(dir: String, trackId: String, url: String, parts: Boolean) {
        there()?.takeIf { trackId !in refused }?.let { place ->
            if (tried("farVoice") { near.readable(trackId, url) { CoreRequests.farVoice(place.address, place.session, dir, trackId, it, parts) } } != null) return
            refused += trackId
        }
        near.takeVoice(dir, trackId, url, parts)
    }

    override fun elsewhere(trackId: String): Boolean = trackId !in refused && there() != null

    override fun another(trackId: String): Boolean = elsewhere(trackId) && refused.add(trackId)

    private suspend fun <T> tried(what: String, ask: suspend () -> T): T? = try {
        ask().also { failed = 0 }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("FarEars", "$what: ${e.message}")
        // Switched off, or one is not at home: it is left alone for a while.
        if (++failed >= FAILS) { failed = 0; restsUntil = now() + REST_MS }
        null
    }

    private companion object {
        const val FAILS = 3
        const val REST_MS = 10 * 60_000L
    }
}
