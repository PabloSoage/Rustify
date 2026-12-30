package com.varuna.rustify.ui.components

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SetShape
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongsFlow
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * A list put in the order in which each song goes best into the next, by key, tempo and energy: seen first, then played, or kept.
 * [onOrder] writes it to the list itself, with a way back; where there is none, it goes to a playlist of one's choice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowOrderSheet(name: String, load: suspend () -> List<FullTrack>, onOrder: ((List<String>) -> Unit)?, onDismiss: () -> Unit) {
    val player = LocalPlayer.current
    var songs by remember { mutableStateOf<List<FullTrack>?>(null) }
    var shape by remember { mutableStateOf(SetShape.STEADY) }
    var flow by remember { mutableStateOf<SongsFlow?>(null) }
    var kept by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { songs = SongInsights.asked("songs of a list") { load() }.orEmpty().filter { it.id != null } }
    LaunchedEffect(songs, shape) {
        val all = songs ?: return@LaunchedEffect
        flow = null
        flow = SongInsights.asked("songsFlow") {
            CoreRequests.songsFlow(all.map { it.id.orEmpty() }, shape, all.map { it.artists.firstOrNull()?.name.orEmpty() })
        } ?: SongsFlow()
    }
    val now = flow
    val order = now?.order.orEmpty().mapNotNull { i -> songs?.getOrNull(i)?.let { it to now?.songs?.getOrNull(i) } }
    if (picking) {
        PlaylistPicker(order.map { it.first }, checkNotNull(SpotifyRepository.instance), onDismiss = { picking = false }, onAdded = onDismiss)
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(Res.string.flow_order), style = MaterialTheme.typography.titleMedium)
            Text(name, color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    SetShape.STEADY to Res.string.sounds_shape_steady, SetShape.UP to Res.string.sounds_shape_up,
                    SetShape.DOWN to Res.string.sounds_shape_down, SetShape.WAVE to Res.string.sounds_shape_wave,
                ).forEach { (one, label) -> FilterChip(shape == one, { shape = one; kept = false }, { Text(stringResource(label)) }) }
            }
            if (now == null) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
            else if (now.heard < 2) Text(stringResource(Res.string.flow_none_heard), color = Color.LightGray)
            else {
                Text(stringResource(Res.string.flow_smooth, (now.before * 100).roundToInt(), (now.after * 100).roundToInt()), color = AccentColor)
                if (now.heard < order.size) Text(stringResource(Res.string.flow_not_heard, order.size - now.heard), color = Color.Gray, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ player.loadPlaylist(order.map { it.first }, 0) }) { Text(stringResource(Res.string.sounds_play)) }
                    if (onOrder == null) OutlinedButton({ picking = true }) { Text(stringResource(Res.string.flow_to_playlist)) }
                    else OutlinedButton({
                        onOrder(if (kept) songs.orEmpty().mapNotNull { it.id } else order.mapNotNull { it.first.id })
                        kept = !kept
                    }) { Text(stringResource(if (kept) Res.string.flow_undo else Res.string.flow_keep)) }
                }
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    itemsIndexed(order) { i, (track, heard) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}", color = Color.Gray, fontSize = 12.sp, modifier = Modifier.width(32.dp))
                            Column(Modifier.weight(1f)) {
                                Text(track.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                                Text(track.artists.joinToString(", ") { it.name }, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                            }
                            val told = listOfNotNull(heard?.key?.let(SongInsight::camelot), heard?.bpm?.let { "${it.roundToInt()} BPM" }).joinToString(" · ")
                            if (told.isNotEmpty()) Text(told, color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
