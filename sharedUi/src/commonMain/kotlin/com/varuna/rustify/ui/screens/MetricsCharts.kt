package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal val ChartGreen get() = AccentColor
private val ChartCard: Color get() = tone(0x1E)
internal val ChartBackground get() = PageBackground

@Composable
internal fun StatGrid(cells: List<Triple<String, String, Color>>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        cells.chunked(3).forEach { rowCells ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowCells.forEach { (value, label, color) ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = ChartCard),
                        shape = rounded(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(value, color = color, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Spacer(Modifier.height(3.dp))
                            Text(label, color = Color.Gray, fontSize = 10.sp, textAlign = TextAlign.Center, maxLines = 2)
                        }
                    }
                }
                repeat(3 - rowCells.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Radial 24h clock: one bar per hour, length proportional to the value; clock face in the center. */
@Composable
internal fun RadialHourClock(values: List<Float>, label: String, color: Color, modifier: Modifier = Modifier) {
    val maxV = (values.maxOrNull() ?: 0f).coerceAtLeast(0.0001f)
    Card(colors = CardDefaults.cardColors(containerColor = ChartCard), shape = rounded(12.dp), modifier = modifier) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(140.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val cx = size.width / 2f; val cy = size.height / 2f
                    val inner = size.minDimension * 0.20f
                    val outer = size.minDimension * 0.46f
                    // guide ring
                    drawCircle(color = tone(0x33), radius = outer, center = Offset(cx, cy), style = Stroke(width = 1f))
                    for (h in 0 until 24) {
                        val frac = (values.getOrElse(h) { 0f } / maxV).coerceIn(0f, 1f)
                        val len = inner + (outer - inner) * frac
                        val ang = ((h / 24.0) * 360.0 - 90.0) * (PI / 180.0)
                        val sx = cx + inner * cos(ang).toFloat(); val sy = cy + inner * sin(ang).toFloat()
                        val ex = cx + len * cos(ang).toFloat(); val ey = cy + len * sin(ang).toFloat()
                        drawLine(
                            color = color.copy(alpha = 0.35f + 0.65f * frac),
                            start = Offset(sx, sy), end = Offset(ex, ey),
                            strokeWidth = 5f, cap = StrokeCap.Round
                        )
                    }
                }
                Text("🕛", fontSize = 20.sp)
                Text("0", color = Color.Gray, fontSize = 8.sp, modifier = Modifier.align(Alignment.TopCenter))
                Text("6", color = Color.Gray, fontSize = 8.sp, modifier = Modifier.align(Alignment.CenterEnd))
                Text("12", color = Color.Gray, fontSize = 8.sp, modifier = Modifier.align(Alignment.BottomCenter))
                Text("18", color = Color.Gray, fontSize = 8.sp, modifier = Modifier.align(Alignment.CenterStart))
            }
            Spacer(Modifier.height(6.dp))
            Text(label, color = Color.Gray, fontSize = 11.sp)
        }
    }
}

/**
 * Simple vertical bars (no Canvas): one per entry, height proportional to the maximum.
 * The bar lives in a weight(1f) area and grows via fillMaxHeight(frac); the number (top) and the
 * label (bottom) are fixed, so a tall column never pushes the label out of the card or off the bottom.
 */
@Composable
internal fun MiniBarChart(values: List<Pair<String, Float>>, color: Color) {
    val maxV = (values.maxOfOrNull { it.second } ?: 0f).coerceAtLeast(0.0001f)
    Card(colors = CardDefaults.cardColors(containerColor = ChartCard), shape = rounded(12.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(160.dp).padding(12.dp), verticalAlignment = Alignment.Bottom) {
            values.forEach { (lbl, v) ->
                val frac = (v / maxV).coerceIn(0f, 1f)
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    // Number on top (fixed). Empty string when 0 to keep the baseline aligned.
                    Text(if (v > 0f) v.toInt().toString() else "", color = Color.Gray, fontSize = 8.sp, maxLines = 1)
                    // Flexible area: the bar scales to the available height, so it never overflows.
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                        Box(
                            Modifier
                                .fillMaxWidth(0.55f)
                                .fillMaxHeight(frac.coerceAtLeast(0.015f))
                                .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                .background(color.copy(alpha = 0.35f + 0.65f * frac))
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    // Label at the bottom (fixed) — always visible.
                    Text(lbl, color = Color.Gray, fontSize = 8.sp, maxLines = 1)
                }
            }
        }
    }
}

/** Line for a time series (full history), normalized to the Canvas height. */
@Composable
internal fun LineChartView(points: List<Float>, color: Color, label: String) {
    val maxV = (points.maxOrNull() ?: 0f).coerceAtLeast(0.0001f)
    Card(colors = CardDefaults.cardColors(containerColor = ChartCard), shape = rounded(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(label, color = Color.Gray, fontSize = 11.sp)
            Spacer(Modifier.height(6.dp))
            Canvas(Modifier.fillMaxWidth().height(90.dp)) {
                if (points.size < 2) return@Canvas
                val w = size.width; val h = size.height
                val dx = w / (points.size - 1)
                val line = Path()
                val fill = Path()
                points.forEachIndexed { i, v ->
                    val x = i * dx
                    val y = h - (v / maxV).coerceIn(0f, 1f) * h
                    if (i == 0) { line.moveTo(x, y); fill.moveTo(x, h); fill.lineTo(x, y) }
                    else { line.lineTo(x, y); fill.lineTo(x, y) }
                }
                fill.lineTo(w, h); fill.close()
                drawPath(fill, color = color.copy(alpha = 0.15f))
                drawPath(line, color = color, style = Stroke(width = 3f, cap = StrokeCap.Round))
            }
        }
    }
}
