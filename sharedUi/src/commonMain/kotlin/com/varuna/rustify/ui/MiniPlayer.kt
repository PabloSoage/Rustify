package com.varuna.rustify.ui

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.FullTrack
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
    modifier: Modifier = Modifier
) {
    val spotifyGreen = AccentColor
    val imgUrl = track.effectiveCoverUrl()
    val seek = remember(track.id) { MiniSeek() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF2A2A2A))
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
                    .clip(RoundedCornerShape(4.dp)),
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
                    modifier = Modifier.bouncingMarquee()
                )
                // While dragging, where it would land: here, since a finger covers the bar itself.
                val dragMs = seek.dragMs
                Text(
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
                    contentDescription = "Previous",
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
                        contentDescription = if (isPlaying) "Pause" else "Play",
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
                    contentDescription = "Next",
                    tint = if (hasNext) Color.White else Color.Gray,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

private fun clock(ms: Long): String = formatMinSecUs(ms / 60_000, ms / 1000 % 60)
