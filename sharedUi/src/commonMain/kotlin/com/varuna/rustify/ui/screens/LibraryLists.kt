@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.varuna.rustify.ui.screens

import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.IconButton
import com.varuna.rustify.bridge.ListWays
import com.varuna.rustify.ui.components.FolderNameDialog
import com.varuna.rustify.ui.components.FolderPicker
import com.varuna.rustify.ui.components.ListSheet
import com.varuna.rustify.ui.components.rowClickable
import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.player.LibraryOrder
import com.varuna.rustify.ui.components.SongMenu
import com.varuna.rustify.ui.components.TrackRowItem
import kotlinx.coroutines.launch

@Composable
fun LibraryPlaylists(
    spotifyRepo: SpotifyRepository,
    onPlaylistClick: (String, String, List<SpotifyImage>) -> Unit,
    order: LibraryOrder,
    searchQuery: String = "",
) {
    val playlists = spotifyRepo.savedPlaylists
    val isLoading = spotifyRepo.isSyncingPlaylists
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (playlists.isEmpty() && !isLoading) {
            spotifyRepo.syncPlaylists()
        }
    }

    val prefs = com.varuna.rustify.ui.LocalAppPlatform.current.prefs()
    val player = com.varuna.rustify.player.LocalPlayer.current
    val recent = remember { com.varuna.rustify.player.RecentContexts.read(prefs) }
    fun played(id: String) = recent[com.varuna.rustify.player.ContextRef.Playlist(id).wire]
    var inside by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var showHidden by remember { mutableStateOf(false) }
    var menuOf by remember { mutableStateOf<Shelf?>(null) }
    val folders = ListWays.folders
    val here = folders.firstOrNull { it.id == inside }
    val searching = searchQuery.isNotBlank()
    com.varuna.rustify.ui.PlatformBackHandler(enabled = here != null && !searching) { inside = here?.inside }

    // The device's own have their tab; here they are only where one has put them in a folder.
    val all = playlists.map { Shelf.Playlist(it.id, it.name, it.owner?.name.orEmpty(), it.images) } +
        spotifyRepo.localPlaylists.filter { pl -> folders.any { pl.id in it.lists } }.map { Shelf.Playlist(it.id, it.name, "", emptyList()) }
    val (hidden, seen) = all.partition { ListWays.hidden(it.id, played(it.id)) }
    val shown = remember(all, hidden, order, folders, inside, searching, showHidden) {
        val sorted = LibraryOrder.sort(if (showHidden) all else seen, order, { it.name }) { played(it.id) }
        when {
            // Found wherever it is.
            searching -> LibraryOrder.sort(all, order, { it.name }) { played(it.id) }
            here != null -> listOf(Shelf.Up(here.name)) + folders.filter { it.inside == here.id }.map(::folderShelf) + sorted.filter { it.id in here.lists }
            else -> folders.filter { f -> f.inside == null || folders.none { it.id == f.inside } }.map(::folderShelf) +
                sorted.filter { pl -> folders.none { pl.id in it.lists } } + if (hidden.isEmpty()) emptyList() else listOf(Shelf.Hidden(hidden.size))
        }
    }

    LibraryContentList(
        isLoading = isLoading,
        errorMessage = null,
        items = if (isLoading && playlists.isEmpty()) null else shown,
        onRetry = {
            coroutineScope.launch {
                spotifyRepo.syncPlaylists()
            }
        },
        itemContent = { _, shelf ->
            when (shelf) {
                is Shelf.Playlist -> SearchResultRow(
                    title = shelf.name,
                    subtitle = shelf.owner,
                    imageUrl = shelf.images.firstOrNull()?.url,
                    onClick = { onPlaylistClick(shelf.id, shelf.name, shelf.images) },
                    onMoreClick = { menuOf = shelf },
                )
                is Shelf.Folder -> ShelfRow(Icons.Default.Folder, shelf.name, stringResource(Res.string.list_count, shelf.lists), { menuOf = shelf }) { inside = shelf.id }
                is Shelf.Up -> ShelfRow(Icons.AutoMirrored.Filled.ArrowBack, shelf.name, "") { inside = here?.inside }
                is Shelf.Hidden -> ShelfRow(if (showHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(Res.string.list_hidden, shelf.how), "") { showHidden = !showHidden }
            }
        },
        emptyMessage = "No playlists found.",
        searchQuery = searchQuery,
        search = LibrarySearch(
            name = com.varuna.rustify.util.LocalSearch.PLAYLISTS,
            id = { it.id },
            fields = { listOf(it.name, (it as? Shelf.Playlist)?.owner.orEmpty()) }
        )
    )
    menuOf?.let { shelf ->
        ShelfMenu(shelf, onPlay = {
            coroutineScope.launch {
                val songs = ListWays.listsIn(shelf.id).flatMap { id ->
                    runCatching { if (com.varuna.rustify.bridge.PlaylistRef.isLocal(id)) spotifyRepo.localPlaylistTracks(id) else spotifyRepo.getAllPlaylistTracks(id) }.getOrDefault(emptyList())
                }
                if (songs.isNotEmpty()) player.loadPlaylist(songs, 0)
            }
        }) { menuOf = null }
    }
}

/** What the playlists' tab is made of. */
private sealed interface Shelf {
    val id: String
    val name: String

    data class Playlist(override val id: String, override val name: String, val owner: String, val images: List<SpotifyImage>) : Shelf
    data class Folder(override val id: String, override val name: String, val lists: Int) : Shelf
    data class Up(override val name: String) : Shelf { override val id get() = "up" }
    data class Hidden(val how: Int) : Shelf { override val id get() = "hidden"; override val name get() = "" }
}

private fun folderShelf(folder: com.varuna.rustify.bridge.ListFolder) = Shelf.Folder(folder.id, folder.name, ListWays.listsIn(folder.id).size)

@Composable
private fun ShelfRow(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, detail: String, onMore: (() -> Unit)? = null, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().rowClickable(onClick, onMore).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp).background(tone(0x24), rounded(4.dp)), contentAlignment = Alignment.Center) { Icon(icon, null, tint = AccentColor) }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(name, color = Color.White, maxLines = 1)
            if (detail.isNotEmpty()) Text(detail, color = Color.Gray, style = MaterialTheme.typography.bodySmall)
        }
        if (onMore != null) IconButton(onMore) { Icon(Icons.Default.MoreVert, stringResource(Res.string.cd_more_options), tint = Color.LightGray) }
    }

@Composable
private fun ShelfMenu(shelf: Shelf, onPlay: () -> Unit, onDismiss: () -> Unit) {
    var moving by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    if (moving) return FolderPicker(list = (shelf as? Shelf.Playlist)?.id, folder = (shelf as? Shelf.Folder)?.id, onDismiss = onDismiss)
    if (naming) return FolderNameDialog(shelf.name, onDismiss) { ListWays.renameFolder(shelf.id, it) }
    ListSheet(shelf.name, onDismiss) {
        if (shelf is Shelf.Folder) SettingLink(stringResource(Res.string.list_play_folder), Icons.Default.PlayArrow) { onPlay(); onDismiss() }
        SettingLink(stringResource(Res.string.list_into_folder), Icons.Default.Folder) { moving = true }
        if (shelf is Shelf.Folder) {
            SettingLink(stringResource(Res.string.list_rename_folder), Icons.Default.Edit) { naming = true }
            SettingLink(stringResource(Res.string.list_remove_folder), Icons.Default.Delete, stringResource(Res.string.list_remove_folder_hint)) { ListWays.removeFolder(shelf.id); onDismiss() }
        } else {
            val hidden = ListWays.of(shelf.id).hiddenAt != null
            com.varuna.rustify.ui.screens.SettingSwitchRow(stringResource(Res.string.list_hide), stringResource(Res.string.list_hide_hint), hidden) { ListWays.hide(shelf.id, it); onDismiss() }
        }
    }
}

@Composable
fun LibraryAlbums(
    spotifyRepo: SpotifyRepository,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
    order: LibraryOrder,
    searchQuery: String = ""
) {
    val albums = spotifyRepo.savedAlbums
    val isLoading = spotifyRepo.isSyncingAlbums
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (albums.isEmpty() && !isLoading) {
            spotifyRepo.syncAlbums()
        }
    }

    val prefs = com.varuna.rustify.ui.LocalAppPlatform.current.prefs()
    val recent = remember { com.varuna.rustify.player.RecentContexts.read(prefs) }
    val sorted = remember(albums.toList(), order) {
        LibraryOrder.sort(albums.toList(), order, { it.name }) {
            recent[com.varuna.rustify.player.ContextRef.Album(it.id).wire]
        }
    }

    LibraryContentList(
        isLoading = isLoading,
        errorMessage = null,
        items = if (isLoading && albums.isEmpty()) null else sorted,
        onRetry = {
            coroutineScope.launch {
                spotifyRepo.syncAlbums()
            }
        },
        itemContent = { _, album ->
            SearchResultRow(
                title = album.name,
                subtitle = album.artists.joinToString(", ") { it.name },
                imageUrl = album.images.firstOrNull()?.url,
                onClick = { onAlbumClick(album.id, album.name, album.images) }
            )
        },
        emptyMessage = "No albums found.",
        searchQuery = searchQuery,
        search = LibrarySearch(
            name = com.varuna.rustify.util.LocalSearch.ALBUMS,
            id = { it.id },
            fields = { listOf(it.name) + it.artists.map { artist -> artist.name } }
        )
    )
}

@Composable
fun LibraryArtists(
    spotifyRepo: SpotifyRepository,
    onArtistClick: (String) -> Unit,
    searchQuery: String = ""
) {
    val artists = spotifyRepo.followedArtists
    val isLoading = spotifyRepo.isSyncingArtists
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (artists.isEmpty() && !isLoading) {
            spotifyRepo.syncArtists()
        }
    }

    LibraryContentList(
        isLoading = isLoading,
        errorMessage = null,
        items = if (isLoading && artists.isEmpty()) null else artists.toList(),
        onRetry = {
            coroutineScope.launch {
                spotifyRepo.syncArtists()
            }
        },
        itemContent = { _, artist ->
            SearchResultRow(
                title = artist.name,
                subtitle = stringResource(Res.string.search_subtitle_artist),
                imageUrl = artist.images.firstOrNull()?.url,
                isCircle = true,
                onClick = { onArtistClick(artist.id) }
            )
        },
        emptyMessage = "No artists found.",
        searchQuery = searchQuery,
        search = LibrarySearch(
            name = com.varuna.rustify.util.LocalSearch.ARTISTS,
            id = { it.id },
            fields = { listOf(it.name) }
        )
    )
}

@Composable
fun LibraryTracks(
    spotifyRepo: SpotifyRepository,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onAddToQueue: (FullTrack) -> Unit,
    onGoToQueue: () -> Unit,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
    onArtistClick: (String) -> Unit,
    onGoToRadio: ((String, String) -> Unit)? = null,
    onShufflePlay: (List<FullTrack>) -> Unit = {},
    currentTrackId: String?,
    searchQuery: String = ""
) {
    val tracks = spotifyRepo.likedTracks
    val isSyncing = spotifyRepo.isSyncingLikedTracks
    val coroutineScope = rememberCoroutineScope()
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val lazyListState = rememberLazyListState()
    var isScrollbarDragging by remember { mutableStateOf(false) }
    var selectedTrackForMenu by remember { mutableStateOf<FullTrack?>(null) }
    val isLandscape = com.varuna.rustify.ui.isLandscape()
    val bottomPadding = if (isLandscape) 16.dp else 100.dp

    // The album is in the
    // fields as well as the title and the artists — remembering "that song from Kid A" and not its
    // name is exactly how people look for a song, and the old `contains` could not answer it.
    val filteredTracks = rememberFound(com.varuna.rustify.util.LocalSearch.TRACKS, tracks, searchQuery, { it.id }) {
        listOf(it.name) + it.artists.map { a -> a.name } + listOf(it.album?.name.orEmpty())
    }

    Column(modifier = Modifier.fillMaxSize()) {

        // Pull-to-refresh, like the other library sections: forces a real sync so a list left stale
        // by a network error can be retried in place. The indicator follows the repo's sync flag.
        PullToRefreshBox(
            isRefreshing = isSyncing,
            onRefresh = { coroutineScope.launch { runCatching { spotifyRepo.syncLikedTracks() } } },
            modifier = Modifier.fillMaxSize()
        ) {
        if (tracks.isEmpty() && isSyncing) {
            Box(modifier = Modifier.fillMaxSize()) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = AccentColor
                )
            }
        } else if (tracks.isEmpty()) {
            // Still a scrollable list so the empty state can be pulled to refresh.
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().height(240.dp)) {
                        Text(
                            text = stringResource(Res.string.library_no_liked),
                            color = Color.Gray,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier
                            .size(36.dp)
                            .clickable {
                                if (tracks.isNotEmpty()) {
                                    onTrackClick(tracks.toList(), 0)
                                }
                            },
                        shape = CircleShape,
                        color = AccentColor
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = stringResource(Res.string.match_play),
                                tint = Color.Black,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .size(36.dp)
                            .clickable {
                                if (tracks.isNotEmpty()) {
                                    onShufflePlay(tracks.toList())
                                }
                            },
                        shape = CircleShape,
                        color = AccentColor
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shuffle,
                                contentDescription = stringResource(Res.string.cd_shuffle_play),
                                tint = Color.Black,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = lazyListState,
                        contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
                        modifier = Modifier.fillMaxSize()
                    ) {
                    itemsIndexed(filteredTracks, key = { index, track -> track.id ?: "local_${index}_${track.name.hashCode()}" }) { index, track ->
                        val trackId = track.id ?: ""
                        val isLiked = spotifyRepo.isTrackLiked(trackId)
                        
                        val dismissState = rememberSwipeToDismissBoxState(
                            positionalThreshold = { it * 0.4f }
                        )

                        LaunchedEffect(dismissState.currentValue) {
                            if (dismissState.currentValue == SwipeToDismissBoxValue.StartToEnd) {
                                onAddToQueue(track)
                                platform.toast(Res.string.added_to_queue)
                                dismissState.snapTo(SwipeToDismissBoxValue.Settled)
                            }
                        }

                        SwipeToDismissBox(
                            state = dismissState,
                            backgroundContent = {
                                val color by animateColorAsState(
                                    if (dismissState.targetValue == SwipeToDismissBoxValue.StartToEnd)
                                        AccentColor else Color.Transparent,
                                    animationSpec = tween(300),
                                    label = "SwipeBackgroundColor"
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(color)
                                        .padding(horizontal = 20.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (dismissState.targetValue == SwipeToDismissBoxValue.StartToEnd) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                            contentDescription = stringResource(Res.string.track_menu_add_queue),
                                            tint = Color.White
                                        )
                                    }
                                }
                            },
                            enableDismissFromEndToStart = false,
                            content = {
                                TrackRowItem(
                                    index = index + 1,
                                    track = track,
                                    fallbackCoverUrl = null,
                                    onClick = { onTrackClick(filteredTracks, index) },
                                    isLiked = isLiked,
                                    isCurrentTrack = track.id == currentTrackId,
                                    onLikeToggle = {
                                        coroutineScope.launch {
                                            spotifyRepo.toggleLikeTrack(track)
                                        }
                                    },
                                    isScrollbarDragging = isScrollbarDragging,
                                    onMoreClick = { selectedTrackForMenu = track },
                                    modifier = Modifier.background(PageBackground)
                                )
                            }
                        )
                    }
                }

                VerticalScrollbarWithTooltip(
                    lazyListState = lazyListState,
                    itemsCount = tracks.size,
                    getDateForItem = { index ->
                        val track = tracks.getOrNull(index)
                        formatAddedAt(track?.addedAt)
                    },
                    onDragStateChanged = { isScrollbarDragging = it },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = 8.dp, bottom = bottomPadding)
                )
            }
        }
        }
        }
    }

    selectedTrackForMenu?.let { track ->
        SongMenu(track, spotifyRepo, { selectedTrackForMenu = null }, onAddToQueue, onGoToQueue, onAlbumClick, onArtistClick, onGoToRadio)
    }
}

/**
 * How a list is searched, when it is searched in the core — point J.
 *
 * Supplying one of these replaces the old per-tab `contains` predicate: the list is folded once when
 * it changes, and each keystroke asks the core for ids in ranked order. [fields] are in importance
 * order, `fields[0]` being what the thing is called.
 */
data class LibrarySearch<T>(
    /** Which index to keep it under — one of the constants on [com.varuna.rustify.util.LocalSearch]. */
    val name: String,
    val id: (T) -> String?,
    val fields: (T) -> List<String>
)

@Composable
fun <T> LibraryContentList(
    isLoading: Boolean,
    errorMessage: String?,
    items: List<T>?,
    onRetry: () -> Unit,
    itemContent: @Composable (Int, T) -> Unit,
    emptyMessage: String,
    filterPredicate: ((T, String) -> Boolean)? = null,
    search: LibrarySearch<T>? = null,
    searchQuery: String = ""
) {
    val filteredItems = when {
        items == null || searchQuery.isBlank() -> items
        search != null -> rememberFound(search.name, items, searchQuery, search.id, search.fields)
        filterPredicate != null -> remember(items, searchQuery) { items.filter { filterPredicate(it, searchQuery) } }
        else -> items
    }

    val isLandscape = com.varuna.rustify.ui.isLandscape()
    val bottomPadding = if (isLandscape) 16.dp else 100.dp
    
    Column(modifier = Modifier.fillMaxSize()) {
        // Pull-to-refresh forces a real reload (onRetry runs the network sync) for cached sections,
        // so a section left with stale or empty cache after a network error can be retried without
        // clearing the image cache and reopening the app. The indicator is driven by isLoading (the
        // repo's sync flag). The empty state is still a scrollable LazyColumn, so it can be pulled to
        // refresh even with no results.
        PullToRefreshBox(
            isRefreshing = isLoading,
            onRefresh = onRetry,
            modifier = Modifier.fillMaxSize()
        ) {
            if (isLoading && items == null) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = AccentColor
                )
            } else if (errorMessage != null && items == null) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(errorMessage, color = MaterialTheme.colorScheme.error)
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = onRetry,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentColor)
                    ) {
                        Text(stringResource(Res.string.general_retry), color = Color.White)
                    }
                }
            } else if (filteredItems != null) {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = bottomPadding)
                ) {
                    
                    if (filteredItems.isEmpty()) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                                Text(text = emptyMessage, color = Color.Gray)
                            }
                        }
                    } else {
                        itemsIndexed(filteredItems) { index, item ->
                            itemContent(index, item)
                        }
                    }
                }
            }
        }
}
}

fun formatAddedAt(addedAt: String?): String {
    if (addedAt.isNullOrEmpty()) return ""
    try {
        if (addedAt.length >= 7) {
            val year = addedAt.substring(0, 4)
            val monthNum = addedAt.substring(5, 7)
            val monthName = when (monthNum) {
                "01" -> "Jan"
                "02" -> "Feb"
                "03" -> "Mar"
                "04" -> "Apr"
                "05" -> "May"
                "06" -> "Jun"
                "07" -> "Jul"
                "08" -> "Aug"
                "09" -> "Sep"
                "10" -> "Oct"
                "11" -> "Nov"
                "12" -> "Dec"
                else -> ""
            }
            return if (monthName.isNotEmpty()) "$monthName $year" else year
        }
    } catch (_: Exception) {
        // ignore
    }
    return ""
}
