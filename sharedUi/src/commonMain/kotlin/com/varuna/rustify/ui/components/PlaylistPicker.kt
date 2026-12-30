package com.varuna.rustify.ui.components

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmAccountSession
import com.varuna.rustify.bridge.ytmTrackOf
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.appString
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Whose playlists can hold a song: the device's take its files, YouTube Music's its videos, Spotify's its own. */
internal enum class PlaylistHome {
    DEVICE, YTM, SPOTIFY;

    companion object {
        fun of(track: FullTrack): PlaylistHome? = when (TrackRef.parse(track.id)) {
            is TrackRef.Local -> DEVICE
            is TrackRef.Ytm -> YTM
            is TrackRef.Spotify -> SPOTIFY
            // A station and an episode are nobody's song, and a file named inside a Spotify playlist cannot be added.
            is TrackRef.SpotifyLocal, is TrackRef.Radio, is TrackRef.Episode, null -> null
        }

        /** The one place that can hold all of [tracks], or null when no place can. */
        fun of(tracks: List<FullTrack>): PlaylistHome? =
            tracks.mapTo(mutableSetOf()) { of(it) }.singleOrNull()
    }
}

/** A playlist to add to. [add] answers how many songs were new to it, and throws when it was refused. */
internal class PickablePlaylist(
    val name: String,
    val detail: String = "",
    val cover: String? = null,
    /** The songs it is known to have; null when nobody has looked. */
    val holds: suspend () -> Set<String>? = { null },
    val add: suspend (List<FullTrack>) -> Int,
)

/**
 * "Add to a playlist", for one song or for many: the playlists that can hold them, and a new one.
 *
 * Every screen adds through this. There were four of these dialogs, and each knew something the others did not: only one left
 * out the playlists of other people, which Spotify refuses to write to after a long wait.
 *
 * [all] brings the whole list when [tracks] is only what a screen has loaded so far.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPicker(
    tracks: List<FullTrack>,
    spotifyRepo: SpotifyRepository,
    onDismiss: () -> Unit,
    all: (suspend () -> List<FullTrack>)? = null,
    onAdded: () -> Unit = {},
) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    val home = remember(tracks) { PlaylistHome.of(tracks) }
    val ytm = remember(home) { if (home == PlaylistHome.YTM) YtMusicRepository(platform.filesDir) else null }
    val account = stringResource(Res.string.ytm_account)
    var ofSpotify by remember { mutableStateOf<List<PickablePlaylist>?>(null) }
    var adding by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    /** The places in the list of those marked, to add to all of them at once. */
    var marked by remember { mutableStateOf(emptySet<Int>()) }
    var there by remember { mutableStateOf(emptySet<Int>()) }

    LaunchedEffect(home) {
        if (home != PlaylistHome.SPOTIFY) return@LaunchedEffect
        ofSpotify = try {
            spotifyPlaylists(spotifyRepo)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            platform.toast(Res.string.playlists_load_failed, e.message ?: "", long = true)
            emptyList()
        }
    }
    val playlists = when (home) {
        PlaylistHome.DEVICE -> spotifyRepo.localPlaylists.map { it.pickable(spotifyRepo) }
        PlaylistHome.YTM -> ytm!!.playlists.map { pl -> PickablePlaylist(pl.name, "${pl.items.size}") { ytm.addAllToPlaylist(pl.localId, it.mapNotNull(::ytmTrackOf)) } } +
            YtmAccountSession.library.playlists.map { pl ->
                PickablePlaylist(pl.title, account) { songs ->
                    songs.mapNotNull { ytmTrackOf(it)?.videoId }.also { YtmAccountSession.addToPlaylist(pl.playlistId, it) }.size
                }
            }
        PlaylistHome.SPOTIFY -> ofSpotify
        null -> emptyList()
    }

    /** One write at a time: a second tap while the first waits is a second write, on a service that answers 429 when pushed. */
    fun addTo(playlists: suspend () -> List<PickablePlaylist>) {
        if (adding) return
        adding = true
        scope.launch {
            try {
                val songs = all?.invoke() ?: tracks
                val into = playlists()
                // One that is done is not marked any more: trying again goes on from the one that failed.
                val added = into.sumOf { one -> one.add(songs).also { marked = marked.drop(1).toSet() } }
                platform.toast(
                    when {
                        added == 0 -> appString(Res.string.local_playlist_already_added)
                        songs.size == 1 -> appString(Res.string.added_to_playlist, into.joinToString(", ") { it.name })
                        else -> appString(Res.string.entity_menu_added_n_to_playlist, added, into.joinToString(", ") { it.name })
                    }
                )
                onAdded()
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // It stays open: closing took the error away along with the chance to try again.
                platform.toast(addFailureMessage(e.message), long = true)
            } finally {
                adding = false
            }
        }
    }

    if (naming) NewPlaylistDialog(onDismiss = { naming = false }) { name ->
        naming = false
        addTo {
            listOf(when (home) {
                PlaylistHome.DEVICE -> spotifyRepo.createLocalPlaylist(name).pickable(spotifyRepo)
                PlaylistHome.YTM -> ytm!!.createPlaylist(name).let { pl ->
                    PickablePlaylist(pl.name) { ytm.addAllToPlaylist(pl.localId, it.mapNotNull(::ytmTrackOf)) }
                }
                PlaylistHome.SPOTIFY, null -> spotifyRepo.createPlaylist(spotifyRepo.getMe().id, name).let { spotifyPickable(spotifyRepo, it.id, it.name) }
            })
        }
    }
    LaunchedEffect(playlists?.size, tracks) {
        // One song: where it already is.
        val song = tracks.singleOrNull()?.id ?: return@LaunchedEffect
        there = playlists.orEmpty().withIndex().filter { song in it.value.holds().orEmpty() }.mapTo(HashSet()) { it.index }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                stringResource(Res.string.track_menu_add_playlist), Modifier.padding(bottom = 12.dp),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            )
            if (home == null) {
                Text(stringResource(Res.string.playlist_mixed_songs), Modifier.padding(vertical = 24.dp), color = Color.Gray)
                return@Column
            }
            PickerRow(!adding, onClick = { naming = true }) {
                Icon(Icons.Default.Add, contentDescription = null, tint = AccentColor, modifier = Modifier.padding(8.dp).size(24.dp))
                Text(stringResource(Res.string.entity_menu_new_playlist), Modifier.padding(start = 16.dp).weight(1f), color = Color.White)
                if (adding || playlists == null) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = AccentColor)
            }
            if (marked.isNotEmpty()) Button({ addTo { marked.map { playlists.orEmpty()[it] } } }, Modifier.fillMaxWidth().padding(vertical = 6.dp), enabled = !adding) {
                Text(stringResource(Res.string.list_add_to_n, marked.size))
            }
            HorizontalDivider(color = Color.DarkGray)
            if (playlists?.isEmpty() == true) Text(
                stringResource(if (home == PlaylistHome.SPOTIFY) Res.string.playlist_none_owned else Res.string.playlist_not_found),
                Modifier.padding(vertical = 24.dp), color = Color.Gray,
            )
            LazyColumn(Modifier.fillMaxHeight(0.6f)) {
                itemsIndexed(playlists.orEmpty()) { i, playlist ->
                    fun mark() { marked = if (i in marked) marked - i else marked + i }
                    PickerRow(!adding, onClick = { if (marked.isEmpty()) addTo { listOf(playlist) } else mark() }) {
                        Surface(Modifier.size(40.dp).clip(rounded(4.dp)), color = Color.DarkGray) {
                            if (playlist.cover.isNullOrEmpty()) Icon(Icons.AutoMirrored.Filled.QueueMusic, null, Modifier.padding(10.dp), tint = Color.Gray)
                            else AsyncImage(playlist.cover, contentDescription = null, contentScale = ContentScale.Crop)
                        }
                        Text(
                            playlist.name, Modifier.padding(horizontal = 16.dp).weight(1f), fontWeight = FontWeight.SemiBold,
                            color = if (adding) Color.Gray else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(if (i in there) stringResource(Res.string.list_has_it) else playlist.detail, color = if (i in there) AccentColor else Color.Gray, fontSize = 12.sp)
                        Checkbox(i in marked, { mark() }, enabled = !adding)
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerRow(enabled: Boolean, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(enabled, onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, content = content)

private fun com.varuna.rustify.bridge.LocalPlaylist.pickable(repo: SpotifyRepository) =
    PickablePlaylist(name, "${trackIds.size}", holds = { trackIds.toSet() }) { songs -> songs.count { song -> song.id?.let { repo.addToLocalPlaylist(id, it) } == true } }

private fun spotifyPickable(repo: SpotifyRepository, id: String, name: String, cover: String? = null) =
    PickablePlaylist(name, cover = cover, holds = { repo.songsKnownIn(id) }) { songs -> repo.addAllTracksToPlaylist(id, songs.mapNotNull { it.id }) }

/**
 * Only the account's own. The saved ones include every playlist it follows, and Spotify refuses a write to those with an error
 * that says nothing. (One shared to write in is left out too: what says so is not in the list, and asking for each is how a 429
 * is earned.)
 */
private suspend fun spotifyPlaylists(repo: SpotifyRepository): List<PickablePlaylist> {
    val me = try {
        repo.getMe().id
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    // The library has them all, those in folders too; before it is read, the first ones.
    return repo.savedPlaylists.toList().ifEmpty { repo.getSavedPlaylists(limit = 50).items }.filter { me == null || it.owner?.id == me }
        .map { pl -> spotifyPickable(repo, pl.id, pl.name, pl.images.minByOrNull { it.width ?: 999 }?.url) }
}

/** Asks for a name, and nothing else. */
@Composable
internal fun NewPlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.entity_menu_new_playlist)) },
        text = {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(Res.string.entity_menu_new_playlist_hint)) })
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(Res.string.entity_menu_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.entity_menu_cancel)) } },
    )
}

/**
 * Turns a failed write into something a toast can actually convey.
 *
 * The engine reports `API error 429:{"error":{"status":429,…}}` — a status code welded to a JSON
 * body. A short toast cut that off at the status, which is the one part that means nothing to
 * anyone reading it, so the whole message was "429". Each case that a person can act on gets its
 * own sentence; anything unrecognised keeps the raw text, trimmed to what will fit.
 *
 * "What will fit" is the limit, not the information. A GraphQL refusal arrives as a JSON envelope
 * whose useful part — which variable is missing, which member of the union came back — sits past
 * anything a toast can hold, so the untrimmed text goes to the log (Settings → Logs) every time.
 */
private suspend fun addFailureMessage(error: String?): String {
    val raw = error.orEmpty()
    Log.e("PlaylistPicker", "add to playlist failed: $raw")
    return when {
        // A GraphQL error names the problem inside the envelope. Show the message field rather than
        // the wrapper, which is all a toast has room for otherwise.
        raw.contains("\"message\"") -> {
            val msg = Regex("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                .find(raw)?.groupValues?.get(1)?.take(140)
            appString(Res.string.playlist_add_failed, msg ?: raw.take(140))
        }
        // The mutation names its own refusal in the payload. Show it verbatim rather than folding it
        // into "not writable": the useful cases (not yours, gone, already there) differ only there.
        raw.contains("addToPlaylist") -> appString(Res.string.playlist_add_failed, raw.take(140))
        raw.contains("429") -> appString(Res.string.error_rate_limited)
        raw.contains("403") -> appString(Res.string.error_playlist_not_writable)
        raw.contains("401") || raw.contains("expired", ignoreCase = true) ->
            appString(Res.string.error_session_expired)
        else -> appString(Res.string.playlist_add_failed, raw.take(140).ifBlank { "?" })
    }
}
