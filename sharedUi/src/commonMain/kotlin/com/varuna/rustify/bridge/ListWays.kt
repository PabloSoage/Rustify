package com.varuna.rustify.bridge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.engine.PlayingList
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.ContextRef
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.RecentContexts
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** What the songs of a list are put in order by. [OWN] is the list's own order, the only one that can be changed by hand. */
@Serializable
enum class ListSort { OWN, TITLE, ARTIST, ALBUM, ADDED, BY, DURATION, TEMPO, KEY }

/** The list this one was copied from. */
@Serializable
data class ListSource(val id: String, val name: String)

/** What one has set for a playlist, whoever owns it: how it is shown, how it plays and what it counts for. */
@Serializable
data class ListWay(
    val sort: ListSort = ListSort.OWN,
    val backwards: Boolean = false,
    /** Its songs go into each other as a DJ would do it, whatever the settings say. */
    val mixed: Boolean = false,
    /** Each row says its key, its tempo and whether it goes well after the one before. */
    val sounds: Boolean = false,
    val fit: Fit = Fit(),
    /** What is heard from it does not say what one likes. */
    val apart: Boolean = false,
    /** When it was put out of sight in the library; until it is played again. */
    val hiddenAt: Long? = null,
    /** Songs suggested for it that are not to be suggested again. */
    val refused: List<String> = emptyList(),
    /** What one wrote about a song of it, by the song's id. */
    val notes: Map<String, String> = emptyMap(),
    val from: ListSource? = null,
    /** The speed of a song of it while it plays from here, by the song's id. */
    val speeds: Map<String, Float> = emptyMap(),
    /** Shuffled, songs that would go well with it come in among its own. */
    val sprinkled: Boolean = false,
)

/** A folder of playlists; those in it are named by their ids, in its own order. */
@Serializable
data class ListFolder(
    val id: String, val name: String, val lists: List<String> = emptyList(), val inside: String? = null,
    /** It is one of Spotify's, and there it is named and moved. */
    val spotify: Boolean = false,
    /** What one took out of it here: Spotify goes on saying it is in it. */
    val left: List<String> = emptyList(),
)

/** A folder as Spotify has it. */
@Serializable
data class SavedFolder(val id: String, val name: String, val inside: String? = null, val playlists: List<SimplePlaylist> = emptyList())

/** The [ListWay] of each playlist and the folders they are in. Kept with the settings, and so in their copies. */
object ListWays {
    private const val WAYS = "list_ways"
    private const val FOLDERS = "list_folders"
    private const val MOST_REFUSED = 500
    private val shape = MapSerializer(String.serializer(), ListWay.serializer())
    private val folderShape = ListSerializer(ListFolder.serializer())

    private var prefs: KeyValueStore? = null

    var all by mutableStateOf<Map<String, ListWay>>(emptyMap())
        private set
    var folders by mutableStateOf<List<ListFolder>>(emptyList())
        private set

    /** The playlists one has opened by a link that lets one add songs, and its key. */
    var invitations by mutableStateOf<Map<String, String>>(emptyMap())

    fun load(from: KeyValueStore) {
        if (prefs != null) return
        prefs = from
        all = read(from, WAYS) { RustifyJson.decodeFromString(shape, it) } ?: emptyMap()
        folders = read(from, FOLDERS) { RustifyJson.decodeFromString(folderShape, it) } ?: emptyList()
    }

    private fun <T> read(from: KeyValueStore, key: String, decode: (String) -> T): T? =
        runCatching { from.getString(key)?.let(decode) }.onFailure { Log.w("ListWays", "$key not read", it) }.getOrNull()

    fun of(id: String): ListWay = all[id] ?: ListWay()

    fun change(id: String, by: (ListWay) -> ListWay) {
        val now = by(of(id)).let { it.copy(refused = it.refused.takeLast(MOST_REFUSED)) }
        all = if (now == ListWay()) all - id else all + (id to now)
        prefs?.putString(WAYS, RustifyJson.encodeToString(shape, all))
    }

    /** That playlist is no more. */
    fun forget(id: String) {
        change(id) { ListWay() }
        if (folders.any { id in it.lists }) keep(folders.map { it.copy(lists = it.lists - id) })
    }

    /** Out of sight until it is played again after having been put there. */
    fun hidden(id: String, lastPlayed: Long?): Boolean = of(id).hiddenAt.let { it != null && (lastPlayed ?: 0) <= it }

    fun hide(id: String, hidden: Boolean) = change(id) { it.copy(hiddenAt = if (hidden) currentTimeMillis() else null) }

    // ── Folders ─────────────────────────────────────────────────────────────────────────────────

    private fun keep(next: List<ListFolder>) {
        folders = next
        prefs?.putString(FOLDERS, RustifyJson.encodeToString(folderShape, next))
    }

    @OptIn(ExperimentalUuidApi::class)
    fun newFolder(name: String, inside: String? = null): ListFolder =
        ListFolder(Uuid.random().toString(), name.trim(), inside = inside).also { keep(folders + it) }

    fun renameFolder(id: String, name: String) = keep(folders.map { if (it.id == id) it.copy(name = name.trim()) else it })

    /** With null, back among the rest. A playlist is in one folder at most. */
    fun put(list: String, folder: String?) =
        keep(folders.map { f ->
            when {
                f.id == folder -> f.copy(lists = f.lists - list + list, left = f.left - list)
                f.spotify && list in f.lists -> f.copy(lists = f.lists - list, left = f.left + list)
                else -> f.copy(lists = f.lists - list)
            }
        })

    /** Spotify's folders as they are there now. One's own stay, and so does what was taken out of Spotify's here. */
    fun fromSpotify(now: List<SavedFolder>) {
        val own = folders.filterNot { it.spotify }
        val before = folders.filter { it.spotify }.associateBy { it.id }
        val taken = own.flatMapTo(HashSet()) { it.lists }
        val theirs = now.map { f ->
            val left = before[f.id]?.left.orEmpty()
            val ids = f.playlists.map { it.id }
            // One put here in another folder of Spotify's stays in that one.
            val brought = before[f.id]?.lists.orEmpty().filter { id -> before.values.any { id in it.left } }
            ListFolder(f.id, f.name, (ids.filter { it !in left && it !in taken } + brought).distinct(), f.inside, spotify = true, left = left)
        }
        val there = (own + theirs).mapTo(HashSet()) { it.id }
        val next = own.map { if (it.inside == null || it.inside in there) it else it.copy(inside = null) } + theirs
        if (next != folders) keep(next)
    }

    /** Never into itself, nor into one of those in it. */
    fun putFolder(id: String, inside: String?) {
        if (inside != null && inside in within(id)) return
        keep(folders.map { if (it.id == id) it.copy(inside = inside) else it })
    }

    /** What was in it goes where the folder was. */
    fun removeFolder(id: String) {
        val gone = folders.firstOrNull { it.id == id } ?: return
        keep(folders.filter { it.id != id }.map { f ->
            when {
                f.inside == id -> f.copy(inside = gone.inside)
                f.id == gone.inside -> f.copy(lists = f.lists + gone.lists)
                else -> f
            }
        })
    }

    /** Its name, after those of the ones it is in. */
    fun path(id: String): String = generateSequence(folders.firstOrNull { it.id == id }) { f -> folders.firstOrNull { it.id == f.inside } }
        .take(8).toList().reversed().joinToString(" / ") { it.name }

    /** That folder and all those under it. */
    fun within(id: String): Set<String> {
        val found = linkedSetOf(id)
        do { val before = found.size; folders.filterTo(ArrayList()) { it.inside in found }.forEach { found += it.id } } while (found.size > before)
        return found
    }

    /** The playlists of a folder and of the folders in it. */
    fun listsIn(id: String): List<String> = within(id).flatMap { one -> folders.first { it.id == one }.lists }

    // ── What plays ──────────────────────────────────────────────────────────────────────────────

    /** The playlist [player] is playing from. */
    fun playing(player: PlayerController): String? = (player.queueContext?.id?.let(ContextRef::parse) as? ContextRef.Playlist)?.playlistId

    /** The speed that song has in the list that plays. */
    var speedNow: (String) -> Float? = { null }
        private set

    /** From now on, the way of the list [player] is playing from is heard. */
    fun follow(player: PlayerController) {
        fun now(): ListWay? = playing(player)?.let { all[it] }
        speedNow = { id -> now()?.speeds?.get(id) }
        PlayingList.mixed = { now()?.mixed == true }
        PlayingList.apart = { now()?.apart == true }
    }

    fun lastPlayed(prefs: KeyValueStore): (String) -> Long? {
        val recent = RecentContexts.read(prefs)
        return { recent[ContextRef.Playlist(it).wire] }
    }
}
