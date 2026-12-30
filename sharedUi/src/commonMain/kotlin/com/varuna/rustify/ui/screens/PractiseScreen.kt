// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/PractiseScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongPartKind
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.player.Karaoke
import com.varuna.rustify.player.PlaybackSpeed
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.PlayerFeature
import com.varuna.rustify.player.rememberSongInsight
import com.varuna.rustify.player.shownState
import com.varuna.rustify.studio.*
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.components.AppMenu
import com.varuna.rustify.ui.components.AppMenuItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.util.LatestWrite
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** How each song is played, by whoever practises: read once, kept in the app's folder. */
object MySongNotes {
    private var notes: SongNotes? = null

    fun of(platform: AppPlatform): SongNotes = notes ?: run {
        val file = platform.filesDir.child("song_notes.json")
        var latest = ""
        val writing = LatestWrite(CoroutineScope(SupervisorJob() + Dispatchers.IO), "song notes") { file.writeTextAtomically(latest) }
        SongNotes(file.readTextOrNull()) { latest = it; writing.save() }.also { notes = it }
    }
}

/** What the metronome and the diagrams were left at. */
private class PractiseSettings(private val prefs: KeyValueStore) {
    var instrument by mutableStateOf(runCatching { Instrument.valueOf(prefs.getString("practise_instrument") ?: "") }.getOrDefault(Instrument.GUITAR))
    var clicks by mutableStateOf(false)
    var level by mutableFloatStateOf(prefs.getFloat("practise_clicks", 0.6f))
    var dance by mutableStateOf(prefs.getBoolean("practise_dance", false))
    var countIn by mutableStateOf(prefs.getBoolean("practise_count_in", false))
    var faster by mutableStateOf(false)

    fun keep() {
        prefs.putString("practise_instrument", instrument.name)
        prefs.putFloat("practise_clicks", level)
        prefs.putBoolean("practise_dance", dance)
        prefs.putBoolean("practise_count_in", countIn)
    }
}

/** The song playing on a stand: its chords by bars, how to press them, and what helps to learn it. */
@Composable
fun PractiseScreen(player: PlayerController, onTuner: () -> Unit, onBack: () -> Unit) =
    Practising(player, rememberSongInsight(player.shownState().value.currentTrack?.id), onTuner, onBack)

@Composable
internal fun Practising(player: PlayerController, insight: SongInsight?, onTuner: () -> Unit, onBack: () -> Unit) {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val st by player.shownState()
    val track = st.currentTrack
    val id = track?.id
    val notes = remember { MySongNotes.of(platform) }
    val note = notes.all.collectAsState().value[id] ?: SongNote()
    val settings = remember { PractiseSettings(prefs) }
    val ab by player.abRepeat.collectAsState()
    var speed by remember { mutableFloatStateOf(PlaybackSpeed.speed(prefs)) }
    var key by remember { mutableIntStateOf(PlaybackSpeed.semitones(prefs)) }

    fun sound(newSpeed: Float, newKey: Int) {
        speed = PlaybackSpeed.snap(newSpeed)
        key = newKey.coerceIn(-PlaybackSpeed.MAX_SEMITONES, PlaybackSpeed.MAX_SEMITONES)
        PlaybackSpeed.set(prefs, speed, key)
        player.applyPlaybackSpeed()
    }
    fun change(newSpeed: Float, newKey: Int) {
        sound(newSpeed, newKey)
        if (id != null) notes.change(id) { it.copy(speed = speed, semitones = key) }
    }

    // The song as it was left the last time it was practised, and the next one as it is.
    val asItWas = remember { PlaybackSpeed.speed(prefs) to PlaybackSpeed.semitones(prefs) }
    LaunchedEffect(id) { if (id != null) notes.of(id).let { if (it.speed != speed || it.semitones != key) sound(it.speed, it.semitones) } }
    DisposableEffect(Unit) {
        onDispose {
            settings.keep()
            Clicks.now.value = null
            if (Karaoke.apart.value == Karaoke.Apart.PARTS) Karaoke.turn(Karaoke.Apart.NOTHING)
            if (asItWas != speed to key) sound(asItWas.first, asItWas.second)
        }
    }
    LaunchedEffect(id, insight, settings.clicks, settings.level, settings.dance) {
        Clicks.now.value = if (!settings.clicks || id == null || insight == null) null
        else Clicks.of(insight, settings.level, settings.dance)?.let { id to it }
    }
    // Each time round the loop, a little faster.
    LaunchedEffect(ab, settings.faster) {
        val from = ab.a ?: return@LaunchedEffect
        if (!settings.faster || !ab.isLooping) return@LaunchedEffect
        val faster = Faster()
        player.state.collect { now -> faster.heard(now.positionMs, from, speed)?.let { sound(it, key) } }
    }

    val shown = key - note.capo
    val bars = remember(insight, shown) { insight?.chart(shown).orEmpty() }
    val now = bars.indexOfLast { it.startMs <= st.positionMs + 60 }
    var looping by remember(id) { mutableStateOf<LoopStep?>(null) }
    fun endOf(bar: Int) = bars.getOrNull(bar + 1)?.startMs ?: insight?.durationMs?.takeIf { it > 0 } ?: st.durationMs
    fun tapped(bar: Int) = when (val step = looping) {
        null -> player.seekTo(bars[bar].startMs)
        LoopStep.From -> looping = LoopStep.To(bar)
        is LoopStep.To -> {
            val (first, last) = minOf(step.from, bar) to maxOf(step.from, bar)
            player.setAbRepeat(bars[first].startMs, endOf(last))
            player.seekTo(bars[first].startMs)
            looping = null
        }
    }
    fun startOver() {
        val a = ab.a?.takeIf { ab.isLooping } ?: 0L
        if (settings.countIn && id != null && insight != null && bars.size > 1) {
            // The bar before it, with only the clicks.
            val first = bars.indexOfFirst { it.startMs >= a - 60 }.coerceAtLeast(1)
            Clicks.of(insight, settings.level, settings.dance, silentUntil = bars[first].startMs)?.let { Clicks.now.value = id to it }
            player.seekTo(bars[first - 1].startMs)
        } else {
            player.seekTo(a)
        }
        player.play()
    }

    // The keys of a keyboard or of a pedal that turns pages: four bars forward or back.
    fun bars(by: Int) { if (bars.isNotEmpty()) player.seekTo(bars[(now.coerceAtLeast(0) + by).coerceIn(bars.indices)].startMs) }
    fun pressed(key: Key): Boolean {
        when (key) {
            Key.PageDown, Key.DirectionRight, Key.DirectionDown -> bars(4)
            Key.PageUp, Key.DirectionLeft, Key.DirectionUp -> bars(-4)
            Key.Spacebar, Key.Enter, Key.NumPadEnter -> player.togglePlayPause()
            Key.MoveHome, Key.R -> startOver()
            Key.L -> if (ab.isLooping) player.setAbRepeat(null, null) else looping = if (looping == null) LoopStep.From else null
            Key.M -> settings.clicks = !settings.clicks
            else -> return false
        }
        return true
    }
    val keys = remember { FocusRequester() }
    LaunchedEffect(Unit) { keys.requestFocus() }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(PageBackground)
            .onKeyEvent { it.type == KeyEventType.KeyDown && pressed(it.key) }.focusRequester(keys).focusTarget(),
    ) {
        val wide = maxWidth > 840.dp
        val head = @Composable {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.settings_back), tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(track?.name ?: stringResource(Res.string.practise), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track?.artists?.joinToString(", ") { it.name }.orEmpty(), color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (track != null) Repertoire(track, note, notes, player)
                IconButton(onClick = onTuner) { Icon(Icons.Default.GraphicEq, stringResource(Res.string.tuner), tint = Color.White) }
                if (insight != null && track != null) ExportSong(track.name, track.artists.joinToString(", ") { it.name }, id!!, insight, note.capo, key)
            }
        }
        val stand = @Composable { modifier: Modifier ->
            when {
                track == null || id == null || TrackRef.isStream(id) -> Said(stringResource(Res.string.practise_nothing), modifier)
                insight == null || insight.told -> Said(stringResource(Res.string.practise_listening), modifier)
                bars.isEmpty() -> Said(stringResource(Res.string.practise_no_beat), modifier)
                else -> Stand(bars, insight?.spelling(shown) ?: Chord.NOTES, now, ab.a.takeIf { ab.isLooping }, ab.b, st.isPlaying, ::tapped, modifier)
            }
        }
        val tools = @Composable {
            if (insight != null && bars.isNotEmpty()) Fingers(insight, bars, now, st.positionMs, shown, settings)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = player::skipToPrevious) { Icon(Icons.Default.SkipPrevious, stringResource(Res.string.widget_previous), tint = Color.White) }
                IconButton(onClick = ::startOver) { Icon(Icons.Default.Replay, stringResource(Res.string.practise_start_over), tint = Color.White) }
                FilledIconButton(onClick = player::togglePlayPause, colors = IconButtonDefaults.filledIconButtonColors(AccentColor, Color.Black)) {
                    Icon(if (st.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, playPauseLabel(st.isPlaying))
                }
                IconButton(onClick = player::skipToNext) { Icon(Icons.Default.SkipNext, stringResource(Res.string.widget_next), tint = Color.White) }
                if (player.can(PlayerFeature.SPEED)) Stepper(stringResource(Res.string.practise_speed), "${(speed * 100).toInt()} %", { change(speed - PlaybackSpeed.SPEED_STEP, key) }, { change(speed + PlaybackSpeed.SPEED_STEP, key) })
            }
            if (player.can(PlayerFeature.SPEED)) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Stepper(stringResource(Res.string.practise_key), insight?.key?.let { Chord.of(it)?.up(key)?.name(insight.spelling(key)) } ?: signed(key), { change(speed, key - 1) }, { change(speed, key + 1) })
                Stepper(stringResource(Res.string.practise_capo), if (note.capo == 0) "–" else note.capo.toString(), { if (id != null) notes.change(id) { it.copy(capo = (it.capo - 1).coerceAtLeast(0)) } }, { if (id != null) notes.change(id) { it.copy(capo = (it.capo + 1).coerceAtMost(11)) } })
            }
            val easiest = remember(insight, key) { insight?.chordWeights()?.mapKeys { it.key.up(key) }?.takeIf { it.isNotEmpty() }?.let { Capo.best(it) } }
            if (id != null && easiest != null && easiest.fret != note.capo && settings.instrument == Instrument.GUITAR) {
                TextButton({ notes.change(id) { it.copy(capo = easiest.fret) } }) {
                    Text(if (easiest.fret == 0) stringResource(Res.string.practise_capo_none) else stringResource(Res.string.practise_capo_easiest, easiest.fret), color = AccentColor)
                }
            }
            if (id != null && bars.isNotEmpty()) Loops(player, ab.a, ab.b, ab.isLooping, looping, { looping = it }, note.loops, settings) { change -> notes.change(id, change) }
            if (insight != null && insight.beats.isNotEmpty()) Metronome(settings)
            Parts(prefs)
            if (id != null) OutlinedTextField(
                note.text, { text -> notes.change(id) { it.copy(text = text) } }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(Res.string.practise_notes)) }, minLines = 1, maxLines = 6,
            )
            Spacer(Modifier.height(96.dp))
        }
        if (wide) Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1.6f)) { head(); stand(Modifier.weight(1f).fillMaxWidth()) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { tools() }
        } else Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
            head()
            stand(Modifier.weight(0.9f).fillMaxWidth())
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { tools() }
        }
    }
}

private fun signed(n: Int) = if (n > 0) "+$n" else "$n"

/** Which bar of a loop is being asked for. */
private sealed interface LoopStep {
    data object From : LoopStep
    data class To(val from: Int) : LoopStep
}

@Composable
private fun Said(text: String, modifier: Modifier) = Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
    Text(text, color = Color.Gray, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

@Composable
private fun Stepper(name: String, value: String, less: () -> Unit, more: () -> Unit) = Column {
    Text(name, color = Color.Gray, fontSize = 12.sp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = less, Modifier.size(36.dp).semantics { contentDescription = "$name −" }) { Text("−", color = Color.White, fontSize = 20.sp) }
        Text(value, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.widthIn(min = 44.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        IconButton(onClick = more, Modifier.size(36.dp).semantics { contentDescription = "$name +" }) { Text("+", color = Color.White, fontSize = 20.sp) }
    }
}

internal fun SongPartKind.title(): StringResource = when (this) {
    SongPartKind.INTRO -> Res.string.part_intro
    SongPartKind.VERSE -> Res.string.part_verse
    SongPartKind.CHORUS -> Res.string.part_chorus
    SongPartKind.BRIDGE -> Res.string.part_bridge
    SongPartKind.OUTRO -> Res.string.part_outro
}

/** The bars, in rows of four or eight as on paper; the one that sounds is kept in sight. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Stand(bars: List<ChartBar>, notes: List<String>, now: Int, a: Long?, b: Long?, playing: Boolean, onBar: (Int) -> Unit, modifier: Modifier) = BoxWithConstraints(modifier) {
    val across = if (maxWidth > 720.dp) 8 else 4
    val grid = rememberLazyGridState()
    LaunchedEffect(now / across, playing) {
        if (!playing || now < 0 || grid.isScrollInProgress) return@LaunchedEffect
        grid.animateScrollToItem((now / across - 1).coerceAtLeast(0) * across)
    }
    LazyVerticalGrid(GridCells.Fixed(across), state = grid, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
        itemsIndexed(bars) { i, bar ->
            val looped = a != null && b != null && bar.startMs >= a - 60 && bar.startMs < b - 60
            Column(
                Modifier.clip(rounded(8.dp))
                    .background(if (i == now) AccentColor.copy(alpha = 0.35f) else tone(0x1E))
                    .border(1.dp, if (looped) AccentColor else Color.Transparent, rounded(8.dp))
                    .clickable { onBar(i) }.heightIn(min = 58.dp).padding(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Text(bar.part?.let { stringResource(it.title()) } ?: "${i + 1}", color = if (bar.part != null) AccentColor else Color.Gray, fontSize = 10.sp, maxLines = 1)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val names = bar.chords.map { it.second?.name(notes) ?: "–" }
                    // What does not fit in a line goes on to the next.
                    val size = when { names.size == 1 -> 20.sp; names.sumOf { it.length + 1 } <= 8 -> 15.sp; else -> 12.sp }
                    names.forEach { name -> Text(name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = size, maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}

/** How to press the chord that sounds and the one that comes. */
@Composable
private fun Fingers(insight: SongInsight, bars: List<ChartBar>, now: Int, positionMs: Long, moved: Int, settings: PractiseSettings) {
    val i = insight.chords.indexOfLast { it[0] <= positionMs }
    val sounding = insight.chords.getOrNull(i)?.let { Chord.of(it[1].toInt()) }?.up(moved)
    val next = insight.chords.drop(i + 1).firstNotNullOfOrNull { Chord.of(it[1].toInt()) }?.up(moved)
    val notes = insight.spelling(moved)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Instrument.entries.forEach { one ->
            FilterChip(settings.instrument == one, { settings.instrument = one; settings.keep() }, { Text(stringResource(one.title)) })
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        ChordDiagram(sounding ?: next, notes, settings.instrument, Modifier.height(130.dp).weight(1f, fill = false))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(Res.string.chord_next), color = Color.Gray, fontSize = 11.sp)
            ChordDiagram(next, notes, settings.instrument, Modifier.height(90.dp), faint = true)
        }
    }
}

@Composable
private fun Loops(
    player: PlayerController, a: Long?, b: Long?, on: Boolean, step: LoopStep?, setStep: (LoopStep?) -> Unit, saved: List<SavedLoop>,
    settings: PractiseSettings, change: ((SongNote) -> SongNote) -> Unit,
) {
    var naming by remember { mutableStateOf<String?>(null) }
    fun time(ms: Long) = formatMinSec(ms / 60_000, ms / 1000 % 60)
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(on || step != null, {
            when {
                step != null -> setStep(null)
                on -> player.setAbRepeat(null, null)
                else -> setStep(LoopStep.From)
            }
        }, { Text(if (on && a != null && b != null) "${time(a)} – ${time(b)}" else stringResource(Res.string.practise_loop)) }, leadingIcon = { Icon(Icons.Default.Repeat, null, Modifier.size(18.dp)) })
        if (on && a != null && b != null) {
            FilterChip(settings.faster, { settings.faster = !settings.faster }, { Text(stringResource(Res.string.practise_faster)) })
            if (saved.none { it.a == a && it.b == b }) TextButton({ naming = "${time(a)} – ${time(b)}" }) { Text(stringResource(Res.string.practise_loop_save), color = AccentColor) }
        }
        saved.forEach { loop ->
            InputChip(on && loop.a == a && loop.b == b, { player.setAbRepeat(loop.a, loop.b); player.seekTo(loop.a) }, { Text(loop.name) }, trailingIcon = {
                Icon(Icons.Default.Close, stringResource(Res.string.practise_loop_forget, loop.name), Modifier.size(16.dp).clickable { change { it.copy(loops = it.loops - loop) } })
            })
        }
    }
    if (step != null) Hint(stringResource(if (step is LoopStep.To) Res.string.practise_loop_to else Res.string.practise_loop_from))
    naming?.let { name ->
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text(stringResource(Res.string.practise_loop_save)) },
            text = { OutlinedTextField(name, { naming = it.take(40) }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && a != null && b != null, onClick = {
                    change { it.copy(loops = (it.loops + SavedLoop(name.trim(), a!!, b!!)).sortedBy(SavedLoop::a)) }
                    naming = null
                }) { Text(stringResource(Res.string.practise_loop_save), color = AccentColor) }
            },
            dismissButton = { TextButton({ naming = null }) { Text(stringResource(Res.string.common_cancel)) } },
        )
    }
}

@Composable
private fun Metronome(settings: PractiseSettings) {
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(settings.clicks, { settings.clicks = !settings.clicks }, { Text(stringResource(Res.string.practise_metronome)) }, leadingIcon = { Icon(Icons.Default.Timer, null, Modifier.size(18.dp)) })
        FilterChip(settings.countIn, { settings.countIn = !settings.countIn }, { Text(stringResource(Res.string.practise_count_in)) })
        if (settings.clicks) FilterChip(settings.dance, { settings.dance = !settings.dance }, { Text(stringResource(Res.string.practise_dance)) })
    }
    val metronome = stringResource(Res.string.practise_metronome)
    if (settings.clicks) Slider(settings.level, { settings.level = it }, Modifier.semantics { contentDescription = metronome }, valueRange = 0.1f..1f)
}

/** In the order of [Karaoke.Mix]. */
private val partNames = listOf(Res.string.part_drums, Res.string.part_bass, Res.string.part_others, Res.string.karaoke_voice)

/** Drums, bass, voice and the rest, each with its own level: silent, or alone. */
@Composable
private fun Parts(prefs: KeyValueStore) {
    val apart = Karaoke.apart.collectAsState().value == Karaoke.Apart.PARTS
    val state by Karaoke.state.collectAsState()
    val mix by Karaoke.mix.collectAsState()
    FilterChip(apart, { Karaoke.turn(if (apart) Karaoke.Apart.NOTHING else Karaoke.Apart.PARTS) }, { Text(stringResource(Res.string.practise_parts)) }, leadingIcon = { Icon(Icons.Default.Tune, null, Modifier.size(18.dp)) })
    if (!apart) return
    karaokeSaid(state)?.let { Text(it, color = Color.LightGray, fontSize = 12.sp) }
    (state as? Karaoke.State.Working)?.let { LinearProgressIndicator({ it.part }, Modifier.fillMaxWidth(), color = AccentColor) }
    if (state != Karaoke.State.Ready) return
    val levels = mix.levels
    fun set(change: (Int, Float) -> Float) {
        val new = levels.mapIndexed(change)
        Karaoke.setMix(prefs, Karaoke.Mix(new[0], new[1], new[2], new[3]))
    }
    partNames.forEachIndexed { i, name ->
        val alone = levels[i] > 0 && levels.indices.all { it == i || levels[it] == 0f }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(name), color = Color.White, fontSize = 13.sp, modifier = Modifier.width(76.dp), maxLines = 1)
            Slider(levels[i], { v -> set { j, was -> if (j == i) v else was } }, Modifier.weight(1f))
            val title = stringResource(name)
            val solo = stringResource(Res.string.part_alone, title)
            val mute = stringResource(Res.string.part_silent, title)
            IconButton({ set { j, was -> if (j == i) (if (was > 0f) 0f else 1f) else was } }) {
                Icon(if (levels[i] > 0f) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, mute, tint = if (levels[i] > 0f) Color.White else Color.Gray)
            }
            IconButton({ set { j, _ -> if (alone || j == i) 1f else 0f } }) { Icon(Icons.Default.Headphones, solo, tint = if (alone) AccentColor else Color.Gray) }
        }
    }
}

/** The songs being practised, each as it is played: this one goes among them, and any of them opens with the rest behind. */
@Composable
private fun Repertoire(track: FullTrack, note: SongNote, notes: SongNotes, player: PlayerController) {
    val id = track.id ?: return
    val all by notes.all.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) {
            Icon(if (note.track != null) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, stringResource(Res.string.practise_repertoire), tint = if (note.track != null) AccentColor else Color.White)
        }
        AppMenu(open, { open = false }) {
            AppMenuItem(stringResource(if (note.track == null) Res.string.practise_repertoire_add else Res.string.practise_repertoire_remove)) {
                notes.change(id) { it.copy(track = if (it.track == null) track else null) }
                open = false
            }
            val songs = all.values.filter { it.track != null }.sortedBy { it.track!!.name.lowercase() }
            songs.forEachIndexed { i, one ->
                val how = listOfNotNull(
                    one.semitones.takeIf { it != 0 }?.let(::signed), one.capo.takeIf { it != 0 }?.let { stringResource(Res.string.practise_capo) + " $it" },
                    one.speed.takeIf { it != 1f }?.let { "${(it * 100).toInt()} %" },
                )
                AppMenuItem((listOf(one.track!!.name) + how).joinToString(" · "), chosen = one.track!!.id == id) {
                    player.loadPlaylist(songs.map { it.track!! }, i)
                    open = false
                }
            }
        }
    }
}

/** The song on paper: ChordPro, and MIDI with its chords, bass and tempo. */
@Composable
private fun ExportSong(name: String, artist: String, id: String, insight: SongInsight, capo: Int, key: Int) {
    val platform = LocalAppPlatform.current
    val lyrics = LocalAppServices.current.lyrics
    val scope = rememberCoroutineScope()
    val done = stringResource(Res.string.practise_exported)
    val failed = stringResource(Res.string.practise_export_failed)
    val saved: (Result<Unit>?) -> Unit = { r -> r?.onSuccess { platform.toast(done) }?.onFailure { platform.toast(failed) } }
    val text = rememberSaveFile("text/plain", saved)
    val midi = rememberSaveFile("audio/midi", saved)
    var open by remember { mutableStateOf(false) }
    val flac = rememberSaveFile("audio/flac", saved)
    val apart = Karaoke.apart.collectAsState().value == Karaoke.Apart.PARTS && Karaoke.state.collectAsState().value == Karaoke.State.Ready
    val file = name.replace(Regex("""[\\/:*?"<>|]"""), "_").take(80)
    Box {
        IconButton({ open = true }) { Icon(Icons.Default.GetApp, stringResource(Res.string.practise_export), tint = Color.White) }
        AppMenu(open, { open = false }) {
            DropdownMenuItem({ Text("ChordPro") }, {
                open = false
                scope.launch {
                    val words = runCatching { lyrics.getLyrics(id, artist, name, (insight.durationMs / 1000).toInt()) }.getOrNull()?.synced.orEmpty()
                    text("$file.cho") { it.write(chordPro(name, artist, insight, words, key, capo).encodeToByteArray()) }
                }
            })
            DropdownMenuItem({ Text("MIDI") }, {
                open = false
                scope.launch {
                    val sung = com.varuna.rustify.player.SongInsights.asked("voiceLevels") { com.varuna.rustify.bridge.CoreRequests.voiceLevels(id) }
                    val bytes = MidiFile.write(name, insight, sung?.notes.orEmpty())
                    if (bytes == null) platform.toast(failed) else midi("$file.mid") { it.write(bytes) }
                }
            })
            if (apart) partNames.forEachIndexed { i, part ->
                val title = stringResource(part)
                DropdownMenuItem({ Text("FLAC: $title") }, {
                    open = false
                    flac("$file - $title.flac") { to ->
                        val alone = Karaoke.alone(id, i)
                        try { to.write(alone.readHeadBytes(Int.MAX_VALUE)) } finally { alone.deleteFile() }
                    }
                })
            }
        }
    }
}
