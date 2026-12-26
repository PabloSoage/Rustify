@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LocalFolders
import com.varuna.rustify.bridge.LocalPlaylist
import com.varuna.rustify.bridge.M3u
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.ui.components.TrackOptionsMenuBottomSheet
import com.varuna.rustify.ui.components.TrackRowItem
import kotlinx.coroutines.launch

/**
 * Where [selected] is among the tabs shown. Not its ordinal: with local music or YouTube Music off the
 * row is shorter than the enum, and the line sat under the wrong tab, or past the last one.
 */
internal fun tabIndex(tabs: List<LibraryTab>, selected: LibraryTab): Int = tabs.indexOf(selected).coerceAtLeast(0)

enum class LibraryTab {
    PLAYLISTS,
    ALBUMS,
    ARTISTS,
    TRACKS,
    LOCAL,
    YTMUSIC
}


@Composable
fun LibraryScreen(
    spotifyRepo: SpotifyRepository,
    selectedTab: LibraryTab,
    onTabSelected: (LibraryTab) -> Unit,
    selectedGroup: String,
    onGroupSelected: (String) -> Unit,
    onPlaylistClick: (String, String, List<SpotifyImage>) -> Unit,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onAddToQueue: (FullTrack) -> Unit,
    onGoToQueue: () -> Unit,
    onArtistClick: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onSmartPlaylists: () -> Unit = {},
    onStations: () -> Unit = {},
    onPodcasts: () -> Unit = {},
    onImport: () -> Unit = {},
    onWhatSong: () -> Unit = {},
    onGoToRadio: ((String, String) -> Unit)? = null,
    onShufflePlay: (List<FullTrack>) -> Unit = {},
    // The liked songs tab plays as a context of its own ("continue listening" offers it back);
    // every other tab plays a plain list.
    onLikedTrackClick: (List<FullTrack>, Int) -> Unit = onTrackClick,
    onLikedShufflePlay: (List<FullTrack>) -> Unit = onShufflePlay,
    // YouTube Music: shared repo plus navigation callbacks to the top-level NavHost screens.
    ytmRepo: YtMusicRepository? = null,
    onYtmOpenSearch: () -> Unit = {},
    onYtmOpenAlbum: (String, String) -> Unit = { _, _ -> },
    onYtmOpenArtist: (String, String) -> Unit = { _, _ -> },
    onYtmOpenLocalPlaylist: (String) -> Unit = {},
    onYtmOpenPlaylist: (String, String) -> Unit = { _, _ -> },
    onYtmPasteLink: () -> Unit = {},
    /** Whether a Spotify account is connected; its tabs offer to connect one when not. */
    isSignedIn: Boolean = true,
    onSignIn: () -> Unit = {},
    currentTrackId: String?
) {
    val darkBackground = AppBackground
    val spotifyGreen = AccentColor
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    // Remembered: Android answers a new store each call, and the effect below is keyed on it.
    val prefs = remember(platform) { platform.prefs("rustify_settings") }
    val enableLocalMusic = prefs.getBoolean("enable_local_music", true)
    val enableYtmMusic = prefs.getBoolean("enable_ytm_music", true)
    var ytmResultFilter by remember { mutableStateOf("all") }
    var ytmUseScraper by remember { mutableStateOf((prefs.getString("ytm_search_mode") ?: "api") == "scraper") }
    // React to the scraper toggle being changed elsewhere (Settings) while this screen is alive.
    androidx.compose.runtime.LaunchedEffect(prefs) {
        prefs.changes("ytm_search_mode").collect {
            ytmUseScraper = (prefs.getString("ytm_search_mode") ?: "api") == "scraper"
        }
    }
    var ytmPendingPlaylistTrack by remember { mutableStateOf<YtmTrack?>(null) }
    var showYtmCreatePlaylistDialog by remember { mutableStateOf(false) }
    var ytmNewPlaylistName by remember { mutableStateOf("") }
    
    val tabs = remember(enableLocalMusic, enableYtmMusic) {
        LibraryTab.entries.filter { tab ->
            when (tab) {
                LibraryTab.LOCAL -> enableLocalMusic
                LibraryTab.YTMUSIC -> enableYtmMusic
                else -> true
            }
        }
    }

    // -- Search bar collapsible state --
    // searchBarOffset in [-searchBarFullHeightPx, 0]; 0 = fully shown, negative = collapsed.
    var searchBarOffset by remember { mutableFloatStateOf(0f) }
    var searchBarFullHeightPx by remember { mutableFloatStateOf(0f) }
    var hasMeasuredSearchBar by remember { mutableStateOf(false) }
    var tabsHeightPx by remember { mutableFloatStateOf(0f) }
    var hasMeasuredTabs by remember { mutableStateOf(false) }
    val density = LocalDensity.current

    // Dynamic visible header height: shrinks from (searchBarHeight + tabsHeight) down
    // to tabsHeight as the bar collapses. Used as content padding-top.
    val visibleHeaderHeightDp = with(density) {
        (tabsHeightPx + (searchBarFullHeightPx + searchBarOffset).coerceAtLeast(0f)).toDp()
    }

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            // Both collapse (scroll up) and expand (scroll down) happen here.
            // When swiping up (available.y < 0), the bar collapses first before the list scrolls.
            // When swiping down (available.y > 0), the bar expands first before the list scrolls.
            // Net movement = padding shrinks/grows X + list scrolls 0 = X. 1:1 with finger.
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (hasMeasuredSearchBar) {
                    val prevOffset = searchBarOffset
                    searchBarOffset = (searchBarOffset + available.y)
                        .coerceIn(-searchBarFullHeightPx, 0f)
                    return Offset(0f, searchBarOffset - prevOffset) // consume used amount
                }
                return Offset.Zero
            }
        }
    }

    var globalSearchQuery by rememberSaveable { mutableStateOf("") }

    // Root Box: content underneath, header (bar+tabs) overlay on top.
    // The header Column translates as a block: when the bar collapses, the tabs
    // slide up to the top of the screen. The content has a FIXED padding-top
    // equal to the full header height, so the list never reflows.
    // clipToBounds prevents the bar from leaking into the status bar area.
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(darkBackground)
            .clipToBounds()
            .nestedScroll(nestedScrollConnection)
    ) {
        // --- Content (list): dynamic padding-top that shrinks as the bar collapses ---
        // Using padding change (not graphicsLayer) means the Box expands upward,
        // giving the LazyColumn more visible area — no whole-container translation,
        // no black gap at the bottom, and no scroll-position jump.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = visibleHeaderHeightDp)
        ) {
            val needsSpotify = selectedTab == LibraryTab.PLAYLISTS || selectedTab == LibraryTab.ALBUMS ||
                selectedTab == LibraryTab.ARTISTS || selectedTab == LibraryTab.TRACKS
            if (needsSpotify && !isSignedIn) {
                // The account's own lists, with no account: say so instead of an empty list that
                // looks like an empty library.
                Column(Modifier.fillMaxSize()) {
                if (selectedTab == LibraryTab.PLAYLISTS) MoreInLibrary(onSmartPlaylists, onStations, onPodcasts, onImport, onWhatSong)
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        stringResource(Res.string.library_spotify_signed_out),
                        color = Color.LightGray,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onSignIn, colors = ButtonDefaults.buttonColors(containerColor = spotifyGreen)) {
                        Text(stringResource(Res.string.spotify_sign_in), color = Color.Black)
                    }
                }
                }
            } else when (selectedTab) {
                LibraryTab.PLAYLISTS -> LibraryPlaylists(spotifyRepo, onPlaylistClick, globalSearchQuery, onSmartPlaylists, onStations, onPodcasts, onImport, onWhatSong)
                LibraryTab.ALBUMS -> LibraryAlbums(spotifyRepo, onAlbumClick, globalSearchQuery)
                LibraryTab.ARTISTS -> LibraryArtists(spotifyRepo, onArtistClick, globalSearchQuery)
                LibraryTab.TRACKS -> LibraryTracks(
                    spotifyRepo = spotifyRepo,
                    onTrackClick = onLikedTrackClick,
                    onAddToQueue = onAddToQueue,
                    onGoToQueue = onGoToQueue,
                    onAlbumClick = onAlbumClick,
                    onArtistClick = onArtistClick,
                    onGoToRadio = onGoToRadio,
                    onShufflePlay = onLikedShufflePlay,
                    currentTrackId = currentTrackId,
                    searchQuery = globalSearchQuery
                )
                LibraryTab.LOCAL -> LibraryLocalMusic(
                    spotifyRepo = spotifyRepo,
                    onTrackClick = onTrackClick,
                    onAddToQueue = onAddToQueue,
                    onGoToQueue = onGoToQueue,
                    onOpenSettings = onOpenSettings,
                    onAlbumClick = onAlbumClick,
                    onArtistClick = onArtistClick,
                    onPlaylistClick = onPlaylistClick,
                    currentTrackId = currentTrackId,
                    searchQuery = globalSearchQuery,
                    selectedGroup = selectedGroup,
                    onGroupSelected = onGroupSelected
                )
                LibraryTab.YTMUSIC -> {
                    // Fallback repo when the caller didn't hoist one (keeps preview/testing simple).
                    val repo = ytmRepo ?: remember { YtMusicRepository(platform.filesDir) }
                    YtMusicLibraryContent(
                        repo = repo,
                        searchQuery = globalSearchQuery,
                        onPasteLink = onYtmPasteLink,
                        onTrackClick = onTrackClick,
                        onOpenAlbum = onYtmOpenAlbum,
                        onOpenArtist = onYtmOpenArtist,
                        onOpenLocalPlaylist = onYtmOpenLocalPlaylist,
                        onOpenPlaylist = onYtmOpenPlaylist,
                        onAddToQueue = { tracks -> tracks.forEach { onAddToQueue(it) } },
                        onGoToQueue = onGoToQueue,
                        onAddToPlaylist = { track -> ytmPendingPlaylistTrack = track },
                        resultFilter = ytmResultFilter,
                        onFilterChanged = { ytmResultFilter = it },
                        useScraper = ytmUseScraper,
                        onToggleScraper = {
                            ytmUseScraper = !ytmUseScraper
                            prefs.putString("ytm_search_mode", if (ytmUseScraper) "scraper" else "api")
                        },
                        currentTrackId = currentTrackId
                    )
                }
            }
        }

        // --- Header overlay (search bar + tabs): translates as a single block ---
        // When searchBarOffset == 0 → fully visible (bar + tabs).
        // When searchBarOffset == -searchBarFullHeightPx → bar hidden, tabs at very top.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationY = searchBarOffset }
        ) {
            // Search bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(darkBackground)
                    .onGloballyPositioned { coordinates ->
                        val h = coordinates.size.height.toFloat()
                        if (h > 0 && !hasMeasuredSearchBar) {
                            searchBarFullHeightPx = h
                            hasMeasuredSearchBar = true
                        }
                    }
            ) {
                OutlinedTextField(
                    value = globalSearchQuery,
                    onValueChange = { globalSearchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(24.dp),
                    placeholder = { Text(stringResource(Res.string.search_placeholder), color = Color.Gray) },
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = stringResource(Res.string.nav_search), tint = Color.White)
                    },
                    trailingIcon = {
                        Row {
                            if (selectedTab == LibraryTab.YTMUSIC) {
                                var showFilterMenu by remember { mutableStateOf(false) }
                                Box {
                                    IconButton(onClick = { showFilterMenu = true }) {
                                        Icon(Icons.Default.FilterList, contentDescription = "Filter", tint = Color.White)
                                    }
                                    DropdownMenu(
                                        expanded = showFilterMenu,
                                        onDismissRequest = { showFilterMenu = false }
                                    ) {
                                        Text(stringResource(Res.string.ytm_search_filter_title), color = Color.Gray,
                                            fontSize = 11.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                                        val filters = listOf("all" to Res.string.search_filter_all, "tracks" to Res.string.search_filter_tracks,
                                            "albums" to Res.string.search_filter_albums, "artists" to Res.string.search_filter_artists,
                                            "playlists" to Res.string.search_filter_playlists)
                                        filters.forEach { (f, label) ->
                                            DropdownMenuItem(
                                                text = { Text(stringResource(label), fontSize = 14.sp,
                                                    color = if (ytmResultFilter == f) AccentColor else Color.White) },
                                                onClick = { ytmResultFilter = f; showFilterMenu = false },
                                                leadingIcon = if (ytmResultFilter == f) {{ Icon(Icons.Default.Check, null, tint = AccentColor) }}
                                                    else {{ Spacer(Modifier.size(24.dp)) }}
                                            )
                                        }
                                        HorizontalDivider(color = Color.DarkGray)
                                        DropdownMenuItem(
                                            text = { Text(stringResource(Res.string.settings_ytm_scraper), fontSize = 14.sp,
                                                color = if (ytmUseScraper) Color(0xFFE65100) else Color.White) },
                                            onClick = {
                                                ytmUseScraper = !ytmUseScraper
                                                prefs.putString("ytm_search_mode", if (ytmUseScraper) "scraper" else "api")
                                                showFilterMenu = false
                                            },
                                            leadingIcon = {
                                                Icon(Icons.Default.FilterList, null,
                                                    tint = if (ytmUseScraper) Color(0xFFE65100) else Color.White)
                                            }
                                        )
                                        HorizontalDivider(color = Color.DarkGray)
                                        DropdownMenuItem(
                                            text = { Text(stringResource(Res.string.ytm_paste_link), fontSize = 14.sp, color = Color.White) },
                                            onClick = { showFilterMenu = false; onYtmPasteLink() },
                                            leadingIcon = { Icon(Icons.Default.Add, null, tint = Color.White) }
                                        )
                                    }
                                }
                            }
                            if (globalSearchQuery.isNotEmpty()) {
                                IconButton(onClick = { globalSearchQuery = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear", tint = Color.White)
                                }
                            }
                        }
                    },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color(0xFF242424),
                        unfocusedContainerColor = Color(0xFF242424),
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = AccentColor
                    ),
                    singleLine = true
                )
            }

            // Tabs
            androidx.compose.material3.SecondaryScrollableTabRow(
                selectedTabIndex = tabIndex(tabs, selectedTab),
                containerColor = darkBackground,
                contentColor = Color.White,
                indicator = {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabIndex(tabs, selectedTab)),
                        color = spotifyGreen
                    )
                },
                modifier = Modifier.onGloballyPositioned { coordinates ->
                    val h = coordinates.size.height.toFloat()
                    if (h > 0 && !hasMeasuredTabs) {
                        tabsHeightPx = h
                        hasMeasuredTabs = true
                    }
                }
            ) {
                tabs.forEachIndexed { index, tab ->
                    val title = when (tab) {
                        LibraryTab.PLAYLISTS -> stringResource(Res.string.library_tab_playlists)
                        LibraryTab.ALBUMS -> stringResource(Res.string.library_tab_albums)
                        LibraryTab.ARTISTS -> stringResource(Res.string.library_tab_artists)
                        LibraryTab.LOCAL -> stringResource(Res.string.library_tab_local_music)
                        LibraryTab.TRACKS -> stringResource(Res.string.library_tab_liked_tracks)
                        LibraryTab.YTMUSIC -> stringResource(Res.string.ytm_title)
                    }
                    Tab(
                        selected = selectedTab == tab,
                        onClick = {
                            onTabSelected(tab)
                        },
                        text = {
                            Text(
                                text = title,
                                fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        selectedContentColor = spotifyGreen,
                        unselectedContentColor = Color.LightGray
                    )
                }
            }
        }

        // ── YTM: playlist selector dialog (uses YTM playlists, not local) ──
        if (ytmPendingPlaylistTrack != null) {
            val track = ytmPendingPlaylistTrack!!
            val repo = ytmRepo ?: remember { YtMusicRepository(platform.filesDir) }
            AlertDialog(
                onDismissRequest = { ytmPendingPlaylistTrack = null },
                title = { Text(stringResource(Res.string.local_playlist_selector_title)) },
                text = {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                ytmNewPlaylistName = ""; showYtmCreatePlaylistDialog = true
                            }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Add, null, tint = AccentColor)
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(Res.string.local_playlist_create), color = Color.White)
                        }
                        HorizontalDivider(color = Color.DarkGray)
                        val ofAccount = com.varuna.rustify.bridge.YtmAccountSession.library.playlists
                        val failedMsg = stringResource(Res.string.playlist_add_failed, track.title)
                        val addedMsg = stringResource(Res.string.local_playlist_added)
                        ofAccount.forEach { pl ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    com.varuna.rustify.bridge.YtmAccountSession.addLater(pl.playlistId, track) { platform.toast(if (it) addedMsg else failedMsg) }
                                    ytmPendingPlaylistTrack = null
                                }.padding(vertical = 12.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(pl.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(Res.string.ytm_account), color = Color.Gray, fontSize = 12.sp)
                            }
                        }
                        if (repo.playlists.isEmpty() && ofAccount.isEmpty()) {
                            Text(stringResource(Res.string.playlist_not_found), color = Color.Gray, modifier = Modifier.padding(16.dp))
                        } else {
                            repo.playlists.forEach { pl ->
                                Row(
                                    Modifier.fillMaxWidth().clickable {
                                        repo.addToPlaylist(pl.localId, track)
                                        ytmPendingPlaylistTrack = null
                                    }.padding(vertical = 12.dp, horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(pl.name, color = Color.White,
                                        fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { ytmPendingPlaylistTrack = null }) {
                        Text(stringResource(Res.string.cancel))
                    }
                }
            )
        }
        if (showYtmCreatePlaylistDialog) {
            val repo = ytmRepo ?: remember { YtMusicRepository(platform.filesDir) }
            AlertDialog(
                onDismissRequest = { showYtmCreatePlaylistDialog = false; ytmNewPlaylistName = "" },
                title = { Text(stringResource(Res.string.local_playlist_create)) },
                text = {
                    OutlinedTextField(
                        value = ytmNewPlaylistName, onValueChange = { ytmNewPlaylistName = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(Res.string.local_playlist_name_hint)) }
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (ytmNewPlaylistName.isNotBlank()) {
                            val pl = repo.createPlaylist(ytmNewPlaylistName.trim())
                            ytmPendingPlaylistTrack?.let { repo.addToPlaylist(pl.localId, it) }
                        }
                        showYtmCreatePlaylistDialog = false
                        ytmNewPlaylistName = ""
                        ytmPendingPlaylistTrack = null
                    }) { Text(stringResource(Res.string.local_playlist_create_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { showYtmCreatePlaylistDialog = false; ytmNewPlaylistName = "" }) {
                        Text(stringResource(Res.string.cancel))
                    }
                }
            )
        }
    }
}

@Composable
fun LibraryPlaylists(
    spotifyRepo: SpotifyRepository,
    onPlaylistClick: (String, String, List<SpotifyImage>) -> Unit,
    searchQuery: String = "",
    onSmartPlaylists: () -> Unit = {},
    onStations: () -> Unit = {},
    onPodcasts: () -> Unit = {},
    onImport: () -> Unit = {},
    onWhatSong: () -> Unit = {},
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
    var order by remember { mutableStateOf(com.varuna.rustify.player.LibraryOrder.read(prefs)) }
    val recent = remember { com.varuna.rustify.player.RecentContexts.read(prefs) }
    val sorted = remember(playlists.toList(), order) {
        com.varuna.rustify.player.LibraryOrder.sort(playlists.toList(), order, { it.name }) {
            recent[com.varuna.rustify.player.ContextRef.Playlist(it.id).wire]
        }
    }

    Column {
    LibraryOrderChips(order) { order = it; com.varuna.rustify.player.LibraryOrder.write(prefs, it) }
    MoreInLibrary(onSmartPlaylists, onStations, onPodcasts, onImport, onWhatSong)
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
}

/** What is in the library besides the account's lists, and so there with no account too. */
@Composable
private fun MoreInLibrary(
    onSmartPlaylists: () -> Unit,
    onStations: () -> Unit,
    onPodcasts: () -> Unit,
    onImport: () -> Unit,
    onWhatSong: () -> Unit,
) = Links(
    Res.string.smart_playlists to onSmartPlaylists,
    Res.string.radio_stations to onStations,
    Res.string.podcasts to onPodcasts,
    Res.string.what_song to onWhatSong,
    Res.string.import_playlist to onImport,
)

/** A few places to go, one after another. */
@Composable
internal fun Links(vararg places: Pair<org.jetbrains.compose.resources.StringResource, () -> Unit>) {
    androidx.compose.foundation.layout.FlowRow(Modifier.padding(horizontal = 8.dp)) {
        places.forEach { (label, open) ->
            androidx.compose.material3.TextButton(onClick = open) { Text(stringResource(label), color = AccentColor) }
        }
    }
}

/** Recent / added / A–Z, for the playlists and albums tabs; the choice is shared and remembered. */
@Composable
private fun LibraryOrderChips(
    order: com.varuna.rustify.player.LibraryOrder,
    onChange: (com.varuna.rustify.player.LibraryOrder) -> Unit,
) {
    val options = listOf(
        com.varuna.rustify.player.LibraryOrder.RECENT to Res.string.library_order_recent,
        com.varuna.rustify.player.LibraryOrder.ADDED to Res.string.library_order_added,
        com.varuna.rustify.player.LibraryOrder.ALPHABETICAL to Res.string.library_order_alpha,
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for ((value, label) in options) {
            androidx.compose.material3.FilterChip(
                selected = order == value,
                onClick = { onChange(value) },
                label = { Text(stringResource(label)) },
                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                    selectedContainerColor = AccentColor,
                    selectedLabelColor = Color.Black,
                    labelColor = Color.White
                )
            )
        }
    }
}

@Composable
fun LibraryAlbums(
    spotifyRepo: SpotifyRepository,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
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
    var order by remember { mutableStateOf(com.varuna.rustify.player.LibraryOrder.read(prefs)) }
    val recent = remember { com.varuna.rustify.player.RecentContexts.read(prefs) }
    val sorted = remember(albums.toList(), order) {
        com.varuna.rustify.player.LibraryOrder.sort(albums.toList(), order, { it.name }) {
            recent[com.varuna.rustify.player.ContextRef.Album(it.id).wire]
        }
    }

    Column {
    LibraryOrderChips(order) { order = it; com.varuna.rustify.player.LibraryOrder.write(prefs, it) }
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

@Composable
fun LibraryLocalMusic(
    spotifyRepo: SpotifyRepository,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onAddToQueue: (FullTrack) -> Unit,
    onGoToQueue: () -> Unit,
    onOpenSettings: () -> Unit,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
    onArtistClick: (String) -> Unit,
    onPlaylistClick: (String, String, List<SpotifyImage>) -> Unit,
    currentTrackId: String?,
    searchQuery: String = "",
    selectedGroup: String,
    onGroupSelected: (String) -> Unit
) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val tracks = spotifyRepo.localTracks
    val isLoading = spotifyRepo.isScanningLocalTracks
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var selectedTrackForMenu by remember { mutableStateOf<FullTrack?>(null) }

    val prefs = platform.prefs("rustify_settings")
    val localMusicDirs = prefs.getStringSet("local_music_directories", emptySet())
    
    LaunchedEffect(localMusicDirs) {
        spotifyRepo.scanLocalMusic()
    }

    val sortedTracks: List<FullTrack> = tracks.sortedBy { it.name.lowercase().trim() }

    // The sixth and last of the `contains` predicates this screen used to carry. Local files are
    // where accent-folding earns its keep most: the tags come from whatever ripped or tagged them,
    // so `Bjork` and `Björk` are both in there and neither used to find the other.
    remember(sortedTracks) {
        com.varuna.rustify.util.LocalSearch.index(
            com.varuna.rustify.util.LocalSearch.LOCAL,
            sortedTracks,
            { it.id },
            { listOf(it.name) + it.artists.map { a -> a.name } + listOf(it.album?.name.orEmpty()) }
        )
        sortedTracks
    }
    val filteredTracks: List<FullTrack> = remember(sortedTracks, searchQuery) {
        com.varuna.rustify.util.LocalSearch.filter(
            com.varuna.rustify.util.LocalSearch.LOCAL, sortedTracks, searchQuery
        ) { it.id }
    }

    val albumGroups: List<Pair<String, List<FullTrack>>> = filteredTracks.groupBy { it.album?.name ?: "Unknown Album" }
        .toList().sortedBy { it.first.lowercase().trim() }
    // Every artist of a track, not just the first: "A; B" is filed under both (ArtistSeparators).
    val artistGroups: List<Pair<String, List<FullTrack>>> = filteredTracks
        .flatMap { t -> t.artists.map { it.name }.ifEmpty { listOf("Unknown Artist") }.distinct().map { it to t } }
        .groupBy({ it.first }, { it.second })
        .toList().sortedBy { it.first.lowercase().trim() }

    val isLandscape = com.varuna.rustify.ui.isLandscape()
    val bottomPadding = if (isLandscape) 16.dp else 100.dp
    val groupOptions = listOf(
        stringResource(Res.string.local_group_tracks) to "Tracks",
        stringResource(Res.string.local_group_albums) to "Albums",
        stringResource(Res.string.local_group_artists) to "Artists",
        stringResource(Res.string.local_group_folders) to "Folders",
        stringResource(Res.string.local_group_playlists) to "Playlists",
        stringResource(Res.string.local_group_favorites) to "Favorites"
    )

    Column(modifier = Modifier.fillMaxSize()) {
        // Filter chips
        androidx.compose.foundation.lazy.LazyRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(groupOptions.size) { i ->
                val (label, key) = groupOptions[i]
                androidx.compose.material3.FilterChip(
                    selected = selectedGroup == key,
                    onClick = { onGroupSelected(key) },
                    label = { Text(label) },
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AccentColor,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        // Content
        if (localMusicDirs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(Res.string.library_local_not_configured), color = Color.Gray)
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = onOpenSettings,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentColor)
                    ) {
                        Text(stringResource(Res.string.library_local_configure_btn), color = Color.White)
                    }
                }
            }
        } else if (isLoading && tracks.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AccentColor)
            }
        } else if (errorMessage != null && tracks.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(errorMessage!!, color = MaterialTheme.colorScheme.error)
            }
        } else if (filteredTracks.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(Res.string.library_local_no_tracks), color = Color.Gray)
            }
        } else when (selectedGroup) {
            "Tracks" -> {
                val tracksLazyListState = androidx.compose.foundation.lazy.rememberLazyListState()
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = tracksLazyListState,
                        contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(filteredTracks, key = { index, t -> t.id ?: "local_${index}_${t.name.hashCode()}" }) { index, track ->
                            val cover = track.externalUri.takeIf { it.isNotBlank() }
                            TrackRowItem(
                                index = index + 1,
                                track = track,
                                fallbackCoverUrl = cover,
                                onClick = { onTrackClick(filteredTracks, index) },
                                isLiked = track.id?.let { spotifyRepo.isLocalFavorite(it) } ?: false,
                                isCurrentTrack = track.id == currentTrackId,
                                onLikeToggle = { track.id?.let { spotifyRepo.toggleLocalFavorite(it) } },
                                onMoreClick = { selectedTrackForMenu = track }
                            )
                        }
                    }
                    VerticalScrollbarWithTooltip(
                        lazyListState = tracksLazyListState,
                        itemsCount = filteredTracks.size,
                        getDateForItem = { "" },
                        onDragStateChanged = { },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(top = 8.dp, bottom = bottomPadding)
                    )
                }
            }
            "Albums" -> {
                val albumsLazyListState = androidx.compose.foundation.lazy.rememberLazyListState()
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = albumsLazyListState,
                        contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        albumGroups.forEach { (albumName, albumTracks) ->
                            item(key = "album_$albumName") {
                                val sortedTracks = albumTracks.sortedBy { it.name.lowercase() }
                                SearchResultRow(
                                    title = albumName,
                                    subtitle = pluralStringResource(Res.plurals.track_count, albumTracks.size, albumTracks.size),
                                    imageUrl = albumTracks.firstOrNull()?.externalUri,
                                    onClick = {
                                        val localId = "local_album:$albumName"
                                        SpotifyRepository.localAlbumTracks[localId] = sortedTracks
                                        onAlbumClick(localId, albumName, emptyList())
                                    }
                                )
                            }
                        }
                    }
                    VerticalScrollbarWithTooltip(
                        lazyListState = albumsLazyListState,
                        itemsCount = albumGroups.size,
                        getDateForItem = { "" },
                        onDragStateChanged = { },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(top = 8.dp, bottom = bottomPadding)
                    )
                }
            }
            "Artists" -> {
                val artistsLazyListState = androidx.compose.foundation.lazy.rememberLazyListState()
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = artistsLazyListState,
                        contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        artistGroups.forEach { (artistName, artistTracks) ->
                            item(key = "artist_$artistName") {
                                val sortedTracks = artistTracks.sortedBy { it.name.lowercase() }
                                SearchResultRow(
                                    title = artistName,
                                    subtitle = pluralStringResource(Res.plurals.track_count, artistTracks.size, artistTracks.size),
                                    imageUrl = artistTracks.firstOrNull()?.externalUri,
                                    isCircle = true,
                                    onClick = {
                                        val localId = "local_artist:$artistName"
                                        SpotifyRepository.localArtistTracks[localId] = sortedTracks
                                        onArtistClick(localId)
                                    }
                                )
                            }
                        }
                    }
                    VerticalScrollbarWithTooltip(
                        lazyListState = artistsLazyListState,
                        itemsCount = artistGroups.size,
                        getDateForItem = { "" },
                        onDragStateChanged = { },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(top = 8.dp, bottom = bottomPadding)
                    )
                }
            }

            // Local playlists: create, list, and navigate to the detail view.
            "Playlists" -> {
                val playlistsLazyListState = androidx.compose.foundation.lazy.rememberLazyListState()
                // No remember: reading the SnapshotStateList during composition recomposes on add/remove.
                val playlists = spotifyRepo.localPlaylists.filter {
                    searchQuery.isBlank() || it.name.contains(searchQuery, ignoreCase = true)
                }
                var showCreateDialog by remember { mutableStateOf(false) }
                var newPlaylistName by remember { mutableStateOf("") }
                var pendingDelete by remember { mutableStateOf<LocalPlaylist?>(null) }
                val deletedMsg = stringResource(Res.string.local_playlist_deleted)
                val m3uPlatform = com.varuna.rustify.ui.LocalAppPlatform.current
                val importM3u = com.varuna.rustify.ui.rememberOpenTextFile(
                    listOf("audio/x-mpegurl", "audio/mpegurl", "application/vnd.apple.mpegurl", "*/*")
                ) { picked ->
                    val read = picked ?: return@rememberOpenTextFile
                    read.fold(
                        onSuccess = { file ->
                            val (pl, missing) = spotifyRepo.importM3u(file.name, file.text)
                            m3uPlatform.toast(Res.string.m3u_imported, pl.trackIds.size, missing, long = true)
                        },
                        onFailure = { m3uPlatform.toast(Res.string.m3u_import_failed, long = true) },
                    )
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = playlistsLazyListState,
                        contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item(key = "create_local_playlist") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showCreateDialog = true }
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, tint = AccentColor)
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    stringResource(Res.string.local_playlist_create),
                                    color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        item(key = "import_m3u") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { importM3u() }
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.FileOpen, contentDescription = null, tint = AccentColor)
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    stringResource(Res.string.m3u_import),
                                    color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        items(playlists.size, key = { playlists[it].id }) { i ->
                            val pl = playlists[i]
                            LocalPlaylistRow(
                                playlist = pl,
                                resolvedTracks = remember(pl.id, pl.trackIds.size) {
                                    spotifyRepo.localPlaylistTracks(pl.id)
                                },
                                onClick = {
                                    val resolved = spotifyRepo.localPlaylistTracks(pl.id)
                                    SpotifyRepository.localPlaylistTracksCache[pl.id] = resolved
                                    onPlaylistClick(pl.id, pl.name, emptyList())
                                },
                                onDelete = { pendingDelete = pl }
                            )
                        }
                    }
                    VerticalScrollbarWithTooltip(
                        lazyListState = playlistsLazyListState,
                        itemsCount = playlists.size + 1,
                        getDateForItem = { "" },
                        onDragStateChanged = { },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(top = 8.dp, bottom = bottomPadding)
                    )
                }

                if (showCreateDialog) {
                    AlertDialog(
                        onDismissRequest = { showCreateDialog = false; newPlaylistName = "" },
                        title = { Text(stringResource(Res.string.local_playlist_create)) },
                        text = {
                            OutlinedTextField(
                                value = newPlaylistName,
                                onValueChange = { newPlaylistName = it },
                                singleLine = true,
                                placeholder = { Text(stringResource(Res.string.local_playlist_name_hint)) }
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                if (newPlaylistName.isNotBlank()) {
                                    spotifyRepo.createLocalPlaylist(newPlaylistName.trim())
                                }
                                showCreateDialog = false
                                newPlaylistName = ""
                            }) { Text(stringResource(Res.string.local_playlist_create_confirm)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showCreateDialog = false; newPlaylistName = "" }) {
                                Text(stringResource(Res.string.cancel))
                            }
                        }
                    )
                }

                pendingDelete?.let { pl ->
                    AlertDialog(
                        onDismissRequest = { pendingDelete = null },
                        title = { Text(stringResource(Res.string.local_playlist_delete)) },
                        text = { Text(stringResource(Res.string.local_playlist_delete_msg)) },
                        confirmButton = {
                            TextButton(onClick = {
                                spotifyRepo.deleteLocalPlaylist(pl.id)
                                platform.toast(deletedMsg)
                                pendingDelete = null
                            }) { Text(stringResource(Res.string.local_playlist_delete_confirm), color = Color(0xFFCC2200)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingDelete = null }) {
                                Text(stringResource(Res.string.cancel))
                            }
                        }
                    )
                }
            }

            // Local favorites: "local:" tracks marked as favorites.
            "Folders" -> {
                val pathById = remember(filteredTracks) {
                    filteredTracks.associate { (it.id ?: "") to it.id?.let { id -> M3u.pathOf(id) } }
                }
                val root = remember(pathById) { LocalFolders.root(pathById.values.filterNotNull()) }
                var folderAt by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
                val at = folderAt?.takeIf { LocalFolders.isUnder(it, root) } ?: root
                val level = remember(pathById, at) { LocalFolders.level(filteredTracks, { pathById[it.id ?: ""] }, at) }
                var pendingExclude by remember { mutableStateOf<LocalFolders.Folder?>(null) }
                com.varuna.rustify.ui.PlatformBackHandler(enabled = at != root) {
                    folderAt = at.substringBeforeLast('/')
                }
                val foldersLazyListState = androidx.compose.foundation.lazy.rememberLazyListState()
                LazyColumn(
                    state = foldersLazyListState,
                    contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item(key = "folder_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = at != root) { folderAt = at.substringBeforeLast('/') }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (at != root) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.Gray)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                at.removePrefix("/storage/emulated/0").ifEmpty { "/" },
                                color = Color.Gray, fontSize = 13.sp, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                    items(level.folders, key = { "folder_${it.path}" }) { folder ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { folderAt = folder.path }
                                .padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Folder, contentDescription = null, tint = AccentColor, modifier = Modifier.size(40.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(folder.name, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text(pluralStringResource(Res.plurals.track_count, folder.trackCount, folder.trackCount), color = Color.Gray, fontSize = 13.sp)
                            }
                            IconButton(onClick = { pendingExclude = folder }) {
                                Icon(Icons.Default.VisibilityOff, contentDescription = stringResource(Res.string.local_folder_exclude), tint = Color.Gray)
                            }
                        }
                    }
                    itemsIndexed(level.tracks, key = { index, t -> t.id ?: "folder_track_$index" }) { index, track ->
                        TrackRowItem(
                            index = index + 1,
                            track = track,
                            fallbackCoverUrl = track.externalUri.takeIf { it.isNotBlank() },
                            onClick = { onTrackClick(level.tracks, index) },
                            isLiked = track.id?.let { spotifyRepo.isLocalFavorite(it) } ?: false,
                            isCurrentTrack = track.id == currentTrackId,
                            onLikeToggle = { track.id?.let { spotifyRepo.toggleLocalFavorite(it) } },
                            onMoreClick = { selectedTrackForMenu = track }
                        )
                    }
                }
                pendingExclude?.let { folder ->
                    AlertDialog(
                        onDismissRequest = { pendingExclude = null },
                        title = { Text(stringResource(Res.string.local_folder_exclude)) },
                        text = { Text(stringResource(Res.string.local_folder_exclude_msg, folder.name)) },
                        confirmButton = {
                            TextButton(onClick = {
                                spotifyRepo.excludeLocalFolder(folder.path)
                                pendingExclude = null
                            }) { Text(stringResource(Res.string.local_folder_exclude_confirm)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingExclude = null }) { Text(stringResource(Res.string.cancel)) }
                        }
                    )
                }
            }
            "Favorites" -> {
                val favsLazyListState = androidx.compose.foundation.lazy.rememberLazyListState()
                // No remember: localFavoriteTracks() reads the observable localTracks and localFavoriteIds.
                val favs = spotifyRepo.localFavoriteTracks().filter {
                    searchQuery.isBlank() || it.name.contains(searchQuery, ignoreCase = true)
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = favsLazyListState,
                        contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(favs, key = { index, t -> t.id ?: "fav_${index}_${t.name.hashCode()}" }) { index, track ->
                            val cover = track.externalUri.takeIf { it.isNotBlank() }
                            TrackRowItem(
                                index = index + 1,
                                track = track,
                                fallbackCoverUrl = cover,
                                onClick = { onTrackClick(favs, index) },
                                isLiked = true,
                                isCurrentTrack = track.id == currentTrackId,
                                onLikeToggle = { track.id?.let { spotifyRepo.toggleLocalFavorite(it) } },
                                onMoreClick = { selectedTrackForMenu = track }
                            )
                        }
                    }
                    if (favs.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(stringResource(Res.string.local_favorites_empty), color = Color.Gray)
                        }
                    }
                    VerticalScrollbarWithTooltip(
                        lazyListState = favsLazyListState,
                        itemsCount = favs.size,
                        getDateForItem = { "" },
                        onDragStateChanged = { },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(top = 8.dp, bottom = bottomPadding)
                    )
                }
            }
        }
    }


    // Bottom sheet accessible from both drill-down and main views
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

/**
 * Local playlist row with a 2x2 grid of covers (deduplicated by album) and a delete button.
 */
@Composable
private fun LocalPlaylistRow(
    playlist: LocalPlaylist,
    resolvedTracks: List<FullTrack>,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LocalPlaylistCoverGrid(tracks = resolvedTracks)
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = pluralStringResource(Res.plurals.track_count, playlist.trackIds.size, playlist.trackIds.size),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.LightGray,
                maxLines = 1
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = stringResource(Res.string.local_playlist_delete),
                tint = Color.LightGray
            )
        }
    }
}

/** 2x2 grid (up to 4 covers) deduplicated by album to avoid identical artwork. */
@Composable
private fun LocalPlaylistCoverGrid(tracks: List<FullTrack>) {
    val covers = remember(tracks) {
        tracks.asSequence()
            .mapNotNull { t ->
                val imgUrl = t.album?.images?.firstOrNull()?.url?.takeIf { it.isNotBlank() }
                    ?: t.externalUri.takeIf { it.isNotBlank() }
                val key = t.album?.name?.takeIf { it.isNotBlank() } ?: imgUrl ?: t.id
                if (imgUrl != null) key to imgUrl else null
            }
            .distinctBy { it.first }
            .take(4)
            .map { it.second }
            .toList()
    }
    Surface(
        modifier = Modifier.size(56.dp).clip(RoundedCornerShape(4.dp)),
        color = Color.DarkGray
    ) {
        when (covers.size) {
            0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("♪", color = Color.White, fontSize = 22.sp)
            }
            1 -> AsyncImage(
                model = covers[0],
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            else -> Column(Modifier.fillMaxSize()) {
                val rows = covers.chunked(2)
                rows.forEach { rowItems ->
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        rowItems.forEach { url ->
                            AsyncImage(
                                model = url,
                                contentDescription = null,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                contentScale = ContentScale.Crop
                            )
                        }
                        if (rowItems.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}


