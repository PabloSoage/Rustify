// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ToolsMove.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.PacedSong
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.player.Pacer
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.studio.StepCounter
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private const val PACE = "pace_steps"

/** Songs at the pace of one's steps, counted by the phone or said by hand. */
@Composable
internal fun ColumnScope.CadenceTool(player: PlayerController) {
    val platform = LocalAppPlatform.current
    val motion = LocalAppServices.current.motion
    val scope = rememberCoroutineScope()
    val steps by Pacer.steps.collectAsState()
    val following by Pacer.following.collectAsState()
    var pace by remember { mutableStateOf(platform.prefs().getInt(PACE, 160).toFloat()) }
    var found by remember { mutableStateOf<List<PacedSong>?>(null) }
    LaunchedEffect(pace) {
        kotlinx.coroutines.delay(250)
        platform.prefs().putInt(PACE, pace.roundToInt())
        found = SongInsights.asked("songsForSteps") { CoreRequests.songsForSteps(pace, 60) }.orEmpty()
    }
    Hint(stringResource(Res.string.cadence_hint))
    Spacer(Modifier.height(12.dp))
    if (motion != null) {
        SettingsCard {
            SettingSwitchRow(stringResource(Res.string.cadence_follow), stringResource(Res.string.cadence_follow_desc), following) {
                if (it) Pacer.follow(motion, player) else Pacer.stop()
            }
            if (following) Text(
                steps?.let { stringResource(Res.string.cadence_steps, it.roundToInt()) } ?: stringResource(Res.string.cadence_waiting),
                Modifier.padding(top = 8.dp), color = AccentColor, fontSize = 28.sp, fontWeight = FontWeight.Bold,
            )
        }
    } else Hint(stringResource(Res.string.cadence_no_sensor))
    if (following) return
    SettingsCard {
        Text(stringResource(Res.string.cadence_steps, pace.roundToInt()), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Slider(
            pace, { pace = it.roundToInt().toFloat() }, valueRange = StepCounter.LEAST.toFloat()..StepCounter.MOST.toFloat(),
            colors = SliderDefaults.colors(thumbColor = AccentColor, activeTrackColor = AccentColor),
        )
        val songs = found
        when {
            songs == null -> Unit
            songs.isEmpty() -> Text(stringResource(Res.string.cadence_none), color = Color.Gray, fontSize = 13.sp)
            else -> Button({ scope.launch { Pacer.play(player, pace) } }, colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black)) {
                Text(stringResource(Res.string.cadence_play, songs.size))
            }
        }
    }
    found.orEmpty().take(12).forEachIndexed { i, one ->
        val song = remember(one) { one.song.toFullTrack() }
        TrackRowItem(i + 1, song, fallbackCoverUrl = null, onClick = { player.loadAndPlay(song) })
        Text("${one.bpm.roundToInt()} BPM · ${(one.speed * 100).roundToInt()} %", Modifier.padding(start = 108.dp, bottom = 4.dp), color = AccentColor, fontSize = 11.sp)
    }
}

/** The same recording under several ids: a song liked on two services, an album and its compilation, a file and its stream. */
@Composable
internal fun ColumnScope.TwinsTool(player: PlayerController) {
    var found by remember { mutableStateOf<List<List<PlayEvent>>?>(null) }
    LaunchedEffect(Unit) { found = SongInsights.asked("soundsTwins") { CoreRequests.soundsTwins() }.orEmpty() }
    Hint(stringResource(Res.string.twins_hint))
    val groups = found
    when {
        groups == null -> CircularProgressIndicator(Modifier.padding(24.dp), color = AccentColor)
        groups.isEmpty() -> Text(stringResource(Res.string.twins_none), Modifier.padding(vertical = 16.dp), color = Color.LightGray)
        // Beyond these a page of a hundred groups would be drawn whole.
        else -> groups.take(100).forEach { group ->
            Spacer(Modifier.height(12.dp))
            group.forEachIndexed { i, one ->
                val song = remember(one) { one.toFullTrack() }
                TrackRowItem(i + 1, song, fallbackCoverUrl = null, onClick = { player.loadAndPlay(song) })
                Text(listOf(one.albumName, placeOf(one.trackId)).filter { it.isNotEmpty() }.joinToString(" · "), Modifier.padding(start = 108.dp), color = Color.Gray, fontSize = 11.sp)
            }
        }
    }
}

/** Where a song of this id is from. */
@Composable
private fun placeOf(id: String): String = when {
    id.startsWith("local:") -> stringResource(Res.string.settings_local_music)
    id.startsWith("ytm:") -> "YouTube Music"
    else -> "Spotify"
}
