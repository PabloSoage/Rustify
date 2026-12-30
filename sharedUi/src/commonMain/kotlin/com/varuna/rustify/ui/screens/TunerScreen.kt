// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/TunerScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.studio.Chord
import com.varuna.rustify.studio.PitchEar
import com.varuna.rustify.studio.Tuned
import com.varuna.rustify.studio.Tuning
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.Microphone
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.roundToInt

/** What was heard for [lengthMs]: a note, or null when it was none. */
internal class HeardNote(val hz: Float?, val lengthMs: Double)

internal fun Microphone.notes(lowestHz: Float = 60f, highestHz: Float = 1_400f): Flow<HeardNote> = flow {
    var ear: PitchEar? = null
    var last = ShortArray(0)
    hear().collect { piece ->
        val by = ear ?: PitchEar(piece.rate, lowestHz, highestHz).also { ear = it; last = ShortArray(it.needs) }
        val new = piece.samples
        if (new.size >= last.size) {
            new.copyInto(last, 0, new.size - last.size)
        } else {
            last.copyInto(last, 0, new.size)
            new.copyInto(last, last.size - new.size)
        }
        emit(HeardNote(by.hear(last), new.size * 1_000.0 / piece.rate))
    }
}.flowOn(Dispatchers.Default)

private const val KEY_TUNING = "tuner_tuning"
private const val KEY_A4 = "tuner_a4"
/** Hundredths of a semitone nobody hears. */
private const val IN_TUNE = 5

/** An instrument tuned by ear: the microphone's. What was playing waits. */
@Composable
fun TunerScreen(player: PlayerController, onBack: () -> Unit) {
    val prefs = LocalAppPlatform.current.prefs()
    val microphone = LocalAppServices.current.rememberMicrophone()
    var tuning by remember { mutableStateOf(runCatching { Tuning.valueOf(prefs.getString(KEY_TUNING) ?: "") }.getOrDefault(Tuning.GUITAR)) }
    var a4 by remember { mutableIntStateOf(prefs.getInt(KEY_A4, 440)) }
    var hz by remember { mutableStateOf<Float?>(null) }
    var refused by remember { mutableStateOf(false) }
    var started by remember { mutableIntStateOf(0) }

    LaunchedEffect(microphone != null, started) {
        val mic = microphone ?: return@LaunchedEffect
        player.pause()
        refused = false
        var heard = false
        val recent = ArrayDeque<Float>()
        var silent = 0
        mic.notes(lowestHz = 28f).collect { note ->
            heard = true
            val now = note.hz
            if (now == null) {
                // The last note stays a moment, for whoever looks up from the pegs.
                if (++silent > 20) { hz = null; recent.clear() }
                return@collect
            }
            silent = 0
            // Another string: nothing to do with the one before.
            if (recent.isNotEmpty() && abs(log2(now / recent.last())) > 1f / 24) recent.clear()
            recent.addLast(now)
            if (recent.size > 5) recent.removeFirst()
            hz = recent.sorted()[recent.size / 2]
        }
        if (!heard) refused = true
    }

    val tuned = hz?.let { heard ->
        val exact = Tuned.of(heard, a4.toFloat())
        // The nearest string, in hundredths from it; on its own, the nearest note.
        val string = tuning.strings.minByOrNull { abs(it - exact.midi - exact.cents / 100f) } ?: exact.midi
        string to ((exact.midi - string) * 100 + exact.cents)
    }
    val right = tuned != null && abs(tuned.second) <= IN_TUNE
    Column(
        Modifier.fillMaxSize().background(PageBackground).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.settings_back), tint = Color.White) }
            Text(stringResource(Res.string.tuner), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Tuning.entries.forEach { one ->
                FilterChip(tuning == one, { tuning = one; prefs.putString(KEY_TUNING, one.name) }, { Text(nameOf(one)) })
            }
        }
        Spacer(Modifier.weight(0.5f))
        val said = when {
            tuned == null -> stringResource(Res.string.tuner_play)
            right -> stringResource(Res.string.tuner_right)
            tuned.second < 0 -> stringResource(Res.string.tuner_up)
            else -> stringResource(Res.string.tuner_down)
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(tuned?.let { noteOf(it.first) } ?: "–", color = if (right) AccentColor else Color.White, fontSize = 88.sp, fontWeight = FontWeight.Bold)
            Text(tuned?.let { "${it.first / 12 - 1}" }.orEmpty(), color = Color.Gray, fontSize = 28.sp, modifier = Modifier.padding(bottom = 14.dp))
        }
        Needle(tuned?.second, Modifier.fillMaxWidth().widthIn(max = 420.dp).height(64.dp))
        Text(hz?.let { "${(it * 10).roundToInt() / 10f} Hz" }.orEmpty(), color = Color.Gray, fontSize = 13.sp)
        Text(said, color = if (right) AccentColor else Color.LightGray, fontSize = 16.sp, textAlign = TextAlign.Center)
        if (tuning.strings.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            tuning.strings.forEach { string ->
                val here = tuned?.first == string
                Text(noteOf(string), color = if (here) (if (right) AccentColor else Color.White) else Color.Gray, fontSize = if (here) 24.sp else 20.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (microphone == null || refused) {
            Text(stringResource(Res.string.what_song_no_mic), color = Color.Gray, textAlign = TextAlign.Center)
            if (microphone != null) TextButton({ started++ }) { Text(stringResource(Res.string.general_retry), color = AccentColor) }
        }
        Spacer(Modifier.weight(1f))
        val a4Name = stringResource(Res.string.tuner_a4)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ a4 = (a4 - 1).coerceAtLeast(415); prefs.putInt(KEY_A4, a4) }, Modifier.semantics { contentDescription = "$a4Name −" }) { Text("−", color = Color.White, fontSize = 20.sp) }
            Text("$a4Name $a4 Hz", color = Color.LightGray, fontSize = 13.sp)
            IconButton({ a4 = (a4 + 1).coerceAtMost(466); prefs.putInt(KEY_A4, a4) }, Modifier.semantics { contentDescription = "$a4Name +" }) { Text("+", color = Color.White, fontSize = 20.sp) }
        }
    }
}

private fun noteOf(midi: Int) = Chord.NOTES[midi.mod(12)]

@Composable
private fun nameOf(tuning: Tuning): String = when (tuning) {
    Tuning.GUITAR -> stringResource(Res.string.instrument_guitar)
    Tuning.GUITAR_DROP_D -> stringResource(Res.string.instrument_guitar) + " Drop D"
    Tuning.GUITAR_HALF_DOWN -> stringResource(Res.string.instrument_guitar) + " −½"
    Tuning.GUITAR_OPEN_G -> stringResource(Res.string.instrument_guitar) + " Open G"
    Tuning.GUITAR_DADGAD -> stringResource(Res.string.instrument_guitar) + " DADGAD"
    Tuning.BASS -> stringResource(Res.string.instrument_bass)
    Tuning.BASS_5 -> stringResource(Res.string.instrument_bass) + " (5)"
    Tuning.UKULELE -> stringResource(Res.string.instrument_ukulele)
    Tuning.VIOLIN -> stringResource(Res.string.instrument_violin)
    Tuning.VIOLA -> stringResource(Res.string.instrument_viola)
    Tuning.CELLO -> stringResource(Res.string.instrument_cello)
    Tuning.MANDOLIN -> stringResource(Res.string.instrument_mandolin)
    Tuning.CHROMATIC -> stringResource(Res.string.tuner_any_note)
}

/** How far off, from half a semitone below to half above; in the middle it is right. */
@Composable
private fun Needle(cents: Int?, modifier: Modifier) = Canvas(modifier) {
    val y = size.height * 0.7f
    for (mark in -50..50 step 10) {
        val x = size.width * (mark + 50) / 100f
        drawLine(Color.White.copy(alpha = if (mark == 0) 0.9f else 0.3f), Offset(x, y - if (mark == 0) size.height * 0.4f else size.height * 0.15f), Offset(x, y), if (mark == 0) 4f else 2f)
    }
    if (cents == null) return@Canvas
    val x = size.width * (cents.coerceIn(-50, 50) + 50) / 100f
    val color = if (abs(cents) <= IN_TUNE) AccentColor else if (abs(cents) <= 20) Color(0xFFFFC107) else Color(0xFFE57373)
    drawLine(color, Offset(x, 0f), Offset(x, size.height), 10f, StrokeCap.Round)
}
