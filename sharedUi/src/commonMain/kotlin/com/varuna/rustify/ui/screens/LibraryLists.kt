@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.varuna.rustify.ui.screens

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
import com.varuna.rustify.ui.components.TrackOptionsMenuBottomSheet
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
    val recent = remember { com.varuna.rustify.player.RecentContexts.read(prefs) }
    val sorted = remember(playlists.toList(), order) {
        LibraryOrder.sort(playlists.toList(), order, { it.name }) {
            recent[com.varuna.rustify.player.ContextRef.Playlist(it.id).wire]
        }
    }

    LibraryContentList(
        isLoading = isLoading,
        errorMessage = null,
        items = if (isLoading && playlists.isEmpty()) null else sorted,
        onRetry = {
            coroutineScope.launch {
                spotifyRepo.syncPlaylists()
            }
        },
        itemContent = { _, playlist ->
            SearchResultRow(
                title = playlist.name,
                subtitle = playlist.owner?.name ?: "Unknown",
                imageUrl = playlist.images.firstOrNull()?.url,
                onClick = { onPlaylistClick(playlist.id, playlist.name, playlist.images) }
            )
        },
        emptyMessage = "No playlists found.",
        searchQuery = searchQuery,
        search = LibrarySearch(
            name = com.varuna.rustify.util.LocalSearch.PLAYLISTS,
            id = { it.id },
            fields = { listOf(it.name, it.owner?.name.orEmpty()) }
        )
    )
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

    // Folded once when the list changes; each keystroke only sends the query. The album is in the
    // fields as well as the title and the artists — remembering "that song from Kid A" and not its
    // name is exactly how people look for a song, and the old `contains` could not answer it.
    remember(tracks) {
        com.varuna.rustify.util.LocalSearch.index(
            com.varuna.rustify.util.LocalSearch.TRACKS,
            tracks,
            { it.id },
            { listOf(it.name) + it.artists.map { a -> a.name } + listOf(it.album?.name.orEmpty()) }
        )
        tracks
    }
    val filteredTracks = remember(tracks, searchQuery) {
        com.varuna.rustify.util.LocalSearch.filter(
            com.varuna.rustify.util.LocalSearch.TRACKS, tracks, searchQuery
        ) { it.id }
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
                                contentDescription = "Play",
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
                                            contentDescription = "Add to Queue",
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
                                    modifier = Modifier.background(AppBackground)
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

    if (selectedTrackForMenu != null) {
        TrackOptionsMenuBottomSheet(
            track = selectedTrackForMenu!!,
            spotifyRepo = spotifyRepo,
            onDismiss = { selectedTrackForMenu = null },
            onAddToQueue = {
                onAddToQueue(selectedTrackForMenu!!)
                selectedTrackForMenu = null
            },
            onGoToQueue = {
                onGoToQueue()
                selectedTrackForMenu = null
            },
            onGoToAlbum = { id, name, images ->
                onAlbumClick(id, name, images)
                selectedTrackForMenu = null
            },
            onGoToArtist = { id ->
                onArtistClick(id)
                selectedTrackForMenu = null
            },
            onGoToRadio = onGoToRadio?.let { cb -> {
                val t = selectedTrackForMenu!!
                cb(t.id ?: "", t.name)
                selectedTrackForMenu = null
            } },
            onRemoveFromPlaylist = null
        )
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
    // Folding happens when the list changes, not when the query does. That split is the whole point
    // of the index: the expensive half is paid once per load rather than once per keystroke.
    remember(items, search?.name) {
        if (items != null && search != null) {
            com.varuna.rustify.util.LocalSearch.index(search.name, items, search.id, search.fields)
        }
        items
    }
    val filteredItems = remember(items, searchQuery, search?.name) {
        when {
            items == null -> null
            searchQuery.isBlank() -> items
            search != null ->
                com.varuna.rustify.util.LocalSearch.filter(search.name, items, searchQuery, search.id)
            filterPredicate != null -> items.filter { filterPredicate(it, searchQuery) }
            else -> items
        }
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
