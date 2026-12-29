// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ChordDiagram.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.varuna.rustify.studio.Chord
import com.varuna.rustify.studio.Fingering
import com.varuna.rustify.studio.Fretted
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import org.jetbrains.compose.resources.StringResource

/** What the chords are drawn for. */
enum class Instrument(val title: StringResource, val fretted: Fretted?) {
    GUITAR(Res.string.instrument_guitar, Fretted.GUITAR),
    UKULELE(Res.string.instrument_ukulele, Fretted.UKULELE),
    PIANO(Res.string.instrument_piano, null),
    MANDOLIN(Res.string.instrument_mandolin, Fretted.MANDOLIN),
    BANJO(Res.string.instrument_banjo, Fretted.BANJO),
}

/** Where the fingers of [chord] go; its name alone when nobody has the hand for it. */
@Composable
internal fun ChordDiagram(chord: Chord?, notes: List<String>, instrument: Instrument, modifier: Modifier = Modifier, faint: Boolean = false) {
    val ink = if (faint) Color.Gray else Color.White
    val measurer = rememberTextMeasurer()
    val fingering = chord?.let { c -> instrument.fretted?.let { Fingering.of(it, c) } }
    val said = chord?.name(notes).orEmpty() + fingering?.frets?.joinToString(" ", ": ") { if (it == Fingering.MUTED) "x" else "$it" }.orEmpty()
    Column(modifier.semantics { contentDescription = said }, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(chord?.name(notes) ?: "–", color = ink, fontWeight = FontWeight.Bold, fontSize = if (faint) 15.sp else 22.sp, maxLines = 1)
        if (chord == null) return@Column
        if (instrument.fretted == null) {
            Canvas(Modifier.weight(1f).aspectRatio(2.6f)) { keys(chord, faint) }
        } else if (fingering != null) {
            Canvas(Modifier.weight(1f).fillMaxHeight().aspectRatio(0.95f)) { neck(fingering, ink, faint, measurer) }
        }
    }
}

private fun DrawScope.neck(fingering: Fingering, ink: Color, faint: Boolean, measurer: TextMeasurer) {
    val strings = fingering.frets.size
    val from = fingering.from
    val left = size.width * 0.18f
    val top = size.height * 0.16f
    val across = (size.width - left * 1.5f) / (strings - 1)
    val down = (size.height - top) / Fingering.SPAN
    val dot = minOf(across, down) * 0.36f
    val accent = if (faint) Color.Gray else AccentColor
    for (s in 0 until strings) drawLine(ink.copy(alpha = 0.6f), Offset(left + s * across, top), Offset(left + s * across, size.height), 1.5f)
    for (f in 0..Fingering.SPAN) {
        val nut = f == 0 && from == 1
        drawLine(ink.copy(alpha = if (nut) 1f else 0.4f), Offset(left, top + f * down), Offset(left + (strings - 1) * across, top + f * down), if (nut) 5f else 1.5f)
    }
    if (from > 1) drawText(measurer, "$from", Offset(0f, top + down * 0.2f), TextStyle(ink, (down * 0.5f).toSp()))
    fingering.barre?.let { barre ->
        val first = fingering.frets.indexOf(barre)
        val last = fingering.frets.lastIndexOf(barre)
        val y = top + (barre - from + 0.5f) * down
        drawRoundRect(accent, Offset(left + first * across - dot, y - dot), Size((last - first) * across + dot * 2, dot * 2), CornerRadius(dot))
    }
    fingering.frets.forEachIndexed { s, fret ->
        val x = left + s * across
        when {
            fret > 0 -> drawCircle(accent, dot, Offset(x, top + (fret - from + 0.5f) * down))
            fret == 0 -> drawCircle(ink, dot * 0.55f, Offset(x, top * 0.45f), style = Stroke(2f))
            else -> {
                val r = dot * 0.5f
                drawLine(ink, Offset(x - r, top * 0.45f - r), Offset(x + r, top * 0.45f + r), 2f)
                drawLine(ink, Offset(x + r, top * 0.45f - r), Offset(x - r, top * 0.45f + r), 2f)
            }
        }
    }
}

/** Two octaves of a keyboard with the chord's notes, its root at the bottom. */
private fun DrawScope.keys(chord: Chord, faint: Boolean) {
    val accent = if (faint) Color.Gray else AccentColor
    val pressed = chord.shape.notes.map { chord.root + it }.toSet()
    val whites = (0 until 24).filter { it % 12 !in BLACK }
    val wide = size.width / whites.size
    whites.forEachIndexed { i, note ->
        drawRect(if (note in pressed) accent else Color(0xFFE8E8E8), Offset(i * wide + 1, 0f), Size(wide - 2, size.height))
    }
    whites.forEachIndexed { i, note ->
        if ((note + 1) % 12 !in BLACK || note == 23) return@forEachIndexed
        drawRect(if (note + 1 in pressed) accent else Color(0xFF101010), Offset((i + 1) * wide - wide * 0.3f, 0f), Size(wide * 0.6f, size.height * 0.6f))
        drawRect(Color.Black, Offset((i + 1) * wide - wide * 0.3f, 0f), Size(wide * 0.6f, size.height * 0.6f), style = Stroke(1f))
    }
}

private val BLACK = setOf(1, 3, 6, 8, 10)
