package com.varuna.rustify.ui.components

import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.TapAndPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.ListenAgain
import com.varuna.rustify.bridge.Pins
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.largest
import com.varuna.rustify.util.ShareUtils

/**
 * Generic 3-dot context menu for albums, playlists and artists.
 *
 * Mirrors the visual style of [TrackOptionsMenuBottomSheet] (ModalBottomSheet + menu rows +
 * nested playlist selector). Items are enabled per entity type / available data:
 *  - Share (always) via [ShareUtils.shareSpotifyLink].
 *  - Go to artist (only when [primaryArtistId] != null).
 *  - Add all tracks to a playlist (only when tracks is not empty).
 *
 * Signature is a hard contract consumed by the detail/listing screens; extend it with defaulted
 * parameters rather than changing what is there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntityOptionsMenuBottomSheet(
    entityType: String,        // "album" | "playlist" | "artist"
    entityId: String,
    entityName: String,
    primaryArtistId: String?,  // for "go to artist" from album/playlist; null on artist
    /**
     * What the calling screen currently has — which for a paged album or playlist is **the part
     * that has been scrolled to**, not the whole thing. Used for the header, the share artwork and
     * for deciding whether "add all" is offered at all. Never used as the list to add: see
     * [loadAllTracks].
     */
    tracks: List<FullTrack>,
    onDismiss: () -> Unit,
    onGoToArtist: (String) -> Unit,
    // Artwork attached when sharing as a Rustify link. Defaults to the first track's album cover,
    // which is exact for an album and a reasonable stand-in for a playlist/artist.
    coverUrl: String? = null,
    /**
     * The complete track list, fetched at the moment "add all" is confirmed.
     *
     * This parameter exists because [tracks] cannot answer the question. Opening a 142-track
     * playlist and hitting the menu before the rest had loaded added the 50 on screen and said
     * "50 songs added" — a wrong answer delivered as a success, which had to be undone by deleting
     * fifty songs one at a time. Waiting is the right trade here: this is a deliberate, rare action
     * behind a spinner that already exists, and the alternative is being quietly wrong.
     *
     * Null means [tracks] really is everything — an artist's top tracks, a local playlist.
     */
    loadAllTracks: (suspend () -> List<FullTrack>)? = null,
    /** Keeps the songs of the list in another order, where the list is on this device. */
    onOrder: ((List<String>) -> Unit)? = null,
    /** What only this list can have done to it. */
    more: List<MenuEntry> = emptyList(),
) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val player = com.varuna.rustify.player.LocalPlayer.current
    val coroutineScope = rememberCoroutineScope()

    // Nested playlist selector state (mirrors TrackOptionsMenu flow).
    var showPlaylistSelector by remember { mutableStateOf(false) }
    val tags = com.varuna.rustify.ui.LocalAppServices.current.rememberTagWriter()
    var showTag by remember { mutableStateOf(false) }
    var showCode by remember { mutableStateOf(false) }
    var showFlow by remember { mutableStateOf(false) }
    var showTransitions by remember { mutableStateOf(false) }

    // Whether there is anything to offer "add all" for. The list itself is asked for at the moment of
    // adding, not here — see [loadAllTracks].
    val hasAddableTracks = remember(tracks) { tracks.any { it.id != null } }

    val entityLink = "https://open.spotify.com/$entityType/$entityId"

    // Share label + link path derived from the entity type.
    val shareLabelRes = when (entityType) {
        "album" -> Res.string.entity_menu_share_album
        "playlist" -> Res.string.entity_menu_share_playlist
        else -> Res.string.entity_menu_share_artist
    }

    if (showTag && tags != null) {
        com.varuna.rustify.ui.screens.TagDialog(tags, entityLink, entityName, onDismiss)
    } else if (showCode) {
        CodeSheet(entityLink, entityName, "", coverUrl ?: tracks.firstOrNull()?.album?.images?.largest()?.url, onDismiss)
    } else if (showFlow) {
        FlowOrderSheet(entityName, load = { loadAllTracks?.invoke() ?: tracks }, onOrder = onOrder, onDismiss = onDismiss)
    } else if (showTransitions) {
        TransitionsSheet(entityName, load = { loadAllTracks?.invoke() ?: tracks }, onDismiss = onDismiss)
    } else if (showPlaylistSelector) {
        PlaylistPicker(tracks, checkNotNull(SpotifyRepository.instance), onDismiss = { showPlaylistSelector = false }, all = loadAllTracks, onAdded = onDismiss)
    } else {
        // Main entity options sheet.
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            containerColor = solid(0x1E),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                // Header: entity name.
                Text(
                    text = entityName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                HorizontalDivider(color = Color.DarkGray)
                Spacer(modifier = Modifier.height(8.dp))

                // Share (always) — plain Spotify URL.
                EntityMenuRow(
                    icon = Icons.Default.Share,
                    label = stringResource(shareLabelRes),
                    onClick = {
                        ShareUtils.shareSpotifyLink(platform, entityType, entityId)
                        onDismiss()
                    }
                )

                EntityMenuRow(icon = Icons.Default.QrCode, label = stringResource(Res.string.code_scan), onClick = { showCode = true })

                if (tags != null) {
                    EntityMenuRow(icon = Icons.Default.TapAndPlay, label = stringResource(Res.string.tag_write), onClick = { showTag = true })
                }

                val cover = coverUrl ?: tracks.firstOrNull()?.album?.images?.largest()?.url
                val pin = ListenAgain.Shortcut(entityType, entityId, entityName, "", cover.orEmpty())
                val pinned = Pins.has(pin)
                EntityMenuRow(
                    icon = Icons.Default.PushPin,
                    label = stringResource(if (pinned) Res.string.unpin_home else Res.string.pin_home),
                    onClick = {
                        Pins.toggle(platform.prefs(), pin)
                        onDismiss()
                    }
                )

                for (entry in more) EntityMenuRow(entry.icon, entry.label, onClick = { entry.onClick(); onDismiss() })

                // Extra "Share as Rustify" shown only when the Settings toggle is on.
                val prefs = platform.prefs("rustify_settings")
                if (prefs.getBoolean("share_as_rustify_link", false)) {
                    EntityMenuRow(
                        icon = Icons.Default.Share,
                        label = stringResource(Res.string.entity_menu_share_rustify),
                        onClick = {
                            ShareUtils.shareRustifyLink(
                                platform, entityType, entityId,
                                title = entityName,
                                subtitle = tracks.firstOrNull()
                                    ?.artists?.joinToString(", ") { it.name },
                                imageUrl = coverUrl
                                    ?: tracks.firstOrNull()?.album?.images?.largest()?.url
                            )
                            onDismiss()
                        }
                    )
                }

                // Go to artist (only when we have a primary artist id).
                if (!primaryArtistId.isNullOrBlank()) {
                    EntityMenuRow(
                        icon = Icons.Default.Person,
                        label = stringResource(Res.string.entity_menu_go_artist),
                        onClick = {
                            onGoToArtist(primaryArtistId)
                            onDismiss()
                        }
                    )
                }

                // Add all tracks to the playback queue (only when there are tracks).
                if (tracks.isNotEmpty()) {
                    val addedToQueueMsg = stringResource(Res.string.added_to_queue)
                    EntityMenuRow(
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        label = stringResource(Res.string.track_menu_add_queue),
                        onClick = {
                            player.enqueueAll(tracks)
                            platform.toast(addedToQueueMsg)
                            onDismiss()
                        }
                    )
                }

                if (tracks.size > 2 && entityType != "artist") {
                    EntityMenuRow(
                        icon = Icons.Default.Waves,
                        label = stringResource(Res.string.flow_order),
                        onClick = { showFlow = true }
                    )
                }
                // The page's own player joins songs its own way.
                if (tracks.size > 1 && entityType != "artist" && platform.kind != com.varuna.rustify.ui.AppPlatform.Kind.WEB) {
                    EntityMenuRow(
                        icon = Icons.Default.Tune,
                        label = stringResource(Res.string.transitions),
                        onClick = { showTransitions = true }
                    )
                }

                // Add all tracks to a playlist (only when there are tracks).
                if (hasAddableTracks) {
                    EntityMenuRow(
                        icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                        label = stringResource(Res.string.entity_menu_add_all_playlist),
                        onClick = { showPlaylistSelector = true }
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

/** One more thing in a menu: choosing it closes the menu. */
class MenuEntry(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/** Menu row matching TrackOptionsMenu's MenuOptionItem style (that one is private to its file). */
@Composable
private fun EntityMenuRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
