// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ListeningCalendar.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.ListeningDays
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.day_open
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

// One hue on a dark ground: the darkest is a little, the brightest a lot.
private val STEPS = listOf(0xFF2A2A2A, 0xFF0E4429, 0xFF006D32, 0xFF1A9A48, 0xFF39D353).map { Color(it) }

/** How much a day shines, 0 (nothing) to 4, against the days with music: [sorted] is theirs. */
internal fun step(minutes: Long, sorted: List<Long>): Int {
    if (minutes <= 0 || sorted.isEmpty()) return 0
    val below = sorted.count { it < minutes }
    return 1 + below * 4 / sorted.size
}

/** The last year in squares, a column a week, from Monday. */
@Composable
fun ListeningCalendar(days: ListeningDays) {
    val minutes = days.minutes
    val first = days.today - minutes.size + 1
    val heard = remember(minutes) { minutes.filter { it > 0 }.sorted() }
    // Rows above the first day in its week: 1970 began on a Thursday.
    val before = (first + 3).mod(7)
    val weeks = (before + minutes.size + 6) / 7
    val scroll = rememberScrollState()
    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    var picked by remember(minutes) { mutableIntStateOf(minutes.lastIndex) }
    val cell = 13.dp
    val cellPx = with(LocalDensity.current) { cell.toPx() }
    Card(colors = CardDefaults.cardColors(containerColor = solid(0x1E)), shape = rounded(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Canvas(
                Modifier.horizontalScroll(scroll).width(cell * weeks).height(cell * 7).pointerInput(minutes) {
                    detectTapGestures { at ->
                        val i = (at.x / cellPx).toInt() * 7 + (at.y / cellPx).toInt() - before
                        if (i in minutes.indices) picked = i
                    }
                }
            ) {
                val side = Size(cellPx * 0.82f, cellPx * 0.82f)
                val round = CornerRadius(cellPx * 0.18f)
                minutes.forEachIndexed { i, m ->
                    val corner = Offset((i + before) / 7 * cellPx, (i + before) % 7 * cellPx)
                    drawRoundRect(STEPS[step(m, heard).coerceAtMost(4)], corner, side, round)
                    if (i == picked) drawRoundRect(Color.White, corner, side, round, style = Stroke(cellPx * 0.1f))
                }
            }
            val day = Instant.fromEpochMilliseconds((first + picked) * 86_400_000).toString().take(10)
            val listened = minutes.getOrElse(picked) { 0 }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("$day · ${formatListened(listened * 60_000)}", color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.weight(1f))
                if (listened > 0) TextButton(onClick = { Overlays.day = first + picked }) {
                    Text(stringResource(Res.string.day_open), color = AccentColor, fontSize = 12.sp)
                }
            }
        }
    }
}
