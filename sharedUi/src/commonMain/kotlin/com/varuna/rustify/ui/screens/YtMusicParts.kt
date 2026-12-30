package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.material.icons.filled.TableChart
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.toast
import org.jetbrains.compose.resources.StringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.download
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.util.ShareUtils
import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.util.canonicalUrl

internal val YtmGreen get() = AccentColor
internal val YtmDark get() = PageBackground

/** Convert a list of YTM tracks to FullTracks (id = "ytm:videoId") for the player. */
internal fun List<YtmTrack>.toFullTracks(): List<FullTrack> = map { it.toFullTrack() }

// -----------------------------------------------------------------------------
// Search screen
// -----------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YtmDetailScaffold(
    title: String,
    onBack: () -> Unit,
    onShare: (() -> Unit)? = null,
    onCsv: (() -> Unit)? = null,
    /** What this page is, for pinning it to Home; without it the button is not there. */
    pin: com.varuna.rustify.bridge.ListenAgain.Shortcut? = null,
    content: @Composable (PaddingValues) -> Unit
) {
    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        containerColor = YtmDark,
        topBar = {
            TopAppBar(
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                title = { Text(title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                    }
                },
                actions = {
                    if (pin != null) {
                        val prefs = com.varuna.rustify.ui.LocalAppPlatform.current.prefs()
                        val pinned = com.varuna.rustify.bridge.Pins.has(pin)
                        IconButton(onClick = { com.varuna.rustify.bridge.Pins.toggle(prefs, pin) }) {
                            Icon(
                                Icons.Default.PushPin, stringResource(if (pinned) Res.string.unpin_home else Res.string.pin_home),
                                tint = if (pinned) YtmGreen else Color.White,
                            )
                        }
                    }
                    if (onCsv != null) {
                        IconButton(onClick = onCsv) {
                            Icon(androidx.compose.material.icons.Icons.Default.TableChart, stringResource(Res.string.export_csv), tint = Color.White)
                        }
                    }
                    if (onShare != null) {
                        IconButton(onClick = onShare) {
                            Icon(Icons.Default.Share, stringResource(Res.string.ytm_share), tint = Color.White)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = YtmDark)
            )
        },
        content = content
    )
}

@Composable
internal fun YtmLoading(padding: PaddingValues) {
    Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
        CircularProgressIndicator(color = YtmGreen)
    }
}

@Composable
internal fun YtmNotFound(padding: PaddingValues) {
    Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
        Text(stringResource(Res.string.ytm_not_found), color = Color.Gray)
    }
}

/** Error state for remote loads: a graceful message + a retry button (no crash on null). */
@Composable
internal fun YtmError(padding: PaddingValues, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(24.dp)
        ) {
            Text(stringResource(Res.string.ytm_load_error), color = Color.Gray)
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = YtmGreen)
            ) {
                Text(stringResource(Res.string.ytm_retry), color = Color.Black)
            }
        }
    }
}

@Composable
fun YtmSectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
        color = Color.White,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
    )
}

/**
 * YTM track row with a custom ⋮ dropdown menu (Add to Queue, Go to Artist, Go to Album, Share).
 */
@Composable
fun YtmTrackListItem(
    track: YtmTrack,
    index: Int,
    currentTrackId: String?,
    isFavorite: Boolean,
    onFavoriteToggle: () -> Unit,
    onClick: () -> Unit,
    onAddToQueue: (() -> Unit)? = null,
    onGoToQueue: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onOpenArtist: ((String, String) -> Unit)? = null,
    onOpenAlbum: ((String, String) -> Unit)? = null
) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val full = remember(track) { track.toFullTrack() }
    val prefs = platform.prefs("rustify_settings")
    val shareAsRustify = prefs.getBoolean("share_as_rustify_link", false)
    var showMenu by remember { mutableStateOf(false) }

    Box {
        TrackRowItem(
            index = index + 1,
            track = full,
            fallbackCoverUrl = track.thumbnailUrl.takeIf { it.isNotBlank() },
            onClick = onClick,
            isLiked = isFavorite,
            isCurrentTrack = full.id == currentTrackId,
            onLikeToggle = onFavoriteToggle,
            onMoreClick = { showMenu = true }
        )
        Box(Modifier.align(Alignment.TopEnd).size(1.dp)) {
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false }
        ) {
            if (onAddToQueue != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.track_menu_add_queue)) },
                    onClick = { showMenu = false; onAddToQueue() },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) }
                )
            }
            if (onGoToQueue != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.track_menu_go_queue)) },
                    onClick = { showMenu = false; onGoToQueue() },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null) }
                )
            }
            if (onAddToPlaylist != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.track_menu_add_playlist)) },
                    onClick = { showMenu = false; onAddToPlaylist() },
                    leadingIcon = { Icon(Icons.Default.Add, null) }
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.select_songs)) },
                onClick = { showMenu = false; com.varuna.rustify.ui.components.TrackSelection.toggle(full) },
                leadingIcon = { Icon(Icons.Default.Checklist, null) }
            )
            if (track.artists.isNotEmpty() && onOpenArtist != null) {
                val a = track.artists.first()
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.track_options_view_artist)) },
                    onClick = { showMenu = false; onOpenArtist(a.id, a.name) },
                    leadingIcon = { Icon(Icons.Default.Person, null) }
                )
            }
            val albumId = track.albumId
            if (albumId != null && onOpenAlbum != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.track_menu_go_album)) },
                    onClick = { showMenu = false; onOpenAlbum(albumId, "") },
                    leadingIcon = { Icon(Icons.Default.Album, null) }
                )
            }
            val services = com.varuna.rustify.ui.LocalAppServices.current
            val downloadUriStr = prefs.getString("download_directory")
            if (downloadUriStr != null) {
                val downloadingStr = stringResource(Res.string.track_menu_getting_url)
                // Where the platform cannot download, the item says so rather than doing nothing.
                val canDownload = services.can(com.varuna.rustify.ui.AppServices.Feature.DOWNLOADS)
                DropdownMenuItem(
                    text = {
                        if (canDownload) Text(stringResource(Res.string.track_menu_download))
                        else Column {
                            Text(stringResource(Res.string.track_menu_download))
                            Text(stringResource(Res.string.feature_not_on_platform), fontSize = 12.sp)
                        }
                    },
                    enabled = canDownload,
                    onClick = {
                        showMenu = false
                        services.download(full, downloadUriStr)
                        platform.toast(downloadingStr)
                    },
                    leadingIcon = { Icon(Icons.Default.Download, null) }
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.track_menu_share)) },
                onClick = {
                    showMenu = false
                    ShareUtils.shareYtmLink(platform, LinkTarget.YtmTrack(track.videoId).canonicalUrl)
                },
                leadingIcon = { Icon(Icons.Default.Share, null) }
            )
            if (shareAsRustify) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.track_menu_share_rustify)) },
                    onClick = {
                        showMenu = false
                        ShareUtils.shareRustifyUrl(
                            platform,
                            url = LinkTarget.YtmTrack(track.videoId).canonicalUrl,
                            title = track.title,
                            subtitle = track.artists.joinToString(", ") { it.name },
                            imageUrl = track.thumbnailUrl.takeIf { it.isNotBlank() }
                        )
                    },
                    leadingIcon = { Icon(Icons.Default.Share, null) }
                )
            }
        }
    }
}
}

/** Album / artist / playlist result row (image + title + subtitle). */
@Composable
fun YtmResultRow(
    title: String,
    subtitle: String,
    imageUrl: String?,
    isCircle: Boolean,
    trailing: @Composable (() -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val shape = if (isCircle) CircleShape else rounded(4.dp)
        Surface(Modifier.size(56.dp).clip(shape), color = Color.DarkGray) {
            if (!imageUrl.isNullOrBlank()) {
                AsyncImage(imageUrl, title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(title.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Color.LightGray,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke()
    }
}

@Composable
internal fun YtmDetailHeader(
    thumbnail: String,
    title: String,
    isCircle: Boolean,
    info1: String?,
    info2: String?,
    isSaved: Boolean?,
    onSave: (() -> Unit)?,
    onPlayAll: (() -> Unit)?
) {
    Column {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top) {
            val shape = if (isCircle) CircleShape else rounded(12.dp)
            Surface(Modifier.size(120.dp).clip(shape), color = Color.DarkGray) {
                if (thumbnail.isNotBlank()) {
                    AsyncImage(thumbnail, title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Text(title.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleLarge)
                if (!info1.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(info1, color = Color.LightGray, style = MaterialTheme.typography.bodyMedium)
                }
                if (!info2.isNullOrBlank()) {
                    Text(info2, color = Color.Gray, style = MaterialTheme.typography.bodyMedium)
                }
                if (isSaved != null && onSave != null) {
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onSave,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSaved) YtmGreen else Color.DarkGray)
                    ) {
                        Icon(
                            if (isSaved) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            null, tint = if (isSaved) Color.Black else Color.White
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(if (isSaved) Res.string.ytm_unsave else Res.string.ytm_save),
                            color = if (isSaved) Color.Black else Color.White
                        )
                    }
                }
            }
        }
        if (onPlayAll != null) {
            Button(
                onClick = onPlayAll,
                colors = ButtonDefaults.buttonColors(containerColor = YtmGreen),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.Black)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.ytm_play_all), color = Color.Black)
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** Short, localized save/favorite feedback. Kept here so all YTM screens share it. */
fun com.varuna.rustify.ui.AppPlatform.ytmToast(msg: StringResource) = toast(msg)
