package com.varuna.rustify.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.engine.EqBand
import com.varuna.rustify.engine.FilterKind
import com.varuna.rustify.engine.FineEqualizer
import com.varuna.rustify.engine.FineEqualizer.MAX_DB
import com.varuna.rustify.engine.FineEqualizer.MAX_HZ
import com.varuna.rustify.engine.FineEqualizer.MIN_HZ
import com.varuna.rustify.player.AudioSettings
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import org.jetbrains.compose.resources.stringResource
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private val SPAN = MAX_HZ / MIN_HZ

/** 0 to 1 across the picture, an octave as wide anywhere. */
internal fun placeOf(hz: Float): Float = ln(hz / MIN_HZ) / ln(SPAN)

internal fun hzAt(place: Float): Float = MIN_HZ * SPAN.pow(place.coerceIn(0f, 1f))

private fun heard(hz: Float): String = if (hz >= 1000f) "${(hz / 100).roundToInt() / 10f} kHz" else "${hz.roundToInt()} Hz"

private fun tenth(x: Float): String = "${(x * 10).roundToInt() / 10f}"

/** The curve, its points to be dragged, and the one touched last under it, with sliders for who cannot drag. */
@Composable
internal fun FineEqualizerPoints(audio: AudioSettings) {
    var points by remember { mutableStateOf(audio.eqPoints()) }
    var chosen by remember { mutableIntStateOf(0) }
    // Heard while it moves, but not at every pixel.
    LaunchedEffect(Unit) {
        snapshotFlow { points }.drop(1).conflate().collect {
            audio.setEqPoints(it)
            delay(60)
        }
    }
    DisposableEffect(Unit) { onDispose { if (points != audio.eqPoints()) audio.setEqPoints(points) } }
    fun change(index: Int, how: (EqBand) -> EqBand) {
        points = points.mapIndexed { i, p -> if (i == index) how(p) else p }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                FineEqualizer.Shape.FLAT to Res.string.eq_flat,
                FineEqualizer.Shape.BASS_MORE to Res.string.eq_bass_more,
                FineEqualizer.Shape.BASS_LESS to Res.string.eq_bass_less,
                FineEqualizer.Shape.TREBLE_MORE to Res.string.eq_treble_more,
                FineEqualizer.Shape.VOICES to Res.string.eq_voices,
                FineEqualizer.Shape.SMALL_SPEAKERS to Res.string.eq_small_speakers,
                FineEqualizer.Shape.QUIETLY to Res.string.eq_quietly,
            ).forEach { (shape, name) ->
                val these = remember(shape) { shape.points() }
                FilterChip(points == these, { points = these; chosen = 0 }, { Text(stringResource(name), fontSize = 12.sp) })
            }
        }
        val accent = AccentColor
        Canvas(
            Modifier.fillMaxWidth().height(200.dp).padding(vertical = 8.dp)
                .pointerInput(Unit) { detectTapGestures { at -> chosen = nearest(points, at, size.width, size.height) } }
                .pointerInput(Unit) {
                    detectDragGestures(onDragStart = { chosen = nearest(points, it, size.width, size.height) }) { touch, _ ->
                        touch.consume()
                        val db = (1 - touch.position.y / size.height * 2) * MAX_DB
                        change(chosen) {
                            // To the half decibel: nobody hears less, and zero can be found again.
                            it.copy(freqHz = hzAt(touch.position.x / size.width), gainDb = (db * 2).roundToInt().coerceIn(-24, 24) / 2f)
                        }
                    }
                },
        ) {
            val y = { db: Float -> size.height * (0.5f - db / MAX_DB / 2) }
            for (db in listOf(-6f, 0f, 6f)) drawLine(Color.White.copy(alpha = if (db == 0f) 0.25f else 0.1f), Offset(0f, y(db)), Offset(size.width, y(db)))
            for (hz in listOf(100f, 1_000f, 10_000f)) placeOf(hz).let { drawLine(Color.White.copy(alpha = 0.1f), Offset(it * size.width, 0f), Offset(it * size.width, size.height)) }
            val curve = Path()
            for (i in 0..CURVE) {
                val at = Offset(size.width * i / CURVE, y(FineEqualizer.response(points, hzAt(i.toFloat() / CURVE))).coerceIn(0f, size.height))
                if (i == 0) curve.moveTo(at.x, at.y) else curve.lineTo(at.x, at.y)
            }
            val under = Path().apply {
                addPath(curve)
                lineTo(size.width, y(0f))
                lineTo(0f, y(0f))
                close()
            }
            drawPath(under, accent.copy(alpha = 0.18f))
            drawPath(curve, accent, style = Stroke(2.dp.toPx()))
            points.forEachIndexed { i, p ->
                val at = Offset(placeOf(p.freqHz) * size.width, y(p.gainDb))
                drawCircle(if (i == chosen) Color.White else accent, (if (i == chosen) 7 else 5).dp.toPx(), at)
            }
        }
        Box(Modifier.fillMaxWidth()) {
            listOf(MIN_HZ to "20 Hz", 100f to "100", 1_000f to "1k", 10_000f to "10k").forEach { (hz, name) ->
                Text(name, color = Color.Gray, fontSize = 10.sp, modifier = Modifier.align(BiasAlignment(placeOf(hz) * 2 - 1, 0f)))
            }
        }
        val one = points.getOrNull(chosen)
        if (one != null) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    FilterKind.LOW_SHELF to Res.string.eq_low_shelf,
                    FilterKind.PEAK to Res.string.eq_peak,
                    FilterKind.HIGH_SHELF to Res.string.eq_high_shelf,
                ).forEach { (kind, name) ->
                    FilterChip(one.kind == kind, { change(chosen) { it.copy(kind = kind) } }, { Text(stringResource(name), fontSize = 12.sp) })
                }
            }
            PointSlider(stringResource(Res.string.eq_frequency), heard(one.freqHz), placeOf(one.freqHz), 0f..1f) { v -> change(chosen) { it.copy(freqHz = hzAt(v)) } }
            PointSlider(stringResource(Res.string.eq_gain), "${tenth(one.gainDb)} dB", one.gainDb, -MAX_DB..MAX_DB) { v ->
                change(chosen) { it.copy(gainDb = (v * 2).roundToInt() / 2f) }
            }
            // Wide on the left: a Q that grows is a band that narrows.
            val narrow = ln(FineEqualizer.MAX_Q / FineEqualizer.MIN_Q)
            PointSlider(stringResource(Res.string.eq_narrowness), tenth(one.q), ln(one.q / FineEqualizer.MIN_Q) / narrow, 0f..1f) { v ->
                change(chosen) { it.copy(q = FineEqualizer.MIN_Q * (FineEqualizer.MAX_Q / FineEqualizer.MIN_Q).pow(v)) }
            }
        }
        Row {
            TextButton({ points = points + EqBand(freqHz = 1_000f, q = FineEqualizer.Q); chosen = points.lastIndex }, enabled = points.size < FineEqualizer.MOST) {
                Text(stringResource(Res.string.eq_add))
            }
            TextButton({ points = points.filterIndexed { i, _ -> i != chosen }; chosen = (chosen - 1).coerceAtLeast(0) }, enabled = one != null) {
                Text(stringResource(Res.string.eq_remove))
            }
        }
    }
}

private const val CURVE = 120

private fun nearest(points: List<EqBand>, at: Offset, width: Int, height: Int): Int = points.indices.minByOrNull { i ->
    (Offset(placeOf(points[i].freqHz) * width, height * (0.5f - points[i].gainDb / MAX_DB / 2)) - at).getDistanceSquared()
} ?: 0

@Composable
private fun PointSlider(name: String, value: String, at: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.width(92.dp))
        Slider(at.coerceIn(range), onChange, valueRange = range, modifier = Modifier.weight(1f))
        Text(value, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.width(64.dp).padding(start = 8.dp))
    }
}
