package com.varuna.rustify.player

import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.bridge.FullTrack
import kotlinx.coroutines.flow.MutableStateFlow
import com.varuna.rustify.util.Lock
import com.varuna.rustify.util.locked
import com.varuna.rustify.util.optLong
import com.varuna.rustify.util.optObject
import com.varuna.rustify.util.optString
import com.varuna.rustify.util.optStringOrNull
import com.varuna.rustify.util.parseArray
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile

/**
 * Songs and artists the user never wants to hear (`23` §2; Spotube 6 calls it the blacklist).
 *
 * A blocked one is never added by the radio, and the queue steps over it when it moves on by
 * itself or with next/previous. Choosing it by hand still plays it: the user asked for that one
 * song, and a tap that does nothing would look like a bug.
 *
 * Kept with the name beside the id, so the list in Settings can say what it holds without a
 * request per row.
 */
object Blocklist {
    private const val KEY_TRACKS = "blocklist_tracks"
    private const val KEY_ARTISTS = "blocklist_artists"
    private const val KEY_RESTING = "blocklist_resting"
    private const val KEY_EXPLICIT = "blocklist_explicit"
    private const val KEY_FEWER = "blocklist_fewer"
    const val REST_DAYS = 30

    /** [until] is when a song that rests comes back, ms since the epoch; 0 for one blocked for good. */
    data class Entry(val id: String, val name: String, val detail: String = "", val until: Long = 0)

    data class Lists(
        val tracks: List<Entry> = emptyList(), val artists: List<Entry> = emptyList(), val resting: List<Entry> = emptyList(),
        val noExplicit: Boolean = false,
        /** Artists whose music is said to be made by a machine; empty unless the person wants them out ([AiArtists]). */
        val ai: Set<String> = emptySet(),
        /** Artists that are not to be chosen for somebody for a while; asked for, they play. By [artistKey]: each service has its own ids. */
        val fewer: List<Entry> = emptyList(),
    ) {
        private val fewerKeys = fewer.associate { it.id to it.until }

        /** Of songs that nobody asked for one by one, the ones that may be played. */
        fun choose(songs: List<FullTrack>, now: Long = currentTimeMillis()): List<FullTrack> =
            songs.filterNot { t -> blocks(t) || t.artists.any { (fewerKeys[artistKey(it.name)] ?: 0) > now } }

        private val restingIds = resting.associate { it.id to it.until }
        private val trackIds = tracks.mapTo(HashSet()) { it.id }
        private val artistIds = artists.mapTo(HashSet()) { it.id }

        fun blocksTrack(id: String?) = id != null && id in trackIds
        fun blocksArtist(id: String?) = id != null && id in artistIds

        /** Blocked itself, or by any of its artists. */
        fun blocks(trackId: String?, artistIds: List<String>): Boolean =
            blocksTrack(trackId) || artistIds.any { blocksArtist(it) }

        fun rests(id: String?, now: Long = currentTimeMillis()): Boolean = id != null && (restingIds[id] ?: 0) > now

        fun blocks(track: FullTrack): Boolean = blocks(track.id, track.artists.map { it.id }) || rests(track.id) ||
            (noExplicit && track.explicit) || (ai.isNotEmpty() && track.artists.any { it.id in ai })
    }

    private val _lists = MutableStateFlow(Lists())
    val lists: StateFlow<Lists> = _lists

    @Volatile private var loaded = false
    private val lock = Lock()

    fun current(prefs: KeyValueStore): Lists {
        if (!loaded) lock.locked {
            if (!loaded) {
                val now = currentTimeMillis()
                _lists.value = Lists(
                    decode(prefs.getString(KEY_TRACKS)), decode(prefs.getString(KEY_ARTISTS)),
                    decode(prefs.getString(KEY_RESTING)).filter { it.until > now }, prefs.getBoolean(KEY_EXPLICIT, false), _lists.value.ai,
                    decode(prefs.getString(KEY_FEWER)).filter { it.until > now },
                )
                loaded = true
            }
        }
        return _lists.value
    }

    fun toggleTrack(prefs: KeyValueStore, track: FullTrack) {
        val id = track.id ?: return
        val l = current(prefs)
        val tracks = if (l.blocksTrack(id)) l.tracks.filterNot { it.id == id }
            else l.tracks + Entry(id, track.name, track.artists.joinToString(", ") { it.name })
        save(prefs, l.copy(tracks = tracks))
    }

    fun toggleArtist(prefs: KeyValueStore, id: String, name: String) {
        if (id.isBlank()) return
        val l = current(prefs)
        val artists = if (l.blocksArtist(id)) l.artists.filterNot { it.id == id } else l.artists + Entry(id, name)
        save(prefs, l.copy(artists = artists))
    }

    /** Away for [REST_DAYS] days, or back now. */
    fun toggleRest(prefs: KeyValueStore, track: FullTrack, now: Long = currentTimeMillis()) {
        val id = track.id ?: return
        val l = current(prefs)
        val others = l.resting.filter { it.id != id && it.until > now }
        save(prefs, l.copy(resting = if (l.rests(id, now)) others
            else others + Entry(id, track.name, track.artists.joinToString(", ") { it.name }, now + REST_DAYS * 86_400_000L)))
    }

    private fun artistKey(name: String) = name.trim().lowercase()

    /** Neither [track] nor its artist is chosen for somebody for [REST_DAYS] days. */
    fun less(prefs: KeyValueStore, track: FullTrack, now: Long = currentTimeMillis()) {
        if (!current(prefs).rests(track.id, now)) toggleRest(prefs, track, now)
        val artist = track.artists.firstOrNull()?.name?.trim()?.ifEmpty { null } ?: return
        val l = current(prefs)
        save(prefs, l.copy(fewer = l.fewer.filter { it.id != artistKey(artist) && it.until > now } + Entry(artistKey(artist), artist, until = now + REST_DAYS * 86_400_000L)))
    }

    fun asBefore(prefs: KeyValueStore, artist: Entry) {
        val l = current(prefs)
        save(prefs, l.copy(fewer = l.fewer - artist))
    }

    fun setNoExplicit(prefs: KeyValueStore, on: Boolean) {
        save(prefs, current(prefs).copy(noExplicit = on))
    }

    internal fun setAi(prefs: KeyValueStore, ids: Set<String>) {
        current(prefs)
        _lists.update { it.copy(ai = ids) }
    }

    private fun save(prefs: KeyValueStore, l: Lists) {
        _lists.value = l
        prefs.putString(KEY_TRACKS, encode(l.tracks))
        prefs.putString(KEY_ARTISTS, encode(l.artists))
        prefs.putString(KEY_RESTING, encode(l.resting))
        prefs.putBoolean(KEY_EXPLICIT, l.noExplicit)
        prefs.putString(KEY_FEWER, encode(l.fewer))
    }

    /**
     * The first index from [start] on, stepping by [step], whose track is allowed; null when the
     * rest of the queue in that direction is all blocked.
     */
    fun firstAllowed(size: Int, start: Int, step: Int, blocked: (Int) -> Boolean): Int? {
        var i = start
        while (i in 0 until size) {
            if (!blocked(i)) return i
            i += step
        }
        return null
    }

    fun encode(entries: List<Entry>): String = buildJsonArray {
        entries.forEach { addJsonObject { put("id", it.id); put("name", it.name); put("detail", it.detail); if (it.until > 0) put("until", it.until) } }
    }.toString()

    // An entry without an id is not one: org.json's getString threw, and the whole list read as empty.
    fun decode(raw: String?): List<Entry> = runCatching {
        val a = parseArray(raw ?: return emptyList())
        a.map { it.optObject() ?: error("not an object") }.map { o ->
            Entry(o["id"].optStringOrNull() ?: error("no id"), o["name"].optString(), o["detail"].optString(), o["until"].optLong(0))
        }
    }.getOrDefault(emptyList())
}
