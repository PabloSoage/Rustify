package com.varuna.rustify.ui

import androidx.compose.ui.draw.clip
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.ui.theme.Look
import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.platform.IO
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.BrowseSection
import com.varuna.rustify.bridge.BrowseSectionItem
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.ui.screens.AlbumScreen
import com.varuna.rustify.ui.screens.ArtistAllSongsScreen
import com.varuna.rustify.ui.screens.ArtistScreen
import com.varuna.rustify.ui.screens.HomeScreen
import com.varuna.rustify.ui.screens.LibraryScreen
import com.varuna.rustify.ui.screens.MetricsScreen
import com.varuna.rustify.ui.screens.NewReleasesScreen
import com.varuna.rustify.ui.screens.Overlays
import com.varuna.rustify.ui.screens.PlaylistScreen
import com.varuna.rustify.ui.screens.RadioScreen
import com.varuna.rustify.ui.screens.SearchScreen
import com.varuna.rustify.ui.screens.TrackScreen
import com.varuna.rustify.ui.screens.YtMusicAlbumScreen
import com.varuna.rustify.ui.screens.YtMusicArtistScreen
import com.varuna.rustify.ui.screens.YtMusicLocalPlaylistScreen
import com.varuna.rustify.ui.screens.YtMusicPlaylistScreen
import com.varuna.rustify.ui.screens.YtMusicSearchScreen
import com.varuna.rustify.util.LinkTarget
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.varuna.rustify.key
import com.varuna.rustify.Screen
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.homeError
import com.varuna.rustify.navigateDeepLink
import com.varuna.rustify.resumeListening
import com.varuna.rustify.ui.resources.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RustifyApp(
    spotifyRepo: SpotifyRepository,
    shell: AppShell,
    modifier: Modifier = Modifier,
    initialDeepLink: String? = null,
    intentFlow: kotlinx.coroutines.flow.Flow<String> = kotlinx.coroutines.flow.emptyFlow(),
    onLanguageChanged: (String) -> Unit = {}
) {
    val platform = LocalAppPlatform.current
    val services = LocalAppServices.current
    // Single shared YTM repository so favorites/playlists stay consistent across the library tab
    // and all first-class YTM screens.
    val ytmRepo = remember { YtMusicRepository(platform.filesDir) }
    val saveableStateHolder = rememberSaveableStateHolder()

    val audioPlayerService = com.varuna.rustify.player.LocalPlayer.current
    // Don't tear down the player on every Activity dispose (rotation/recomposition would kill
    // playback mid-song). Persist state synchronously; the foreground service + onTaskRemoved
    // handle actual teardown when the user leaves for real.
    DisposableEffect(audioPlayerService) {
        onDispose {
            audioPlayerService.saveNow()
        }
    }


    var isRunning by remember { mutableStateOf(false) }
    // Optimistic login: if a saved session already exists (sp_dc cookie), enter the app directly
    // (with cached Home/library and local music accessible) and refresh the token IN THE BACKGROUND,
    // instead of blocking the whole app behind a network validation that, if Spotify fails, would
    // leave the user stuck on the login screen unable to even open local music.
    var isLoggedIn by remember { mutableStateOf(spotifyRepo.hasSavedSession()) }
    // «Keep Spotify up to date»: the day's batch, if it is on and due (docs `31` §13.3).
    LaunchedEffect(isLoggedIn) {
        if (isLoggedIn) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.varuna.rustify.metrics.SpotifyKeepUp.runIfDue(platform.prefs(), spotifyRepo)
        }
    }
    // What the account plays in Spotify's own apps, while this one is open.
    LaunchedEffect(isLoggedIn) {
        if (isLoggedIn) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            services.keepSpotifyPlaysInBackground(com.varuna.rustify.metrics.SpotifyPlays.enabled(platform.prefs()))
            com.varuna.rustify.metrics.SpotifyPlays.keepSyncing(platform.prefs(), spotifyRepo)
        }
    }
    // And in YouTube Music's.
    val ytmAccount = com.varuna.rustify.bridge.YtmAccountSession.isConnected
    LaunchedEffect(ytmAccount) {
        if (ytmAccount) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            com.varuna.rustify.metrics.YtmPlays.keepSyncing(platform.prefs(), Unit)
        }
    }
    // The saved session was revoked: Home says so in place of its sections, once, instead of the
    // whole app turning into a login screen as it did up to 3.7.
    var sessionExpired by remember { mutableStateOf(false) }
    var showWebView by remember { mutableStateOf(false) }
    var showYtmConnectDialog by remember { mutableStateOf(false) }
    var showOnboarding by remember {
        mutableStateOf(
            com.varuna.rustify.ui.screens.OnboardingState.shouldShow(
                prefs = platform.prefs(),
                hasSpotifySession = spotifyRepo.hasSavedSession(),
                hasYtmSession = com.varuna.rustify.bridge.YtmAccountSession.hasSavedCookie(platform),
            )
        )
    }
    var homeFeedMode by remember {
        mutableStateOf(com.varuna.rustify.bridge.HomeFeedMode.load(platform.prefs()))
    }
    var browseSections by remember { mutableStateOf<List<BrowseSection>?>(null) }
    // What you were in the middle of. Refreshed whenever Home becomes visible, because it changes
    // while you are elsewhere in the app — playing something is what updates it.
    var continueListening by remember {
        mutableStateOf<List<com.varuna.rustify.bridge.ListeningSession>>(emptyList())
    }
    var listenAgain by remember { mutableStateOf(com.varuna.rustify.bridge.ListenAgain()) }
    LaunchedEffect(Unit) { services.resumeDownloads() }
    LaunchedEffect(Unit) { com.varuna.rustify.bridge.SmartDownloads.start(platform, ytmRepo, services.lyrics) }
    LaunchedEffect(Unit) { com.varuna.rustify.bridge.Suitcase.start(platform, services.lyrics) }
    LaunchedEffect(Unit) {
        com.varuna.rustify.bridge.YtmAccountSession.start(
            platform = platform,
            refreshCookie = shell::refreshYtmCookie,
            clearProfile = shell::clearYtmLoginProfile,
        )
    }
    com.varuna.rustify.ui.screens.MyDevicesPresence(spotifyRepo, ytmRepo)
    com.varuna.rustify.ui.screens.FriendsPresence()
    /** The row being resumed, if any — it refetches the context, which is not instant. */
    var resumingSessionId by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val coroutineScope = rememberCoroutineScope()
    val navigationStack = remember { mutableStateListOf<Screen>(Screen.Home) }

    // Settings category is hoisted here so it survives pushing a sub-screen (View Logs, Metrics,
    // Match editor…) and popping back — otherwise Settings recomposes fresh at the root menu instead of
    // returning to the category you came from.
    var settingsCategory by rememberSaveable { mutableStateOf<String?>(null) }

    // Hoisted state for LibraryScreen to survive rotation and navigation pops
    // Without an account the Spotify tabs only offer to connect one, so start on the music that is here.
    var librarySelectedTab by rememberSaveable {
        mutableStateOf(
            if (spotifyRepo.hasSavedSession()) com.varuna.rustify.ui.screens.LibraryTab.PLAYLISTS
            else com.varuna.rustify.ui.screens.LibraryTab.LOCAL
        )
    }
    var librarySelectedGroup by rememberSaveable { mutableStateOf("Tracks") }

    LaunchedEffect(Unit) {
        if (initialDeepLink != null) {
            navigateDeepLink(initialDeepLink, navigationStack, audioPlayerService, shell::resolveMapsLink)
        }
    }

    LaunchedEffect(intentFlow) {
        intentFlow.collect { deepLink ->
            navigateDeepLink(deepLink, navigationStack, audioPlayerService, shell::resolveMapsLink)
        }
    }

    // What a platform screen reaches in the root.
    val host = ShellHost(
        spotifyRepo = spotifyRepo,
        ytmRepo = ytmRepo,
        player = audioPlayerService,
        navigate = { navigationStack.add(it) },
        back = { if (navigationStack.size > 1) navigationStack.removeAt(navigationStack.lastIndex) },
        isSignedInNow = { isLoggedIn },
        signIn = { showWebView = true },
        isSigningInNow = { showWebView || showOnboarding || showYtmConnectDialog },
        signedOut = {
            shell.onSignedOut()
            isLoggedIn = false
            browseSections = null
            errorMessage = null
        },
        settingsCategoryNow = { settingsCategory },
        onSettingsCategory = { settingsCategory = it },
        onLanguageChanged = { newCode ->
            onLanguageChanged(newCode)
            coroutineScope.launch {
                try {
                    browseSections = spotifyRepo.getBrowseSections(10)
                } catch (e: Exception) {
                    com.varuna.rustify.platform.Log.w("RustifyApp", "Failed to refresh", e)
                }
            }
        },
    )
    // Updates, Drive sync, the web player mode (Android's).
    shell.StartupEffects(host)

    // Physical / Gesture Back Button handling
    PlatformBackHandler(enabled = navigationStack.size > 1) {
        navigationStack.removeAt(navigationStack.lastIndex)
    }

    // Background session refresh (we're already INSIDE if a session existed, see isLoggedIn).
    // Non-blocking: Home shows its own spinner/cache and the other tabs (Search/Library/local) remain
    // navigable meanwhile. A TRANSIENT network failure keeps the user inside with cached data
    // (restoreSession does not clear credentials in that case); only a REALLY dead session
    // (credentials cleared) sends the user to the login screen.
    LaunchedEffect(Unit) {
        // Whatever Home showed last time, before anything touches the network. Without it a start
        // with no connection was a spinner and then an error, with nothing else on the screen.
        // How long each step of Home takes, one line each (tag HomeTiming). Home was reported slow
        // on an iPhone 15 (docs serie-4.x/31 §4) with nothing to say which step: the cache, the
        // session or the sections. These lines are what the next test reads.
        val t0 = com.varuna.rustify.platform.currentTimeMillis()
        fun since() = com.varuna.rustify.platform.currentTimeMillis() - t0
        if (spotifyRepo.hasSavedSession()) {
            browseSections = spotifyRepo.cachedBrowseSections()
            com.varuna.rustify.platform.Log.i("HomeTiming", "cached sections (${browseSections?.size ?: 0}) at ${since()} ms")
        }
        if (spotifyRepo.hasSavedSession()) {
            isRunning = true
            val result = spotifyRepo.restoreSession()
            com.varuna.rustify.platform.Log.i("HomeTiming", "session restored (${result?.success}) at ${since()} ms")
            if (result?.success == true) {
                try {
                    browseSections = spotifyRepo.getBrowseSections(10)
                    com.varuna.rustify.platform.Log.i("HomeTiming", "sections fetched (${browseSections?.size ?: 0}) at ${since()} ms")
                } catch (e: Exception) {
                    errorMessage = homeError(platform, e.message)
                }
            } else if (!spotifyRepo.hasSavedSession()) {
                // Dead session (really revoked/expired → restoreSession cleared the credentials).
                // The app stays usable; Home asks to sign in again where the sections were.
                isLoggedIn = false
                browseSections = null
                sessionExpired = true
            } else {
                // A saved session still exists = transient failure: stay with the cached Home.
                errorMessage = homeError(platform, result?.error)
            }
            isRunning = false
        }
    }

    if (showWebView) {
        shell.SignIn(
            onLogin = { codeOrCookie ->
                showWebView = false
                isRunning = true

                coroutineScope.launch {
                    val result = spotifyRepo.login(codeOrCookie)
                    if (result.success) {
                        isLoggedIn = true
                        sessionExpired = false
                        com.varuna.rustify.ui.screens.OnboardingState.markCompleted(platform.prefs())
                        // Whatever sent us to the login screen is over. Without this, the "Saved
                        // session expired" that the start-up restore left here outlived the login
                        // that answered it, and Home showed it with a retry button over a session
                        // that was working — only the retry cleared it.
                        errorMessage = null
                        try {
                            browseSections = spotifyRepo.getBrowseSections(10)
                        } catch (e: Exception) {
                            errorMessage = homeError(platform, e.message)
                        }
                    } else {
                        errorMessage = appString(Res.string.login_failed_fmt, result.error.orEmpty())
                        // A stale `sp_dc` that persists in the WebView (from closing the app mid-login)
                        // can auto-trigger this login and fail repeatedly. On failure, clear the cookies
                        // so the next attempt shows a clean form.
                        shell.onLoginFailed()
                    }
                    isRunning = false
                }
            },
            onCancel = { showWebView = false }
        )
        return
    }

    if (showYtmConnectDialog) {
        com.varuna.rustify.ui.screens.YtmConnectDialog(
            shell = shell,
            onDone = {
                showYtmConnectDialog = false
                if (com.varuna.rustify.bridge.YtmAccountSession.isConnected) {
                    com.varuna.rustify.ui.screens.OnboardingState.markCompleted(platform.prefs())
                }
            },
        )
    }

    if (showOnboarding) {
        com.varuna.rustify.ui.screens.OnboardingScreen(
            spotifyConnected = isLoggedIn,
            spotifyBusy = isRunning,
            spotifyError = errorMessage,
            onConnectSpotify = { showWebView = true },
            onConnectYtm = { showYtmConnectDialog = true },
            onDone = {
                com.varuna.rustify.ui.screens.OnboardingState.markCompleted(platform.prefs())
                showOnboarding = false
            },
        )
        return
    }

    // No login wall since 4.0. Up to 3.7 this was a full-screen "Login to Spotify" that stood in front
    // of everything — local music, YouTube Music, settings — none of which needs Spotify. Signing in
    // is now offered where Spotify is what is missing: Home, the Spotify tabs of the library, and
    // Settings.

    // Render screen based on current navigation stack state
    val currentScreen = navigationStack.lastOrNull() ?: Screen.Home
    val bottomNavScreens = listOf(Screen.Home, Screen.Search, Screen.Library)
    val isBottomNavScreen = bottomNavScreens.contains(currentScreen)
    val isTravelScreen = currentScreen is Screen.Travel

    val playerStateHolder = audioPlayerService.shownState()
    // Without the clock, which moves twice a second: what shows it asks playerStateHolder.
    val playerState by remember(playerStateHolder) {
        derivedStateOf { playerStateHolder.value.copy(positionMs = 0L, bufferPercent = 0) }
    }
    // IMPORTANT: currentTrack must be a LIVE read (derivedStateOf), not a flat snapshot. The screen
    // content is wrapped in `remember(currentScreen){ movableContentOf { … } }` (below), which
    // captures variables once per screen. A `val currentTrack = playerState.currentTrack` would
    // freeze there until the screen changes → the miniplayer and the green "now playing" highlight
    // would stay on the previous song. With derivedStateOf, reading `currentTrack` inside the
    // movableContent recomposes when the track changes.
    val currentTrack by remember { derivedStateOf { playerStateHolder.value.currentTrack } }

    val lightsServices = LocalAppServices.current
    val lightsPlatform = LocalAppPlatform.current
    val lightsContext = coil3.compose.LocalPlatformContext.current
    LaunchedEffect(Unit) { if (lightsPlatform.kind != AppPlatform.Kind.WEB) Lights.follow(audioPlayerService, lightsPlatform.prefs(), lightsServices, lightsContext) }
    LaunchedEffect(Unit) { DiscordStatus.follow(audioPlayerService, lightsPlatform) }
    LaunchedEffect(Unit) { NowPlayingFiles.follow(audioPlayerService, lightsPlatform) }
    LaunchedEffect(Unit) { lightsServices.pulse?.let { com.varuna.rustify.player.BeatPulse.follow(audioPlayerService, lightsPlatform.prefs(), it) } }
    // Not tied to the screen: a song keeps its way with the app closed.
    LaunchedEffect(Unit) { FollowedSongs.start(audioPlayerService, lightsPlatform, lightsServices) }
    LaunchedEffect(Unit) { com.varuna.rustify.util.RecentDownloads.follow(lightsServices.downloads, lightsPlatform.prefs()) }
    CoverAccent(currentTrack?.album?.images?.lastOrNull()?.url)

    // What the station playing says is on. Android's player hears it by itself; elsewhere the core is asked.
    val stationOn by remember {
        derivedStateOf { playerStateHolder.value.run { currentTrack?.id?.takeIf { isPlaying && com.varuna.rustify.bridge.TrackRef.isRadio(it) } } }
    }
    LaunchedEffect(stationOn) {
        val url = com.varuna.rustify.bridge.TrackRef.streamUrlOf(stationOn)
        val feeds = com.varuna.rustify.bridge.Feeds
        if (url == null) { if (!feeds.playerTellsTitle) feeds.onAir = "" }
        while (url != null && !feeds.playerTellsTitle) {
            feeds.onAir = runCatching { com.varuna.rustify.bridge.CoreRequests.radioTitle(url) }.getOrDefault("")
            kotlinx.coroutines.delay(15_000)
        }
    }
    val likedLabel = stringResource(Res.string.library_tab_liked_tracks)
    val likedContext = remember(likedLabel) {
        com.varuna.rustify.player.PlaybackContext(
            id = com.varuna.rustify.player.PlaybackContext.LIKED_SONGS_ID,
            label = likedLabel
        )
    }

    LaunchedEffect(currentTrack?.id) {
        val current = currentTrack?.id
        if (current != null && currentScreen is Screen.TrackDetail) {
            if (currentScreen.id != current) {
                navigationStack[navigationStack.lastIndex] = Screen.TrackDetail(current)
            }
        }
    }

    val playerOpen = navigationStack.any { it is Screen.TrackDetail }
    LaunchedEffect(playerOpen) { if (!playerOpen) com.varuna.rustify.ui.screens.LyricsOpen.close() }

    // After the one that goes back a screen, so it is asked first.
    PlatformBackHandler(enabled = com.varuna.rustify.ui.components.TrackSelection.active) { com.varuna.rustify.ui.components.TrackSelection.clear() }

    val isLandscape = isLandscape()
    shell.SystemBars(isLandscape)
    com.varuna.rustify.ui.screens.CrashPrompt()
    com.varuna.rustify.ui.screens.AppOverlays(shell, host)

    Box(Modifier.fillMaxSize()) {
    com.varuna.rustify.ui.theme.Backdrop(currentTrack?.effectiveCoverUrl())
    Scaffold(
        bottomBar = {
            if (isTravelScreen) return@Scaffold // Travel draws its own miniplayer over the map.
            // With no tab bar under it, the miniplayer keeps clear of the system's own bar.
            val tabs = isBottomNavScreen && !isLandscape
            Column(modifier = Modifier.fillMaxWidth().then(if (tabs) Modifier else Modifier.navigationBarsPadding())) {
                OfflineBanner(platform)
                com.varuna.rustify.ui.screens.PlayingElsewhereNotice()
                ResumedNotice(audioPlayerService)
                PrivateNotice()
                com.varuna.rustify.ui.components.SelectionBar(spotifyRepo, audioPlayerService)
                if (currentTrack != null && currentScreen !is Screen.TrackDetail) {
                    val queueIndex = playerState.queue.indexOfFirst { it.id == currentTrack!!.id }
// "Previous" is never disabled: on the first track it rewinds, which is what the notification has
// always done and what the core answers with (`Effect::SeekTo(0)`). Greying it out here was the UI
// disagreeing with the engine about what the button does -- and the notification button proved which
// of the two was right.
                    val hasPrevious = queueIndex >= 0
                    val hasNext = queueIndex != -1 && queueIndex < playerState.queue.lastIndex

                    MiniPlayer(
                        track = currentTrack!!,
                        isPlaying = playerState.isPlaying,
                        isBuffering = playerState.isBuffering,
                        positionMs = { playerStateHolder.value.positionMs },
                        durationMs = playerState.durationMs,
                        hasPrevious = hasPrevious,
                        hasNext = hasNext,
                        onTogglePlayPause = { audioPlayerService.togglePlayPause() },
                        onSkipPrevious = { audioPlayerService.skipToPrevious() },
                        onSkipNext = { audioPlayerService.skipToNext() },
                        onSeek = { audioPlayerService.seekTo(it) },
                        onClick = {
                            currentTrack!!.id?.let { id ->
                                navigationStack.add(Screen.TrackDetail(id))
                            }
                        },
                        onTitle = currentTrack!!.takeIf { windowWidthDp() >= 600 }?.let(::albumOf)?.let { page -> { navigationStack.add(page) } },
                        onArtist = currentTrack!!.takeIf { windowWidthDp() >= 600 && !com.varuna.rustify.bridge.TrackRef.isStream(it.id) }
                            ?.let { track -> { artist -> navigationStack.add(artistOf(track, artist)) } },
                        more = { if (windowWidthDp() >= 720) com.varuna.rustify.ui.components.VolumeControl(audioPlayerService) },
                    )
                }
                if (tabs) {
                    val floating = Look.style.floating
                    NavigationBar(
                        modifier = if (floating) Modifier.navigationBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp).height(68.dp).clip(rounded(20.dp)) else Modifier,
                        containerColor = if (floating) tone(0x2A) else PageBackground,
                        contentColor = AccentColor,
                        windowInsets = if (floating) WindowInsets(0, 0, 0, 0) else androidx.compose.material3.NavigationBarDefaults.windowInsets,
                    ) {
                        NavigationBarItem(
                            selected = currentScreen == Screen.Home,
                            onClick = {
                                if (currentScreen != Screen.Home) {
                                    navigationStack.removeAll { bottomNavScreens.contains(it) }
                                    navigationStack.add(Screen.Home)
                                }
                            },
                            icon = { 
                                val activeDownloads by services.activeDownloadCount.collectAsState()
                                if (activeDownloads > 0 && currentScreen != Screen.Home) {
                                    androidx.compose.material3.BadgedBox(
                                        badge = {
                                            androidx.compose.material3.Badge(containerColor = Color.Red) {
                                                Text(activeDownloads.toString(), color = Color.White)
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Default.Home, contentDescription = stringResource(Res.string.nav_home))
                                    }
                                } else {
                                    Icon(Icons.Default.Home, contentDescription = stringResource(Res.string.nav_home))
                                }
                            },
                            label = { Text(stringResource(Res.string.nav_home)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AccentColor,
                                selectedTextColor = AccentColor,
                                unselectedIconColor = Color.LightGray,
                                unselectedTextColor = Color.LightGray,
                                indicatorColor = tone(0x2A)
                            )
                        )
                        NavigationBarItem(
                            selected = currentScreen == Screen.Search,
                            onClick = {
                                if (currentScreen != Screen.Search) {
                                    navigationStack.removeAll { bottomNavScreens.contains(it) }
                                    navigationStack.add(Screen.Search)
                                }
                            },
                            // Held, it finds anything by its name (CommandPalette), as Ctrl+K does.
                            icon = {
                                Icon(
                                    Icons.Default.Search, contentDescription = stringResource(Res.string.nav_search),
                                    modifier = Modifier.pointerInput(Unit) {
                                        detectTapGestures(
                                            onLongPress = { com.varuna.rustify.ui.screens.Overlays.palette = true },
                                            onTap = {
                                                if (navigationStack.lastOrNull() != Screen.Search) {
                                                    navigationStack.removeAll { bottomNavScreens.contains(it) }
                                                    navigationStack.add(Screen.Search)
                                                }
                                            },
                                        )
                                    },
                                )
                            },
                            label = { Text(stringResource(Res.string.nav_search)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AccentColor,
                                selectedTextColor = AccentColor,
                                unselectedIconColor = Color.LightGray,
                                unselectedTextColor = Color.LightGray,
                                indicatorColor = tone(0x2A)
                            )
                        )
                        NavigationBarItem(
                            selected = currentScreen == Screen.Library,
                            onClick = {
                                if (currentScreen != Screen.Library) {
                                    navigationStack.removeAll { bottomNavScreens.contains(it) }
                                    navigationStack.add(Screen.Library)
                                }
                            },
                            icon = { Icon(Icons.Default.LibraryMusic, contentDescription = stringResource(Res.string.nav_library)) },
                            label = { Text(stringResource(Res.string.nav_library)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AccentColor,
                                selectedTextColor = AccentColor,
                                unselectedIconColor = Color.LightGray,
                                unselectedTextColor = Color.LightGray,
                                indicatorColor = tone(0x2A)
                            )
                        )
                    }
                }
            }
        },
        containerColor = PageBackground,
        contentWindowInsets = if (isLandscape || isTravelScreen) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets
    ) { paddingValues ->
        val contentModifier = if (isLandscape) {
            // Above the miniplayer. The song's own screen and the map have none, and take it all.
            val whole = isTravelScreen || currentScreen is Screen.TrackDetail
            modifier.fillMaxSize().padding(bottom = if (whole) 0.dp else paddingValues.calculateBottomPadding())
        } else {
            modifier.fillMaxSize().padding(paddingValues)
        }
        val screenKey = currentScreen.key()

        val screenContent = remember(currentScreen) {
            movableContentOf {
                saveableStateHolder.SaveableStateProvider(screenKey) {
                    when (currentScreen) {
                    is Screen.Home -> {
                        // Refreshed whenever Home is shown: what you were in the middle of changes
                        // while you are somewhere else in the app, because playing is what changes it.
                        LaunchedEffect(currentScreen) {
                            continueListening = com.varuna.rustify.bridge.ContinueListening.list()
                        }
                        LaunchedEffect(currentScreen) {
                            runCatching {
                                com.varuna.rustify.metrics.ListeningTracker.migrateLegacyFile(platform)
                                com.varuna.rustify.bridge.CoreRequests.listenAgain(com.varuna.rustify.util.deviceZoneOffsetsJson(), songs = 20, shortcuts = 8)
                            }.onSuccess { listenAgain = it }
                                .onFailure { com.varuna.rustify.platform.Log.w("RustifyApp", "nothing to listen to again", it) }
                        }
                        remember { com.varuna.rustify.bridge.Pins.load(platform.prefs()); com.varuna.rustify.bridge.Shelves.load(platform.prefs()) }
                        LaunchedEffect(currentScreen) {
                            runCatching { com.varuna.rustify.bridge.HomeMixes.refreshMoment() }
                                .onFailure { com.varuna.rustify.platform.Log.w("RustifyApp", "nothing for this hour", it) }
                        }
                        // The day's mixes: the last ones at once, today's a while after, so that their
                        // requests do not compete with Home's own.
                        LaunchedEffect(currentScreen) {
                            if (com.varuna.rustify.bridge.HomeMixes.restore(platform)) return@LaunchedEffect
                            kotlinx.coroutines.delay(8_000)
                            try {
                                com.varuna.rustify.bridge.HomeMixes.refresh(platform, spotifyRepo, ytmRepo)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                com.varuna.rustify.platform.Log.w("RustifyApp", "no mixes today", e)
                            }
                        }
                        val openLibrary = { tab: com.varuna.rustify.ui.screens.LibraryTab ->
                            librarySelectedTab = tab
                            navigationStack.removeAll { it in bottomNavScreens }
                            navigationStack.add(Screen.Library)
                        }
                        // Without an account Home is built from the public catalogue and your history.
                        var publicSections by remember { mutableStateOf<List<BrowseSection>>(emptyList()) }
                        LaunchedEffect(isLoggedIn) {
                            if (!isLoggedIn) publicSections = com.varuna.rustify.bridge.PublicHome.sections(platform, spotifyRepo)
                        }
                        val withYtm = remember { platform.prefs().getBoolean("enable_ytm_music", true) }
                        val ytmConnected = com.varuna.rustify.bridge.YtmAccountSession.isConnected
                        val ytmSeeds = remember(currentTrack?.id, ytmRepo.favorites.size, ytmConnected) {
                            com.varuna.rustify.ui.screens.ytmHomeSeeds(currentTrack?.id, ytmRepo.allFavorites)
                        }
                        // Kept three hours, and asked only when it is going to be seen.
                        val showsYtm = withYtm && homeFeedMode != com.varuna.rustify.bridge.HomeFeedMode.SPOTIFY
                        LaunchedEffect(currentScreen, ytmConnected, showsYtm) { if (showsYtm) ytmRepo.ensureHome(ytmSeeds) }
                        HomeScreen(
                            spotifyRepo = spotifyRepo,
                            browseSections = browseSections,
                            publicSections = publicSections,
                            isRunning = isRunning,
                            errorMessage = errorMessage,
                            isSignedIn = isLoggedIn,
                            sessionExpired = sessionExpired,
                            onSignIn = { showWebView = true },
                            feedMode = homeFeedMode,
                            onFeedModeChange = { mode ->
                                homeFeedMode = mode
                                com.varuna.rustify.bridge.HomeFeedMode.save(platform.prefs(), mode)
                            },
                            youtube = if (!withYtm) null else com.varuna.rustify.ui.screens.HomeYouTube(
                                home = ytmRepo.home,
                                loading = ytmRepo.isHomeLoading,
                                failed = ytmRepo.homeLoadFailed,
                                connected = ytmConnected,
                                currentTrackId = currentTrack?.id,
                                onRefresh = { coroutineScope.launch { ytmRepo.ensureHome(ytmSeeds, force = true) } },
                                onConnect = { showYtmConnectDialog = true },
                                onPlay = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                                onOpenAlbum = { id, title -> navigationStack.add(Screen.YtmAlbumDetail(id, title)) },
                                onOpenArtist = { id, name -> navigationStack.add(Screen.YtmArtistDetail(id, name)) },
                                onOpenPlaylist = { id, title -> navigationStack.add(Screen.YtmPlaylistDetail(id, title)) },
                            ),
                            onRetry = {
                                if (!isLoggedIn) {
                                    coroutineScope.launch { publicSections = com.varuna.rustify.bridge.PublicHome.sections(platform, spotifyRepo, refresh = true) }
                                    return@HomeScreen
                                }

                                coroutineScope.launch {
                                    isRunning = true
                                    errorMessage = null
                                    try {
                                        browseSections = spotifyRepo.getBrowseSections(10)
                                    } catch (e: Exception) {
                                        errorMessage = homeError(platform, e.message)
                                    }
                                    isRunning = false
                                }
                            },
                            onItemClick = { item ->
                                when (item) {
                                    is BrowseSectionItem.PlaylistItem -> {
                                        navigationStack.add(Screen.PlaylistDetail(item.playlist.id, item.playlist.name, item.playlist.images))
                                    }
                                    is BrowseSectionItem.AlbumItem -> {
                                        navigationStack.add(Screen.AlbumDetail(item.album.id, item.album.name, item.album.images))
                                    }
                                }
                            },
                            onSettingsClick = {
                                navigationStack.add(Screen.Settings)
                            },
                            onSoundsClick = { navigationStack.add(Screen.Sounds()) },
                            onToolsClick = { navigationStack.add(Screen.Tools()) },
                            onDownloadsClick = {
                                navigationStack.add(Screen.Downloads)
                            },
                            onNewReleasesClick = {
                                navigationStack.add(Screen.NewReleases)
                            },
                            onMetricsClick = {
                                navigationStack.add(Screen.Metrics)
                            },
                            onDjClick = {
                                navigationStack.add(Screen.Dj)
                            },
                            onFriendsClick = { navigationStack.add(Screen.Friends()) },
                            onTravelClick = {
                                navigationStack.add(Screen.Travel)
                            },
                            onWebPlayerClick = {
                                navigationStack.add(Screen.WebPlayer)
                            },
                            again = listenAgain,
                            againActions = com.varuna.rustify.ui.screens.HomeAgainActions(
                                onPlay = { songs, index -> audioPlayerService.loadPlaylist(songs.map { it.toFullTrack() }, index) },
                                onOpen = { s ->
                                    if (s.kind == "track") audioPlayerService.loadPlaylist(
                                        listOf(with(com.varuna.rustify.bridge.TrackStubs) { of(s.id, s.name, s.subtitle).withCover(s.imageUrl) }), 0,
                                    )
                                    else if (s.kind == "folder") {
                                        com.varuna.rustify.bridge.Shelves.inside = s.id
                                        openLibrary(com.varuna.rustify.ui.screens.LibraryTab.PLAYLISTS)
                                    }
                                    else navigationStack.add(
                                        when {
                                            s.kind == "dj" -> Screen.Dj
                                            s.kind == "show" -> Screen.PodcastDetail(com.varuna.rustify.bridge.FeedItem(s.id, s.name, s.subtitle, s.imageUrl))
                                            s.kind == "playlist" && s.youtubeMusic -> Screen.YtmPlaylistDetail(s.id, s.name)
                                            s.kind == "playlist" -> Screen.PlaylistDetail(
                                                s.id, s.name, listOfNotNull(s.imageUrl.ifBlank { null }?.let { com.varuna.rustify.bridge.SpotifyImage(it, 640, 640) })
                                            )
                                            s.kind == "album" && s.youtubeMusic -> Screen.YtmAlbumDetail(s.id, s.name)
                                            s.kind == "album" -> Screen.AlbumDetail(
                                                s.id, s.name, listOfNotNull(s.imageUrl.ifBlank { null }?.let { com.varuna.rustify.bridge.SpotifyImage(it, 640, 640) })
                                            )
                                            s.youtubeMusic -> Screen.YtmArtistDetail(s.id, s.name)
                                            else -> Screen.ArtistDetail(s.id)
                                        }
                                    )
                                },
                                onLiked = if (isLoggedIn) ({ openLibrary(com.varuna.rustify.ui.screens.LibraryTab.TRACKS) }) else null,
                                onLocalMusic = if (spotifyRepo.localTracks.isNotEmpty()) ({ openLibrary(com.varuna.rustify.ui.screens.LibraryTab.LOCAL) }) else null,
                                onPlayTracks = { audioPlayerService.loadPlaylist(it, 0) },
                            ),
                            continueListening = continueListening,
                            resumingId = resumingSessionId,
                            onResumeListening = { session ->
                                // Resuming refetches the whole context, which on a long playlist is
                                // several round trips — long enough that without a spinner the row
                                // looks like it did nothing, and long enough to be tapped again
                                // while the first one is still in flight. Guarding on the id rather
                                // than on a plain boolean so a *different* row can still be tapped.
                                if (resumingSessionId == null) {
                                    resumingSessionId = session.id
                                    coroutineScope.launch {
                                        try {
                                            resumeListening(
                                                session,
                                                spotifyRepo,
                                                audioPlayerService,
                                                // The spinner ends when the music starts, not when
                                                // the rest of the playlist finishes arriving —
                                                // which now happens afterwards, in the background.
                                                onPlaying = { resumingSessionId = null }
                                            )
                                            continueListening =
                                                com.varuna.rustify.bridge.ContinueListening.list()
                                        } finally {
                                            // Also here, because a resume that failed before playing
                                            // anything would otherwise leave the row permanently
                                            // dead. Setting it twice costs nothing.
                                            resumingSessionId = null
                                        }
                                    }
                                }
                            },
                            onForgetListening = { session ->
                                coroutineScope.launch {
                                    com.varuna.rustify.bridge.ContinueListening.forget(session.id)
                                    continueListening =
                                        com.varuna.rustify.bridge.ContinueListening.list()
                                }
                            }
                        )
                    }
                    is Screen.Search -> {
                        SearchScreen(
                            spotifyRepo = spotifyRepo,
                            ytm = ytmRepo,
                            onTrackClick = { track -> audioPlayerService.loadPlaylist(listOf(track), 0) },
                            // Pasting a track link opens its detail (doesn't fabricate an
                            // empty stub and try to play it).
                            onOpenTrack = { id -> navigationStack.add(Screen.TrackDetail(id)) },
                            onWhatSong = { navigationStack.add(Screen.WhatSong()) },
                            onStations = { navigationStack.add(Screen.Stations) },
                            onPodcasts = { navigationStack.add(Screen.Podcasts) },
                            onMinigames = { navigationStack.add(Screen.Minigames) },
                            onTools = { navigationStack.add(Screen.Tools()) },
                            onAddToQueue = { track -> audioPlayerService.enqueue(track) },
                            onGoToQueue = {
                                currentTrack?.id?.let { id ->
                                    navigationStack.add(Screen.TrackDetail(id, openQueue = true))
                                }
                            },
                            onAlbumClick = { id, name, images ->
                                navigationStack.add(Screen.AlbumDetail(id, name, images))
                            },
                            onPlaylistClick = { id, name, images ->
                                navigationStack.add(Screen.PlaylistDetail(id, name, images))
                            },
                            onArtistClick = { id -> navigationStack.add(Screen.ArtistDetail(id)) },
                            onGoToRadio = { id, name -> navigationStack.add(Screen.RadioDetail(id, name)) },
                            currentTrackId = currentTrack?.id
                        )
                    }
                    is Screen.Library -> {
                        val localMusic = stringResource(Res.string.settings_local_music)
                        LibraryScreen(
                            spotifyRepo = spotifyRepo,
                            isSignedIn = isLoggedIn,
                            onSignIn = { showWebView = true },
                            selectedTab = librarySelectedTab,
                            onTabSelected = { librarySelectedTab = it },
                            selectedGroup = librarySelectedGroup,
                            onGroupSelected = { librarySelectedGroup = it },
                            onPlaylistClick = { id, name, images ->
                                navigationStack.add(Screen.PlaylistDetail(id, name, images))
                            },
                            onAlbumClick = { id, name, images ->
                                navigationStack.add(Screen.AlbumDetail(id, name, images))
                            },
                            onTrackClick = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                            onShufflePlay = { audioPlayerService.shufflePlay(it) },
                            onLikedTrackClick = { tracks, index ->
                                audioPlayerService.loadPlaylist(tracks, index, context = likedContext)
                            },
                            onLikedShufflePlay = { audioPlayerService.shufflePlay(it, likedContext) },
                            onAddToQueue = { track -> audioPlayerService.enqueue(track) },
                            onGoToQueue = {
                                currentTrack?.id?.let { id ->
                                    navigationStack.add(Screen.TrackDetail(id, openQueue = true))
                                }
                            },
                            onArtistClick = { id -> navigationStack.add(Screen.ArtistDetail(id)) },
                            onSmartPlaylists = { navigationStack.add(Screen.SmartPlaylists) },
                            onBlend = { navigationStack.add(Screen.Blend) },
                            onFriends = { navigationStack.add(Screen.Friends()) },
                            onSounds = { navigationStack.add(Screen.Sounds()) },
                            onStations = { navigationStack.add(Screen.Stations) },
                            onPodcasts = { navigationStack.add(Screen.Podcasts) },
                            onImport = { navigationStack.add(Screen.ImportPlaylist) },
                            onWhatSong = { navigationStack.add(Screen.WhatSong(listen = false)) },
                            onGoToRadio = { id, name -> navigationStack.add(Screen.RadioDetail(id, name)) },
                            onOpenSettings = { Overlays.setting = localMusic; settingsCategory = SettingsSlot.SOURCES.name; navigationStack.add(Screen.Settings) },
                            ytmRepo = ytmRepo,
                            onYtmOpenSearch = { navigationStack.add(Screen.YtmSearch) },
                            onYtmOpenAlbum = { id, title -> navigationStack.add(Screen.YtmAlbumDetail(id, title)) },
                            onYtmOpenArtist = { id, name -> navigationStack.add(Screen.YtmArtistDetail(id, name)) },
                            onYtmOpenLocalPlaylist = { id -> navigationStack.add(Screen.YtmLocalPlaylistDetail(id)) },
                            onYtmOpenPlaylist = { id, title -> navigationStack.add(Screen.YtmPlaylistDetail(id, title)) },
                            onYtmPasteLink = {
                                val pasted = platform.readClipboard()
                                if (pasted.isNullOrBlank()) {
                                    platform.toast(Res.string.paste_clipboard_empty)
                                } else when (val link = LinkTarget.parse(pasted)) {
                                    is LinkTarget.YtmTrack ->
                                        navigateDeepLink("ytmtrack:${link.id}", navigationStack, audioPlayerService)
                                    is LinkTarget.YtmAlbum -> navigationStack.add(Screen.YtmAlbumDetail(link.id, ""))
                                    is LinkTarget.YtmArtist -> navigationStack.add(Screen.YtmArtistDetail(link.id, ""))
                                    is LinkTarget.YtmPlaylist -> navigationStack.add(Screen.YtmPlaylistDetail(link.id, ""))
                                    // A Spotify link pasted into the YouTube Music screen is a link,
                                    // just not one this screen can open.
                                    else -> platform.toast(Res.string.paste_no_ytm_link)
                                }
                            },
                            currentTrackId = currentTrack?.id
                        )
                    }
                is Screen.PlaylistDetail -> {
                    PlaylistScreen(
                        playlistId = currentScreen.id,
                        playlistName = currentScreen.name,
                        playlistImages = currentScreen.images,
                        spotifyRepo = spotifyRepo,
                        onBackClick = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index ->
                            audioPlayerService.loadPlaylist(
                                tracks, index,
                                context = com.varuna.rustify.player.PlaybackContext(
                                    id = com.varuna.rustify.player.ContextRef.Playlist(currentScreen.id).wire,
                                    label = currentScreen.name,
                                    imageUrl = currentScreen.images.firstOrNull()?.url.orEmpty()
                                )
                            )
                        },
                        onAddToQueue = { track -> audioPlayerService.enqueue(track) },
                        onGoToQueue = {
                            currentTrack?.id?.let { id ->
                                navigationStack.add(Screen.TrackDetail(id, openQueue = true))
                            }
                        },
                        onAlbumClick = { id, name, images ->
                            navigationStack.add(Screen.AlbumDetail(id, name, images))
                        },
                        onArtistClick = { id -> navigationStack.add(Screen.ArtistDetail(id)) },
                        onGoToRadio = { id, name -> navigationStack.add(Screen.RadioDetail(id, name)) },
                        onShufflePlay = {
                            audioPlayerService.shufflePlay(
                                it,
                                context = com.varuna.rustify.player.PlaybackContext(
                                    id = com.varuna.rustify.player.ContextRef.Playlist(currentScreen.id).wire,
                                    label = currentScreen.name,
                                    imageUrl = currentScreen.images.firstOrNull()?.url.orEmpty()
                                )
                            )
                            val list = currentScreen.id
                            if (com.varuna.rustify.bridge.ListWays.of(list).sprinkled && !com.varuna.rustify.bridge.PlaylistRef.isLocal(list)) {
                                coroutineScope.launch { com.varuna.rustify.player.Sprinkle.into(audioPlayerService, spotifyRepo, platform, list, currentScreen.name, it) }
                            }
                        },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.AlbumDetail -> {
                    AlbumScreen(
                        albumId = currentScreen.id,
                        albumName = currentScreen.name,
                        albumImages = currentScreen.images,
                        spotifyRepo = spotifyRepo,
                        onBackClick = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index ->
                            audioPlayerService.loadPlaylist(
                                tracks, index,
                                context = com.varuna.rustify.player.PlaybackContext(
                                    id = com.varuna.rustify.player.ContextRef.Album(currentScreen.id).wire,
                                    label = currentScreen.name,
                                    imageUrl = currentScreen.images.firstOrNull()?.url.orEmpty()
                                )
                            )
                        },
                        onAddToQueue = { track -> audioPlayerService.enqueue(track) },
                        onGoToQueue = {
                            currentTrack?.id?.let { id ->
                                navigationStack.add(Screen.TrackDetail(id, openQueue = true))
                            }
                        },
                        onAlbumClick = { id, name, images ->
                            navigationStack.add(Screen.AlbumDetail(id, name, images))
                        },
                        onArtistClick = { id -> navigationStack.add(Screen.ArtistDetail(id)) },
                        onGoToRadio = { id, name -> navigationStack.add(Screen.RadioDetail(id, name)) },
                        onShufflePlay = { audioPlayerService.shufflePlay(it) },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.ArtistDetail -> {
                    ArtistScreen(
                        artistId = currentScreen.id,
                        spotifyRepo = spotifyRepo,
                        onBackClick = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                        onAddToQueue = { track -> audioPlayerService.enqueue(track) },
                        onGoToQueue = {
                            currentTrack?.id?.let { id ->
                                navigationStack.add(Screen.TrackDetail(id, openQueue = true))
                            }
                        },
                        onAlbumClick = { id, name, images -> navigationStack.add(Screen.AlbumDetail(id, name, images)) },
                        onArtistClick = { id -> navigationStack.add(Screen.ArtistDetail(id)) },
                        onGoToRadio = { id, name -> navigationStack.add(Screen.RadioDetail(id, name)) },
                        onShufflePlay = { audioPlayerService.shufflePlay(it) },
                        onViewAllSongs = { name -> navigationStack.add(Screen.ArtistAllSongs(currentScreen.id, name)) },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.ArtistAllSongs -> {
                    ArtistAllSongsScreen(
                        artistId = currentScreen.id,
                        artistName = currentScreen.name,
                        spotifyRepo = spotifyRepo,
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                        onShufflePlay = { audioPlayerService.shufflePlay(it) },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.TrackDetail -> {
                    TrackScreen(
                        trackId = currentScreen.id,
                        spotifyRepo = spotifyRepo,
                        audioPlayerService = audioPlayerService,
                        onBackClick = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onAlbumClick = { id, name, images -> navigationStack.add(Screen.AlbumDetail(id, name, images)) },
                        onArtistClick = { id -> navigationStack.add(Screen.ArtistDetail(id)) },
                        onGoToRadio = { id, name -> navigationStack.add(Screen.RadioDetail(id, name)) },
                        ytmRepo = ytmRepo,
                        openQueueOnOpen = currentScreen.openQueue,
                        onSearch = { com.varuna.rustify.bridge.SearchFor.text = it; navigationStack.add(Screen.Search) },
                    )
                }
                is Screen.RadioDetail -> {
                    RadioScreen(
                        trackId = currentScreen.trackId,
                        trackName = currentScreen.trackName,
                        spotifyRepo = spotifyRepo,
                        audioPlayerService = audioPlayerService,
                        onBackClick = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onOpenTrack = { id -> navigationStack.add(Screen.TrackDetail(id)) }
                    )
                }
                is Screen.NewReleases -> {
                    NewReleasesScreen(
                        spotifyRepo = spotifyRepo,
                        ytmRepo = ytmRepo,
                        onBackClick = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onAlbumClick = { id, name, images -> navigationStack.add(Screen.AlbumDetail(id, name, images)) },
                        onYtmAlbumClick = { id, title -> navigationStack.add(Screen.YtmAlbumDetail(id, title)) }
                    )
                }
                is Screen.YtmSearch -> {
                    YtMusicSearchScreen(
                        repo = ytmRepo,
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                        onAlbum = { id, title -> navigationStack.add(Screen.YtmAlbumDetail(id, title)) },
                        onArtist = { id, name -> navigationStack.add(Screen.YtmArtistDetail(id, name)) },
                        onPlaylist = { id, title -> navigationStack.add(Screen.YtmPlaylistDetail(id, title)) },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.YtmAlbumDetail -> {
                    YtMusicAlbumScreen(
                        repo = ytmRepo,
                        browseId = currentScreen.browseId,
                        title = currentScreen.title,
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.YtmArtistDetail -> {
                    YtMusicArtistScreen(
                        repo = ytmRepo,
                        channelId = currentScreen.channelId,
                        name = currentScreen.name,
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                        onAlbum = { id, title -> navigationStack.add(Screen.YtmAlbumDetail(id, title)) },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.YtmPlaylistDetail -> {
                    YtMusicPlaylistScreen(
                        repo = ytmRepo,
                        playlistId = currentScreen.playlistId,
                        title = currentScreen.title,
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.YtmLocalPlaylistDetail -> {
                    YtMusicLocalPlaylistScreen(
                        repo = ytmRepo,
                        localId = currentScreen.localId,
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onTrackClick = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                        currentTrackId = currentTrack?.id
                    )
                }
                is Screen.Downloads -> {
                    com.varuna.rustify.ui.screens.DownloadsScreen(
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onPlay = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                        onOpenCustom = { navigationStack.add(Screen.CustomDownload) }
                    )
                }
                is Screen.Travel, is Screen.TravelWithDestination -> {
                    val destination = currentScreen as? Screen.TravelWithDestination
                    val index = playerState.queue.indexOfFirst { it.id == currentTrack?.id }
                    com.varuna.rustify.ui.screens.TravelScreen(
                        spotifyRepo = spotifyRepo,
                        onPlayTracks = { tracks -> if (tracks.isNotEmpty()) audioPlayerService.loadPlaylist(tracks, 0) },
                        onBack = { host.back() },
                        currentTrack = currentTrack,
                        isPlaying = playerState.isPlaying,
                        isBuffering = playerState.isBuffering,
                        positionMs = { playerStateHolder.value.positionMs },
                        durationMs = playerState.durationMs,
                        hasPrev = index > 0,
                        hasNext = index != -1 && index < playerState.queue.lastIndex,
                        onTogglePlayPause = { audioPlayerService.togglePlayPause() },
                        onSkipPrev = { audioPlayerService.skipToPrevious() },
                        onSkipNext = { audioPlayerService.skipToNext() },
                        onSeek = { audioPlayerService.seekTo(it) },
                        onMiniPlayerClick = {
                            currentTrack?.id?.let { id -> navigationStack.add(Screen.TrackDetail(id)) }
                        },
                        initialDestination = destination?.let {
                            com.varuna.rustify.travel.TravelRouting.Geo(lat = it.lat, lon = it.lon, label = it.label ?: "")
                        }
                    )
                }
                // Not moved yet (docs serie-4.x/27): the platform draws them.
                is Screen.WebPlayer, is Screen.CustomDownload,
                is Screen.AudioLab -> shell.PlatformScreen(currentScreen, host)
                is Screen.NanoChat -> {
                    // The platform's model (Gemini Nano on Android); without one, the shell's screen.
                    val chat = services.chatModel()
                    if (chat == null) shell.PlatformScreen(currentScreen, host)
                    else com.varuna.rustify.ui.screens.NanoChatScreen(
                        chat = chat,
                        onBack = { host.back() },
                        spotifyRepo = spotifyRepo,
                        nowPlaying = currentTrack,
                        queue = playerState.queue,
                        onPlayTracks = { tracks -> if (tracks.isNotEmpty()) audioPlayerService.loadPlaylist(tracks, 0) },
                        onEnqueueTracks = { tracks -> if (tracks.isNotEmpty()) audioPlayerService.enqueueAll(tracks) },
                        onControl = { action ->
                            when (action) {
                                com.varuna.rustify.dj.ChatAction.Pause -> audioPlayerService.pause()
                                com.varuna.rustify.dj.ChatAction.Resume -> audioPlayerService.play()
                                com.varuna.rustify.dj.ChatAction.Next -> audioPlayerService.skipToNext()
                                com.varuna.rustify.dj.ChatAction.Previous -> audioPlayerService.skipToPrevious()
                                else -> {}
                            }
                        }
                    )
                }
                is Screen.Dj -> {
                    // currentTrack and playerState are read through their State, so the DJ sees the
                    // song and queue of the moment it is asked, not of when the screen opened.
                    com.varuna.rustify.ui.screens.DjScreen(
                        spotifyRepo = spotifyRepo,
                        nowPlaying = currentTrack,
                        queue = playerState.queue,
                        onPlayTracks = { tracks -> if (tracks.isNotEmpty()) audioPlayerService.loadPlaylist(tracks, 0) },
                        onEnqueueTracks = { tracks -> if (tracks.isNotEmpty()) audioPlayerService.enqueueAll(tracks) },
                        onBack = { host.back() },
                        onOpenSettings = { settingsCategory = SettingsSlot.DJ.name; navigationStack.add(Screen.Settings) }
                    )
                }
                is Screen.Settings -> com.varuna.rustify.ui.screens.SettingsScreen(shell, host)
                is Screen.MatchEditor -> {
                    com.varuna.rustify.ui.screens.MatchEditorScreen(
                        spotifyRepo = spotifyRepo,
                        audioPlayerService = audioPlayerService,
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) }
                    )
                }
                is Screen.LogViewer -> {
                    com.varuna.rustify.ui.screens.LogViewerScreen(
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) }
                    )
                }
                is Screen.Metrics -> {
                    MetricsScreen(
                        spotifyRepo = spotifyRepo,
                        onBack = { navigationStack.removeAt(navigationStack.lastIndex) },
                        onMinigames = { navigationStack.add(Screen.Minigames) },
                        onSmartPlaylists = { navigationStack.add(Screen.SmartPlaylists) },
                    )
                }
                is Screen.Tools -> com.varuna.rustify.ui.screens.ToolsScreen(currentScreen.tool, host, 0.dp)
                is Screen.Minigames -> com.varuna.rustify.ui.screens.MinigamesScreen(
                    onTundle = { navigationStack.add(Screen.Tundle) },
                    onGuess = { navigationStack.add(Screen.Guess) },
                    onBack = { host.back() },
                )
                is Screen.Tundle -> com.varuna.rustify.ui.screens.TundleScreen(
                    ytmRepo = ytmRepo,
                    onPlay = { audioPlayerService.loadAndPlay(it) },
                    onBack = { host.back() },
                )
                is Screen.Stations -> com.varuna.rustify.ui.screens.StationsScreen(
                    onPlay = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                    onBack = { host.back() },
                )
                is Screen.ImportPlaylist -> com.varuna.rustify.ui.screens.ImportPlaylistScreen(
                    repo = ytmRepo,
                    onOpen = { id -> navigationStack.add(Screen.YtmLocalPlaylistDetail(id)) },
                    onBack = { host.back() },
                )
                is Screen.WhatSong -> com.varuna.rustify.ui.screens.WhatSongScreen(
                    listenNow = currentScreen.listen,
                    onFind = { text ->
                        com.varuna.rustify.bridge.SearchFor.text = text
                        navigationStack.add(Screen.Search)
                    },
                    onBack = { host.back() },
                )
                is Screen.Podcasts -> com.varuna.rustify.ui.screens.PodcastsScreen(
                    onShow = { navigationStack.add(Screen.PodcastDetail(it)) },
                    onPlay = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                    onBack = { host.back() },
                )
                is Screen.PodcastDetail -> com.varuna.rustify.ui.screens.PodcastScreen(
                    item = currentScreen.item,
                    onPlay = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                    onBack = { host.back() },
                )
                is Screen.Guess -> com.varuna.rustify.ui.screens.GuessScreen(onBack = { host.back() })
                is Screen.Sounds -> com.varuna.rustify.ui.screens.SoundsScreen(audioPlayerService, currentScreen.tab, onBack = { host.back() })
                is Screen.Blend -> com.varuna.rustify.ui.screens.BlendScreen(
                    spotifyRepo = spotifyRepo,
                    onPlay = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                    onBack = { host.back() },
                )
                is Screen.Friends -> com.varuna.rustify.ui.screens.FriendsScreen(
                    chat = currentScreen.chat,
                    spotify = spotifyRepo.takeIf { it.hasSavedSession() },
                    player = audioPlayerService,
                    onChat = { navigationStack.add(Screen.Friends(it)) },
                    onSearch = { com.varuna.rustify.bridge.SearchFor.text = it; navigationStack.add(Screen.Search) },
                    onLink = { navigateDeepLink(it, navigationStack, audioPlayerService, shell::resolveMapsLink) },
                    onBack = { host.back() },
                )
                is Screen.SmartPlaylists -> com.varuna.rustify.ui.screens.SmartPlaylistsScreen(
                    spotifyRepo = spotifyRepo,
                    onPlay = { tracks, index -> audioPlayerService.loadPlaylist(tracks, index) },
                    onShuffle = { audioPlayerService.shufflePlay(it) },
                    onBack = { host.back() },
                )
            }
                }
            }
        }

        // Deeper comes from the right, back from the left, and the player from below; the tabs only fade.
        val depth = navigationStack.size
        val lastDepth = remember { mutableIntStateOf(depth) }
        val coming = remember(currentScreen) {
            val way = (depth - lastDepth.intValue).coerceIn(-1, 1)
            lastDepth.intValue = depth
            way
        }
        val arrival = remember(currentScreen) { Animatable(0f) }
        LaunchedEffect(currentScreen) { if (com.varuna.rustify.ui.theme.Look.still) arrival.snapTo(1f) else arrival.animateTo(1f, tween(240, easing = FastOutSlowInEasing)) }
        val entering = Modifier.graphicsLayer {
            val left = 1f - arrival.value
            alpha = 0.2f + 0.8f * arrival.value
            if (currentScreen is Screen.TrackDetail && coming > 0) translationY = left * 72.dp.toPx() else translationX = coming * left * 36.dp.toPx()
        }

        if (isLandscape && isBottomNavScreen) {
            Row(modifier = contentModifier) {
                NavigationRail(
                    containerColor = PageBackground,
                    contentColor = AccentColor,
                    modifier = Modifier.fillMaxHeight(),
                    windowInsets = WindowInsets(0, 0, 0, 0)
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    NavigationRailItem(
                        selected = currentScreen == Screen.Home,
                        onClick = {
                            if (currentScreen != Screen.Home) {
                                navigationStack.removeAll { bottomNavScreens.contains(it) }
                                navigationStack.add(Screen.Home)
                            }
                        },
                        icon = { Icon(Icons.Default.Home, contentDescription = stringResource(Res.string.nav_home)) },
                        label = { Text(stringResource(Res.string.nav_home)) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = AccentColor,
                            selectedTextColor = AccentColor,
                            unselectedIconColor = Color.LightGray,
                            unselectedTextColor = Color.LightGray,
                            indicatorColor = tone(0x2A)
                        )
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    NavigationRailItem(
                        selected = currentScreen == Screen.Search,
                        onClick = {
                            if (currentScreen != Screen.Search) {
                                navigationStack.removeAll { bottomNavScreens.contains(it) }
                                navigationStack.add(Screen.Search)
                            }
                        },
                        icon = { Icon(Icons.Default.Search, contentDescription = stringResource(Res.string.nav_search)) },
                        label = { Text(stringResource(Res.string.nav_search)) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = AccentColor,
                            selectedTextColor = AccentColor,
                            unselectedIconColor = Color.LightGray,
                            unselectedTextColor = Color.LightGray,
                            indicatorColor = tone(0x2A)
                        )
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    NavigationRailItem(
                        selected = currentScreen == Screen.Library,
                        onClick = {
                            if (currentScreen != Screen.Library) {
                                navigationStack.removeAll { bottomNavScreens.contains(it) }
                                navigationStack.add(Screen.Library)
                            }
                        },
                        icon = { Icon(Icons.Default.LibraryMusic, contentDescription = stringResource(Res.string.nav_library)) },
                        label = { Text(stringResource(Res.string.nav_library)) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = AccentColor,
                            selectedTextColor = AccentColor,
                            unselectedIconColor = Color.LightGray,
                            unselectedTextColor = Color.LightGray,
                            indicatorColor = tone(0x2A)
                        )
                    )
                    Spacer(modifier = Modifier.weight(1f))
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight().then(entering)) {
                    screenContent()
                }
            }
        } else {
            Box(modifier = contentModifier.then(entering)) {
                screenContent()
            }
        }
    }
    }
}

/**
 * Said while there is no network, over whatever screen it is. The platforms answer whether there is
 * one but do not all tell when that changes, so it is asked; twice in a row, or changing from wifi to
 * mobile data would flash it.
 */
@Composable
private fun OfflineBanner(platform: AppPlatform) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val offline by androidx.compose.runtime.produceState(false, platform, lifecycle) {
        var missed = 0
        while (true) {
            // Nobody to tell while the app is not on screen: asked again on coming back.
            lifecycle.currentStateFlow.first { it.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) }
            val online = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { platform.isOnline() }
            missed = if (online) 0 else missed + 1
            value = missed >= 2
            kotlinx.coroutines.delay(if (missed == 1) 1_000 else 4_000)
        }
    }
    if (!offline) return
    Text(
        stringResource(Res.string.offline_banner),
        color = Color.White,
        fontSize = 12.sp,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth().background(Color(0xFF424242)).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/**
 * "Resumed at 34:12 · Start over" (4.9), while a long track has just picked up where it was left.
 * It goes away by itself after a few seconds; the place is kept unless "start over" is pressed.
 */
@Composable
private fun ResumedNotice(audioPlayerService: com.varuna.rustify.player.PlayerController) {
    val resumed by audioPlayerService.resumedAt.collectAsState()
    val at = resumed ?: return
    LaunchedEffect(at) {
        kotlinx.coroutines.delay(8_000)
        audioPlayerService.dismissResumed()
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(tone(0x2A), rounded(10.dp))
            .padding(horizontal = 14.dp, vertical = 2.dp)
    ) {
        Text(
            stringResource(Res.string.resumed_at, formatPlace(at.second)),
            color = Color.White,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
        androidx.compose.material3.TextButton(onClick = { audioPlayerService.startOver() }) {
            Text(stringResource(Res.string.start_over), color = AccentColor)
        }
    }
}

/** For as long as nothing heard is told: a session forgotten on would leave a hole in the year. */
@Composable
private fun PrivateNotice() {
    val on by com.varuna.rustify.engine.PrivateSession.on.collectAsState()
    if (!on) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).background(tone(0x2A), rounded(10.dp)).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.VisibilityOff, contentDescription = null, tint = AccentColor, modifier = Modifier.size(16.dp))
        Text(stringResource(Res.string.private_session), color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp).weight(1f))
        androidx.compose.material3.TextButton(onClick = { com.varuna.rustify.engine.PrivateSession.set(false) }) { Text(stringResource(Res.string.private_session_end), color = AccentColor) }
    }
}

/** 34:12, or 1:34:12 past the hour. */
private fun formatPlace(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) formatHourMinSec(h, m, sec) else formatMinSec(m, sec)
}

/** The page of the album [track] is on; null for what has none, as a song of YouTube Music, which does not say. */
private fun albumOf(track: com.varuna.rustify.bridge.FullTrack): Screen? = track.album
    ?.takeIf { it.id.isNotBlank() && !com.varuna.rustify.bridge.TrackRef.isYtm(track.id) && !com.varuna.rustify.bridge.TrackRef.isStream(track.id) }
    ?.let { Screen.AlbumDetail(it.id, it.name, it.images) }

private fun artistOf(track: com.varuna.rustify.bridge.FullTrack, artist: com.varuna.rustify.bridge.SimpleArtist): Screen =
    if (com.varuna.rustify.bridge.TrackRef.isYtm(track.id)) Screen.YtmArtistDetail(artist.id, artist.name) else Screen.ArtistDetail(artist.id)
