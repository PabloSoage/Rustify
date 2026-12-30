// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/SmartPlaylists.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.SaidList
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.toSong
import com.varuna.rustify.util.deviceZoneOffsetsJson
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer

/** The playlists that make themselves, of rules or of what was said, kept with the settings so that they travel in the backup with them. */
object SmartPlaylists {
    private const val KEY = "smart_playlists"
    private const val EVERY_DAY = 0b1111111
    /** One that goes on growing stops here. */
    const val LONGEST = 200
    private val list = ListSerializer(SmartPlaylist.serializer())
    private val one = Mutex()

    fun read(prefs: KeyValueStore): List<SmartPlaylist> {
        val text = prefs.getString(KEY) ?: return emptyList()
        return runCatching { RustifyJson.decodeFromString(list, text) }
            .onFailure { Log.w("SmartPlaylists", "could not be read", it) }.getOrDefault(emptyList())
    }

    /** Puts [playlist] in the place of the one called [replacing], or last. */
    fun save(prefs: KeyValueStore, playlist: SmartPlaylist, replacing: String?) {
        val all = read(prefs).toMutableList()
        val at = all.indexOfFirst { it.name == replacing }
        if (at >= 0) all[at] = playlist else all.add(playlist)
        write(prefs, all)
    }

    fun delete(prefs: KeyValueStore, name: String) = write(prefs, read(prefs).filter { it.name != name })

    private fun write(prefs: KeyValueStore, all: List<SmartPlaylist>) = prefs.putString(KEY, RustifyJson.encodeToString(list, all))

    /** When [keep] has it made again, from now. */
    suspend fun nextOf(keep: KeptBySelf): Long = CoreRequests.alarmNext(deviceZoneOffsetsJson(), keep.at, if (keep.days == 0) EVERY_DAY else keep.days)

    /** Makes again the ones whose time has come, and answers whether there was any. One at a time, whoever asks. */
    suspend fun makeDue(prefs: KeyValueStore, liked: () -> List<String>): Boolean = one.withLock {
        val due = read(prefs).filter { it.said.isNotEmpty() && it.next <= currentTimeMillis() }
        for (playlist in due) {
            val songs = SongInsights.asked("made again") { make(playlist, liked()) } ?: continue
            val next = SongInsights.asked("alarmNext") { nextOf(playlist.keep) } ?: continue
            // It may have been changed, or deleted, while it was being made.
            if (read(prefs).any { it == playlist }) save(prefs, playlist.copy(songs = songs, next = next), playlist.name)
        }
        due.isNotEmpty()
    }

    /** Its songs as they are to be now. With none to be found, those there were. */
    suspend fun make(playlist: SmartPlaylist, liked: List<String>): List<PlayEvent> {
        val narrowed = playlist.rules != SmartRules()
        var songs = emptyList<FullTrack>()
        // With rules over it, more are asked for, since some will not pass.
        val most = if (narrowed) playlist.keep.most * 4 else playlist.keep.most
        for (text in playlist.said) songs = SaidList.songsOf(songs, SaidList.change(text, songs, most))
        if (narrowed) {
            val pass = CoreRequests.smartPlaylist(playlist.rules.copy(most = 1_000), if (playlist.rules.likedOnly) liked else emptyList()).mapTo(HashSet()) { it.trackId }
            songs = songs.filter { it.id in pass }
        }
        return joined(playlist, songs.mapNotNull { it.toSong() }.take(playlist.keep.most))
    }

    internal fun joined(playlist: SmartPlaylist, made: List<PlayEvent>): List<PlayEvent> {
        if (made.isEmpty()) return playlist.songs
        if (!playlist.keep.onTop) return made
        val there = playlist.songs.mapTo(HashSet()) { it.trackId }
        return (made.filter { it.trackId !in there } + playlist.songs).take(LONGEST)
    }
}
