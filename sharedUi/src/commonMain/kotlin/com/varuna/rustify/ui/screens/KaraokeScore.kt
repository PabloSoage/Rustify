// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/KaraokeScore.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Group
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.player.Karaoke
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.player.PlaybackSpeed
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.shownState
import com.varuna.rustify.studio.EarClock
import com.varuna.rustify.studio.SingingScore
import com.varuna.rustify.studio.SongNote
import com.varuna.rustify.studio.singerAt
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import org.jetbrains.compose.resources.stringResource

/** Sung less of the song than this, and it is not kept: it says nothing of who sang. */
private const val ENOUGH = 0.5f

/**
 * How well one sings: the note the microphone hears against the one of the song's own voice, once that was taken out. By
 * turns, two sing it, a pair of lines each. The best ones stay with the song.
 */
@Composable
internal fun KaraokeScore(trackId: String?, lines: List<LyricLine>) {
    val microphone = LocalAppServices.current.rememberMicrophone() ?: return
    if (!Karaoke.on.collectAsState().value || Karaoke.state.collectAsState().value != Karaoke.State.Ready || trackId == null) return
    val platform = LocalAppPlatform.current
    val notes = remember { MySongNotes.of(platform) }
    val best = (notes.all.collectAsState().value[trackId] ?: SongNote()).sung
    val st by LocalPlayer.current.shownState()
    val position = rememberSmoothPosition(st.positionMs, st.isPlaying)
    var on by remember { mutableStateOf(false) }
    var two by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    var hit by remember { mutableFloatStateOf(0f) }
    var scores by remember(trackId, on, two) { mutableStateOf(listOf(0, 0)) }
    var turn by remember { mutableIntStateOf(0) }

    LaunchedEffect(trackId, on, two) {
        if (!on) return@LaunchedEffect
        refused = false
        val song = SongInsights.asked("voiceLevels") { CoreRequests.voiceLevels(trackId) }?.takeIf { it.notes.isNotEmpty() } ?: return@LaunchedEffect
        val singers = List(if (two) 2 else 1) { SingingScore(song.notes, song.stepMs) }
        // What one hears is moved by the player's key; the song's own notes are not.
        val key = PlaybackSpeed.pitchFactor(PlaybackSpeed.semitones(platform.prefs()))
        var heard = false
        val clock = EarClock()
        try {
            microphone.notes(lowestHz = 75f, highestHz = 1_100f).collect { note ->
                heard = true
                if (!st.isPlaying) return@collect
                val at = clock.at(position.value, note.lengthMs)
                turn = if (two) singerAt(lines, at) else 0
                singers[turn].sang(at, note.hz?.div(key), note.lengthMs.toInt())?.let { hit = hit * 0.6f + it * 0.4f }
                scores = singers.map { it.score }
            }
            if (!heard) refused = true
        } finally {
            singers.forEachIndexed { i, s -> if (s.sungPart * singers.size >= ENOUGH) notes.change(trackId) { it.withSung(if (two) i + 1 else 0, s.score) } }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(on, { on = !on }, { Text(stringResource(Res.string.karaoke_score)) }, leadingIcon = { Icon(Icons.Default.EmojiEvents, null, Modifier.size(18.dp)) })
            if (on) FilterChip(two, { two = !two }, { Text(stringResource(Res.string.karaoke_two)) }, leadingIcon = { Icon(Icons.Default.Group, null, Modifier.size(18.dp)) })
            if (on) scores.take(if (two) 2 else 1).forEachIndexed { i, score ->
                Text(if (two) "${i + 1}: $score" else "$score", color = if (!two || i == turn) AccentColor else Color.Gray, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.weight(1f))
            best.firstOrNull()?.let { Text(stringResource(Res.string.guess_best, it.score), color = Color.Gray, fontSize = 12.sp) }
        }
        if (on) LinearProgressIndicator({ hit }, Modifier.fillMaxWidth().padding(vertical = 4.dp), color = AccentColor)
        if (on) Hint(stringResource(if (refused) Res.string.what_song_no_mic else Res.string.karaoke_score_hint))
    }
}
