// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/OwnRadioTool.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.dj.OwnRadio
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val DECADES = listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020)

/** A radio of one's own: from several things at once, as new as wanted, and of the years wanted. */
@Composable
internal fun ColumnScope.OwnRadioTool(host: ShellHost) {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val scope = rememberCoroutineScope()
    val playing = host.player.shownState().value.currentTrack
    var kept by remember { mutableStateOf(OwnRadio.kept(prefs)) }
    var radio by remember { mutableStateOf(OwnRadio()) }
    var words by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var made by remember { mutableStateOf<List<FullTrack>?>(null) }
    fun add(seed: OwnRadio.Seed) {
        if (seed.text.isBlank() || radio.seeds.size >= OwnRadio.MOST_SEEDS || radio.seeds.any { it.text.equals(seed.text, ignoreCase = true) }) return
        radio = radio.copy(seeds = radio.seeds + seed)
        words = ""
    }
    fun play(which: OwnRadio) {
        if (busy) return
        busy = true
        radio = which
        scope.launch {
            val songs = SongInsights.asked("own radio") { OwnRadio.make(which, platform, host.spotifyRepo, host.ytmRepo) }.orEmpty()
            made = songs
            busy = false
            if (songs.isEmpty()) platform.toast(Res.string.own_radio_none)
            else {
                kept = OwnRadio.keep(prefs, which)
                host.player.loadPlaylist(songs, 0)
            }
        }
    }
    Hint(stringResource(Res.string.own_radio_hint))
    Spacer(Modifier.height(12.dp))
    SettingsCard {
        OutlinedTextField(
            words, { words = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = radio.seeds.size < OwnRadio.MOST_SEEDS,
            placeholder = { Text(stringResource(Res.string.own_radio_words)) },
            trailingIcon = { IconButton({ add(OwnRadio.Seed(words.trim())) }) { Icon(Icons.Default.Add, stringResource(Res.string.own_radio_add)) } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add(OwnRadio.Seed(words.trim())) }),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            radio.seeds.forEach { seed ->
                InputChip(true, { radio = radio.copy(seeds = radio.seeds - seed) }, { Text(seed.text, maxLines = 1) }, trailingIcon = { Icon(Icons.Default.Close, stringResource(Res.string.own_radio_remove), Modifier.size(16.dp)) })
            }
            playing?.takeIf { t -> t.id != null && radio.seeds.none { it.song == t.id } }?.let { t ->
                AssistChip({ add(OwnRadio.Seed(t.name, t.id)) }, { Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }, leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(16.dp)) })
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(Res.string.own_radio_known), color = Color.LightGray, fontSize = 13.sp)
            Text(stringResource(Res.string.own_radio_new), color = Color.LightGray, fontSize = 13.sp)
        }
        Slider(radio.newness.toFloat(), { radio = radio.copy(newness = it.toInt()) }, valueRange = 0f..100f)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(radio.from == 0 && radio.to == 0, { radio = radio.copy(from = 0, to = 0) }, { Text(stringResource(Res.string.own_radio_any_time)) })
            DECADES.forEach { d ->
                val on = radio.from in 1..d && radio.to >= d + 9
                FilterChip(on, {
                    // Touched beside what is chosen, it is made longer.
                    radio = when {
                        radio.from == 0 -> radio.copy(from = d, to = d + 9)
                        d + 10 == radio.from -> radio.copy(from = d)
                        d == radio.to + 1 -> radio.copy(to = d + 9)
                        on && radio.to - radio.from == 9 -> radio.copy(from = 0, to = 0)
                        else -> radio.copy(from = d, to = d + 9)
                    }
                }, { Text("$d") })
            }
        }
        Button({ play(radio) }, Modifier.padding(top = 8.dp), enabled = !busy && radio.seeds.isNotEmpty(), colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black)) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp) else Text(stringResource(Res.string.sounds_play))
        }
    }
    val songs = made
    if (songs.isNullOrEmpty()) kept.forEach { one ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ play(one) }, Modifier.weight(1f), enabled = !busy) {
                Icon(Icons.Default.PlayArrow, null)
                Text(one.name, Modifier.weight(1f).padding(start = 8.dp), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton({ kept = OwnRadio.forget(prefs, one) }) { Icon(Icons.Default.Close, stringResource(Res.string.own_radio_remove), tint = Color.Gray) }
        }
    } else songs.forEachIndexed { i, song ->
        TrackRowItem(i + 1, song, fallbackCoverUrl = null, onClick = { host.player.loadPlaylist(songs, i) }, isCurrentTrack = playing?.id == song.id)
    }
}
