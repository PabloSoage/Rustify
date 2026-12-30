package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.ui.components.TrackRowItem

/**
 * All of an artist's tracks (their full discography) ordered by release date, most recent first.
 * The list is held in the repository ([SpotifyRepository.artistAllTracksLive]) and loaded in the
 * background, so it survives opening/closing the miniplayer and fills in progressively.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistAllSongsScreen(
    artistId: String,
    artistName: String,
    spotifyRepo: SpotifyRepository,
    onBack: () -> Unit,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onShufflePlay: (List<FullTrack>) -> Unit = {},
    currentTrackId: String?,
) {
    val green = AccentColor
    val tracks = spotifyRepo.artistAllTracksLive(artistId)
    val loading = spotifyRepo.isArtistAllLoading(artistId)
    val listState = rememberLazyListState()

    LaunchedEffect(artistId) { spotifyRepo.loadArtistAllTracks(artistId) }

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        containerColor = PageBackground,
        topBar = {
            TopAppBar(
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                title = { Text(artistName, color = Color.White, maxLines = 1, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White)
                    }
                },
                actions = {
                    IconButton(onClick = { if (tracks.isNotEmpty()) onShufflePlay(tracks.toList()) }) {
                        Icon(Icons.Default.Shuffle, contentDescription = stringResource(Res.string.cd_shuffle_play), tint = green)
                    }
                    IconButton(onClick = { if (tracks.isNotEmpty()) onTrackClick(tracks.toList(), 0) }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = stringResource(Res.string.match_play), tint = green)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PageBackground)
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (tracks.isEmpty() && loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = green) }
            } else if (tracks.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(Res.string.common_no_tracks), color = Color.Gray) }
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    item {
                        Text(
                            if (tracks.size == 1) stringResource(Res.string.songs_count_one) else stringResource(Res.string.songs_count, tracks.size),
                            color = Color.Gray, fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    itemsIndexed(tracks, key = { index, t -> t.id?.takeIf { it.isNotBlank() } ?: "all_${index}_${t.name.hashCode()}" }) { index, track ->
                        TrackRowItem(
                            index = index + 1,
                            track = track,
                            fallbackCoverUrl = track.album?.images?.firstOrNull()?.url,
                            onClick = { onTrackClick(tracks.toList(), index) },
                            isCurrentTrack = track.id != null && track.id == currentTrackId
                        )
                    }
                    if (loading) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = green, modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                }
                if (tracks.size > 25) {
                    VerticalScrollbarWithTooltip(
                        lazyListState = listState,
                        itemsCount = tracks.size + 1, // +1 for the counter header
                        getDateForItem = { idx -> tracks.getOrNull(idx - 1)?.name?.take(14) ?: "" },
                        onDragStateChanged = {},
                        modifier = Modifier.align(Alignment.CenterEnd).padding(vertical = 8.dp, horizontal = 2.dp)
                    )
                }
            }
        }
    }
}
