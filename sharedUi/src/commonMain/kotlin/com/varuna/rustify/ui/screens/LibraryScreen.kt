@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.varuna.rustify.ui.screens

import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.automirrored.filled.Sort
import com.varuna.rustify.ui.components.AppMenuDivider
import com.varuna.rustify.ui.components.AppMenuItem
import com.varuna.rustify.ui.components.AppMenu
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.player.LibraryOrder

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
    val orderPrefs = remember(platform) { platform.prefs() }
    var order by remember { mutableStateOf(LibraryOrder.read(orderPrefs)) }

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
                Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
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
            } else when (selectedTab) {
                LibraryTab.PLAYLISTS -> LibraryPlaylists(spotifyRepo, onPlaylistClick, order, globalSearchQuery)
                LibraryTab.ALBUMS -> LibraryAlbums(spotifyRepo, onAlbumClick, order, globalSearchQuery)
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
                                    AppMenu(showFilterMenu, { showFilterMenu = false }) {
                                        listOf("all" to Res.string.search_filter_all, "tracks" to Res.string.search_filter_tracks,
                                            "albums" to Res.string.search_filter_albums, "artists" to Res.string.search_filter_artists,
                                            "playlists" to Res.string.search_filter_playlists).forEach { (f, label) ->
                                            AppMenuItem(stringResource(label), if (ytmResultFilter == f) Icons.Default.Check else null, ytmResultFilter == f) {
                                                ytmResultFilter = f; showFilterMenu = false
                                            }
                                        }
                                        AppMenuDivider()
                                        AppMenuItem(stringResource(Res.string.settings_ytm_scraper), Icons.Default.FilterList, ytmUseScraper) {
                                            ytmUseScraper = !ytmUseScraper
                                            prefs.putString("ytm_search_mode", if (ytmUseScraper) "scraper" else "api")
                                            showFilterMenu = false
                                        }
                                        AppMenuItem(stringResource(Res.string.ytm_paste_link), Icons.Default.Add) { showFilterMenu = false; onYtmPasteLink() }
                                    }
                                }
                            }
                            if (globalSearchQuery.isNotEmpty()) {
                                IconButton(onClick = { globalSearchQuery = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear", tint = Color.White)
                                }
                            }
                            LibraryMenu(
                                order = order.takeIf { selectedTab == LibraryTab.PLAYLISTS || selectedTab == LibraryTab.ALBUMS },
                                onOrder = { order = it; LibraryOrder.write(orderPrefs, it) },
                                Res.string.smart_playlists to onSmartPlaylists,
                                Res.string.radio_stations to onStations,
                                Res.string.podcasts to onPodcasts,
                                Res.string.what_song to onWhatSong,
                                Res.string.import_playlist to onImport,
                            )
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

private val ORDERS = listOf(
    LibraryOrder.RECENT to Res.string.library_order_recent,
    LibraryOrder.ADDED to Res.string.library_order_added,
    LibraryOrder.ALPHABETICAL to Res.string.library_order_alpha,
)

/** The search bar's three dots: how the tab is ordered (null where it has no order), and the [places] with no tab of their own. */
@Composable
private fun LibraryMenu(
    order: LibraryOrder?,
    onOrder: (LibraryOrder) -> Unit,
    vararg places: Pair<org.jetbrains.compose.resources.StringResource, () -> Unit>,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.cd_more_options), tint = Color.White)
        }
        AppMenu(open, { open = false }) {
            if (order != null) {
                for ((value, label) in ORDERS) {
                    AppMenuItem(stringResource(label), if (order == value) Icons.Default.Check else Icons.AutoMirrored.Filled.Sort, order == value) { open = false; onOrder(value) }
                }
                AppMenuDivider()
            }
            for ((label, go) in places) {
                val icon = when (label) {
                    Res.string.smart_playlists -> Icons.Default.AutoAwesome
                    Res.string.radio_stations -> Icons.Default.Radio
                    Res.string.podcasts -> Icons.Default.Podcasts
                    Res.string.what_song -> Icons.Default.Mic
                    else -> Icons.AutoMirrored.Filled.PlaylistAdd
                }
                AppMenuItem(stringResource(label), icon) { open = false; go() }
            }
        }
    }
}
