package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.ui.components.TrackRowItem

/**
 * "Song radio" — related tracks for a seed track, via SpotifyRepository.getTrackRadio.
 * Reached from the track 3-dot menu ("Go to radio"). Play all / add all to queue / open a track.
 */
@Composable
fun RadioScreen(
    trackId: String,
    trackName: String,
    spotifyRepo: SpotifyRepository,
    audioPlayerService: com.varuna.rustify.player.PlayerController,
    onBackClick: () -> Unit,
    onOpenTrack: (String) -> Unit
) {
    var tracks by remember { mutableStateOf<List<FullTrack>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    // A radio is a context like any other, so it leaves a "continue listening" row. It was left out
    // of 3.3 and the omission was correct-but-incomplete: a radio has a name, a cover and a place
    // you got to, which is everything the row needs. It resumes by regenerating from the same seed
    // track rather than by refetching a list that never existed as a list.
    val radioContext = remember(trackId, trackName, tracks) {
        com.varuna.rustify.player.PlaybackContext(
            id = com.varuna.rustify.player.ContextRef.Radio(trackId).wire,
            label = trackName,
            subtitle = "",
            imageUrl = tracks.firstOrNull()?.effectiveCoverUrl().orEmpty()
        )
    }

    LaunchedEffect(trackId) {
        isLoading = true
        tracks = try {
            spotifyRepo.getTrackRadio(trackId)
        } catch (_: Exception) {
            emptyList()
        } finally {
            isLoading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PageBackground)
    ) {
        // Top bar: back + "Radio" / seed track name.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 40.dp, start = 8.dp, end = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackClick) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
            }
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Radio",
                    style = MaterialTheme.typography.labelMedium,
                    color = AccentColor,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = trackName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        when {
            isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AccentColor)
            }
            tracks.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(Res.string.radio_empty),
                    color = Color.Gray,
                    modifier = Modifier.padding(24.dp)
                )
            }
            else -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { audioPlayerService.loadPlaylist(tracks, 0, context = radioContext) },
                        colors = ButtonDefaults.buttonColors(containerColor = AccentColor),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(Res.string.radio_play_all), color = Color.Black)
                    }
                    OutlinedButton(
                        onClick = { audioPlayerService.enqueueAll(tracks) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = Color.White)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(Res.string.track_menu_add_queue), color = Color.White)
                    }
                }

                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(tracks) { index, track ->
                        TrackRowItem(
                            index = index + 1,
                            track = track,
                            fallbackCoverUrl = null,
                            onClick = { audioPlayerService.loadPlaylist(tracks, index, context = radioContext) },
                            onMoreClick = { track.id?.let(onOpenTrack) }
                        )
                    }
                }
            }
        }
    }
}
