// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SuitcaseTool.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.EpisodeFiles
import com.varuna.rustify.bridge.Feeds
import com.varuna.rustify.bridge.Suitcase
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.dj.OwnRadio
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.shownState
import com.varuna.rustify.platform.IO
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

private val HOURS = listOf(0, 2, 4, 6, 8, 12, 24)
private val EPISODES = listOf(0, 1, 2, 3, 5, 10)

private fun size(bytes: Long): String =
    if (bytes < 1_000_000_000) "${bytes / 1_000_000} MB" else "${bytes / 1_000_000_000}.${bytes % 1_000_000_000 / 100_000_000} GB"

/** So many hours of music and so many episodes, to take along ([Suitcase]). */
@Composable
internal fun ColumnScope.SuitcaseTool(host: ShellHost) {
    val platform = LocalAppPlatform.current
    val trip by Suitcase.trip.collectAsState()
    val doing by Suitcase.doing.collectAsState()
    val scope = rememberCoroutineScope()
    Hint(stringResource(Res.string.suitcase_hint))
    Spacer(Modifier.height(12.dp))
    val here = trip
    if (here == null) Packing(host, doing) else Trip(host, here, doing) { scope.launch(Dispatchers.IO) { Suitcase.unpack(platform) } }
}

@Composable
private fun Packing(host: ShellHost, doing: Suitcase.Doing) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    val radios = remember { OwnRadio.kept(platform.prefs()) }
    val free by produceState<Long?>(null) { value = withContext(Dispatchers.IO) { Suitcase.free(platform) } }
    var hours by remember { mutableIntStateOf(6) }
    var episodes by remember { mutableIntStateOf(0) }
    var radio by remember { mutableStateOf<OwnRadio?>(null) }
    LaunchedEffect(Unit) { SongInsights.asked("shows") { Feeds.load() } }
    val takes = Suitcase.estimate(hours * 60, episodes)
    val fits = takes + Suitcase.RESERVE_BYTES < (free ?: Long.MAX_VALUE)
    SettingsCard {
        Text(stringResource(Res.string.suitcase_music), color = Color.White, fontSize = 14.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HOURS.forEach { h -> FilterChip(hours == h, { hours = h }, { Text("$h h") }) }
        }
        if (radios.isNotEmpty() && hours > 0) {
            Text(stringResource(Res.string.suitcase_from), color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(radio == null, { radio = null }, { Text(stringResource(Res.string.suitcase_mine)) })
                radios.forEach { r -> FilterChip(radio == r, { radio = r }, { Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }) }
            }
        }
        if (Feeds.shows.isNotEmpty()) {
            Text(stringResource(Res.string.suitcase_episodes), color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EPISODES.forEach { n -> FilterChip(episodes == n, { episodes = n }, { Text("$n") }) }
            }
        }
        free?.let { Hint(stringResource(Res.string.suitcase_space, size(takes), size(it))) }
        if (!fits) Hint(stringResource(Res.string.suitcase_full))
        val busy = doing == Suitcase.Doing.CHOOSING
        Button(
            {
                scope.launch {
                    if (SongInsights.asked("suitcase") { Suitcase.pack(platform, host.spotifyRepo, host.ytmRepo, hours * 60, episodes, radio, host.player.state.value.queue) } != true) platform.toast(Res.string.suitcase_none)
                }
            },
            Modifier.padding(top = 8.dp), enabled = !busy && fits && hours + episodes > 0, colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp) else Text(stringResource(Res.string.suitcase_pack))
        }
    }
}

@Composable
private fun Trip(host: ShellHost, trip: Suitcase.Trip, doing: Suitcase.Doing, onUnpack: () -> Unit) {
    val platform = LocalAppPlatform.current
    val playing = host.player.shownState().value.currentTrack
    val songs = remember(trip.packed) { trip.packed.map { it.track } }
    val shows = remember(trip.episodes, trip.mine) { trip.episodes.map { it to (EpisodeFiles.of(platform, it.id) != null) } }
    var asking by remember { mutableStateOf(false) }
    SettingsCard {
        if (trip.minutes > 0) {
            Text(stringResource(Res.string.suitcase_has, formatListened(trip.packedMs), "${trip.minutes / 60} h", size(trip.bytes)), color = Color.White, fontSize = 14.sp)
            LinearProgressIndicator({ (trip.packedMs / (trip.minutes * 60_000f)).coerceAtMost(1f) }, Modifier.fillMaxWidth().padding(vertical = 8.dp), color = AccentColor)
        }
        when (doing) {
            Suitcase.Doing.PACKING -> Hint(stringResource(Res.string.smart_downloads_working))
            Suitcase.Doing.WAITING -> Hint(stringResource(Res.string.smart_downloads_waiting))
            Suitcase.Doing.REFUSED -> Hint(stringResource(Res.string.suitcase_refused))
            Suitcase.Doing.FULL -> Hint(stringResource(Res.string.suitcase_full))
            else -> if (trip.closed && trip.packedMs < trip.minutes * 60_000L) Hint(stringResource(Res.string.suitcase_short))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button({ host.player.loadPlaylist(songs, 0) }, enabled = songs.isNotEmpty(), colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black)) {
                Text(stringResource(Res.string.sounds_play))
            }
            TextButton({ asking = true }) { Text(stringResource(Res.string.suitcase_unpack)) }
        }
    }
    shows.forEach { (episode, here) ->
        TextButton({ host.player.loadPlaylist(listOf(episode.toFullTrack()), 0) }, Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Podcasts, null, tint = if (here) AccentColor else Color.Gray)
            Text(episode.title, Modifier.weight(1f).padding(start = 8.dp), color = if (here) Color.White else Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    songs.forEachIndexed { i, song ->
        TrackRowItem(i + 1, song, fallbackCoverUrl = null, onClick = { host.player.loadPlaylist(songs, i) }, isCurrentTrack = playing?.id == song.id)
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(Res.string.suitcase_unpack)) },
        text = { Text(stringResource(Res.string.suitcase_unpack_ask, size(trip.bytes))) },
        confirmButton = { TextButton({ asking = false; onUnpack() }) { Text(stringResource(Res.string.suitcase_unpack)) } },
        dismissButton = { TextButton({ asking = false }) { Text(stringResource(Res.string.cancel)) } },
    )
}
