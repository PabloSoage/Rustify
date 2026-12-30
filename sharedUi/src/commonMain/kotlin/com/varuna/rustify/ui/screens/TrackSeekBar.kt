package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.JoinInner
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.ui.formatMinSecUs
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * Where the song is, and where to go in it. Once the song has been listened to ([insight]) the bar is its
 * waveform, and under it are its key and tempo; a tap there shows the chords as they come.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrackSeekBar(positionMs: Long, durationMs: Long, insight: SongInsight?, onVisualizer: () -> Unit = {}, onGoesWith: () -> Unit = {}, onPractise: () -> Unit = {}, onSeek: (Long) -> Unit) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    var chords by rememberSaveable { mutableStateOf(false) }
    val end = durationMs.toFloat().coerceAtLeast(1f)
    val shown = (dragged ?: positionMs.toFloat()).coerceIn(0f, end)
    val touches = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val wave = insight?.wave.orEmpty()
    val colors = SliderDefaults.colors(
        thumbColor = Color.White, activeTrackColor = AccentColor, inactiveTrackColor = Color.Gray.copy(alpha = 0.5f),
    )

    val state = remember { SliderState(shown / end) }
    // Here and not in an effect, which would draw two frames more each time the song moves on.
    state.value = shown / end
    Slider(
        state = state,
        onValueChange = { dragged = it * end },
        onValueChangeFinished = {
            dragged?.let { onSeek(it.toLong()) }
            dragged = null
        },
        colors = colors,
        interactionSource = touches,
        thumb = {
            if (wave.isEmpty()) SliderDefaults.Thumb(touches, colors = colors)
            else Box(Modifier.size(3.dp, 44.dp).clip(CircleShape).background(Color.White))
        },
        track = {
            if (wave.isEmpty()) SliderDefaults.Track(it, colors = colors)
            else Wave(wave, shown / end, Modifier.fillMaxWidth().height(40.dp))
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(clock(shown.toLong()), color = Color.LightGray, fontSize = 12.sp)
        val facts = insight?.let(::factsOf).orEmpty()
        if (facts.isNotEmpty()) {
            Text(
                facts, color = if (chords) AccentColor else Color(0xFFB8B8B8), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(rounded(10.dp)).background(Color.White.copy(alpha = 0.07f))
                    .noRippleClickable { chords = !chords }.padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
        Text(clock(durationMs), color = Color.LightGray, fontSize = 12.sp)
    }
    AnimatedVisibility(chords && insight?.chords?.isNotEmpty() == true) {
        // In a column: what is animated is laid one over another.
        insight?.let { Column { ChordsNow(it, shown.toLong(), onVisualizer, onGoesWith, onPractise) } }
    }
}

private fun clock(ms: Long): String = formatMinSecUs(ms / 60_000, ms / 1000 % 60)

/** "8A · Am · 124 BPM", what is known of it. */
internal fun factsOf(insight: SongInsight): String = listOfNotNull(
    insight.key?.let { SongInsight.camelot(it) },
    insight.key?.let { SongInsight.chordName(it, SongInsight.notesOf(it)) },
    insight.bpm?.let { "${it.roundToInt()} BPM" },
).joinToString(" · ")

@Composable
private fun Wave(wave: List<Int>, played: Float, modifier: Modifier) {
    Canvas(modifier) {
        val step = 4.dp.toPx()
        val bars = (size.width / step).toInt().coerceIn(1, wave.size)
        val each = size.width / bars
        val thick = (each * 0.6f).coerceAtLeast(1f)
        for (i in 0 until bars) {
            // The loudest of what the bar covers, so that a hit is not averaged away.
            val from = i * wave.size / bars
            val level = (from until ((i + 1) * wave.size / bars).coerceAtLeast(from + 1)).maxOf { wave[it] } / 255f
            val tall = (size.height * level).coerceAtLeast(thick)
            drawRoundRect(
                color = if ((i + 0.5f) / bars <= played) AccentColor else Color.White.copy(alpha = 0.28f),
                topLeft = Offset(i * each + (each - thick) / 2, (size.height - tall) / 2),
                size = Size(thick, tall),
                cornerRadius = CornerRadius(thick / 2),
            )
        }
    }
}

/** The chord sounding, the one that comes, and the beat of the bar. */
@Composable
private fun ChordsNow(insight: SongInsight, positionMs: Long, onVisualizer: () -> Unit, onGoesWith: () -> Unit, onPractise: () -> Unit) {
    val (now, next) = insight.chordsAt(positionMs)
    val beat = insight.beatAt(positionMs)
    val count = insight.meter ?: 4
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (insight.beats.isNotEmpty()) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (i in 0 until count) {
                    // The first of the bar is the one that is counted aloud.
                    val color = if (i == beat) AccentColor else Color.White.copy(alpha = 0.2f)
                    Box(Modifier.padding(2.dp).size(if (i == 0) 9.dp else 7.dp).clip(CircleShape).background(color))
                }
            }
            Text(if (count == 6) "6/8" else "$count/4", color = Color.Gray, fontSize = 11.sp)
        }
        // Before the first chord, or between two, the one that comes: something to put the fingers on.
        Text(
            now ?: next ?: "–", color = Color.White.copy(alpha = if (now == null) 0.35f else 1f), fontSize = 30.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, softWrap = false, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(16.sp, 30.sp),
            modifier = Modifier.padding(horizontal = 12.dp).width(92.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Column {
            Text(stringResource(Res.string.chord_next), color = Color.Gray, fontSize = 11.sp)
            Text(next ?: "–", color = Color(0xFFB8B8B8), fontSize = 18.sp)
        }
        Spacer(Modifier.width(12.dp))
        IconButton(onClick = onPractise) {
            Icon(Icons.Default.MusicNote, contentDescription = stringResource(Res.string.practise), tint = Color.White)
        }
        IconButton(onClick = onVisualizer) {
            Icon(Icons.Default.GraphicEq, contentDescription = stringResource(Res.string.visualizer), tint = Color.White)
        }
        IconButton(onClick = onGoesWith) {
            Icon(Icons.Default.JoinInner, contentDescription = stringResource(Res.string.goes_with_title), tint = Color.White)
        }
    }
    val words = insight.sound?.words.orEmpty().map { com.varuna.rustify.ui.components.soundWord(it) }
    if (words.isNotEmpty()) Text(
        stringResource(Res.string.sounds_like, words.joinToString(", ")), color = Color.Gray, fontSize = 12.sp,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}
