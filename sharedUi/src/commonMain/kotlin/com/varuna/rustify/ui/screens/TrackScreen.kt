package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.bridge.TrackRef
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.varuna.rustify.player.shownState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.toast
import com.varuna.rustify.ui.components.TrackOptionsMenuBottomSheet
import kotlinx.coroutines.Dispatchers
import com.varuna.rustify.platform.IO
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

data class YouTubeTrack(
    val id: String,
    val title: String,
    val author: String,
    val durationSec: Int,
    val thumbnailUrl: String
) {
    companion object {
        fun fromJson(json: JsonObject): YouTubeTrack = YouTubeTrack(
            id = json["id"].optString(),
            title = json["title"].optString(),
            author = json["author"].optString(),
            durationSec = json["duration_sec"].optInt(),
            thumbnailUrl = json["thumbnail_url"].optString()
        )

        /** What the core's `searchYouTube` answers; the tracks before the first that is not an object. */
        fun listFromJsonArray(jsonStr: String): List<YouTubeTrack> {
            val list = mutableListOf<YouTubeTrack>()
            try {
                val array = Json.parseToJsonElement(jsonStr) as JsonArray
                for (element in array) {
                    list.add(fromJson(element as JsonObject))
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            return list
        }

        // org.json's optString(key, "") and optInt(key, 0), which this read before: absent or null
        // is the fallback, a string is read as a number, and a number or a boolean as its text.
        private fun JsonElement?.optString(): String = when (this) {
            null, JsonNull -> ""
            is JsonPrimitive -> content
            else -> toString()
        }

        private fun JsonElement?.optInt(): Int =
            (this as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() } ?: 0
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun TrackScreen(
    trackId: String,
    spotifyRepo: SpotifyRepository,
    audioPlayerService: PlayerController,
    onBackClick: () -> Unit,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
    onArtistClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    onGoToRadio: ((String, String) -> Unit)? = null,
    ytmRepo: com.varuna.rustify.bridge.YtMusicRepository? = null,
    // Set by "Go to queue", which opens this screen *with* the queue sheet already showing.
    openQueueOnOpen: Boolean = false,
    onSearch: (String) -> Unit = {},
) {
    var trackDetails by remember { mutableStateOf<FullTrack?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showOptionsMenu by remember { mutableStateOf(false) }
    var showMappingDialog by remember { mutableStateOf(false) }
    var showQueueBottomSheet by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (openQueueOnOpen) showQueueBottomSheet = true }

    val playerState by audioPlayerService.shownState()
    val coroutineScope = rememberCoroutineScope()
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val services = LocalAppServices.current

    val isCurrentTrack = playerState.currentTrack?.id == trackId
    val trackToShow = if (isCurrentTrack) playerState.currentTrack else trackDetails

    val isPlaying = playerState.isPlaying
    val isBuffering = playerState.isBuffering
    val isError = isCurrentTrack && playerState.isError
    val bufferPercent = playerState.bufferPercent

    val currentPosition = if (isCurrentTrack) playerState.positionMs else 0L
    val totalDuration = if (isCurrentTrack) playerState.durationMs else (trackToShow?.durationMs?.toLong() ?: 0L)

    val currentQueue = playerState.queue
    val currentTrackIdx = currentQueue.indexOfFirst { it.id == (trackToShow?.id ?: trackId) }
// "Previous" is never disabled: on the first track it rewinds, which is what the notification has
// always done and what the core answers with (`Effect::SeekTo(0)`). Greying it out here was the UI
// disagreeing with the engine about what the button does -- and the notification button proved which
// of the two was right.
    val hasPrevious = currentTrackIdx >= 0
    val hasNext = currentTrackIdx != -1 && currentTrackIdx < currentQueue.size - 1

    // An auth failure that survived the retry means the saved session is gone for good, and the raw
    // engine text for it is a wall of JSON ("API error 401: {...expired access token}") that reads
    // like the *link* expired. Resolved here because a string cannot be looked up inside the effect.
    val sessionExpiredMsg = stringResource(Res.string.error_session_expired)

    LaunchedEffect(trackId) {
        if (!isCurrentTrack) {
            isLoading = true
            errorMessage = null
            try {
                trackDetails = spotifyRepo.getTrack(trackId)
            } catch (e: Exception) {
                errorMessage = when (com.varuna.rustify.util.classifyError(e)) {
                    com.varuna.rustify.util.ErrorKind.AUTH -> sessionExpiredMsg
                    else -> e.message ?: "Failed to load track"
                }
            } finally {
                isLoading = false
            }
        } else {
            isLoading = false
        }
    }

    // Observe the lyrics the player preloaded.
    val preloadedLyrics by audioPlayerService.preloadedLyrics.collectAsState()
    var lyricsResult by remember(trackToShow?.id) { mutableStateOf<LyricsResult?>(null) }
    var lyricsLoading by remember(trackToShow?.id) { mutableStateOf(false) }

    LaunchedEffect(trackToShow?.id) {
        val track = trackToShow ?: return@LaunchedEffect
        val trackId = track.id ?: return@LaunchedEffect

        // First check if preloaded lyrics are already available for this track
        val cached = preloadedLyrics
        if (cached != null && audioPlayerService.preloadedLyricsTrackId == track.id) {
            lyricsResult = cached
            lyricsLoading = false
            return@LaunchedEffect
        }

        lyricsLoading = true
        lyricsResult = null
        val artist = track.artists.firstOrNull()?.name ?: ""
        val durationSec = track.durationMs / 1000
        try {
            lyricsResult = services.lyrics.getLyrics(
                trackId = trackId,
                artist = artist,
                title = track.name,
                durationSec = durationSec
            )
        } catch (_: Exception) {}
        lyricsLoading = false
    }

    // React to preloaded lyrics arriving asynchronously (skip-to-next scenario)
    LaunchedEffect(preloadedLyrics) {
        val track = trackToShow ?: return@LaunchedEffect
        val trackId = track.id ?: return@LaunchedEffect
        if (preloadedLyrics != null && audioPlayerService.preloadedLyricsTrackId == trackId) {
            lyricsResult = preloadedLyrics
            lyricsLoading = false
        }
    }

    val spotifyGreen = AccentColor
    val darkBackground = PageBackground

    val imgUrl = trackToShow?.effectiveCoverUrl()

    // Canvas (full-screen video shown behind the cover art).
    var canvasUrl by remember(trackId) { mutableStateOf<String?>(null) }
    var mediaTab by rememberSaveable { mutableIntStateOf(0) } // 0=image, 1=canvas, 2=video
    var videoUrl by remember(trackId) { mutableStateOf<Pair<String, String?>?>(null) }
    val prefs = platform.prefs("RustifyPrefs")
    val maxQuality = remember { prefs.getBoolean("high_quality_video", true) }
    // 0 = nothing attempted, 1 = resolving, 2 = finished with no video. Without this the tab silently
    // fell back to the cover art, so "this song has no video" and "something went wrong" looked
    // identical — which is exactly the distinction needed to chase the reported crash.
    var videoLookup by remember(trackId) { mutableIntStateOf(0) }
    LaunchedEffect(mediaTab, trackId, maxQuality) {
        if (mediaTab == 2 && videoUrl == null && !TrackRef.isLocal(trackId) && !TrackRef.isStream(trackId)) {
            videoLookup = 1
            // resolveYouTubeIdNative blocks on network inside Rust, so it must not run on the main
            // thread (the canvas effect below already does this) — on the UI thread it freezes the
            // frame and can take the app down with it.
            val ytId = TrackRef.youtubeVideoIdOf(trackId)
                ?: runCatching {
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        Regex("[A-Za-z0-9_-]{11}")
                            .find(NativeEngine.resolveYouTubeId(trackId, ""))?.value
                    }
                }.getOrNull()
            if (!ytId.isNullOrBlank()) {
                videoUrl = runCatching {
                    services.resolveVideo(ytId, maxQuality)
                }.getOrNull()
            }
            videoLookup = if (videoUrl == null) 2 else 0
        }
    }
    LaunchedEffect(trackId) {
        canvasUrl = null
        // Through the repository rather than the bridge: the canvas endpoint needs the user token,
        // so it is one of the calls that stops working once the session ages out, and going direct
        // meant no session refresh and no retry. Silence was the second half of the problem — a
        // failure and "this song has no canvas" both ended as `null`, so a canvas tab that stopped
        // appearing left nothing behind to look at.
        canvasUrl = try {
            spotifyRepo.getTrackCanvas(trackId)
        } catch (e: Exception) {
            if (com.varuna.rustify.util.classifyError(e) != com.varuna.rustify.util.ErrorKind.AUTH) {
                com.varuna.rustify.platform.Log.w("TrackScreen", "canvas lookup failed for $trackId", e)
            }
            null
        }
    }
    val screenWidthDp = com.varuna.rustify.ui.windowWidthDp()
    val screenHeightDp = com.varuna.rustify.ui.windowHeightDp()
    val isLandscape = com.varuna.rustify.ui.isLandscape()
    // Cover sized to the screen (4.7.1). Fixed 180/280 dp suited a phone and left a tablet's player
    // a stamp-sized cover over an empty half screen. Phones in portrait keep 280.
    val coverSize = when {
        isLandscape -> minOf(screenHeightDp - 140, (screenWidthDp * 0.42f).toInt()).coerceAtLeast(180).dp
        // 0.38 of the height leaves the lyrics panel in view under the controls on a tablet.
        screenWidthDp >= 600 -> minOf(screenWidthDp - 96, (screenHeightDp * 0.38f).toInt()).dp
        else -> 280.dp
    }

    Scaffold(
        containerColor = darkBackground,
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { _ ->
        Box(modifier = Modifier.fillMaxSize()) {
            // The player's own arrow only exists once there is a track. iOS and the desktop have no
            // system back, so without this one a track that does not load is the end of the road.
            if (isLoading || errorMessage != null) {
                IconButton(onClick = onBackClick, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding()) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                }
            }
            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = spotifyGreen)
                }
            } else if (errorMessage != null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(errorMessage!!, color = MaterialTheme.colorScheme.error)
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = {
                            coroutineScope.launch {
                                isLoading = true
                                errorMessage = null
                                try {
                                    trackDetails = spotifyRepo.getTrack(trackId)
                                } catch (e: Exception) {
                                    errorMessage = e.message ?: "Failed to load track"
                                } finally {
                                    isLoading = false
                                }
                            }
                        }) { Text(stringResource(Res.string.general_retry)) }
                    }
                }
            } else {
                trackToShow?.let { track ->
                    val showCanvas = mediaTab == 1 && !canvasUrl.isNullOrEmpty()
                    val showVideo = mediaTab == 2 && videoUrl != null
                    val isVideoOrCanvas = showCanvas || showVideo
                    var uiVisible by remember { mutableStateOf(true) }
                    com.varuna.rustify.ui.FrameLike(imgUrl, isVideoOrCanvas)

                    Box(modifier = Modifier.fillMaxSize()) {
                        // ── Background layer ──
                        if (showVideo) {
                            services.PlayerVideo(videoUrl!!)
                        } else if (showCanvas) {
                            val canvasFitWidth = remember {
                                platform.prefs("rustify_settings")
                                    .getBoolean("canvas_fit_width", true)
                            }
                            services.CanvasVideo(url = canvasUrl!!, fitWidth = canvasFitWidth)
                        } else if (!imgUrl.isNullOrEmpty()) {
                            com.varuna.rustify.ui.SoftCover(imgUrl, alpha = 0.5f, Modifier.fillMaxSize())
                        }

                        // Say what happened on the Video tab instead of quietly showing the cover.
                        if (mediaTab == 2 && videoUrl == null && videoLookup != 0) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                if (videoLookup == 1) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(28.dp),
                                        color = AccentColor,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Text(
                                        text = stringResource(Res.string.track_video_unavailable),
                                        color = Color(0xFFB0B0B0),
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }

                        // Tap to show UI when hidden
                        if (isVideoOrCanvas && !uiVisible) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable(
                                        indication = null,
                                        interactionSource = remember { MutableInteractionSource() }
                                    ) { uiVisible = true }
                            )
                        }

                        // ── UI layer (fades in/out on tap) ──
                        AnimatedVisibility(
                            visible = uiVisible,
                            enter = fadeIn(animationSpec = tween(250)),
                            exit = fadeOut(animationSpec = tween(250)),
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                // Gradient / dark overlay
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            if (isVideoOrCanvas) {
                                                Brush.verticalGradient(
                                                    colors = listOf(Color(0xFF0A0A0A), Color.Transparent, Color.Transparent, Color(0xFF0A0A0A)),
                                                    startY = 0f,
                                                    endY = Float.POSITIVE_INFINITY
                                                )
                                            } else {
                                                Brush.verticalGradient(
                                                    colors = listOf(Color.Transparent, darkBackground.copy(alpha = 0.8f), darkBackground),
                                                    startY = 0f,
                                                    endY = 1500f
                                                )
                                            }
                                        )
                                )

                                // Content
                                if (isLandscape) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(top = 48.dp)
                                            .padding(horizontal = 24.dp, vertical = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (!isVideoOrCanvas) {
                                            TrackCoverSimple(
                                                imgUrl = imgUrl,
                                                contentDescription = track.name,
                                                size = coverSize,
                                                playing = isPlaying || isBuffering,
                                                onHold = { on: Boolean -> audioPlayerService.holdSpeed(on) }.takeIf { isCurrentTrack && isPlaying && audioPlayerService.can(com.varuna.rustify.player.PlayerFeature.SPEED) },
                                            )
                                            Spacer(modifier = Modifier.width(24.dp))
                                        } else {
                                            // Tappable placeholder — preserves layout, tap to hide UI
                                            Box(
                                                modifier = Modifier
                                                    .size(coverSize)
                                                    .clickable(
                                                        indication = null,
                                                        interactionSource = remember { MutableInteractionSource() }
                                                    ) { uiVisible = false }
                                            )
                                            Spacer(modifier = Modifier.width(24.dp))
                                        }

                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .verticalScroll(rememberScrollState()),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            TrackScreenControls(
                                                track = track,
                                                lyricsResult = lyricsResult,
                                                onLyricsChanged = { lyricsResult = it },
                                                lyricsLoading = lyricsLoading,
                                                isBuffering = isBuffering,
                                                isPlaying = isPlaying,
                                                bufferPercent = bufferPercent,
                                                hasPrevious = hasPrevious,
                                                hasNext = hasNext,
                                                isCurrentTrack = isCurrentTrack,
                                                currentPosition = currentPosition,
                                                totalDuration = totalDuration,
                                                playerState = playerState,
                                                audioPlayerService = audioPlayerService,
                                                spotifyRepo = spotifyRepo,
                                                onShowMappingDialog = { showMappingDialog = true },
                                                onShowQueue = { showQueueBottomSheet = true },
                                                onAlbumClick = onAlbumClick,
                                                onArtistClick = onArtistClick,
                                                coroutineScope = coroutineScope,
                                                ytmRepo = ytmRepo,
                                                isError = isError,
                                                onSearch = onSearch,
                                            )
                                        }
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            // Below the two-row top bar (buttons, then the tabs).
                                            .padding(top = 120.dp)
                                            .padding(horizontal = 24.dp, vertical = 16.dp)
                                            .verticalScroll(rememberScrollState()),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        if (!isVideoOrCanvas) {
                                            TrackCoverSimple(
                                                imgUrl = imgUrl,
                                                contentDescription = track.name,
                                                size = coverSize,
                                                playing = isPlaying || isBuffering,
                                                onHold = { on: Boolean -> audioPlayerService.holdSpeed(on) }.takeIf { isCurrentTrack && isPlaying && audioPlayerService.can(com.varuna.rustify.player.PlayerFeature.SPEED) },
                                            )
                                            Spacer(modifier = Modifier.height(24.dp))
                                        } else {
                                            // Tappable placeholder — preserves layout, tap to hide UI
                                            Box(
                                                modifier = Modifier
                                                    .size(coverSize)
                                                    .clickable(
                                                        indication = null,
                                                        interactionSource = remember { MutableInteractionSource() }
                                                    ) { uiVisible = false }
                                            )
                                            Spacer(modifier = Modifier.height(24.dp))
                                        }

                                        TrackScreenControls(
                                            track = track,
                                            lyricsResult = lyricsResult,
                                            onLyricsChanged = { lyricsResult = it },
                                            lyricsLoading = lyricsLoading,
                                            isBuffering = isBuffering,
                                            isPlaying = isPlaying,
                                            bufferPercent = bufferPercent,
                                            hasPrevious = hasPrevious,
                                            hasNext = hasNext,
                                            isCurrentTrack = isCurrentTrack,
                                            currentPosition = currentPosition,
                                            totalDuration = totalDuration,
                                            playerState = playerState,
                                            audioPlayerService = audioPlayerService,
                                            spotifyRepo = spotifyRepo,
                                            onShowMappingDialog = { showMappingDialog = true },
                                            onShowQueue = { showQueueBottomSheet = true },
                                            onAlbumClick = onAlbumClick,
                                            onArtistClick = onArtistClick,
                                            coroutineScope = coroutineScope,
                                            ytmRepo = ytmRepo,
                                            isError = isError,
                                            onSearch = onSearch,
                                        )
                                    }
                                }

                                // ── Top bar (back + canvas tabs + menu) ──
                                // Image | Canvas | Video tab selector
                                val mediaTabs = buildList {
                                    add(0 to stringResource(Res.string.track_tab_image))
                                    // Where the platform plays no video (the desktop, docs serie-4.x/27), only the image.
                                    val video = services.can(com.varuna.rustify.ui.AppServices.Feature.VIDEO)
                                    if (video && !canvasUrl.isNullOrEmpty()) add(1 to stringResource(Res.string.track_tab_canvas))
                                    if (video && !TrackRef.isLocal(trackId) && !TrackRef.isStream(trackId)) add(2 to stringResource(Res.string.track_tab_video))
                                }
                                val tabSelector: @Composable () -> Unit = {
                                    if (mediaTabs.size > 1) {
                                        Row(
                                            modifier = Modifier
                                                .clip(rounded(20.dp))
                                                .background(Color.White.copy(alpha = 0.10f))
                                                .padding(2.dp)
                                        ) {
                                            mediaTabs.forEach { (mode, label) ->
                                                val selected = mediaTab == mode
                                                Text(
                                                    text = label,
                                                    color = if (selected) Color.Black else Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                    modifier = Modifier
                                                        .clip(rounded(18.dp))
                                                        .background(if (selected) spotifyGreen else Color.Transparent)
                                                        .clickable { mediaTab = mode }
                                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                // In portrait the eight controls did not fit one row and came out tiny, so
                                // the tabs get a row of their own, centred under the buttons (5.0.1).
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = if (isLandscape) 8.dp else 40.dp, start = 8.dp, end = 8.dp)
                                        .align(Alignment.TopCenter),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(onClick = onBackClick) {
                                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                                        }
                                        if (isLandscape) tabSelector() else Spacer(Modifier.weight(1f))
                                        AbRepeatButton(audioPlayerService)
                                        SpeedButton(audioPlayerService)
                                        SleepTimerButton(audioPlayerService)
                                        trackToShow.let {
                                            IconButton(onClick = { showOptionsMenu = true }) {
                                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.cd_more_options), tint = Color.White)
                                            }
                                        }
                                    }
                                    if (!isLandscape) tabSelector()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMappingDialog) {
        trackToShow?.let { track ->
            val alternativeChangedMsg = stringResource(Res.string.track_alternative_changed)
            YouTubeMappingDialog(
                track = track,
                audioPlayerService = audioPlayerService,
                onDismiss = { showMappingDialog = false },
                onMappingSelected = { ytId ->
                    showMappingDialog = false
                    track.id?.let { tid ->
                        audioPlayerService.chooseRecording(tid, ytId)
                        platform.toast(alternativeChangedMsg)
                        
                        val inQueue = playerState.queue.any { it.id == tid }
                        if (isCurrentTrack) {
                            audioPlayerService.retryCurrentTrack(ytId, fallbackTrackId = tid)
                        } else if (inQueue) {
                            audioPlayerService.playSpecificTrackInQueue(tid, ytId)
                        } else {
                            audioPlayerService.loadAndPlay(track)
                            audioPlayerService.retryCurrentTrack(ytId)
                        }
                    }
                }
            )
        }
    }

    if (showQueueBottomSheet) {
        QueueBottomSheet(
            playerState = playerState,
            audioPlayerService = audioPlayerService,
            onKeep = { list, song -> spotifyRepo.addTracksToPlaylist(list, listOfNotNull(song.id)).success },
            onDismiss = { showQueueBottomSheet = false }
        )
    }

    if (showOptionsMenu && trackToShow != null) {
        TrackOptionsMenuBottomSheet(
            track = trackToShow,
            canSavePictures = true,
            canvasUrl = canvasUrl,
            spotifyRepo = spotifyRepo,
            onDismiss = { showOptionsMenu = false },
            onAddToQueue = {
                audioPlayerService.enqueue(trackToShow)
                showOptionsMenu = false
            },
            onGoToQueue = {
                showOptionsMenu = false
                showQueueBottomSheet = true
            },
            onGoToAlbum = { id, name, images ->
                showOptionsMenu = false
                onAlbumClick(id, name, images)
            },
            onGoToArtist = { id ->
                showOptionsMenu = false
                onArtistClick(id)
            },
            onGoToRadio = onGoToRadio?.let { cb -> {
                showOptionsMenu = false
                cb(trackToShow.id ?: "", trackToShow.name)
            } }
        )
    }
}
