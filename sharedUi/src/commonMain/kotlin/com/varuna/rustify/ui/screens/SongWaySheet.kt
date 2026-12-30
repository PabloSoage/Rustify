// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SongWaySheet.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlaybackSpeed
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongVersions
import com.varuna.rustify.player.shownState
import com.varuna.rustify.studio.SongMark
import com.varuna.rustify.studio.SongNote
import com.varuna.rustify.studio.SongWay
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.formatMinSec
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

private fun clock(ms: Long) = formatMinSec(ms / 60_000, ms / 1000 % 60)

/** How a song is heard whenever it plays, and what was written at a moment of it. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun SongWaySheet(track: FullTrack, player: PlayerController, onDismiss: () -> Unit) {
    val id = track.id ?: return
    val platform = LocalAppPlatform.current
    val audio = LocalAppServices.current.audioSettings
    val notes = remember { MySongNotes.of(platform) }
    val all by notes.all.collectAsState()
    val note = all[id] ?: SongNote()
    val way = note.way ?: SongWay()
    val state by player.shownState()
    val here = state.currentTrack?.id == id
    val at = if (here) state.positionMs else 0L
    fun set(new: SongWay) = notes.change(id) { it.copy(way = new.takeIf { w -> w != SongWay() }) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(track.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            Hint(stringResource(Res.string.way_desc))
            if (!here) TextButton({ player.loadAndPlay(track) }) { Text(stringResource(Res.string.way_play_it), color = AccentColor) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(way.startMs > 0, { set(way.copy(startMs = if (way.startMs > 0 || !here) 0 else at)) }, {
                    Text(if (way.startMs > 0) stringResource(Res.string.way_starts, clock(way.startMs)) else stringResource(Res.string.way_start_here))
                }, enabled = here || way.startMs > 0)
                FilterChip(way.endMs > 0, { set(way.copy(endMs = if (way.endMs > 0 || !here || at <= way.startMs) 0 else at)) }, {
                    Text(if (way.endMs > 0) stringResource(Res.string.way_ends, clock(way.endMs)) else stringResource(Res.string.way_end_here))
                }, enabled = here || way.endMs > 0)
            }
            val speed = way.speed ?: 1f
            SettingName(stringResource(Res.string.practise_speed) + " · " + (way.speed?.let { "${(it * 100).roundToInt()} %" } ?: stringResource(Res.string.way_as_always)))
            Slider(speed, { v -> set(way.copy(speed = ((v / PlaybackSpeed.SPEED_STEP).roundToInt() * PlaybackSpeed.SPEED_STEP).takeIf { (it * 100).roundToInt() != 100 })) }, valueRange = PlaybackSpeed.MIN_SPEED..PlaybackSpeed.MAX_SPEED)
            SettingName(stringResource(Res.string.practise_key) + " · " + (way.semitones?.let { if (it > 0) "+$it" else "$it" } ?: stringResource(Res.string.way_as_always)))
            Slider((way.semitones ?: 0).toFloat(), { v -> set(way.copy(semitones = v.roundToInt().takeIf { it != 0 })) }, valueRange = -PlaybackSpeed.MAX_SEMITONES.toFloat()..PlaybackSpeed.MAX_SEMITONES.toFloat())
            val presets = remember { audio.eqPresets() }
            if (presets.isNotEmpty()) SettingChoice(stringResource(Res.string.way_equaliser), listOf<Pair<Int?, String>>(null to stringResource(Res.string.way_as_always)) + presets.mapIndexed { i, n -> i to n }, way.eqPreset) { set(way.copy(eqPreset = it)) }

            SettingsTitle(stringResource(Res.string.marks))
            var text by remember(id) { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(text, { text = it }, Modifier.weight(1f), singleLine = true, label = { Text(stringResource(Res.string.marks_at, clock(at))) }, enabled = here)
                TextButton({
                    val mark = SongMark(at, text.trim())
                    notes.change(id) { n -> n.copy(marks = (n.marks + mark).sortedBy { it.atMs }) }
                    text = ""
                }, enabled = here && text.isNotBlank()) { Text(stringResource(Res.string.ok), color = AccentColor) }
            }
            if (here) TextButton({ player.seekTo((state.positionMs - 30_000).coerceAtLeast(0)) }) {
                Icon(Icons.Default.Replay30, null, tint = AccentColor)
                Text(stringResource(Res.string.marks_back), Modifier.padding(start = 8.dp), color = AccentColor)
            }
            note.marks.forEach { mark ->
                Row(Modifier.fillMaxWidth().clickable(enabled = here) { player.seekTo(mark.atMs) }, verticalAlignment = Alignment.CenterVertically) {
                    Text(clock(mark.atMs), color = AccentColor, fontSize = 13.sp, modifier = Modifier.width(52.dp))
                    Text(mark.text, Modifier.weight(1f), fontSize = 14.sp)
                    IconButton({ notes.change(id) { n -> n.copy(marks = n.marks - mark) } }) { Icon(Icons.Default.Close, stringResource(Res.string.marks_remove), tint = Color.Gray, modifier = Modifier.size(18.dp)) }
                }
            }
        }
    }
}

/** The same song sung by others, on stage, unplugged, remixed. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun VersionsSheet(track: FullTrack, repo: SpotifyRepository, player: PlayerController, onDismiss: () -> Unit) {
    var found by remember { mutableStateOf<List<Pair<SongVersions.Kind, FullTrack>>?>(null) }
    var compared by remember { mutableStateOf<FullTrack?>(null) }
    LaunchedEffect(track.id) {
        found = try {
            SongVersions.find(track) { repo.searchTracks(it, 50).items }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Versions", "not found", e)
            emptyList()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(stringResource(Res.string.versions_of, SongVersions.plain(track.name)), Modifier.padding(horizontal = 16.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            compared?.let {
                TextButton({ compared = null }, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(Res.string.compare_back), color = AccentColor) }
                CompareVersions(track, it, player)
                return@Column
            }
            val all = found
            if (all == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp), color = AccentColor)
            else if (all.isEmpty()) Text(stringResource(Res.string.versions_none), Modifier.padding(16.dp), color = Color.Gray)
            else {
                val songs = all.map { it.second }
                LazyColumn(Modifier.fillMaxHeight(0.7f)) {
                    itemsIndexed(all) { i, (kind, song) ->
                        if (i == 0 || all[i - 1].first != kind) Text(
                            stringResource(when (kind) {
                                SongVersions.Kind.OTHERS -> Res.string.versions_others
                                SongVersions.Kind.LIVE -> Res.string.versions_live
                                SongVersions.Kind.UNPLUGGED -> Res.string.versions_unplugged
                                SongVersions.Kind.REMIX -> Res.string.versions_remix
                                SongVersions.Kind.INSTRUMENTAL -> Res.string.versions_instrumental
                                SongVersions.Kind.EXTENDED -> Res.string.versions_extended
                            }), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = AccentColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TrackRowItem(i + 1, song, null, onClick = { player.loadPlaylist(songs, i) }, modifier = Modifier.weight(1f))
                            IconButton({ compared = song }) { Icon(Icons.Default.Compare, stringResource(Res.string.compare), tint = Color.LightGray) }
                        }
                    }
                }
            }
        }
    }
}
