package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.varuna.rustify.player.shownState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongVersions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import com.varuna.rustify.platform.IO
import kotlinx.coroutines.launch

@Composable
fun YouTubeMappingDialog(
    track: FullTrack,
    audioPlayerService: PlayerController,
    onDismiss: () -> Unit,
    onMappingSelected: (String) -> Unit
) {
    var query by remember { mutableStateOf("${track.name} ${track.artists.joinToString(" ") { it.name }}") }
    var results by remember { mutableStateOf<List<YouTubeTrack>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    
    var selectedTrackId by remember { mutableStateOf<String?>(null) }
    var playingPreviewId by remember { mutableStateOf<String?>(null) }
    
    // What the automatic search gives today, whatever is kept: a match of an old version may be a wrong one.
    var again by remember { mutableStateOf<YouTubeTrack?>(null) }
    var noneAgain by remember { mutableStateOf<String?>(null) }

    val coroutineScope = rememberCoroutineScope()
    val playerState by audioPlayerService.shownState()
    // Current match for this track, used to indicate and highlight the active option in the list.
    val currentAltId = remember(track.id) {
        runCatching { NativeEngine.getAlternativeTrackNative(track.id ?: "") }.getOrDefault("")
    }
    val isCurrentAndLocal = playerState.currentTrack?.id == track.id && playerState.isLocalSource

    LaunchedEffect(Unit) {
        isSearching = true
        coroutineScope.launch(Dispatchers.IO) {
            val json = NativeEngine.searchYouTube(query, everywhere = true)
            results = YouTubeTrack.listFromJsonArray(json)
            isSearching = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.track_assign_youtube)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                Text(
                    when {
                        isCurrentAndLocal -> stringResource(Res.string.match_now_local)
                        currentAltId.isNotBlank() -> stringResource(Res.string.match_now_youtube, currentAltId)
                        else -> stringResource(Res.string.match_now_auto)
                    },
                    color = AccentColor, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp)
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(Res.string.track_search_youtube)) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentColor,
                        focusedLabelColor = AccentColor
                    )
                )
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !isSearching,
                        onClick = {
                            isSearching = true
                            noneAgain = null
                            coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    val found = YouTubeTrack.fromJson(CoreRequests.matchAgain(track))
                                    again = found
                                    results = listOf(found) + results.filter { it.id != found.id }
                                    selectedTrackId = found.id
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    noneAgain = e.message.orEmpty()
                                }
                                isSearching = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(Res.string.match_again), color = AccentColor) }
                    Button(
                        onClick = {
                            isSearching = true
                            coroutineScope.launch(Dispatchers.IO) {
                                val json = NativeEngine.searchYouTube(query, everywhere = true)
                                results = YouTubeTrack.listFromJsonArray(json)
                                isSearching = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AccentColor)
                    ) { Text(stringResource(Res.string.common_search)) }
                }
                // The long one leaves room at both ends to go in and out of it.
                TextButton(enabled = !isSearching, onClick = {
                    query = "${SongVersions.plain(track.name)} ${track.artists.firstOrNull()?.name.orEmpty()} extended mix"
                    isSearching = true
                    coroutineScope.launch(Dispatchers.IO) {
                        results = YouTubeTrack.listFromJsonArray(NativeEngine.searchYouTube(query, everywhere = true))
                        isSearching = false
                    }
                }) { Text(stringResource(Res.string.versions_extended), color = AccentColor) }
                val said = noneAgain?.let { stringResource(Res.string.match_again_none, it) }
                    ?: again?.let { stringResource(if (it.id == currentAltId) Res.string.match_again_same else Res.string.match_again_found) }
                said?.let { Text(it, color = Color.Gray, fontSize = 12.sp) }
                
                Spacer(modifier = Modifier.height(16.dp))
                
                if (isSearching) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally), color = AccentColor)
                } else {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(results) { yt ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedTrackId = yt.id }
                                    .background(
                                        when {
                                            selectedTrackId == yt.id -> Color.White.copy(alpha = 0.1f)
                                            yt.id == currentAltId && currentAltId.isNotBlank() -> AccentColor.copy(alpha = 0.14f)
                                            else -> Color.Transparent
                                        }
                                    )
                                    .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AsyncImage(
                                    model = yt.thumbnailUrl,
                                    contentDescription = null,
                                    modifier = Modifier.size(60.dp, 45.dp).clip(rounded(4.dp)),
                                    contentScale = ContentScale.Crop
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        yt.title + (if (yt.id == currentAltId && currentAltId.isNotBlank()) " · " + stringResource(Res.string.match_now_this) else ""),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 14.sp
                                    )
                                    Text(listOfNotNull(yt.author.ifBlank { null }, yt.durationSec.takeIf { it > 0 }?.let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" }).joinToString(" · "), fontSize = 12.sp, color = Color.Gray)
                                }
                                
                                // Preview play button
                                IconButton(onClick = {
                                    // Previewing an alternative also selects it, so the confirm button
                                    // becomes enabled. Otherwise a user who only taps preview (the natural
                                    // way to try an alternative) leaves selectedTrackId null, leaving the
                                    // confirm button disabled and seemingly unresponsive.
                                    selectedTrackId = yt.id
                                    if (playingPreviewId == yt.id) {
                                        audioPlayerService.pause()
                                        playingPreviewId = null
                                    } else {
                                        playingPreviewId = yt.id
                                        audioPlayerService.playPreview(track, yt.id)
                                    }
                                }) {
                                    Icon(
                                        imageVector = if (playingPreviewId == yt.id && playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = stringResource(Res.string.travel_preview),
                                        tint = AccentColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { selectedTrackId?.let { onMappingSelected(it) } },
                enabled = selectedTrackId != null
            ) {
                Text(stringResource(Res.string.common_confirm), color = AccentColor)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.common_cancel)) }
        }
    )
}
