// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/Furigana.kt
package com.varuna.rustify.ui.screens

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.LineHeightStyle
import com.varuna.rustify.bridge.KanjiSaid

/** How big the reading is beside the kanji under it. */
private const val SMALL = 0.5f

/** How tall a line has to be for its reading to fit over it, in times its letters. */
internal const val WITH_READING = 1.95f

/** All of the room a line has to spare goes over it, the first one's too. */
internal val ROOM_ABOVE = LineHeightStyle(LineHeightStyle.Alignment.Bottom, LineHeightStyle.Trim.None)

/** Kanji that fall on two lines, as the pieces of each: the reading goes with the longer one. */
internal fun TextLayoutResult.longestOnOneLine(said: KanjiSaid): IntRange? {
    val end = minOf(said.at + said.len, layoutInput.text.length)
    if (said.at >= end) return null
    return (said.at until end).groupBy { getLineForOffset(it) }.values.maxBy { it.size }.let { it.first()..it.last() }
}

/** The readings, each centred over its kanji; a long one is squeezed by the edges of the text and not by its neighbours. */
internal fun DrawScope.drawFurigana(text: TextLayoutResult, readings: List<KanjiSaid>, measurer: TextMeasurer, colour: Color) {
    val size = text.layoutInput.style.fontSize * SMALL
    val gap = size.toPx() * 0.1f
    for (said in readings) {
        val on = text.longestOnOneLine(said) ?: continue
        val (first, last) = text.getBoundingBox(on.first) to text.getBoundingBox(on.last)
        val small = measurer.measure(said.say, TextStyle(fontSize = size), softWrap = false, maxLines = 1)
        // The baseline is the only thing that says where the letters are: the box is as tall as the line.
        val top = text.getLineBaseline(text.getLineForOffset(on.first)) - text.layoutInput.style.fontSize.toPx() * 0.9f
        val x = ((first.left + last.right) / 2 - small.size.width / 2f).coerceIn(0f, maxOf(0f, text.size.width - small.size.width.toFloat()))
        drawText(small, colour, Offset(x, top - small.lastBaseline - gap))
    }
}
