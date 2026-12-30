package com.varuna.rustify.ui

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.animation.core.Animatable
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.TrackFavorites
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.ui.components.SpotifyLikeButton
import com.varuna.rustify.util.bouncingMarquee
import kotlinx.coroutines.launch
import com.varuna.rustify.ui.resources.*

@Composable
fun MiniPlayer(
    track: FullTrack,
    isPlaying: Boolean,
    isBuffering: Boolean,
    /** Asked while drawing, so that the bar moving lays nothing out again. */
    positionMs: () -> Long,
    durationMs: Long,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The song's album and artists, where there is room to aim at them; elsewhere the whole bar opens the player. */
    onTitle: (() -> Unit)? = null,
    onArtist: ((SimpleArtist) -> Unit)? = null,
    /** After the buttons, where there is room. */
    more: @Composable () -> Unit = {},
) {
    val spotifyGreen = AccentColor
    val imgUrl = track.effectiveCoverUrl()
    val seek = remember(track.id) { MiniSeek() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(rounded(14.dp))
            .background(tone(0x2A))
            .swipeSong(hasPrevious, hasNext, onSkipPrevious, onSkipNext)
            .clickable { onClick() }
    ) {
        // Taller than what it draws, to be easy to catch; the row below gives up its padding for it.
        MiniSeekBar(seek, positionMs, durationMs, onSeek, Modifier.fillMaxWidth().height(14.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Mini Cover Art
            Surface(
                modifier = Modifier
                    .size(40.dp)
                    .clip(rounded(4.dp)),
                color = Color.DarkGray
            ) {
                if (!imgUrl.isNullOrEmpty()) {
                    AsyncImage(
                        model = imgUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = Color.LightGray,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Title and Artist
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.name,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.bouncingMarquee().link(stringResource(Res.string.track_menu_go_album), onTitle)
                )
                // While dragging, where it would land: here, since a finger covers the bar itself.
                val dragMs = seek.dragMs
                val openable = if (dragMs == null && onArtist != null) track.artists.filter { it.id.isNotBlank() } else emptyList()
                if (openable.isNotEmpty() && onArtist != null) Row(Modifier.bouncingMarquee()) {
                    track.artists.forEachIndexed { i, artist ->
                        if (i > 0) Text(", ", color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                        Text(
                            artist.name, color = Color.LightGray, fontSize = 12.sp, maxLines = 1,
                            modifier = Modifier.link(stringResource(Res.string.track_options_view_artist), if (artist in openable) ({ onArtist(artist) }) else null),
                        )
                    }
                } else Text(
                    text = if (dragMs != null) "${clock(dragMs)} / ${clock(durationMs)}"
                    else if (com.varuna.rustify.bridge.TrackRef.isRadio(track.id) && com.varuna.rustify.bridge.Feeds.onAir.isNotEmpty()) com.varuna.rustify.bridge.Feeds.onAir
                    else track.artists.joinToString(", ") { it.name },
                    color = if (dragMs != null) Color.White else Color.LightGray,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier = if (dragMs != null) Modifier else Modifier.bouncingMarquee()
                )
            }

            // Save to library. Same control as the track screen — a "+" that becomes the green
            // check — so the two never disagree about what "saved" looks like. It is here so that
            // hearting the song you are listening to does not mean opening it first.
            //
            // No parameter for it: [TrackFavorites.isSaved] reads Compose state, so this recomposes
            // by itself when the song is saved from anywhere else, and both call sites of MiniPlayer
            // get the button without threading anything through.
            val favDir = LocalAppPlatform.current.filesDir
            val favScope = rememberCoroutineScope()
            SpotifyLikeButton(
                isLiked = TrackFavorites.isSaved(favDir, track),
                onClick = { favScope.launch { TrackFavorites.toggle(favDir, track) } }
            )

            // Previous Button
            IconButton(
                onClick = onSkipPrevious,
                enabled = hasPrevious
            ) {
                Icon(
                    imageVector = Icons.Default.SkipPrevious,
                    contentDescription = stringResource(Res.string.widget_previous),
                    tint = if (hasPrevious) Color.White else Color.Gray,
                    modifier = Modifier.size(24.dp)
                )
            }

            // Play/Pause button
            IconButton(onClick = onTogglePlayPause) {
                if (isBuffering) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = spotifyGreen,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = playPauseLabel(isPlaying),
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            // Next Button
            IconButton(
                onClick = onSkipNext,
                enabled = hasNext
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = stringResource(Res.string.widget_next),
                    tint = if (hasNext) Color.White else Color.Gray,
                    modifier = Modifier.size(24.dp)
                )
            }
            more()
        }
    }
}

/** Underlined under the pointer, as a link; the text as it was with nothing to open. */
@Composable
private fun Modifier.link(label: String, open: (() -> Unit)?): Modifier {
    if (open == null) return this
    val pointer = remember { MutableInteractionSource() }
    val over by pointer.collectIsHoveredAsState()
    return hoverable(pointer).pointerHoverIcon(PointerIcon.Hand).clickable(pointer, null, onClickLabel = label) { open() }.drawWithContent {
        drawContent()
        if (over) drawLine(Color.White, Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f), 1.dp.toPx())
    }
}

private fun clock(ms: Long): String = formatMinSecUs(ms / 60_000, ms / 1000 % 60)

/** Pushed to a side, the miniplayer goes to the song on the other; let go halfway, it comes back. */
@Composable
private fun Modifier.swipeSong(hasPrevious: Boolean, hasNext: Boolean, onPrevious: () -> Unit, onNext: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val moved = remember { Animatable(0f) }
    val touch = LocalHapticFeedback.current
    val previous by rememberUpdatedState(onPrevious)
    val next by rememberUpdatedState(onNext)
    // Where the text runs from right to left, forward is the other way.
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    return pointerInput(hasPrevious, hasNext, forward) {
        val enough = 72.dp.toPx()
        detectHorizontalDragGestures(
            onDragEnd = {
                val way = moved.value * forward
                if (way > enough && hasNext) { touch.performHapticFeedback(HapticFeedbackType.LongPress); next() }
                else if (way < -enough && hasPrevious) { touch.performHapticFeedback(HapticFeedbackType.LongPress); previous() }
                scope.launch { moved.animateTo(0f) }
            },
            onDragCancel = { scope.launch { moved.animateTo(0f) } },
        ) { change, by ->
            change.consume()
            // It hardly gives where there is no song.
            val there = if ((moved.value + by) * forward > 0) hasNext else hasPrevious
            scope.launch { moved.snapTo((moved.value + by * if (there) 1f else 0.2f).coerceIn(-enough * 2, enough * 2)) }
        }
    }.graphicsLayer { translationX = moved.value * 0.6f }
}

/** What the button does now, for whoever hears the screen and does not see its icon. */
@Composable
internal fun playPauseLabel(playing: Boolean): String = stringResource(if (playing) Res.string.tile_pause else Res.string.tile_play)
