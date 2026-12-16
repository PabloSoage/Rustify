package com.varuna.rustify.audio

import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked

/**
 * Backends whose stream the player was refused, so the chain stops handing them out.
 *
 * A backend can *resolve* perfectly and still give a URL that the CDN then refuses to serve: the
 * answer is a 403 from googlevideo, not an error from the backend. That is what InnerTube did on two
 * devices in December 2026 while the emulator on the same network played the same songs. The player
 * read the 403 as "URL expired", asked the chain again, and the chain asked InnerTube first again,
 * because InnerTube had answered: a fresh URL, the same 403, until the retries ran out and the song
 * failed with "Source error". yt-dlp, the next backend in line, was never asked.
 *
 * Two memories, both short-lived, since a refusal is a state YouTube is in, not a fact about the backend:
 *  - **per track**: the backend that was refused for a song is skipped for that song for
 *    [TRACK_TTL_MS];
 *  - **per backend**: refused on [BENCH_AFTER] different songs within [WINDOW_MS], it is skipped for
 *    every song for [BENCH_MS], so the next song does not spend its own retries finding out.
 *
 * Before either, the backend gets one chance to repair itself ([shouldRefresh],
 * [AudioSourceProvider.refreshAfterRefusal]): what was refused on the tablet was the state of an old
 * install, and a fresh visitor id may be all it needs. The chance is spent per backend, not per song,
 * and comes back after [WINDOW_MS] or once one of its streams plays.
 *
 * The chain never skips its way to nothing: if every backend is excluded it asks them all (see
 * [AudioSourceChain]).
 */
class StreamRefusals(private val now: () -> Long = ::currentTimeMillis) {

    private val lock = Lock()
    private val byTrack = HashMap<String, Pair<String, Long>>()
    private val recent = HashMap<String, MutableList<Pair<String, Long>>>()
    private val benchedUntil = HashMap<String, Long>()

    private val refreshedAt = HashMap<String, Long>()

    /**
     * Whether [providerId] should refresh its state and be asked once more instead of being
     * skipped: true for its first refusal in [WINDOW_MS]. Marks the refresh as spent.
     */
    fun shouldRefresh(providerId: String): Boolean = lock.locked {
        val t = now()
        val last = refreshedAt[providerId]
        if (last != null && t - last < WINDOW_MS) return@locked false
        refreshedAt[providerId] = t
        true
    }

    /** The player was refused [providerId]'s stream for [trackId]. */
    fun report(trackId: String, providerId: String): Unit = lock.locked {
        val t = now()
        byTrack[trackId] = providerId to t
        val list = recent.getOrPut(providerId) { mutableListOf() }
        list.removeAll { (id, at) -> id == trackId || t - at > WINDOW_MS }
        list += trackId to t
        if (list.size >= BENCH_AFTER) benchedUntil[providerId] = t + BENCH_MS
    }

    /** Backends not to ask for [trackId] right now. */
    fun excludedFor(trackId: String): Set<String> = lock.locked {
        val t = now()
        val out = HashSet<String>()
        byTrack[trackId]?.let { (id, at) -> if (t - at < TRACK_TTL_MS) out += id else byTrack.remove(trackId) }
        benchedUntil.entries.removeAll { it.value <= t }
        out += benchedUntil.keys
        out
    }

    /** [providerId] served a stream that played: whatever was refusing it has stopped. */
    fun played(providerId: String): Unit = lock.locked {
        recent.remove(providerId)
        benchedUntil.remove(providerId)
        refreshedAt.remove(providerId)
    }

    companion object {
        const val TRACK_TTL_MS = 30 * 60_000L
        const val WINDOW_MS = 10 * 60_000L
        const val BENCH_AFTER = 2
        const val BENCH_MS = 30 * 60_000L
    }
}
