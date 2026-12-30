package com.varuna.rustify.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.ytmTrackOf
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.AppServices
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.download
import com.varuna.rustify.ui.rememberNotificationPermissionRequest
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * The songs chosen to do one thing with, from whatever screens: an album's and a search's can go in the same playlist. Empty is
 * not choosing. In the order they were chosen. Main thread only.
 */
object TrackSelection {
    private var chosen by mutableStateOf<Map<String, FullTrack>>(emptyMap())

    val active: Boolean get() = chosen.isNotEmpty()
    val tracks: List<FullTrack> get() = chosen.values.toList()

    fun canHold(track: FullTrack): Boolean = !track.id.isNullOrBlank() && !TrackRef.isStream(track.id)
    fun has(track: FullTrack): Boolean = track.id in chosen
    fun clear() = run { chosen = emptyMap() }

    fun toggle(track: FullTrack) {
        val id = track.id?.takeIf { canHold(track) } ?: return
        chosen = if (id in chosen) chosen - id else chosen + (id to track)
    }
}

/** What can be done with the chosen songs, over the miniplayer while there are any. */
@Composable
fun SelectionBar(spotifyRepo: SpotifyRepository, player: PlayerController) {
    if (!TrackSelection.active) return
    val platform = LocalAppPlatform.current
    val services = LocalAppServices.current
    val scope = rememberCoroutineScope()
    val askToNotify = rememberNotificationPermissionRequest()
    var picking by remember { mutableStateOf(false) }
    val tracks = TrackSelection.tracks
    val folder = platform.prefs("rustify_settings").getString("download_directory")

    if (picking) PlaylistPicker(tracks, spotifyRepo, onDismiss = { picking = false }, onAdded = TrackSelection::clear)
    Row(Modifier.fillMaxWidth().background(tone(0x24)).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Action(Icons.Default.Close, stringResource(Res.string.cancel), TrackSelection::clear)
        Text(stringResource(Res.string.selected_count, tracks.size), Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Action(Icons.Default.PlayArrow, stringResource(Res.string.tile_play)) {
            player.loadPlaylist(tracks)
            TrackSelection.clear()
        }
        Action(Icons.AutoMirrored.Filled.QueueMusic, stringResource(Res.string.track_menu_add_queue)) {
            player.enqueueAll(tracks)
            platform.toast(Res.string.selection_queued, tracks.size)
            TrackSelection.clear()
        }
        Action(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(Res.string.track_menu_add_playlist)) { picking = true }
        Action(Icons.Default.FavoriteBorder, stringResource(Res.string.selection_like)) {
            TrackSelection.clear()
            scope.launch { likeAll(tracks, spotifyRepo, YtMusicRepository(platform.filesDir)) }
        }
        if (folder != null && services.can(AppServices.Feature.DOWNLOADS) && tracks.any { !TrackRef.isLocal(it.id) }) {
            Action(Icons.Default.Download, stringResource(Res.string.track_menu_download)) {
                askToNotify()
                tracks.filter { !TrackRef.isLocal(it.id) }.forEach { services.download(it, folder) }
                TrackSelection.clear()
            }
        }
    }
}

@Composable
private fun Action(icon: ImageVector, name: String, onClick: () -> Unit) =
    IconButton(onClick) { Icon(icon, name, tint = if (icon == Icons.Default.PlayArrow) AccentColor else Color.White) }

/** Likes what is not liked yet, each song where its own heart button does. */
private suspend fun likeAll(tracks: List<FullTrack>, spotifyRepo: SpotifyRepository, ytm: YtMusicRepository) {
    for (track in tracks) {
        val id = track.id ?: continue
        when (PlaylistHome.of(track)) {
            PlaylistHome.DEVICE -> if (!spotifyRepo.isLocalFavorite(id)) spotifyRepo.toggleLocalFavorite(id)
            PlaylistHome.YTM -> ytmTrackOf(track)?.let { if (!ytm.isFavorite(it.videoId)) ytm.toggleFavorite(it) }
            PlaylistHome.SPOTIFY, null -> Unit
        }
    }
    val rest = tracks.filter { PlaylistHome.of(it) == PlaylistHome.SPOTIFY }
    // The first of the selection ends up on top, as in the list they were picked from.
    if (rest.isNotEmpty()) spotifyRepo.setLiked(rest.asReversed(), true)
}
