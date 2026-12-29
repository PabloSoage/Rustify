package com.varuna.rustify.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.player.Karaoke
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.fullPath
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Turns singing along on and off; [onOn] once it is on. */
@Composable
internal fun KaraokeChip(modifier: Modifier = Modifier, onOn: () -> Unit = {}) {
    val on = Karaoke.apart.collectAsState().value == Karaoke.Apart.VOICE
    FilterChip(
        selected = on,
        onClick = {
            Karaoke.turn(!on)
            if (!on) onOn()
        },
        label = { Text(stringResource(Res.string.karaoke)) },
        leadingIcon = { Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(18.dp)) },
        modifier = modifier,
    )
}

/** How the taking apart of a song goes, in words; null when there is nothing to say. */
@Composable
internal fun karaokeSaid(state: Karaoke.State): String? = when (state) {
    Karaoke.State.Off, Karaoke.State.Ready -> null
    Karaoke.State.FetchingModel -> stringResource(Res.string.karaoke_model)
    is Karaoke.State.Working -> stringResource(Res.string.karaoke_working, "${(state.part * 100).toInt()} %")
    Karaoke.State.NotThis -> stringResource(Res.string.karaoke_not_this)
    Karaoke.State.Impossible -> stringResource(Res.string.karaoke_impossible)
    is Karaoke.State.Failed -> stringResource(Res.string.karaoke_failed, state.why)
}

/** Singing along with the song playing: how the voice's leaving goes, and then how much of it is heard. */
@Composable
internal fun KaraokeBar(modifier: Modifier = Modifier, onOn: () -> Unit = {}) {
    val on = Karaoke.apart.collectAsState().value == Karaoke.Apart.VOICE
    val state by Karaoke.state.collectAsState()
    val prefs = LocalAppPlatform.current.prefs()
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KaraokeChip(onOn = onOn)
            val said = karaokeSaid(state)
            if (on && said != null) Text(said, color = Color.LightGray, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
            if (on && state == Karaoke.State.Ready) {
                val level = Karaoke.mix.collectAsState().value.voice
                Text(stringResource(Res.string.karaoke_voice), color = Color.LightGray, fontSize = 13.sp)
                Slider(level * 100f, { Karaoke.setVoice(prefs, it.toInt()) }, valueRange = 0f..100f, modifier = Modifier.weight(1f))
                Text("${(level * 100).toInt()} %", color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.width(44.dp))
            }
        }
        AnimatedVisibility(on && (state is Karaoke.State.Working || state == Karaoke.State.FetchingModel)) {
            val part = (state as? Karaoke.State.Working)?.part ?: 0f
            if (part > 0f) LinearProgressIndicator({ part }, Modifier.fillMaxWidth().padding(vertical = 6.dp), color = AccentColor)
            else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp), color = AccentColor)
        }
    }
}

/** [lyrics] with its words timed by the song's own voice, once that was taken out of it; until then, as they are. */
@Composable
internal fun rememberSungLyrics(trackId: String?, lyrics: LyricsResult?): LyricsResult? {
    val ready = Karaoke.state.collectAsState().value == Karaoke.State.Ready
    var timed by remember(trackId, lyrics) { mutableStateOf(lyrics) }
    LaunchedEffect(trackId, lyrics, ready) {
        if (trackId != null && lyrics != null && lyrics.synced.isNotEmpty()) timed = Karaoke.timed(trackId, lyrics)
    }
    return timed
}

/** How much the songs without their voice may take, and letting go of them. */
@Composable
fun KaraokeSection() {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val dir = remember { platform.filesDir.child("singing").fullPath }
    val scope = rememberCoroutineScope()
    var space by remember { mutableIntStateOf(Karaoke.spaceMb(prefs)) }
    var takenMb by remember { mutableStateOf<Long?>(null) }
    suspend fun trim(most: Long) {
        takenMb = SongInsights.asked("voiceTrim") { CoreRequests.voiceTrim(dir, most) }?.let { it / 1_000_000 }
    }
    LaunchedEffect(Unit) { trim(Long.MAX_VALUE) }
    SettingsCard {
        SettingChoice(
            stringResource(Res.string.karaoke),
            listOf(300, 1_000, 2_000, 5_000, 10_000).map { it to if (it < 1_000) "$it MB" else "${it / 1_000} GB" },
            space,
        ) {
            space = it
            Karaoke.setSpaceMb(prefs, it)
            scope.launch { trim(it * 1_000_000L) }
        }
        Hint(stringResource(Res.string.karaoke_desc, (space / Karaoke.MB_A_MINUTE / 4).toInt()))
        val taken = takenMb ?: 0
        if (taken > 0) TextButton({ scope.launch { trim(0) } }) {
            Text(stringResource(Res.string.karaoke_clear, taken.toString()), color = AccentColor)
        }
    }
}
