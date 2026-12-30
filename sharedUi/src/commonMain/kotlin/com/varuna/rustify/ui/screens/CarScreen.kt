// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/CarScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.TrackFavorites
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.mcp.McpToolError
import com.varuna.rustify.mcp.Orders
import com.varuna.rustify.mcp.Spoken
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** For a phone on a dashboard: what is needed at the wheel, big enough to be hit without looking, and asked for aloud. */
@Composable
internal fun CarScreen(host: ShellHost, onLeave: () -> Unit) {
    val player = host.player
    val platform = LocalAppPlatform.current
    val services = LocalAppServices.current
    val state by player.shownState()
    val scope = rememberCoroutineScope()
    val song = state.currentTrack
    val saved = TrackFavorites.isSaved(platform.filesDir, song)
    var said by remember { mutableStateOf("") }
    var listening by remember { mutableStateOf(false) }
    // The listener asks for the microphone itself. A computer and a browser have none.
    val ears = if (platform.kind == AppPlatform.Kind.ANDROID || platform.kind == AppPlatform.Kind.IOS) services.rememberDjListener().takeIf { it.isAvailable() } else null
    DisposableEffect(ears) { onDispose { ears?.stop() } }
    LaunchedEffect(said) { if (said.isNotEmpty() && !listening) { delay(6_000); said = "" } }

    fun obey(words: String) {
        listening = false
        said = "“$words”"
        scope.launch {
            try {
                Orders.run(Spoken.order(words))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e !is McpToolError) Log.w("CarScreen", "not done", e)
                said = appString(Res.string.car_not_found, words)
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp)) {
        val lying = maxWidth > maxHeight
        val button = ((if (lying) maxWidth * 0.6f else maxWidth) / 3.6f).coerceIn(72.dp, 148.dp)

        @Composable
        fun Song(modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            AsyncImage(song?.effectiveCoverUrl(), null, Modifier.weight(1f, fill = false).aspectRatio(1f).clip(rounded(20.dp)).background(tone(0x22)), contentScale = ContentScale.Crop)
            Text(said.ifEmpty { song?.name.orEmpty() }, Modifier.padding(top = 12.dp), color = Color.White, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(song?.artists.orEmpty().joinToString(", ") { it.name }, color = Color.LightGray, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        @Composable
        fun Buttons(modifier: Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                Big(Icons.Default.SkipPrevious, stringResource(Res.string.settings_headset_previous), button * 0.85f) { player.skipToPrevious() }
                Big(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, playPauseLabel(state.isPlaying), button, AccentColor, Color.Black) { player.togglePlayPause() }
                Big(Icons.Default.SkipNext, stringResource(Res.string.settings_headset_next), button * 0.85f) { player.skipToNext() }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                Big(if (saved) Icons.Default.Favorite else Icons.Default.FavoriteBorder, stringResource(Res.string.car_like), button * 0.7f, tint = if (saved) AccentColor else Color.White) {
                    scope.launch { TrackFavorites.toggle(platform.filesDir, song) }
                }
                if (ears != null) Big(Icons.Default.Mic, stringResource(Res.string.car_say), button * 0.7f, if (listening) Color(0xFFE57373) else tone(0x2A)) {
                    if (listening) { ears.stop(); listening = false } else {
                        val before = state.isPlaying
                        // It would hear the song and not the driver.
                        player.pause()
                        listening = true
                        said = ""
                        ears.listen(com.varuna.rustify.dj.DjSettings.voiceLanguage(platform), { if (before) player.play(); obey(it) }) {
                            listening = false
                            if (before) player.play()
                        }
                    }
                }
                Big(Icons.Default.Close, stringResource(Res.string.car_leave), button * 0.7f, onClick = onLeave)
            }
            // One's lists, a tap away.
            val lists = remember { host.spotifyRepo.localPlaylists.map { it.name } + host.spotifyRepo.savedPlaylists.map { it.name } }
            if (lists.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                lists.distinct().take(12).forEach { name ->
                    Text(
                        name, Modifier.clip(rounded(18.dp)).background(tone(0x2A)).clickable { scope.launch { play(host, name) } }.padding(horizontal = 22.dp, vertical = 20.dp),
                        color = Color.White, fontSize = 18.sp, maxLines = 1,
                    )
                }
            }
        }
        if (lying) Row(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp)) {
            Song(Modifier.weight(0.4f).fillMaxHeight())
            Buttons(Modifier.weight(0.6f).fillMaxHeight())
        } else Column(Modifier.fillMaxSize()) {
            Song(Modifier.weight(1f).fillMaxWidth())
            Spacer(Modifier.height(20.dp))
            Buttons(Modifier.fillMaxWidth())
        }
    }
}

private suspend fun play(host: ShellHost, name: String) {
    try {
        val repo = host.spotifyRepo
        val tracks = repo.localPlaylists.firstOrNull { it.name == name }?.let { repo.getAllPlaylistTracks(it.id) }
            ?: repo.savedPlaylists.firstOrNull { it.name == name }?.let { repo.getAllPlaylistTracks(it.id) } ?: return
        if (tracks.isNotEmpty()) host.player.shufflePlay(tracks)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("CarScreen", "a list could not be played", e)
    }
}

@Composable
private fun Big(icon: ImageVector, name: String, size: Dp, back: Color = tone(0x2A), tint: Color = Color.White, onClick: () -> Unit) =
    Box(Modifier.size(size).clip(CircleShape).background(back).clickable(onClickLabel = name, onClick = onClick), Alignment.Center) {
        Icon(icon, name, Modifier.size(size * 0.55f), tint = tint)
    }
