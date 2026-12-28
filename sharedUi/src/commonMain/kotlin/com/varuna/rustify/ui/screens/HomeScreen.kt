package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.components.AppMenuDivider
import com.varuna.rustify.ui.components.AppMenuItem
import com.varuna.rustify.ui.components.AppMenu
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.BrowseSection
import com.varuna.rustify.bridge.BrowseSectionItem
import com.varuna.rustify.bridge.FeedProvider
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.HomeFeedMixer
import com.varuna.rustify.bridge.HomeFeedMode
import com.varuna.rustify.bridge.MixedCollectionItem
import com.varuna.rustify.bridge.MixedTrackItem
import com.varuna.rustify.bridge.YtmHome
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.ui.components.PlaylistItemCard
import com.varuna.rustify.ui.components.ProviderBadge
import com.varuna.rustify.ui.components.ProviderSectionHeader
import com.varuna.rustify.ui.components.SpotifyBrandColor
import com.varuna.rustify.ui.components.YouTubeMusicBrandColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.TextButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    spotifyRepo: com.varuna.rustify.bridge.SpotifyRepository,
    browseSections: List<BrowseSection>?,
    isRunning: Boolean,
    errorMessage: String?,
    onRetry: () -> Unit,
    onItemClick: (BrowseSectionItem) -> Unit,
    onSettingsClick: () -> Unit,
    onDownloadsClick: () -> Unit,
    onNewReleasesClick: () -> Unit,
    onMetricsClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDjClick: () -> Unit = {},
    onSoundsClick: () -> Unit = {},
    onTravelClick: () -> Unit = {},
    onWebPlayerClick: () -> Unit = {},
    /** What you were in the middle of, newest first. Empty is the normal state on a fresh install. */
    continueListening: List<com.varuna.rustify.bridge.ListeningSession> = emptyList(),
    /** The row being resumed, if any: refetching a long playlist is several round trips. */
    resumingId: String? = null,
    onResumeListening: (com.varuna.rustify.bridge.ListeningSession) -> Unit = {},
    onForgetListening: (com.varuna.rustify.bridge.ListeningSession) -> Unit = {},
    /** No Spotify account connected: the sections' place offers to connect one. */
    isSignedIn: Boolean = true,
    /** The saved session was revoked, rather than never having existed. */
    sessionExpired: Boolean = false,
    onSignIn: () -> Unit = {},
    /** What Home shows without an account: recent albums, charts, moods (see PublicHome). */
    publicSections: List<BrowseSection> = emptyList(),
    /** What the history offers again; nothing on a fresh install. */
    again: com.varuna.rustify.bridge.ListenAgain = com.varuna.rustify.bridge.ListenAgain(),
    againActions: HomeAgainActions? = null,
    /** Selected recommendations feed view (`All`, `Spotify`, `YouTube Music`, `Mix`). */
    feedMode: HomeFeedMode = HomeFeedMode.ALL,
    onFeedModeChange: (HomeFeedMode) -> Unit = {},
    /** Independent YouTube Music Home recommendations state and callbacks. */
    ytmHome: YtmHome? = null,
    ytmLoading: Boolean = false,
    ytmError: Boolean = false,
    ytmConnected: Boolean = false,
    currentTrackId: String? = null,
    onRefreshYtm: () -> Unit = {},
    onConnectYtm: () -> Unit = {},
    onYtmTrackClick: (List<FullTrack>, Int) -> Unit = { _, _ -> },
    onYtmOpenAlbum: (String, String) -> Unit = { _, _ -> },
    onYtmOpenArtist: (String, String) -> Unit = { _, _ -> },
    onYtmOpenPlaylist: (String, String) -> Unit = { _, _ -> },
) {
    val darkBackground = AppBackground
    val gradientColor = Color(0xFF2E2E2E)

    Box(modifier = modifier.fillMaxSize().background(darkBackground)) {
        // Aesthetic Top Gradient Background
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(gradientColor, Color.Transparent)
                    )
                )
        )

        // Home always draws. It used to swap the whole screen for a spinner or an error, which took
        // the menu (settings, downloads, metrics) and "continue listening" with it whenever Spotify
        // could not be reached; the state of Spotify's sections is now one row among the others.
        run {
            val isLandscape = com.varuna.rustify.ui.isLandscape()
            val bottomPadding = if (isLandscape) 16.dp else 100.dp

            var menuOpen by remember { mutableStateOf(false) }
            // Jam is reachable from the queue sheet too, but a guest joins before playing anything.
            var showJam by remember { mutableStateOf(false) }
            val services = com.varuna.rustify.ui.LocalAppServices.current
            if (showJam) services.JamDialog(onDismiss = { showJam = false })
            var showDevices by remember { mutableStateOf(false) }
            if (showDevices) MyDevicesDialog(onDismiss = { showDevices = false })
            val activeDownloads by services.activeDownloadCount.collectAsState()
            val spotifyList = if (isSignedIn) browseSections.orEmpty() else publicSections
            val homeMixCurrent = com.varuna.rustify.bridge.HomeMixes.current
            val spotifyTracksForMix = remember(again.songs, homeMixCurrent) {
                val fromMix = homeMixCurrent.yours
                    .filter { com.varuna.rustify.bridge.TrackRef.parse(it.id) is com.varuna.rustify.bridge.TrackRef.Spotify }
                val fromAgain = again.songs
                    .filter { com.varuna.rustify.bridge.TrackRef.parse(it.trackId) is com.varuna.rustify.bridge.TrackRef.Spotify }
                    .map { it.toFullTrack() }
                fromMix + fromAgain
            }
            val mixedFeed = remember(spotifyList, spotifyTracksForMix, ytmHome, feedMode) {
                if (feedMode == HomeFeedMode.MIX) {
                    HomeFeedMixer.buildMix(
                        spotifySections = spotifyList,
                        spotifyTracks = spotifyTracksForMix,
                        ytmHome = ytmHome,
                    )
                } else null
            }

            PullToRefreshBox(
                isRefreshing = isRunning,
                onRefresh = onRetry,
                modifier = Modifier.fillMaxSize()
            ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 16.dp, bottom = bottomPadding)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val currentHour = com.varuna.rustify.ui.currentHourOfDay()
                        val greeting = when (currentHour) {
                            in 5..11 -> org.jetbrains.compose.resources.stringResource(Res.string.home_greeting_morning)
                            in 12..17 -> org.jetbrains.compose.resources.stringResource(Res.string.home_greeting_afternoon)
                            else -> org.jetbrains.compose.resources.stringResource(Res.string.home_greeting_evening)
                        }
                        Text(
                            text = greeting,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        )

                        // Resolve menu labels outside the DropdownMenu, whose Popup may not
                        // inherit the overridden LocalContext used for localization.
                        val djLabel = stringResource(Res.string.home_dj)
                        val travelLabel = stringResource(Res.string.home_travel)
                        val newReleasesLabel = stringResource(Res.string.home_new_releases)
                        val metricsLabel = stringResource(Res.string.home_metrics)
                        val webPlayerLabel = stringResource(Res.string.web_player_title)
                        val downloadsLabel = stringResource(Res.string.home_downloads)
                        val settingsLabel = stringResource(Res.string.home_settings)
                        val jamLabel = stringResource(Res.string.jam_title)
                        val devicesLabel = stringResource(Res.string.my_devices)

                        // Hamburger icon opens a small context menu, with icons and labels
                        // aligned via DropdownMenuItem's leadingIcon slot.
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                if (activeDownloads > 0) {
                                    androidx.compose.material3.BadgedBox(
                                        badge = {
                                            androidx.compose.material3.Badge(containerColor = Color.Red) {
                                                Text(activeDownloads.toString(), color = Color.White)
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Default.Menu, contentDescription = stringResource(Res.string.a11y_open_menu), tint = Color.White)
                                    }
                                } else {
                                    Icon(Icons.Default.Menu, contentDescription = stringResource(Res.string.a11y_open_menu), tint = Color.White)
                                }
                            }

                            AppMenu(menuOpen, { menuOpen = false }) {
                                AppMenuItem(djLabel, Icons.Default.Radio) { menuOpen = false; onDjClick() }
                                AppMenuItem(jamLabel, Icons.Default.Groups) { menuOpen = false; showJam = true }
                                AppMenuItem(travelLabel, Icons.Default.Map) { menuOpen = false; onTravelClick() }
                                AppMenuItem(newReleasesLabel, Icons.Default.NewReleases) { menuOpen = false; onNewReleasesClick() }
                                AppMenuDivider()
                                AppMenuItem(metricsLabel, Icons.Default.BarChart) { menuOpen = false; onMetricsClick() }
                                AppMenuItem(downloadsLabel, Icons.Default.FileDownload, badge = activeDownloads) { menuOpen = false; onDownloadsClick() }
                                AppMenuItem(devicesLabel, Icons.Default.Devices) { menuOpen = false; showDevices = true }
                                AppMenuItem(webPlayerLabel, Icons.Default.Public) { menuOpen = false; onWebPlayerClick() }
                                AppMenuDivider()
                                AppMenuItem(settingsLabel, Icons.Default.Settings) { menuOpen = false; onSettingsClick() }
                            }
                        }
                    }
                }

                item(key = "feed-mode-bar") {
                    HomeFeedModeBar(
                        selected = feedMode,
                        onSelect = onFeedModeChange,
                    )
                }

                // December: "your year" in sight, as Spotify does with its Wrapped (docs `31` §13.3).
                // The recap itself is there all year from the stats screen.
                val year = com.varuna.rustify.ui.currentYear()
                val december = com.varuna.rustify.platform.currentTimeMillis() >=
                    com.varuna.rustify.ui.startOfYearMillis(year + 1) - 31L * 24 * 3_600_000
                if (december) {
                    item {
                        var showRecap by remember { mutableStateOf(false) }
                        if (showRecap) RecapDialog(year = year, spotifyRepo = spotifyRepo, onDismiss = { showRecap = false })
                        androidx.compose.material3.Card(
                            onClick = { showRecap = true },
                            colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = AccentColor),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Text(
                                org.jetbrains.compose.resources.stringResource(Res.string.recap_open, year),
                                color = Color.Black, fontWeight = FontWeight.Black, fontSize = 18.sp,
                                modifier = Modifier.padding(20.dp)
                            )
                        }
                    }
                }

                if (againActions != null) {
                    item(key = "quick-access") { QuickAccess(again.shortcuts, againActions) }
                    item(key = "sounds") { AskForSound(onSoundsClick) }
                }

                // "Continue listening" — before the browse sections, because it is the only row
                // that is about what *you* were doing rather than what Spotify suggests.
                if (continueListening.isNotEmpty()) {
                    item {
                        ContinueListeningRow(
                            sessions = continueListening,
                            resumingId = resumingId,
                            onResume = onResumeListening,
                            onForget = onForgetListening
                        )
                    }
                }

                if (againActions != null && again.songs.isNotEmpty()) {
                    item(key = "listen-again") { ListenAgainRow(again.songs, againActions) }
                }
                if (againActions != null) {
                    item(key = "mixes") { MixesRow(com.varuna.rustify.bridge.HomeMixes.current, againActions) }
                }

                // ── Spotify Recommendations (ALL or SPOTIFY) ──
                if (feedMode == HomeFeedMode.ALL || feedMode == HomeFeedMode.SPOTIFY) {
                    item(key = "spotify-rec-header") {
                        ProviderSectionHeader(
                            provider = FeedProvider.SPOTIFY,
                            title = stringResource(Res.string.home_spotify_recommendations),
                            refreshing = isRunning,
                            refreshContentDescription = stringResource(Res.string.home_refresh_spotify),
                            onRefresh = onRetry,
                        )
                    }

                    when {
                        !isSignedIn -> item(key = "spotify-signin") {
                            SignInCard(sessionExpired = sessionExpired, onSignIn = onSignIn)
                        }
                        browseSections == null && isRunning -> item(key = "spotify-loading") {
                            Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = SpotifyBrandColor)
                            }
                        }
                        errorMessage != null -> item(key = "spotify-error") {
                            OfflineNotice(
                                showingCached = browseSections != null,
                                detail = errorMessage,
                                onRetry = onRetry
                            )
                        }
                        browseSections != null && browseSections.isEmpty() -> item(key = "spotify-empty") {
                            ProviderEmptyState(
                                message = stringResource(Res.string.home_spotify_empty),
                                onRetry = onRetry,
                            )
                        }
                    }

                    items(spotifyList, key = { "sp:${it.id}:${it.title}" }) { section ->
                        BrowseSectionView(section = section, onItemClick = onItemClick)
                    }
                }

                // ── YouTube Music Recommendations (ALL or YOUTUBE_MUSIC) ──
                if (feedMode == HomeFeedMode.ALL || feedMode == HomeFeedMode.YOUTUBE_MUSIC) {
                    item(key = "ytm-rec-header") {
                        ProviderSectionHeader(
                            provider = FeedProvider.YOUTUBE_MUSIC,
                            title = stringResource(Res.string.home_ytm_recommendations),
                            refreshing = ytmLoading,
                            refreshContentDescription = stringResource(Res.string.home_refresh_ytm),
                            onRefresh = onRefreshYtm,
                        )
                    }

                    if (!ytmConnected) {
                        item(key = "ytm-connect-banner") {
                            YtmConnectBanner(onConnect = onConnectYtm)
                        }
                    }

                    val shelves = ytmHome?.shelves.orEmpty()
                    when {
                        shelves.isNotEmpty() -> {
                            if (ytmError) {
                                item(key = "ytm-cached-error") {
                                    OfflineNotice(
                                        showingCached = true,
                                        detail = stringResource(Res.string.ytm_home_load_failed),
                                        onRetry = onRefreshYtm,
                                    )
                                }
                            }
                            items(shelves, key = { "ytm:${it.id}" }) { shelf ->
                                YtmShelf(
                                    shelf = shelf,
                                    currentTrackId = currentTrackId,
                                    onTrackClick = onYtmTrackClick,
                                    onOpenAlbum = onYtmOpenAlbum,
                                    onOpenArtist = onYtmOpenArtist,
                                    onOpenPlaylist = onYtmOpenPlaylist,
                                )
                            }
                        }
                        ytmLoading -> item(key = "ytm-loading") {
                            Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = YouTubeMusicBrandColor)
                            }
                        }
                        ytmError -> item(key = "ytm-error") {
                            OfflineNotice(
                                showingCached = false,
                                detail = stringResource(Res.string.ytm_home_load_failed),
                                onRetry = onRefreshYtm,
                            )
                        }
                        else -> item(key = "ytm-empty") {
                            ProviderEmptyState(
                                message = stringResource(Res.string.home_ytm_empty),
                                onRetry = onRefreshYtm,
                            )
                        }
                    }
                }

                // ── Mixed Feed (MIX) ──
                if (feedMode == HomeFeedMode.MIX) {
                    val mix = mixedFeed
                    if ((isRunning || ytmLoading) && (mix == null || mix.isEmpty)) {
                        item(key = "mix-loading") {
                            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = AccentColor)
                            }
                        }
                    } else if (mix == null || mix.isEmpty) {
                        item(key = "mix-empty") {
                            ProviderEmptyState(
                                message = stringResource(Res.string.home_mix_empty),
                                onRetry = { onRetry(); onRefreshYtm() },
                            )
                        }
                    } else {
                        if (mix.tracks.isNotEmpty()) {
                            item(key = "mix-tracks") {
                                MixedTracksSection(
                                    tracks = mix.tracks,
                                    currentTrackId = currentTrackId,
                                    onPlay = { list, index -> onYtmTrackClick(list, index) },
                                )
                            }
                        }
                        if (mix.collections.isNotEmpty()) {
                            item(key = "mix-collections") {
                                MixedCollectionsSection(
                                    collections = mix.collections,
                                    onSpotifyClick = onItemClick,
                                    onYtmOpenAlbum = onYtmOpenAlbum,
                                    onYtmOpenPlaylist = onYtmOpenPlaylist,
                                )
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun HomeFeedModeBar(
    selected: HomeFeedMode,
    onSelect: (HomeFeedMode) -> Unit,
) {
    val items = listOf(
        HomeFeedMode.ALL to stringResource(Res.string.home_tab_all),
        HomeFeedMode.SPOTIFY to stringResource(Res.string.provider_spotify),
        HomeFeedMode.YOUTUBE_MUSIC to stringResource(Res.string.provider_ytm),
        HomeFeedMode.MIX to stringResource(Res.string.home_tab_mix),
    )
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.first.prefValue }) { (mode, label) ->
            val isSelected = selected == mode
            val selectedColor = when (mode) {
                HomeFeedMode.YOUTUBE_MUSIC -> YouTubeMusicBrandColor
                HomeFeedMode.SPOTIFY -> SpotifyBrandColor
                else -> AccentColor
            }
            val selectedTextColor = if (mode == HomeFeedMode.YOUTUBE_MUSIC) Color.White else Color.Black
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(mode) },
                label = {
                    Text(
                        text = label,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 13.sp,
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color(0xFF1E1E1E),
                    labelColor = Color.LightGray,
                    selectedContainerColor = selectedColor,
                    selectedLabelColor = selectedTextColor,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = Color(0xFF2E2E2E),
                    selectedBorderColor = Color.Transparent,
                ),
                shape = RoundedCornerShape(999.dp),
            )
        }
    }
}

@Composable
private fun YtmConnectBanner(onConnect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1E1E1E))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.home_ytm_connect_title),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(Res.string.home_ytm_connect_body),
                color = Color.Gray,
                fontSize = 12.sp,
                maxLines = 2,
            )
        }
        Button(
            onClick = onConnect,
            colors = ButtonDefaults.buttonColors(containerColor = YouTubeMusicBrandColor, contentColor = Color.White),
            shape = RoundedCornerShape(999.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Text(stringResource(Res.string.ytm_account_connect), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ProviderEmptyState(message: String, onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1A1A1A))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, color = Color.Gray, fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) {
            Text(stringResource(Res.string.general_retry), color = AccentColor)
        }
    }
}

@Composable
private fun MixedTracksSection(
    tracks: List<MixedTrackItem>,
    currentTrackId: String?,
    onPlay: (List<FullTrack>, Int) -> Unit,
) {
    val fullList = remember(tracks) { tracks.map { it.track } }
    val spotifyLabel = stringResource(Res.string.provider_spotify)
    val ytmLabel = stringResource(Res.string.provider_ytm)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(
            text = stringResource(Res.string.home_mix_tracks_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = Color.White),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(tracks, key = { idx, item -> "${item.provider}:${item.track.id}:$idx" }) { i, item ->
                val isPlaying = currentTrackId != null && currentTrackId == item.track.id
                val cover = item.track.album?.images?.firstOrNull()?.url.orEmpty()
                Column(
                    modifier = Modifier.width(144.dp).clickable { onPlay(fullList, i) }
                ) {
                    Box(modifier = Modifier.size(144.dp)) {
                        AsyncImage(
                            model = cover.ifBlank { null },
                            contentDescription = item.track.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(0xFF2A2A2A)),
                        )
                        ProviderBadge(
                            provider = item.provider,
                            label = if (item.provider == FeedProvider.SPOTIFY) spotifyLabel else ytmLabel,
                            modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = item.track.name,
                        color = if (isPlaying) AccentColor else Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.track.artists.joinToString(", ") { it.name },
                        color = Color(0xFF9E9E9E),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun MixedCollectionsSection(
    collections: List<MixedCollectionItem>,
    onSpotifyClick: (BrowseSectionItem) -> Unit,
    onYtmOpenAlbum: (String, String) -> Unit,
    onYtmOpenPlaylist: (String, String) -> Unit,
) {
    val spotifyLabel = stringResource(Res.string.provider_spotify)
    val ytmLabel = stringResource(Res.string.provider_ytm)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(
            text = stringResource(Res.string.home_mix_collections_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = Color.White),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(collections, key = { it.key }) { item ->
                Column(
                    modifier = Modifier.width(152.dp).clickable {
                        when (item) {
                            is MixedCollectionItem.SpotifyItem -> onSpotifyClick(item.item)
                            is MixedCollectionItem.YtmAlbumItem -> onYtmOpenAlbum(item.album.browseId, item.album.title)
                            is MixedCollectionItem.YtmPlaylistItem -> onYtmOpenPlaylist(item.playlist.playlistId, item.playlist.title)
                        }
                    }
                ) {
                    Box(modifier = Modifier.size(152.dp)) {
                        AsyncImage(
                            model = item.imageUrl.ifBlank { null },
                            contentDescription = item.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(0xFF2A2A2A)),
                        )
                        ProviderBadge(
                            provider = item.provider,
                            label = if (item.provider == FeedProvider.SPOTIFY) spotifyLabel else ytmLabel,
                            modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = item.title,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.subtitle.isNotBlank()) {
                        Text(
                            text = item.subtitle,
                            color = Color.Gray,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Where Spotify's sections go when no account is connected. Everything else on Home still works. */
@Composable
private fun SignInCard(sessionExpired: Boolean, onSignIn: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .background(Color(0xFF1E1E1E), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .padding(20.dp)
    ) {
        Text(
            stringResource(if (sessionExpired) Res.string.spotify_session_expired else Res.string.spotify_sign_in_title),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
        )
        Spacer(Modifier.height(6.dp))
        Text(stringResource(Res.string.spotify_sign_in_body), color = Color.LightGray, fontSize = 13.sp)
        Spacer(Modifier.height(14.dp))
        Button(onClick = onSignIn, colors = ButtonDefaults.buttonColors(containerColor = AccentColor)) {
            Text(stringResource(Res.string.spotify_sign_in), color = Color.Black, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun OfflineNotice(showingCached: Boolean, detail: String, onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(Color(0xFF2A2A2A), androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(if (showingCached) Res.string.home_offline_cached else Res.string.home_error_loading),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Text(detail, color = Color.Gray, fontSize = 11.sp, maxLines = 2)
        }
        androidx.compose.material3.TextButton(onClick = onRetry) {
            Text(stringResource(Res.string.general_retry), color = AccentColor)
        }
    }
}

@Composable
fun BrowseSectionView(
    section: BrowseSection,
    onItemClick: (BrowseSectionItem) -> Unit
) {
    if (section.items.isEmpty()) return

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(
            text = section.title,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                color = Color.White
            ),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(section.items) { item ->
                when (item) {
                    is BrowseSectionItem.PlaylistItem -> PlaylistItemCard(
                        title = item.playlist.name,
                        subtitle = item.playlist.description,
                        images = item.playlist.images,
                        onClick = { onItemClick(item) }
                    )
                    is BrowseSectionItem.AlbumItem -> PlaylistItemCard(
                        title = item.album.name,
                        subtitle = item.album.artists.joinToString(", ") { it.name },
                        images = item.album.images,
                        onClick = { onItemClick(item) }
                    )
                }
            }
        }
    }
}

/**
 * The "continue listening" row.
 *
 * Everything it draws comes from the stored session — label, subtitle, artwork, progress — so it
 * appears with the screen rather than a moment after it. That was the point of storing them: a row
 * about what you were doing is worth nothing if it arrives once you have scrolled past.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContinueListeningRow(
    sessions: List<com.varuna.rustify.bridge.ListeningSession>,
    onResume: (com.varuna.rustify.bridge.ListeningSession) -> Unit,
    onForget: (com.varuna.rustify.bridge.ListeningSession) -> Unit,
    /** Which row is being resumed. Nothing between the tap and the music is worse than a spinner. */
    resumingId: String? = null
) {
    if (sessions.isEmpty()) return

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(
            text = stringResource(Res.string.home_continue_listening),
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                color = Color.White
            ),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(sessions, key = { it.id }) { session ->
                Column(
                    modifier = Modifier
                        .width(140.dp)
                        .combinedClickable(
                            onClick = { onResume(session) },
                            // Long-press to remove: a row about your own listening should be
                            // dismissible without a menu, and a menu on a 140dp card is worse.
                            onLongClick = { onForget(session) }
                        )
                ) {
                    // Resuming refetches the whole context, and on a long playlist that is several
                    // round trips. A spinner over the artwork is the difference between "it is
                    // loading" and "the row did nothing", which is what it looked like without one.
                    Box(
                        modifier = Modifier.size(140.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            // A context with no picture of its own (your liked songs) shows the
                            // song it was left on.
                            model = session.imageUrl.ifBlank { session.trackImageUrl }.takeIf { it.isNotBlank() },
                            contentDescription = session.label,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(140.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF2A2A2A))
                        )
                        if (resumingId == session.id) {
                            Box(
                                modifier = Modifier
                                    .size(140.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0x99000000))
                            )
                            CircularProgressIndicator(
                                color = AccentColor,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                    // The progress line is the whole reason this row is not just "recently played":
                    // it says how far in you were.
                    LinearProgressIndicator(
                        progress = { session.progress },
                        color = AccentColor,
                        trackColor = Color(0xFF404040),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .height(3.dp)
                    )
                    Text(
                        text = session.label,
                        color = Color.White,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    // The track, and where it sits — not the album's subtitle. The bar above is
                    // progress through this track, and without naming it the bar reads as progress
                    // through the album.
                    if (session.positionLabel.isNotBlank()) {
                        Text(
                            text = session.positionLabel,
                            color = Color(0xFF9E9E9E),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
