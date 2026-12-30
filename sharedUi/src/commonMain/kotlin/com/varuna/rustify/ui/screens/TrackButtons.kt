package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.player.shownState
import com.varuna.rustify.engine.SceneKind
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.formatMinSec
import com.varuna.rustify.ui.formatTemplate
import com.varuna.rustify.ui.formatTrimmed
import com.varuna.rustify.ui.toast

/**
 * The sleep timer (4.4): a moon in the track screen's header, a menu of durations, and the minutes
 * left beside it while one runs. The fading and pausing live in [PlayerController.setSleepTimer].
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SleepTimerButton(audioPlayerService: PlayerController) {
    val endsAt by audioPlayerService.sleepTimer.collectAsState()
    val songsLeft by audioPlayerService.sleepTracks.collectAsState()
    var open by remember { mutableStateOf(false) }
    // Ticks the label down once a minute is enough; it reads the flow's deadline each time.
    var now by remember { mutableStateOf(currentTimeMillis()) }
    LaunchedEffect(endsAt) {
        while (endsAt != null) {
            now = currentTimeMillis()
            kotlinx.coroutines.delay(15_000)
        }
    }
    var picking by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    if (picking) {
        val picker = androidx.compose.material3.rememberTimePickerState(0, 0, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = false }, containerColor = solid(0x1E),
            text = { androidx.compose.material3.TimeInput(picker) },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    scope.launch {
                        val at = com.varuna.rustify.bridge.CoreRequests.alarmNext(com.varuna.rustify.util.deviceZoneOffsetsJson(), picker.hour * 60 + picker.minute, 0)
                        audioPlayerService.setSleepTimer(((at - currentTimeMillis() + 30_000) / 60_000).toInt().coerceAtLeast(1))
                    }
                }) { Text(stringResource(Res.string.ok), color = AccentColor) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(Res.string.cancel), color = Color.Gray) } },
        )
    }
    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val active = endsAt != null
            val left = endsAt?.takeIf { it > 0 }?.let { ((it - now) / 60_000 + 1).coerceAtLeast(1) }
            if (left != null) Text("${left}m", color = AccentColor, fontSize = 12.sp)
            else if (songsLeft > 1) Text("${songsLeft}♪", color = AccentColor, fontSize = 12.sp)
            IconButton(onClick = { open = true }) {
                Icon(
                    androidx.compose.material.icons.Icons.Default.Bedtime,
                    contentDescription = stringResource(Res.string.sleep_timer),
                    tint = if (active) AccentColor else Color.White
                )
            }
        }
        androidx.compose.material3.DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = solid(0x1E)
        ) {
            val options = listOf(15, 30, 45, 60).map { m -> stringResource(Res.string.sleep_timer_minutes, m) to m } +
                listOf(stringResource(Res.string.sleep_timer_track_end) to PlayerController.SLEEP_MINUTES_TRACK_END)
            val songOptions = listOf(2, 3, 5)
            options.forEach { (label, minutes) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(label, color = Color.White) },
                    onClick = { audioPlayerService.setSleepTimer(minutes); open = false }
                )
            }
            songOptions.forEach { songs ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(Res.string.sleep_timer_songs, songs), color = Color.White) },
                    onClick = { audioPlayerService.setSleepAfterTracks(songs); open = false }
                )
            }
            androidx.compose.material3.DropdownMenuItem(
                text = { Text(stringResource(Res.string.sleep_timer_at), color = Color.White) },
                onClick = { open = false; picking = true }
            )
            if (endsAt != null) {
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(Res.string.sleep_timer_off), color = Color(0xFFE57373)) },
                    onClick = { audioPlayerService.setSleepTimer(0); open = false }
                )
            }
        }
    }
}

/**
 * A-B repeat (4.10): "A-B" in grey, "A…" once A is marked, "A-B" in green while it loops. The
 * cycling lives in [com.varuna.rustify.player.AbRepeat]; the loop in the service.
 */
@Composable
internal fun AbRepeatButton(audioPlayerService: PlayerController) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val ab by audioPlayerService.abRepeat.collectAsState()
    // A repeat icon with the loop's state beside it: "A-B" alone read as left/right channels (5.0.1).
    val badge = when {
        ab.isLooping -> "A-B"
        ab.a != null -> "A"
        else -> null
    }
    val description = stringResource(
        when {
            ab.isLooping -> Res.string.ab_repeat_clear
            ab.a != null -> Res.string.ab_repeat_set_b
            else -> Res.string.ab_repeat_set_a
        }
    )
    val markedA = stringResource(Res.string.ab_repeat_marked_a)
    val looping = stringResource(Res.string.ab_repeat_looping)
    val cleared = stringResource(Res.string.ab_repeat_cleared)
    fun mmss(ms: Long) = formatMinSec(ms / 60_000, (ms / 1000) % 60)
    IconButton(
        onClick = {
            audioPlayerService.pressAbRepeat()
            // Say what the press did: the jump back to A when the loop starts is the loop working,
            // and without a word it looked like the song stumbling.
            val now = audioPlayerService.abRepeat.value
            val text = when {
                now.isLooping -> formatTemplate(looping, mmss(now.a ?: 0), mmss(now.b ?: 0))
                now.a != null -> formatTemplate(markedA, mmss(now.a ?: 0))
                else -> cleared
            }
            platform.toast(text)
        },
        modifier = Modifier.semantics { contentDescription = description }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Repeat,
                contentDescription = null,
                tint = if (ab.a != null) AccentColor else Color.White,
                modifier = Modifier.size(20.dp)
            )
            if (badge != null) {
                Text(badge, color = AccentColor, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Speed and pitch (4.9): a gauge beside the sleep timer, showing the speed when it is not 1×. The
 * values live in [com.varuna.rustify.player.PlaybackSpeed]; applying them is the service's.
 */
@Composable
internal fun SpeedButton(audioPlayerService: PlayerController) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val ps = com.varuna.rustify.player.PlaybackSpeed
    var open by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(ps.speed(platform.prefs())) }
    var semitones by remember { mutableStateOf(ps.semitones(platform.prefs())) }
    var reverb by remember { mutableStateOf(ps.reverb(platform.prefs())) }
    var scene by remember { mutableStateOf(ps.scene(platform.prefs())) }
    fun apply() {
        ps.set(platform.prefs(), speed, semitones)
        ps.setReverb(platform.prefs(), reverb)
        ps.setScene(platform.prefs(), scene)
        audioPlayerService.applyPlaybackSpeed()
    }
    val changed = !ps.isDefault(speed, semitones) || reverb > 0 || scene != SceneKind.NONE
    // Where the player has no speed (the desktop's engine, until it does), the button stays and says
    // so, as the screen does for what this platform lacks, instead of saving a speed nothing applies.
    val supported = audioPlayerService.can(com.varuna.rustify.player.PlayerFeature.SPEED)
    val notHere = stringResource(Res.string.feature_not_on_platform)
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (supported && ps.snap(speed) != 1f) Text("${formatSpeed(ps.snap(speed))}×", color = AccentColor, fontSize = 12.sp)
        IconButton(onClick = {
            if (supported) {
                // A song or a programme may have brought its own since the last time.
                speed = ps.speed(platform.prefs())
                semitones = ps.semitones(platform.prefs())
                scene = ps.scene(platform.prefs())
                open = true
            } else platform.toast(notHere)
        }) {
            Icon(
                Icons.Default.Speed,
                contentDescription = stringResource(Res.string.playback_speed),
                tint = when {
                    !supported -> Color.White.copy(alpha = 0.35f)
                    changed -> AccentColor
                    else -> Color.White
                }
            )
        }
    }
    if (open) {
        val playing by audioPlayerService.shownState()
        val show = com.varuna.rustify.player.ClearVoice.showOf(playing.currentTrack)
        val clear by com.varuna.rustify.player.ClearVoice.shows.collectAsState()
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { open = false },
            containerColor = solid(0x1E),
            title = { Text(stringResource(Res.string.playback_speed), color = Color.White) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (show != null) SettingSwitchRow(stringResource(Res.string.clear_voice), stringResource(Res.string.clear_voice_what, show), show in clear) {
                        com.varuna.rustify.player.ClearVoice.toggle(platform.prefs(), show)
                        scene = if (it) SceneKind.SPEECH else SceneKind.NONE
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            com.varuna.rustify.player.PlaybackSpeed.Mood.SLOWED to Res.string.mood_slowed,
                            com.varuna.rustify.player.PlaybackSpeed.Mood.NIGHTCORE to Res.string.mood_nightcore,
                            com.varuna.rustify.player.PlaybackSpeed.Mood.HALL to Res.string.mood_hall,
                        ).forEach { (mood, name) ->
                            val on = ps.snap(speed) == mood.speed && semitones == mood.semitones && reverb == mood.reverb
                            androidx.compose.material3.FilterChip(
                                selected = on,
                                onClick = {
                                    speed = if (on) 1f else mood.speed
                                    semitones = if (on) 0 else mood.semitones
                                    reverb = if (on) 0 else mood.reverb
                                    apply()
                                },
                                label = { Text(stringResource(name)) }
                            )
                        }
                    }
                    Text(stringResource(Res.string.sound_scene), color = Color.White)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            SceneKind.UNDERWATER to Res.string.sound_scene_underwater,
                            SceneKind.PHONE to Res.string.sound_scene_phone,
                            SceneKind.LOFI to Res.string.sound_scene_lofi,
                            SceneKind.ECHO to Res.string.sound_scene_echo,
                            SceneKind.CHORUS to Res.string.sound_scene_chorus,
                        ).forEach { (kind, name) ->
                            androidx.compose.material3.FilterChip(
                                selected = scene == kind,
                                onClick = { scene = if (scene == kind) SceneKind.NONE else kind; apply() },
                                label = { Text(stringResource(name)) }
                            )
                        }
                    }
                    Text(stringResource(Res.string.playback_speed_value, formatSpeed(ps.snap(speed))), color = Color.White)
                    androidx.compose.material3.Slider(
                        value = speed,
                        onValueChange = { speed = ps.step(it) },
                        onValueChangeFinished = { apply() },
                        valueRange = ps.MIN_SPEED..ps.MAX_SPEED,
                        steps = ((ps.MAX_SPEED - ps.MIN_SPEED) / ps.SPEED_STEP).toInt() - 1
                    )
                    Text(
                        stringResource(Res.string.playback_pitch_value, if (semitones > 0) "+$semitones" else "$semitones"),
                        color = Color.White
                    )
                    androidx.compose.material3.Slider(
                        value = semitones.toFloat(),
                        onValueChange = { semitones = it.toInt() },
                        onValueChangeFinished = { apply() },
                        valueRange = -ps.MAX_SEMITONES.toFloat()..ps.MAX_SEMITONES.toFloat(),
                        steps = ps.MAX_SEMITONES * 2 - 1
                    )
                    Text(stringResource(Res.string.playback_reverb_value, reverb), color = Color.White)
                    androidx.compose.material3.Slider(
                        value = reverb.toFloat(),
                        onValueChange = { reverb = it.roundToInt() },
                        onValueChangeFinished = { apply() },
                        valueRange = 0f..100f
                    )
                    Text(stringResource(Res.string.playback_speed_desc), color = Color.Gray, fontSize = 12.sp)
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { open = false }) {
                    Text(stringResource(Res.string.settings_close), color = AccentColor)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    enabled = changed,
                    onClick = { speed = 1f; semitones = 0; reverb = 0; scene = SceneKind.NONE; apply() }
                ) { Text(stringResource(Res.string.playback_speed_reset)) }
            }
        )
    }
}

/** 1.25 → "1.25", 1.5 → "1.5", 2 → "2". */
internal fun formatSpeed(speed: Float): String =
    formatTrimmed(speed.toDouble(), 2)
