// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/components/TransitionsSheet.kt
package com.varuna.rustify.ui.components

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongMix
import com.varuna.rustify.engine.Recipe
import com.varuna.rustify.engine.TransitionStyle
import com.varuna.rustify.player.GivenMixes
import com.varuna.rustify.player.HandMix
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.formatMinSec
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.RustifySwitch
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** How each song of a list goes into the next one: the ones made by hand, and a way to make them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransitionsSheet(name: String, load: suspend () -> List<FullTrack>, onDismiss: () -> Unit) {
    var songs by remember { mutableStateOf<List<FullTrack>?>(null) }
    var editing by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { songs = SongInsights.asked("songs of a list") { load() }.orEmpty().filter { it.id != null } }
    ModalBottomSheet(
        onDismissRequest = { if (editing != null) editing = null else onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // The waves are dragged; the sheet is not to come along.
        sheetGesturesEnabled = editing == null,
        containerColor = solid(0x1E), contentColor = Color.White,
    ) {
        val scroll = if (editing != null) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().then(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(Res.string.transitions), style = MaterialTheme.typography.titleMedium)
            val all = songs
            val at = editing
            when {
                all == null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
                at != null -> TransitionEditor(all, at) { editing = null }
                else -> {
                    Text(name, color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(Res.string.transitions_desc), color = Color.Gray, fontSize = 12.sp)
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        itemsIndexed(all.zipWithNext()) { i, (from, to) ->
                            val given = GivenMixes.of(from, to)
                            Row(Modifier.fillMaxWidth().clickable { editing = i }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(from.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                                    Text("→ ${to.name}", color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                                }
                                if (given != null) Text(
                                    "${clock(given.outMs)} · ${seconds(given.lengthMs)}", color = AccentColor, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransitionEditor(songs: List<FullTrack>, at: Int, onBack: () -> Unit) {
    val player = LocalPlayer.current
    val dir = LocalAppPlatform.current.filesDir
    val (from, to) = songs[at] to songs[at + 1]
    val heard by produceState<Pair<SongInsight?, SongInsight?>?>(null, at) {
        SongInsights.heard.collect { value = SongInsights.of(from.id.orEmpty()) to SongInsights.of(to.id.orEmpty()) }
    }
    var automatic by remember(at) { mutableStateOf<SongMix?>(null) }
    var hand by remember(at) { mutableStateOf<HandMix?>(null) }
    LaunchedEffect(at, heard) {
        val (a, b) = heard ?: return@LaunchedEffect
        automatic = SongInsights.worked(from, to)
        if (hand == null) hand = HandMix.of(
            GivenMixes.of(from, to) ?: automatic,
            a?.durationMs?.takeIf { it > 0 } ?: from.durationMs.toLong(), b?.durationMs?.takeIf { it > 0 } ?: to.durationMs.toLong(),
        )
    }
    val now = hand ?: return CircularProgressIndicator(Modifier.padding(24.dp))
    val (a, b) = heard ?: (null to null)
    fun keep(mix: SongMix?) {
        GivenMixes.set(dir, from, to, mix)
        player.transitionsChanged()
    }

    // Two ways of the same step, to hear one and the other. The second starts as a copy of the first.
    var other by remember(at) { mutableStateOf<HandMix?>(null) }
    var second by remember(at) { mutableStateOf(false) }
    fun listen() {
        val mix = hand?.mix ?: return
        keep(mix)
        // From far enough for the next song to be ready when its moment comes.
        player.loadPlaylist(songs, at, startPositionMs = (mix.outMs - LISTEN_FROM_MS).coerceAtLeast(0))
    }
    Text("${from.name} → ${to.name}", color = Color.LightGray, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.transitions_compare), modifier = Modifier.weight(1f))
        for (b in listOf(false, true)) FilterChip(second == b, {
            if (second != b) {
                val next = other ?: now
                other = now
                hand = next
                second = b
            }
        }, { Text(if (b) "B" else "A") })
    }
    Waves(now, a, b) { hand = it }
    if (a == null || b == null) Text(stringResource(Res.string.transitions_not_heard), color = Color.Gray, fontSize = 12.sp)
    Moved(stringResource(Res.string.transitions_out), clock(now.mix.outMs), { hand = now.leaveBeat(a, -1) }, { hand = now.leaveBeat(a, 1) })
    Moved(stringResource(Res.string.transitions_in), clock(now.mix.inMs), { hand = now.enterBeat(b, -1) }, { hand = now.enterBeat(b, 1) })
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(Res.string.transitions_length), modifier = Modifier.weight(1f))
        Text(seconds(now.mix.lengthMs), color = AccentColor)
    }
    Slider(
        now.mix.lengthMs / 1000f, { hand = now.lasting((it * 2).roundToInt() * 500L) },
        valueRange = HandMix.SHORTEST_MS / 1000f..HandMix.LONGEST_MS / 1000f,
    )
    automatic?.rate?.takeIf { it != 1f }?.let { rate ->
        val on = now.mix.rate != 1f
        Row(Modifier.fillMaxWidth().clickable { hand = now.atRate(if (on) 1f else rate) }, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.transitions_tempo), modifier = Modifier.weight(1f))
            Switch(on, { hand = now.atRate(if (it) rate else 1f) }, colors = RustifySwitch.colors())
        }
    }
    val recipe = now.mix.how ?: TransitionStyle.of(LocalAppPlatform.current.prefs()).recipe
    RecipeEditor(recipe) { hand = now.like(it) }
    FlowRow(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(::listen) { Text(stringResource(Res.string.transitions_listen)) }
        Button({ keep(now.mix); onBack() }) { Text(if (other == null) stringResource(Res.string.lyrics_time_save) else stringResource(Res.string.transitions_keep, if (second) "B" else "A")) }
        TextButton({ keep(null); onBack() }) { Text(stringResource(Res.string.transitions_auto)) }
    }
}

/** A style by its name, or each of its pieces apart. */
@Composable
private fun RecipeEditor(recipe: Recipe, onChange: (Recipe) -> Unit) {
    var pieces by remember { mutableStateOf(false) }
    Pick(Res.string.transition_style, TransitionStyle.entries.map { it.recipe to it.title }, recipe, onChange)
    TextButton({ pieces = !pieces }) { Text(stringResource(Res.string.transition_pieces)) }
    if (!pieces) return
    Pick(
        Res.string.transition_volume,
        listOf(
            Recipe.Volume.THROUGH to Res.string.transition_through, Recipe.Volume.CROSS to Res.string.transition_cross,
            Recipe.Volume.LINGER to Res.string.transition_linger, Recipe.Volume.CUT to Res.string.transition_cut,
        ), recipe.volume,
    ) { onChange(recipe.copy(volume = it)) }
    Pick(
        Res.string.transition_filter,
        listOf(
            Recipe.Sweep.NONE to Res.string.transition_none, Recipe.Sweep.RISE to Res.string.transition_rise,
            Recipe.Sweep.SINK to Res.string.transition_sink, Recipe.Sweep.OPEN to Res.string.transition_open,
        ), recipe.sweep,
    ) { onChange(recipe.copy(sweep = it)) }
    Pick(
        Res.string.transition_tail,
        listOf(Recipe.Tail.NONE to Res.string.transition_none, Recipe.Tail.ECHO to Res.string.transition_echo, Recipe.Tail.ROOM to Res.string.transition_room),
        recipe.tail,
    ) { onChange(recipe.copy(tail = it)) }
    Pick(
        Res.string.transition_trick,
        listOf(Recipe.Trick.NONE to Res.string.transition_none, Recipe.Trick.BRAKE to Res.string.transition_brake, Recipe.Trick.LOOP to Res.string.transition_loop),
        recipe.trick,
    ) { onChange(recipe.copy(trick = it)) }
    val swap = recipe.bass == Recipe.Bass.SWAP
    fun bass(on: Boolean) = onChange(recipe.copy(bass = if (on) Recipe.Bass.SWAP else Recipe.Bass.BOTH))
    Row(Modifier.fillMaxWidth().clickable { bass(!swap) }, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(Res.string.transition_bass), modifier = Modifier.weight(1f))
        Switch(swap, { bass(it) }, colors = RustifySwitch.colors())
    }
}

@Composable
private fun <T> Pick(title: StringResource, options: List<Pair<T, StringResource>>, chosen: T, onChange: (T) -> Unit) {
    Text(stringResource(title), color = Color.LightGray, fontSize = 13.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, name) in options) FilterChip(value == chosen, { onChange(value) }, { Text(stringResource(name)) })
    }
}

val TransitionStyle.title: StringResource
    get() = when (this) {
        TransitionStyle.SMOOTH -> Res.string.transition_smooth
        TransitionStyle.CROSS -> Res.string.transition_cross
        TransitionStyle.RISE -> Res.string.transition_rise
        TransitionStyle.SINK -> Res.string.transition_sink
        TransitionStyle.OPEN -> Res.string.transition_open
        TransitionStyle.ECHO -> Res.string.transition_echo
        TransitionStyle.ROOM -> Res.string.transition_room
        TransitionStyle.BRAKE -> Res.string.transition_brake
        TransitionStyle.LOOP -> Res.string.transition_loop
    }

@Composable
private fun Moved(label: String, at: String, back: () -> Unit, on: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        IconButton(back) { Icon(Icons.Default.Remove, "−") }
        Text(at, color = AccentColor)
        IconButton(on) { Icon(Icons.Default.Add, "+") }
    }
}

/** The end of one over the start of the other, as they will sound. Each half is dragged: its song moves under the line. */
@Composable
private fun Waves(hand: HandMix, from: SongInsight?, to: SongInsight?, onChange: (HandMix) -> Unit) {
    val latest by rememberUpdatedState(hand)
    val change by rememberUpdatedState(onChange)
    val beats by rememberUpdatedState(from to to)
    val accent = AccentColor
    Canvas(
        Modifier.fillMaxWidth().height(150.dp).clip(rounded(8.dp)).background(tone(0x12)).pointerInput(Unit) {
            var first = true
            var place = 0f
            detectHorizontalDragGestures(
                onDragStart = { first = it.y < size.height / 2; place = (if (first) latest.mix.outMs else latest.mix.inMs).toFloat() },
                onDragEnd = {
                    val (a, b) = beats
                    change(if (first) latest.leaveAt(HandMix.onBeat(latest.mix.outMs, a)) else latest.enterAt(HandMix.onBeat(latest.mix.inMs, b)))
                },
            ) { event, dx ->
                event.consume()
                place -= dx * (BEFORE_MS + AFTER_MS) / size.width
                change(if (first) latest.leaveAt(place.roundToLong()) else latest.enterAt(place.roundToLong()))
            }
        }
    ) {
        val mix = hand.mix
        val line = size.width * BEFORE_MS / (BEFORE_MS + AFTER_MS)
        val end = line + size.width * mix.lengthMs / (BEFORE_MS + AFTER_MS)
        drawRect(accent.copy(alpha = 0.14f), Offset(line, 0f), Size(end - line, size.height))
        val step = 3.dp.toPx()
        val half = size.height / 2
        fun wave(heard: SongInsight?, anchor: Long, rate: Float, top: Float, loud: (Float) -> Float, colour: Color) {
            val wave = heard?.wave?.takeIf { it.isNotEmpty() } ?: return
            var x = 0f
            while (x < size.width) {
                val ms = anchor + ((x - line) / size.width * (BEFORE_MS + AFTER_MS) * (if (x > line) rate else 1f)).toLong()
                val i = if (heard.durationMs > 0 && ms >= 0) (ms * wave.size / heard.durationMs).toInt() else -1
                val tall = wave.getOrElse(i) { 0 } / 255f * (half - 12.dp.toPx())
                val at = loud(((x - line) / (end - line)).coerceIn(0f, 1f))
                if (tall > 0) drawLine(colour.copy(alpha = 0.2f + 0.8f * at), Offset(x, top + half / 2 - tall / 2), Offset(x, top + half / 2 + tall / 2), step * 0.6f)
                x += step
            }
        }
        wave(from, mix.outMs, mix.rate, 0f, { 1 - it }, Color.White)
        wave(to, mix.inMs, 1f, half, { it }, accent)
        drawLine(accent, Offset(line, 0f), Offset(line, size.height), 1.5.dp.toPx())
        drawLine(accent.copy(alpha = 0.5f), Offset(end, 0f), Offset(end, size.height), 1.dp.toPx())
        drawLine(Color.Gray.copy(alpha = 0.3f), Offset(0f, half), Offset(size.width, half), 1.dp.toPx())
    }
}

private const val BEFORE_MS = 12_000L
private const val AFTER_MS = 34_000L
private const val LISTEN_FROM_MS = 12_000L

private fun clock(ms: Long): String = formatMinSec(ms / 60_000, ms / 1000 % 60) + "." + ms / 100 % 10
private fun seconds(ms: Long): String = "${ms / 1000}.${abs(ms / 100 % 10)} s"
