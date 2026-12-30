package com.varuna.rustify.bridge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.ContextRef
import com.varuna.rustify.player.PlaybackContext

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** Something that was played, and when it last was. */
@Serializable
data class RecentPlace(val what: ListenAgain.Shortcut, val at: Long)

/** What was played lately, the last first, whatever it was: a list, an album, a song on its own, a station, an episode. */
object RecentPlaces {
    private const val KEY = "recent_places"
    private const val MOST = 150
    private val shape = ListSerializer(RecentPlace.serializer())

    var list by mutableStateOf<List<RecentPlace>>(emptyList())
        private set

    fun load(prefs: KeyValueStore) {
        list = runCatching { prefs.getString(KEY)?.let { RustifyJson.decodeFromString(shape, it) } }
            .onFailure { Log.w("RecentPlaces", "not read", it) }.getOrNull().orEmpty()
    }

    fun note(prefs: KeyValueStore, what: ListenAgain.Shortcut, now: Long = currentTimeMillis()) {
        // What it was called then is kept when now it comes without a name: resumed from a link, for one.
        val before = list.firstOrNull { it.what.sameAs(what) }?.what
        val named = if (before == null) what else what.copy(name = what.name.ifBlank { before.name }, subtitle = what.subtitle.ifBlank { before.subtitle }, imageUrl = what.imageUrl.ifBlank { before.imageUrl })
        keep(prefs, (listOf(RecentPlace(named, now)) + list.filterNot { it.what.sameAs(what) }).take(MOST))
    }

    fun forget(prefs: KeyValueStore, what: ListenAgain.Shortcut) = keep(prefs, list.filterNot { it.what.sameAs(what) })

    fun clear(prefs: KeyValueStore) = keep(prefs, emptyList())

    private fun keep(prefs: KeyValueStore, next: List<RecentPlace>) {
        list = next
        prefs.putString(KEY, RustifyJson.encodeToString(shape, next))
    }

    /** What is being heard when [song] plays from [context]: the list it comes from, or itself when it comes from none. */
    fun of(song: FullTrack, context: PlaybackContext?): ListenAgain.Shortcut? {
        val id = song.id ?: return null
        val cover = song.effectiveCoverUrl().orEmpty()
        val by = song.artists.joinToString(", ") { it.name }
        fun itself(kind: String) = ListenAgain.Shortcut(kind, id, song.name, by, cover)
        when (TrackRef.parse(id)) {
            is TrackRef.Radio -> return itself("station")
            is TrackRef.Episode -> return itself("episode")
            // It names a file nobody here has.
            is TrackRef.SpotifyLocal, null -> return null
            is TrackRef.Spotify, is TrackRef.Ytm, is TrackRef.Local -> {}
        }
        fun list(kind: String, id: String) = ListenAgain.Shortcut(kind, id, context!!.label, context.subtitle, context.imageUrl.ifBlank { cover })
        return when (val from = context?.let { ContextRef.parse(it.id) }) {
            is ContextRef.Album -> list("album", from.albumId)
            is ContextRef.Playlist -> list("playlist", from.playlistId)
            is ContextRef.Radio -> list("radio", from.seedTrackId)
            ContextRef.Liked -> ListenAgain.Shortcut("liked", "", context.label)
            is ContextRef.Unknown, null -> itself("track")
        }
    }
}
