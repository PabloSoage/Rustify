package com.varuna.rustify.player

import android.content.Context
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.readTextOrNull
import com.varuna.rustify.ui.writeTextAtomically
import com.varuna.rustify.util.LatestWrite
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * The addresses songs were found at, by track, kept on disk: an address is good for some hours, and finding it again is
 * seconds. Each with its own end. Until 6.0 they had one date between them, renewed by every song played, so an old one
 * could be tried a day later and only then found dead.
 */
internal class StreamUrls(private val context: Context, scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis) {
    private class Kept(val url: String, val until: Long)

    private val kept = ConcurrentHashMap<String, Kept>()

    /** Ends said before the address was kept: the chain answers both, and the player keeps the address once it plays. */
    private val ends = ConcurrentHashMap<String, Long>()
    private val file get() = context.filesDir.child(FILE)
    private val save = LatestWrite(scope, FILE) { write() }

    operator fun get(trackId: String): String? = kept[trackId]?.url

    /** True when an address of [trackId] is known to be past its end, wherever it is held. */
    fun expired(trackId: String): Boolean = (ends[trackId] ?: kept[trackId]?.until)?.let { now() >= it } == true

    fun endsAt(trackId: String, epochMs: Long) {
        ends[trackId] = epochMs
    }

    fun put(trackId: String, url: String) {
        kept[trackId] = Kept(url, ends[trackId] ?: endOf(url) ?: (now() + LASTS_MS))
        if (kept.size > MOST) kept.entries.sortedBy { it.value.until }.take(MOST / 4).forEach { forgetHere(it.key) }
        save.save()
    }

    fun remove(trackId: String) {
        forgetHere(trackId)
        // Where they were before there was a file.
        context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE).edit().remove("cached_url_$trackId").apply()
        save.save()
    }

    private fun forgetHere(trackId: String) {
        kept.remove(trackId)
        ends.remove(trackId)
    }

    /** From the disk, without what has ended. */
    fun load() {
        try {
            val all = JSONObject(file.readTextOrNull() ?: return).optJSONObject("byTrack") ?: return
            for (id in all.keys()) {
                val one = all.getJSONObject(id)
                val until = one.getLong("until")
                if (until > now()) kept.putIfAbsent(id, Kept(one.getString("url"), until))
            }
        } catch (e: Exception) {
            android.util.Log.w("StreamUrls", "the kept addresses could not be read", e)
        }
    }

    private fun write() {
        val all = JSONObject()
        for ((id, one) in kept) if (one.until > now()) all.put(id, JSONObject().put("url", one.url).put("until", one.until))
        file.writeTextAtomically(JSONObject().put("byTrack", all).toString())
    }

    companion object {
        private const val FILE = "stream_url_cache.json"
        private const val MOST = 200

        /** What is given to one that does not say; YouTube's last about six. */
        private const val LASTS_MS = 5 * 60 * 60_000L

        /** YouTube writes the end into the address. */
        internal fun endOf(url: String): Long? = Regex("[?&/]expire[=/](\\d{9,11})").find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000)
    }
}
