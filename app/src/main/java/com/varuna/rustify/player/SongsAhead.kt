package com.varuna.rustify.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * The songs that come next, each found once: a change of the queue drops those that are no longer near and keeps the
 * rest, and a song played while it is being looked for waits for that search and starts no other.
 *
 * Called from one thread.
 */
internal class SongsAhead(private val scope: CoroutineScope, private val host: Host) {
    interface Host {
        /** Where [id] sounds from; null when it could not be found or needs no address. */
        suspend fun find(id: String): String?

        /** [id] sounds off the device, or its address is kept and still good. */
        suspend fun needsNothing(id: String): Boolean

        /** The address of [id] has ended. */
        fun ended(id: String): Boolean

        /** [id] is known, or needs nothing: its first seconds may be brought. */
        suspend fun found(id: String, url: String?)
    }

    private val urls = ConcurrentHashMap<String, String>()
    private val searches = HashMap<String, Deferred<String?>>()
    private var walk: Job? = null
    private var following: List<String> = emptyList()

    operator fun get(id: String): String? = urls[id]?.takeUnless { host.ended(id) }

    fun forget(id: String) {
        urls.remove(id)
        searches.remove(id)?.cancel()
    }

    /** From now on [near] come next, the first the nearest; [playing] is not touched while it is being looked for. */
    fun follow(near: List<String>, playing: String?) {
        // Playing again asks for the same ones, and what is under way for them goes on.
        if (near == following && walk?.isActive == true) return
        following = near
        urls.keys.retainAll { it in near || it == playing }
        for (id in searches.keys.toList()) if (id !in near && id != playing) searches.remove(id)?.cancel()
        walk?.cancel()
        // One after another: the nearest first, and never a burst of requests at a provider.
        walk = scope.launch {
            for (id in near) {
                val url = when {
                    this@SongsAhead[id] != null -> this@SongsAhead[id]
                    host.needsNothing(id) -> null
                    else -> search(id).await()
                }
                host.found(id, url)
            }
        }
    }

    /** Waits for the search of [id] that is under way, if there is one. */
    suspend fun wait(id: String) {
        searches[id]?.join()
    }

    // Not a child of the walk: that one starts again with every change of the queue.
    private fun search(id: String): Deferred<String?> = searches.getOrPut(id) {
        // Started once it is in the map: it may end at once, and it takes itself out.
        scope.async(start = CoroutineStart.LAZY) {
            try {
                host.find(id)?.also { urls[id] = it }
            } finally {
                // Under another search of the same song this one was already taken out.
                if (searches[id] === coroutineContext[Job]) searches.remove(id)
            }
        }
    }.also { it.start() }
}
