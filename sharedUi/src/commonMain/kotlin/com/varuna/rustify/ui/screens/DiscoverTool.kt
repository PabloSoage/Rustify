// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/DiscoverTool.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.dj.Discover
import com.varuna.rustify.player.Blocklist
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.WhySong
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.SoftCover
import com.varuna.rustify.ui.components.PlaylistPicker
import com.varuna.rustify.ui.components.rememberHearts
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** New songs one over another, each sounding for half a minute while it is on the screen. */
@Composable
internal fun DiscoverTool(host: ShellHost, bottomPadding: Dp) {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val player = host.player
    val scope = rememberCoroutineScope()
    val hearts = rememberHearts()
    val reasons by WhySong.reasons.collectAsState()
    val songs = remember { mutableStateListOf<FullTrack>() }
    var asking by remember { mutableStateOf(false) }
    var none by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<FullTrack?>(null) }
    val pages = rememberPagerState { songs.size }

    // Before the last ones: finding more takes seconds.
    LaunchedEffect(pages.currentPage, songs.size) {
        if (asking || songs.size - pages.currentPage > 6) return@LaunchedEffect
        asking = true
        // In the screen's scope: the page turned while they are looked for does not call it off.
        scope.launch {
            val had = songs.mapTo(HashSet()) { it.id }
            val more = SongInsights.asked("discover") { Discover.more(platform, host.spotifyRepo, host.ytmRepo, player.state.value.queue) }.orEmpty().filter { it.id !in had }
            songs += more
            none = songs.isEmpty()
            // With nothing more to be had, not asked again for each page turned.
            asking = more.isEmpty()
        }
    }
    DisposableEffect(Unit) { onDispose { player.endSample() } }
    val here = songs.getOrNull(pages.settledPage)
    var part by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(here?.id, adding != null) {
        val song = here ?: return@LaunchedEffect
        if (adding != null) return@LaunchedEffect
        part = 0f
        song.id?.let { Discover.saw(prefs, it) }
        player.playSample(song, Discover.startOf(song.durationMs.toLong(), SongInsights.of(song.id.orEmpty())))
        launch { player.prepareSamples(songs.drop(pages.settledPage + 1).take(2).map { it to Discover.startOf(it.durationMs.toLong(), null) }) }
        if (player.sampleSounds()) {
            val steps = 120
            repeat(steps) { delay(Discover.CLIP_MS / steps); part = (it + 1f) / steps }
        }
        // One that could not be played is not waited for.
        if (pages.settledPage + 1 < songs.size) pages.animateScrollToPage(pages.settledPage + 1)
    }

    adding?.let { PlaylistPicker(listOf(it), host.spotifyRepo, onDismiss = { adding = null }) }
    if (songs.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (none) Text(stringResource(Res.string.discover_none), color = Color.LightGray, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
            else CircularProgressIndicator()
        }
        return
    }
    VerticalPager(pages, Modifier.fillMaxSize(), key = { songs[it].id ?: it }) { at ->
        val song = songs[at]
        val cover = song.album?.images.orEmpty().maxByOrNull { it.width ?: 0 }?.url.orEmpty()
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (cover.isNotEmpty()) SoftCover(cover, 0.6f, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, PageBackground))))
            val side = minOf(maxWidth - 64.dp, maxHeight * 0.45f, 420.dp)
            Column(
                Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(bottom = bottomPadding + 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                AsyncImage(cover, null, Modifier.size(side).clip(rounded(12.dp)).background(tone(0x2A)), contentScale = ContentScale.Crop)
                Text(song.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    song.artists.joinToString(", ") { it.name }, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(enabled = !song.artists.firstOrNull()?.id.isNullOrBlank()) { host.navigate(com.varuna.rustify.Screen.ArtistDetail(song.artists.first().id)) },
                )
                reasons[song.id]?.of?.takeIf { it.isNotBlank() }?.let { Text(stringResource(Res.string.discover_near, it), color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                LinearProgressIndicator({ if (at == pages.settledPage) part else 0f }, Modifier.width(side).height(3.dp), color = AccentColor, trackColor = Color.White.copy(alpha = 0.2f), drawStopIndicator = {})
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    RoundButton(Icons.Default.ThumbDown, stringResource(Res.string.discover_less)) {
                        Blocklist.less(prefs, song)
                        // The others by the same hand that were waiting go too.
                        val artist = song.artists.firstOrNull()?.name
                        for (i in songs.lastIndex downTo at + 1) if (songs[i].artists.firstOrNull()?.name == artist) songs.removeAt(i)
                        scope.launch { if (at + 1 < songs.size) pages.animateScrollToPage(at + 1) }
                    }
                    if (hearts.canSave(song)) hearts.isSaved(song).let { saved ->
                        RoundButton(if (saved) Icons.Default.Favorite else Icons.Default.FavoriteBorder, stringResource(Res.string.discover_like), if (saved) AccentColor else Color.White) { hearts.toggle(song) }
                    }
                    RoundButton(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(Res.string.discover_add)) { player.endSample(); adding = song }
                    RoundButton(Icons.Default.PlayArrow, stringResource(Res.string.discover_whole)) { player.endSample(); player.loadAndPlay(song); host.back() }
                }
            }
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, tint: Color = Color.White, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(56.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f))) { Icon(icon, label, tint = tint) }
}
