package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.GoesWell
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.player.Karaoke
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import org.jetbrains.compose.resources.stringResource

private const val MOST = 30

/** Of the songs one plays, the ones that would follow [track] best by key and tempo: a tap puts one in the queue. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GoesWithSheet(track: FullTrack, player: PlayerController, onDismiss: () -> Unit) {
    val platform = LocalAppPlatform.current
    var found by remember(track.id) { mutableStateOf<List<GoesWell>?>(null) }
    var known by remember(track.id) { mutableStateOf<SongInsight?>(null) }
    LaunchedEffect(track.id) {
        known = SongInsights.of(track.id.orEmpty())
        found = SongInsights.asked("songGoesWith") { CoreRequests.songGoesWith(track.id.orEmpty(), MOST) }.orEmpty()
    }
    fun add(songs: List<FullTrack>) {
        player.enqueueAll(songs)
        platform.toast(Res.string.selection_queued, songs.size)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(stringResource(Res.string.goes_with, track.name), Modifier.padding(horizontal = 16.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            known?.let { Text(factsOf(it), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Color.Gray, fontSize = 13.sp) }
            if (Karaoke.worthIt(track)) TextButton(onClick = { onDismiss(); Overlays.mashup = track }, Modifier.padding(horizontal = 4.dp)) {
                Text(stringResource(Res.string.mashup), color = AccentColor)
            }
            val songs = found
            when {
                songs == null -> CircularProgressIndicator(Modifier.padding(32.dp).align(Alignment.CenterHorizontally), color = AccentColor)
                songs.isEmpty() -> Text(stringResource(if (known == null) Res.string.visualizer_unheard else Res.string.goes_with_none), Modifier.padding(16.dp), color = Color.Gray)
                else -> {
                    TextButton(onClick = { add(songs.map { it.song.toFullTrack() }); onDismiss() }, Modifier.padding(horizontal = 4.dp)) {
                        Text(stringResource(Res.string.goes_with_all), color = AccentColor)
                    }
                    LazyColumn(Modifier.fillMaxHeight(0.6f)) {
                        itemsIndexed(songs) { i, one ->
                            val song = remember(one) { one.song.toFullTrack() }
                            Column {
                                TrackRowItem(i + 1, song, fallbackCoverUrl = null, onClick = { add(listOf(song)) })
                                Text(
                                    "${(one.score * 100).toInt()}% · " + factsOf(SongInsight(bpm = one.bpm, key = one.key)),
                                    Modifier.padding(start = 108.dp, bottom = 4.dp), color = AccentColor, fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
