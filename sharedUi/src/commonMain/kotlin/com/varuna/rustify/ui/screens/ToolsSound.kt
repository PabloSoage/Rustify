// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ToolsSound.kt
package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.Hummed
import com.varuna.rustify.engine.Hearing
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.WorkTimer
import com.varuna.rustify.player.shownState
import com.varuna.rustify.studio.Abx
import com.varuna.rustify.studio.AbxPair
import com.varuna.rustify.studio.Beats
import com.varuna.rustify.studio.BrainWave
import com.varuna.rustify.studio.NoiseKind
import com.varuna.rustify.studio.NoiseSound
import com.varuna.rustify.studio.Taken
import com.varuna.rustify.studio.Tuned
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt
import kotlin.random.Random

/** What sounds under the music: it goes on with its page closed. Main thread only. */
internal object Noise {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var telling: Job? = null

    var sound by mutableStateOf(NoiseSound())
        private set
    var level by mutableFloatStateOf(0.3f)
        private set
    var failed by mutableStateOf(false)
        private set

    fun set(services: AppServices, sound: NoiseSound = this.sound, level: Float = this.level) {
        this.sound = sound
        this.level = level
        telling?.cancel()
        telling = scope.launch {
            // A slider says it sixty times a second.
            delay(60)
            failed = try {
                services.noise(sound.takeIf { !it.isSilent }, level * level)
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Noise", "it does not sound", e)
                true
            }
        }
    }
}

private fun oneDecimal(x: Float): String = ((x * 10).roundToInt() / 10f).let { if (it == it.toInt().toFloat()) "${it.toInt()}" else "$it" }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.NoiseTool(player: PlayerController) {
    val services = LocalAppServices.current
    val sound = Noise.sound
    SettingsCard {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoiseKind.entries.forEach { kind ->
                val name = when (kind) {
                    NoiseKind.WHITE -> Res.string.noise_white
                    NoiseKind.PINK -> Res.string.noise_pink
                    NoiseKind.BROWN -> Res.string.noise_brown
                    NoiseKind.RAIN -> Res.string.noise_rain
                    NoiseKind.SEA -> Res.string.noise_sea
                }
                FilterChip(sound.noise == kind, { Noise.set(services, sound.copy(noise = kind.takeIf { it != sound.noise })) }, { Text(stringResource(name)) })
            }
        }
        SettingName(stringResource(Res.string.noise_level))
        Slider(Noise.level, { Noise.set(services, level = it) })
        if (Noise.failed) Text(stringResource(Res.string.common_something_wrong), color = Color(0xFFE57373), fontSize = 12.sp)
        if (!sound.isSilent) TextButton({ Noise.set(services, NoiseSound()) }) { Text(stringResource(Res.string.noise_stop), color = AccentColor) }
    }
    WorkAndRest(player)
    SettingsTitle(stringResource(Res.string.beats))
    SettingsCard {
        Hint(stringResource(Res.string.beats_desc))
        Spacer(Modifier.height(8.dp))
        val beats = sound.beats
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BrainWave.entries.forEach { wave ->
                val name = when (wave) {
                    BrainWave.DELTA -> Res.string.wave_delta
                    BrainWave.THETA -> Res.string.wave_theta
                    BrainWave.ALPHA -> Res.string.wave_alpha
                    BrainWave.SMR -> Res.string.wave_smr
                    BrainWave.BETA -> Res.string.wave_beta
                    BrainWave.GAMMA -> Res.string.wave_gamma
                }
                val on = beats != null && BrainWave.of(beats.beatHz) == wave
                FilterChip(on, { Noise.set(services, sound.copy(beats = if (on) null else wave.beats.copy(pulsed = beats?.pulsed == true))) }, {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text(stringResource(name))
                        Text("${wave.range} Hz", fontSize = 11.sp, color = Color.Gray)
                    }
                })
            }
        }
        if (beats != null) {
            fun change(new: Beats) = Noise.set(services, sound.copy(beats = new))
            val usual = stringResource(when (BrainWave.of(beats.beatHz)) {
                BrainWave.DELTA -> Res.string.wave_delta_what
                BrainWave.THETA -> Res.string.wave_theta_what
                BrainWave.ALPHA -> Res.string.wave_alpha_what
                BrainWave.SMR -> Res.string.wave_smr_what
                BrainWave.BETA -> Res.string.wave_beta_what
                BrainWave.GAMMA -> Res.string.wave_gamma_what
            })
            Hint(usual, Modifier.padding(vertical = 6.dp))
            SettingName(stringResource(Res.string.beats_beat, oneDecimal(beats.beatHz)))
            Slider(beats.beatHz, { change(beats.copy(beatHz = (it * 2).roundToInt() / 2f)) }, valueRange = 0.5f..45f)
            SettingName(stringResource(Res.string.beats_tone, oneDecimal(beats.carrierHz)))
            Slider(beats.carrierHz, { change(beats.copy(carrierHz = it.roundToInt().toFloat())) }, valueRange = 60f..500f)
            SettingSwitchRow(stringResource(Res.string.beats_pulsed), stringResource(Res.string.beats_pulsed_desc), beats.pulsed) { change(beats.copy(pulsed = it)) }
            val audio = services.audioSettings
            if (!beats.pulsed && (audio.stereo().let { it.mono || it.crossfeed })) Text(stringResource(Res.string.beats_undone), color = Color(0xFFFFB74D), fontSize = 12.sp)
        }
    }
}

/** [WorkTimer], which quiets the music and the noise in the rests, and brings back what it quieted. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.WorkAndRest(player: PlayerController) {
    val services = LocalAppServices.current
    val platform = LocalAppPlatform.current
    val toWork = stringResource(Res.string.work_again)
    val toRest = stringResource(Res.string.work_rest_now)
    SettingsTitle(stringResource(Res.string.work_title))
    SettingsCard {
        Hint(stringResource(Res.string.work_desc))
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WorkTimer.PLANS.forEach { plan ->
                val on = WorkTimer.plan == plan
                FilterChip(on, {
                    if (on) return@FilterChip WorkTimer.stop()
                    var quieted: NoiseSound? = null
                    var paused = false
                    WorkTimer.start(plan) { working ->
                        platform.toast(if (working) toWork else toRest, long = true)
                        if (working) {
                            quieted?.let { if (Noise.sound.isSilent) Noise.set(services, it) }
                            if (paused) player.play()
                        } else {
                            paused = player.state.value.isPlaying
                            if (paused) player.pause()
                            quieted = Noise.sound.takeIf { !it.isSilent }
                            if (quieted != null) Noise.set(services, NoiseSound())
                        }
                    }
                }, { Text("${plan.workMs / 60_000} + ${plan.restMs / 60_000} min") })
            }
        }
        WorkTimer.now?.let {
            val left = formatMinSec(it.leftMs / 60_000, it.leftMs / 1000 % 60)
            Text(stringResource(if (it.working) Res.string.work_left else Res.string.work_rest_left, left), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            TextButton({ WorkTimer.stop() }) { Text(stringResource(Res.string.work_stop), color = AccentColor) }
        }
    }
}

/** Pulses softer and softer in each ear, until the softest one that is heard. */
@Composable
internal fun ColumnScope.HearingTool(player: PlayerController) {
    val platform = LocalAppPlatform.current
    val audio = LocalAppServices.current.audioSettings
    var ears by remember { mutableStateOf(audio.ears()) }
    var running by remember { mutableStateOf(false) }
    /** Ear and pitch being tried, all of one ear's before the other's. */
    var at by remember { mutableIntStateOf(0) }
    var round by remember { mutableIntStateOf(0) }
    var steps by remember { mutableStateOf(Hearing.Steps()) }
    var failed by remember { mutableStateOf(false) }
    val found = remember { mutableStateListOf<Float>() }
    val before = remember { audio.ears() }

    fun give(new: List<List<Float>>?) {
        audio.setEars(new)
        ears = audio.ears()
    }
    // Left in the middle, what there was comes back.
    DisposableEffect(running) { onDispose { if (running) { player.endSample(); audio.setEars(before) } } }
    LaunchedEffect(running, at, round) {
        if (!running) return@LaunchedEffect
        try {
            delay(400L + Random.nextLong(900))
            val path = CoreRequests.toneFile(toolsFolder(platform), Hearing.HZ[at % Hearing.HZ.size], steps.level, at / Hearing.HZ.size)
            if (!player.playFile(path, 2_000)) failed = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Hearing", "no tone", e)
            failed = true
        }
    }
    fun answer(heard: Boolean) {
        steps.answer(heard)
        val softest = steps.found
        if (softest == null) { round++; return }
        found += softest
        if (found.size < Hearing.HZ.size * 2) {
            steps = Hearing.Steps()
            at++
        } else {
            running = false
            player.endSample()
            val n = Hearing.HZ.size
            give(Hearing.gains(found.take(n), found.drop(n)))
            if (ears == null) platform.toast(Res.string.hearing_even)
        }
    }

    SettingsCard {
        Hint(stringResource(Res.string.hearing_desc))
        Spacer(Modifier.height(10.dp))
        if (running) {
            LinearProgressIndicator({ found.size / (Hearing.HZ.size * 2f) }, Modifier.fillMaxWidth(), color = AccentColor)
            Text(
                stringResource(if (at < Hearing.HZ.size) Res.string.hearing_left else Res.string.hearing_right) + " · ${Hearing.HZ[at % Hearing.HZ.size]} Hz",
                Modifier.padding(vertical = 12.dp), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold,
            )
            if (failed) Text(stringResource(Res.string.common_something_wrong), color = Color(0xFFE57373), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ answer(true) }) { Text(stringResource(Res.string.hearing_heard)) }
                OutlinedButton({ answer(false) }) { Text(stringResource(Res.string.hearing_not)) }
            }
            TextButton({ round++ }) { Text(stringResource(Res.string.hearing_again), color = AccentColor) }
        } else {
            Button({
                audio.setEars(null)
                found.clear(); at = 0; steps = Hearing.Steps(); failed = false; running = true
            }) { Text(stringResource(Res.string.hearing_start)) }
        }
    }
    val now = ears
    if (!running && now != null) {
        SettingsTitle(stringResource(Res.string.hearing_result))
        SettingsCard {
            listOf(Res.string.hearing_left, Res.string.hearing_right).forEachIndexed { ear, name ->
                SettingName(stringResource(name))
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    now[ear].forEachIndexed { i, db ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(oneDecimal(db), color = Color.White, fontSize = 13.sp)
                            Text(Hearing.HZ[i].let { if (it >= 1_000) "${it / 1_000}k" else "$it" }, color = Color.Gray, fontSize = 11.sp)
                        }
                    }
                }
            }
            TextButton({ give(null) }) { Text(stringResource(Res.string.hearing_forget), color = AccentColor) }
        }
    }
}

/** Which of two is the third, sixteen times: whether a difference is heard, or only believed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.AbxTool(player: PlayerController) {
    val platform = LocalAppPlatform.current
    val state by player.shownState()
    val scope = rememberCoroutineScope()
    var take by remember { mutableStateOf(Taken.OVER_16K) }
    var pair by remember { mutableStateOf<AbxPair?>(null) }
    var making by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // Never said before the end: knowing how one goes is a hint.
    val answers = remember { mutableStateListOf<Boolean>() }
    var wholeIsA by remember { mutableStateOf(true) }
    var xIsA by remember { mutableStateOf(true) }
    var sounding by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) { onDispose { player.endSample() } }

    fun play(whole: Boolean) {
        val now = pair ?: return
        sounding?.cancel()
        sounding = scope.launch { if (!player.playFile(if (whole) now.whole else now.less, 8_000)) failed = true }
    }
    SettingsCard {
        Hint(stringResource(Res.string.abx_desc))
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Taken.entries.forEach { one ->
                val name = when (one) {
                    Taken.OVER_16K -> Res.string.abx_16k
                    Taken.OVER_11K -> Res.string.abx_11k
                    Taken.EIGHT_BITS -> Res.string.abx_8bits
                    Taken.QUIETER -> Res.string.abx_quieter
                    Taken.MONO -> Res.string.abx_mono
                }
                FilterChip(take == one, { take = one }, { Text(stringResource(name)) }, enabled = pair == null && !making)
            }
        }
        val song = state.currentTrack
        if (pair == null) {
            if (song == null) Hint(stringResource(Res.string.practise_nothing))
            else Button({
                making = true
                failed = false
                scope.launch {
                    pair = try {
                        val url = player.urlOf(song)
                        url?.let { SongInsights.ears.abx(toolsFolder(platform), it, state.positionMs, take) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("Abx", "not made", e)
                        null
                    }
                    failed = pair == null
                    making = false
                    answers.clear()
                    wholeIsA = Random.nextBoolean()
                    xIsA = Random.nextBoolean()
                }
            }, enabled = !making) { Text(stringResource(Res.string.abx_start, song.name), maxLines = 1) }
            if (making) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = AccentColor)
        }
        if (failed) Text(stringResource(Res.string.common_something_wrong), color = Color(0xFFE57373), fontSize = 12.sp)
    }
    if (pair != null) SettingsCard {
        if (answers.size < Abx.ROUNDS) {
            Text(stringResource(Res.string.abx_round, answers.size + 1, Abx.ROUNDS), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton({ play(wholeIsA) }) { Text("A") }
                OutlinedButton({ play(!wholeIsA) }) { Text("B") }
                Button({ play(xIsA == wholeIsA) }) { Text("X") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(true, false).forEach { a ->
                    TextButton({
                        answers += a == xIsA
                        xIsA = Random.nextBoolean()
                        sounding?.cancel()
                        player.endSample()
                    }) { Text(stringResource(Res.string.abx_is, if (a) "A" else "B"), color = AccentColor) }
                }
            }
        } else {
            val right = answers.count { it }
            val chance = Abx.byChance(right, answers.size)
            Text(stringResource(Res.string.abx_right, right, answers.size), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Hint(stringResource(if (chance < 0.05) Res.string.abx_heard else Res.string.abx_not_heard, oneDecimal((chance * 100).toFloat())))
        }
        TextButton({ player.endSample(); pair = null; answers.clear() }) { Text(stringResource(Res.string.abx_leave), color = Color.Gray) }
    }
}

private const val HUM_STEP_MS = 100
private const val HUM_MOST_MS = 15_000L

@Composable
internal fun ColumnScope.HumTool(host: ShellHost) {
    val microphone = LocalAppServices.current.rememberMicrophone()
    val repo = host.spotifyRepo
    var listening by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Pair<FullTrack, Hummed>>?>(null) }
    LaunchedEffect(listening) {
        val mic = microphone ?: return@LaunchedEffect
        if (!listening) return@LaunchedEffect
        host.player.pause()
        found = null
        val notes = ArrayList<Int>()
        var heardMs = 0.0
        withTimeoutOrNull(HUM_MOST_MS) {
            mic.notes(80f, 900f).collect { heard ->
                val tuned = heard.hz?.let { Tuned.of(it) }
                note = tuned?.name.orEmpty()
                heardMs += heard.lengthMs
                // The microphone's pieces are as long as they are; the core wants a note every tenth of a second.
                while (notes.size < (heardMs / HUM_STEP_MS).toInt()) notes += tuned?.let { it.midi * 100 + it.cents } ?: 0
            }
        }
        val songs = (repo.likedTracks + host.player.state.value.queue + repo.localTracks).filter { it.id != null }.associateBy { it.id!! }
        found = SongInsights.asked("humFind") { CoreRequests.humFind(notes, HUM_STEP_MS, songs.keys.toList(), 10) }.orEmpty().mapNotNull { h -> songs[h.trackId]?.let { it to h } }
        note = ""
        listening = false
    }
    SettingsCard {
        Hint(stringResource(Res.string.hum_desc))
        Spacer(Modifier.height(8.dp))
        if (microphone == null) Text(stringResource(Res.string.feature_not_on_platform), color = Color.Gray)
        else Button({ listening = true }, enabled = !listening) { Text(stringResource(if (listening) Res.string.hum_listening else Res.string.hum_start)) }
        if (listening) {
            Text(note.ifEmpty { "–" }, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentColor)
        }
    }
    found?.let { list ->
        SettingsCard {
            if (list.isEmpty()) Text(stringResource(Res.string.hum_none), color = Color.Gray)
            list.forEachIndexed { i, (song, hummed) ->
                TrackRowItem(i + 1, song, null, onClick = { host.player.playSample(song, (hummed.atMs - 1_000).coerceAtLeast(0)) })
            }
        }
    }
}
