package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.playPauseLabel
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.bridge.TrackRef
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.player.rememberSongInsight
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.ui.components.SpotifyLikeButton
import com.varuna.rustify.util.bouncingMarquee
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest

/**
 * Whether the lyrics are open, and over the whole screen. Each song that starts is a player's screen of its own, and
 * whoever is reading or singing along wants them open in the next one too, until the player is closed.
 */
object LyricsOpen {
    var shown by mutableStateOf(false)
    var full by mutableStateOf(false)

    fun close() {
        shown = false
        full = false
    }
}

@Composable
fun TrackScreenControls(
    track: FullTrack,
    lyricsResult: LyricsResult?,
    lyricsLoading: Boolean,
    isBuffering: Boolean,
    isPlaying: Boolean,
    bufferPercent: Int,
    hasPrevious: Boolean,
    hasNext: Boolean,
    isCurrentTrack: Boolean,
    currentPosition: Long,
    totalDuration: Long,
    playerState: AudioPlayerState,
    audioPlayerService: PlayerController,
    spotifyRepo: SpotifyRepository,
    onShowMappingDialog: () -> Unit,
    onShowQueue: () -> Unit,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
    onArtistClick: (String) -> Unit,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
    ytmRepo: com.varuna.rustify.bridge.YtMusicRepository? = null,
    onLyricsChanged: (LyricsResult?) -> Unit = {},
    isError: Boolean = isCurrentTrack && playerState.isError,
    onSearch: (String) -> Unit = {},
) {
    // Of the song on screen, which is not always the one that sounds.
    val onPlayPause = {
        val id = track.id
        when {
            isCurrentTrack -> audioPlayerService.togglePlayPause()
            id != null && playerState.queue.any { it.id == id } -> audioPlayerService.playSpecificTrackInQueue(id)
            else -> audioPlayerService.loadAndPlay(track)
        }
    }
    val showLyrics = LyricsOpen.shown
    val lyricsListState = rememberLazyListState()

    // Per-track manual sync adjustment (the menu dialog persists it and bumps `version`).
    val lyricsDir = com.varuna.rustify.ui.LocalAppPlatform.current.filesDir
    val lyricsOffsetVersion by com.varuna.rustify.bridge.LyricsOffsetStore.version.collectAsState()
    val lyricOffsetMs = remember(track.id, lyricsOffsetVersion) {
        com.varuna.rustify.bridge.LyricsOffsetStore.get(lyricsDir, track.id ?: "")
    }

    // The current lyric line, applying the offset (a positive value advances the lyrics); -1 without
    // synced lines.
    val currentLyricIdx = lyricsResult?.synced?.takeIf { it.isNotEmpty() }?.let { synced ->
        synced.indexOfLast { it.timeMs <= currentPosition + lyricOffsetMs }.coerceAtLeast(0)
    } ?: -1

    // Reading ahead or back (reported on 5.0.x): a drag stops the following, and it resumes
    // LYRICS_RESUME_MS after the finger lifts, or at once from the button. collectLatest, so a new
    // drag during the wait starts it again.
    var browsingLyrics by remember(track.id) { mutableStateOf(false) }
    LaunchedEffect(lyricsListState) {
        lyricsListState.interactionSource.interactions.collectLatest { interaction ->
            when (interaction) {
                is androidx.compose.foundation.interaction.DragInteraction.Start -> browsingLyrics = true
                is androidx.compose.foundation.interaction.DragInteraction.Stop,
                is androidx.compose.foundation.interaction.DragInteraction.Cancel -> {
                    kotlinx.coroutines.delay(LYRICS_RESUME_MS)
                    browsingLyrics = false
                }
            }
        }
    }

    // Keyed on the line, not the position: the position ticks many times per line, and each tick
    // used to relaunch this and animate a scroll to where the list already was.
    LaunchedEffect(currentLyricIdx, showLyrics, browsingLyrics) {
        if (!showLyrics || browsingLyrics || currentLyricIdx < 0) return@LaunchedEffect
        try {
            lyricsListState.animateScrollToItem(currentLyricIdx)
        } catch (_: Exception) {}
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (isBuffering) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
                    .height(2.dp),
                color = AccentColor,
                trackColor = Color.Transparent
            )
        } else {
            Spacer(modifier = Modifier.height(18.dp))
        }

            // Title and Like button
            val isYtm = TrackRef.isYtm(track.id)
            Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.name,
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth().bouncingMarquee()
                )
                Spacer(modifier = Modifier.height(4.dp))
                // On a station, the song it says is on, which is looked for with a tap.
                val onAir = if (isCurrentTrack && TrackRef.isRadio(track.id)) com.varuna.rustify.bridge.Feeds.onAir else ""
                val leads = !isYtm && !TrackRef.isStream(track.id)
                Text(
                    text = onAir.ifEmpty { track.artists.joinToString(", ") { it.name } },
                    style = MaterialTheme.typography.titleMedium,
                    color = if (leads || onAir.isNotEmpty()) AccentColor else Color.White,
                    modifier = Modifier.fillMaxWidth().bouncingMarquee().run {
                        if (onAir.isNotEmpty()) clickable(onClickLabel = stringResource(Res.string.feed_on_air)) { onSearch(onAir) }
                        else if (leads) clickable {
                            if (track.artists.isNotEmpty()) {
                                onArtistClick(track.artists.first().id)
                            }
                        } else this
                    }
                )
            }

            // Like / YTM Favorite Button
            if (isYtm) {
                val vid = TrackRef.youtubeVideoIdOf(track.id) ?: ""
                val platform = com.varuna.rustify.ui.LocalAppPlatform.current
                val effectiveYtmRepo = ytmRepo ?: remember(platform) {
                    com.varuna.rustify.bridge.YtMusicRepository(platform.filesDir)
                }
                var ytmFav by remember(vid) { mutableStateOf(effectiveYtmRepo.isFavorite(vid)) }
                SpotifyLikeButton(
                    isLiked = ytmFav,
                    onClick = {
                        effectiveYtmRepo.toggleFavorite(com.varuna.rustify.bridge.YtmTrack(
                            videoId = vid, title = track.name,
                            artists = track.artists.map { com.varuna.rustify.bridge.YtmArtistRef(it.id, it.name) },
                            albumId = null, durationSec = track.durationMs / 1000,
                            thumbnailUrl = track.album?.images?.firstOrNull()?.url ?: ""
                        ))
                        ytmFav = !ytmFav
                    }
                )
            } else {
            val hearts = com.varuna.rustify.ui.components.rememberHearts()
            if (hearts.canSave(track)) SpotifyLikeButton(isLiked = hearts.isSaved(track), onClick = { hearts.toggle(track) })
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Album Link — skip for YTM tracks (synthetic album)
        if (!isYtm) {
        Text(
            text = track.album?.name ?: "",
            style = MaterialTheme.typography.bodyLarge,
            color = Color.LightGray,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().bouncingMarquee().clickable {
                track.album?.let {
                    onAlbumClick(it.id, it.name, it.images)
                }
            }.align(Alignment.Start)
        )
        }

        Spacer(modifier = Modifier.height(16.dp))

        ChapterBar(track, audioPlayerService, currentPosition) { if (isCurrentTrack) audioPlayerService.seekTo(it) }
        TrackSeekBar(currentPosition, totalDuration, rememberSongInsight(track.id), onVisualizer = { Overlays.visualizer = true }, onGoesWith = { Overlays.goesWith = track }, onPractise = { Overlays.practise = true }) {
            if (isCurrentTrack) audioPlayerService.seekTo(it)
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Playback Controls Row
        // Compact on a narrow phone (4.7): seven 48 dp buttons and the 72 dp play button do not fit
        // in 360 dp, and the last ones in each group were squeezed to a fraction of their size.
        val compactControls = com.varuna.rustify.ui.windowWidthDp() < 400
        val ctlMod = if (compactControls) Modifier.size(42.dp) else Modifier
        val playSize = if (compactControls) 64.dp else 72.dp
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
        ) {
            // Left Group
            Row(
                modifier = Modifier.weight(1f), 
                horizontalArrangement = Arrangement.SpaceEvenly, 
                verticalAlignment = Alignment.CenterVertically
            ) {
            // Alternative source picker (YouTube mapping)
            val isLocal = TrackRef.isLocal(track.id) || TrackRef.isStream(track.id)
            if (!isLocal) {
                IconButton(onClick = onShowMappingDialog, modifier = ctlMod) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.CallSplit,
                        contentDescription = stringResource(Res.string.track_menu_view_youtube),
                        // Green when the current track is playing from a local file (local match).
                        tint = if (isCurrentTrack && playerState.isLocalSource) AccentColor else Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(48.dp))
            }

            // DJ: only shown during an autonomous DJ session; tap to change the mood from playback.
            val djServices = LocalAppServices.current
            if (djServices.djActive()) {
                IconButton(onClick = { djServices.djNext() }, modifier = ctlMod) {
                    Icon(
                        imageVector = Icons.Default.Radio,
                        contentDescription = stringResource(Res.string.home_dj),
                        tint = AccentColor,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            // Shuffle / Repeat Mode Button
            IconButton(onClick = { audioPlayerService.cyclePlaybackMode() }, modifier = ctlMod) {
                val icon = if (playerState.isRepeat) Icons.Default.Repeat else Icons.Default.Shuffle
                val tint = if (playerState.isShuffle || playerState.isRepeat) AccentColor else Color.White
                Icon(
                    imageVector = icon,
                    contentDescription = stringResource(Res.string.cd_playback_mode),
                    tint = tint,
                    modifier = Modifier.size(28.dp)
                )
            }

            // Previous button
            IconButton(
                modifier = ctlMod,
                onClick = { audioPlayerService.skipToPrevious() },
                enabled = hasPrevious
            ) {
                Icon(
                    imageVector = Icons.Default.SkipPrevious,
                    contentDescription = stringResource(Res.string.widget_previous),
                    tint = if (hasPrevious) Color.White else Color.Gray,
                    modifier = Modifier.size(36.dp)
                )
            }
            } // End Left Group

            // Play/Pause button with buffering indicator
            Box(
                modifier = Modifier.size(playSize),
                contentAlignment = Alignment.Center
            ) {
                // Background circle
                Surface(
                    modifier = Modifier
                        .size(playSize)
                        .clickable(onClick = onPlayPause),
                    shape = CircleShape,
                    color = if (isBuffering) AccentColor.copy(alpha = 0.4f) else AccentColor
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                color = Color.White,
                                strokeWidth = 3.dp
                            )
                        } else {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = playPauseLabel(isPlaying),
                                tint = Color.Black,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }
                }

                // Buffer progress arc drawn OVER the circle
                if (isBuffering && bufferPercent in 1..99) {
                    Canvas(modifier = Modifier.size(80.dp)) {
                        val strokeWidth = 4.dp.toPx()
                        val sweepAngle = (bufferPercent / 100f) * 360f
                        drawArc(
                            color = Color.White.copy(alpha = 0.9f),
                            startAngle = -90f,
                            sweepAngle = sweepAngle,
                            useCenter = false,
                            style = Stroke(
                                width = strokeWidth,
                                cap = StrokeCap.Round
                            )
                        )
                    }
                }
            }

            // Right Group
            Row(
                modifier = Modifier.weight(1f), 
                horizontalArrangement = Arrangement.SpaceEvenly, 
                verticalAlignment = Alignment.CenterVertically
            ) {
            // Next button
            IconButton(
                modifier = ctlMod,
                onClick = { audioPlayerService.skipToNext() },
                enabled = hasNext
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = stringResource(Res.string.widget_next),
                    tint = if (hasNext) Color.White else Color.Gray,
                    modifier = Modifier.size(36.dp)
                )
            }

            // Queue Button
            IconButton(onClick = onShowQueue, modifier = ctlMod) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                    contentDescription = stringResource(Res.string.cd_view_queue),
                    tint = Color.White,
                    modifier = Modifier.size(32.dp)
                )
            }

            // Lyrics Button (Far Right)
            IconButton(onClick = { LyricsOpen.shown = !showLyrics }, modifier = ctlMod) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Subject,
                    contentDescription = stringResource(Res.string.cd_lyrics),
                    tint = if (showLyrics) AccentColor else Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }
            } // End Right Group
        }
        com.varuna.rustify.ui.components.VolumeControl(audioPlayerService, Modifier.align(Alignment.CenterHorizontally))
        
        // Error banner: shown directly below playback controls so it never covers the slider, times, or buttons.
        if (isError) {
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .clip(rounded(8.dp))
                    .background(Color(0xFFCC2200).copy(alpha = 0.85f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = playerState.errorMessage.ifBlank { stringResource(Res.string.track_menu_url_not_found) },
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(onClick = {
                    val showId = track.id
                    val inQueue = playerState.queue.any { it.id == showId }
                    if (inQueue && showId != null) {
                        audioPlayerService.playSpecificTrackInQueue(showId)
                    } else {
                        audioPlayerService.retryCurrentTrack(fallbackTrackId = track.id)
                    }
                }) {
                    Text(stringResource(Res.string.general_retry), color = Color.White, fontSize = 12.sp)
                }
            }
        }

        // Lyrics Panel
        if (showLyrics) {
            Spacer(modifier = Modifier.height(16.dp))
            if (browsingLyrics && currentLyricIdx >= 0) {
                TextButton(
                    onClick = { browsingLyrics = false },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(stringResource(Res.string.lyrics_follow_resume), color = AccentColor, fontSize = 13.sp)
                }
            }
            var timing by remember(track.id) { mutableStateOf(false) }
            val sung = rememberSungLyrics(track.id, lyricsResult)
            if (isCurrentTrack) KaraokeBar(Modifier.padding(horizontal = 8.dp)) { LyricsOpen.full = true }
            @Composable
            fun Lyrics(large: Boolean) = LyricsView(
                lyricsResult = sung,
                isLoading = lyricsLoading,
                currentPositionMs = currentPosition,
                offsetMs = lyricOffsetMs,
                listState = lyricsListState,
                // The provider is part of the key: another provider's lines are other lines to translate.
                trackKey = track.id?.let { "$it|${lyricsResult?.providerId}" },
                track = track,
                playing = isPlaying && isCurrentTrack,
                onSeek = if (isCurrentTrack) { at -> browsingLyrics = false; audioPlayerService.seekTo(at) } else null,
                large = large,
                onExpand = if (large) null else { { LyricsOpen.full = true } },
                onEdit = if (large || !isCurrentTrack || track.id == null || TrackRef.isStream(track.id)) null else { { timing = true } },
            )
            if (timing) LyricsTimer(track, lyricsResult, audioPlayerService, onChanged = onLyricsChanged) { timing = false }
            // One list at a time: both follow the song through the same state.
            if (LyricsOpen.full) LyricsFullScreen(track, sung?.synced.orEmpty(), isPlaying && isCurrentTrack, onPlayPause, onDismiss = { LyricsOpen.full = false }) { Lyrics(large = true) }
            else LyricsProviderSwitcher(track = track, current = lyricsResult, onChange = onLyricsChanged) { Lyrics(large = false) }
        }
    }
}

/** The cover, which steps back a little while the song is paused. */
@Composable
fun TrackCoverSimple(
    imgUrl: String?,
    contentDescription: String,
    size: androidx.compose.ui.unit.Dp,
    playing: Boolean = true,
    /** Told true when a finger stays on it, and false when it lifts. */
    onHold: ((Boolean) -> Unit)? = null,
) {
    var held by remember { mutableStateOf(false) }
    val hold by androidx.compose.runtime.rememberUpdatedState(onHold)
    val touch = androidx.compose.ui.platform.LocalHapticFeedback.current
    val scale = androidx.compose.animation.core.animateFloatAsState(
        if (playing) 1f else 0.88f, androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 260f),
    )
    Surface(
        modifier = Modifier
            .size(size)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(rounded(12.dp))
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    // The one it began with is told of the end, whatever plays by then.
                    val told = hold ?: return@detectTapGestures
                    val lifted = kotlinx.coroutines.withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { tryAwaitRelease() }
                    if (lifted != null) return@detectTapGestures
                    try {
                        held = true
                        touch.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        told(true)
                        tryAwaitRelease()
                    } finally {
                        held = false
                        told(false)
                    }
                })
            },
        color = Color.DarkGray
    ) {
        if (held) Box(Modifier.zIndex(1f), contentAlignment = Alignment.TopCenter) {
            Text("2×", Modifier.padding(12.dp).background(Color.Black.copy(alpha = 0.6f), rounded(16.dp)).padding(horizontal = 14.dp, vertical = 6.dp), color = Color.White, fontWeight = FontWeight.Bold)
        }
        if (!imgUrl.isNullOrEmpty()) {
            AsyncImage(
                model = imgUrl,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.Gray, modifier = Modifier.padding(size * 0.3f))
        }
    }
}

/** How long synced lyrics stay where the user left them before following the song again. */
private const val LYRICS_RESUME_MS = 4_000L
