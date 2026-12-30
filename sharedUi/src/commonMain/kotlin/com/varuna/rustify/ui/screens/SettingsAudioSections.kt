// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SettingsAudioSections.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.engine.EffectsConfig
import com.varuna.rustify.engine.ReplayGainMode
import com.varuna.rustify.engine.SongJoin
import com.varuna.rustify.engine.TransitionStyle
import com.varuna.rustify.ui.components.title
import com.varuna.rustify.engine.StereoConfig
import com.varuna.rustify.engine.VolumeLevel
import com.varuna.rustify.player.AlbumShuffle
import com.varuna.rustify.player.AutoEqEntry
import com.varuna.rustify.player.AutoEqProfile
import com.varuna.rustify.player.AutoEqProfiles
import com.varuna.rustify.player.AiArtists
import com.varuna.rustify.player.Blocklist
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.studio.Impulse
import com.varuna.rustify.ui.rememberOpenFile
import com.varuna.rustify.ui.resources.autoeq_open
import com.varuna.rustify.ui.resources.autoeq_open_desc
import com.varuna.rustify.ui.resources.autoeq_from_file
import com.varuna.rustify.ui.resources.autoeq_not_one
import com.varuna.rustify.ui.resources.impulse
import com.varuna.rustify.ui.resources.impulse_desc
import com.varuna.rustify.ui.resources.impulse_open
import com.varuna.rustify.ui.resources.impulse_remove
import com.varuna.rustify.ui.resources.impulse_not_one
import com.varuna.rustify.ui.resources.impulse_about
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.RustifySwitch
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// What Settings has about how music sounds and how the queue moves, on every platform (docs
// serie-4.x/27 §2.5). Each platform places these where it wants them; the phone, where it always did.

/**
 * Autoplay radio: when a queue runs out, songs like the last one follow instead of silence, and they
 * are added to the queue, somewhere you can find them again.
 */
@Composable
fun AutoplayRadioSection() {
    val audio = LocalAppServices.current.audioSettings
    var enabled by remember { mutableStateOf(audio.autoplayRadio()) }

    SettingsTitle(stringResource(Res.string.settings_autoplay_radio))
    SettingsCard {
        SettingSwitchRow(stringResource(Res.string.settings_autoplay_radio_enabled), stringResource(Res.string.settings_autoplay_radio_desc), enabled) { on ->
                    enabled = on
                    audio.setAutoplayRadio(on)
                }
    }
}

val VolumeLevel.label: StringResource
    get() = when (this) {
        VolumeLevel.QUIET -> Res.string.settings_level_quiet
        VolumeLevel.NORMAL -> Res.string.settings_level_normal
        VolumeLevel.LOUD -> Res.string.settings_level_loud
    }

/**
 * Loudness normalisation (4.2): loud recordings turned down to a [VolumeLevel], so consecutive songs from
 * different uploads sound equally loud. On by default; local files go by their own ReplayGain.
 */
@Composable
fun NormalizeVolumeSection() {
    val prefs = LocalAppServices.current.audioSettings.prefs
    var enabled by remember { mutableStateOf(prefs.getBoolean(EffectsConfig.KEY_NORMALIZE, true)) }
    SettingsCard {
        SettingSwitchRow(stringResource(Res.string.settings_normalize_volume), stringResource(Res.string.settings_normalize_volume_desc), enabled) { on ->
                    enabled = on
                    prefs.putBoolean(EffectsConfig.KEY_NORMALIZE, on)
                }
        if (enabled) {
            var level by remember { mutableStateOf(VolumeLevel.of(prefs)) }
            Hint(stringResource(Res.string.settings_level_desc), Modifier.padding(top = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                VolumeLevel.entries.forEach { one ->
                    androidx.compose.material3.FilterChip(
                        selected = level == one,
                        onClick = { level = one; prefs.putString(EffectsConfig.KEY_LEVEL, one.name) },
                        label = { Text(stringResource(one.label)) }
                    )
                }
            }
        }

        // ReplayGain for local files (4.10): the tags the user's tagger wrote.
        var rgMode by remember {
            mutableStateOf(EffectsConfig.fromSettings(prefs).level.replayGain)
        }
        var preamp by remember { mutableStateOf(prefs.getInt(EffectsConfig.KEY_REPLAYGAIN_PREAMP, 4)) }
        Spacer(Modifier.height(16.dp))
        SettingName(stringResource(Res.string.settings_replaygain))
        Hint(stringResource(Res.string.settings_replaygain_desc))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            listOf(
                ReplayGainMode.OFF to Res.string.settings_replaygain_off,
                ReplayGainMode.AUTO to Res.string.settings_replaygain_auto,
                ReplayGainMode.TRACK to Res.string.settings_replaygain_track,
                ReplayGainMode.ALBUM to Res.string.settings_replaygain_album
            ).forEach { (mode, label) ->
                androidx.compose.material3.FilterChip(
                    selected = rgMode == mode,
                    onClick = { rgMode = mode; prefs.putString(EffectsConfig.KEY_REPLAYGAIN_MODE, mode.name) },
                    label = { Text(stringResource(label)) }
                )
            }
        }
        if (rgMode != ReplayGainMode.OFF) {
            Hint(stringResource(Res.string.settings_replaygain_preamp), Modifier.padding(top = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 2, 4, 6).forEach { db ->
                    androidx.compose.material3.FilterChip(
                        selected = preamp == db,
                        onClick = { preamp = db; prefs.putInt(EffectsConfig.KEY_REPLAYGAIN_PREAMP, db) },
                        label = { Text("+$db dB") }
                    )
                }
            }
        }
    }
}

/**
 * The equaliser (4.4): on/off, the presets, and its bands as sliders. Moving a band turns the preset
 * into a custom curve. What the platform offers decides how many bands there are.
 */
@Composable
fun EqualizerSection() {
    val eq = LocalAppServices.current.audioSettings
    var enabled by remember { mutableStateOf(eq.eqEnabled()) }
    var preset by remember { mutableStateOf(eq.eqPreset()) }
    var bands by remember { mutableStateOf(eq.eqBands()) }
    val presets = remember { eq.eqPresets() }

    SettingsCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            SettingName(stringResource(Res.string.settings_equalizer), Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { on ->
                enabled = on
                eq.setEqEnabled(on)
                bands = eq.eqBands()
            },
                colors = RustifySwitch.colors()
            )
        }
        if (enabled) {
            var fine by remember { mutableStateOf(eq.eqFine()) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to Res.string.eq_simple, true to Res.string.eq_fine).forEach { (which, name) ->
                    androidx.compose.material3.FilterChip(fine == which, { fine = which; eq.setEqFine(which) }, { Text(stringResource(name)) })
                }
            }
            if (fine) {
                FineEqualizerPoints(eq)
                return@SettingsCard
            }
        }
        if (bands.isEmpty()) {
            Hint(stringResource(Res.string.settings_equalizer_unavailable))
            return@SettingsCard
        }
        if (enabled) {
            Spacer(Modifier.height(8.dp))
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(presets.size) { i ->
                    androidx.compose.material3.FilterChip(
                        selected = preset == i,
                        onClick = { preset = i; eq.setEqPreset(i); bands = eq.eqBands() },
                        label = { Text(presets[i], fontSize = 12.sp) }
                    )
                }
            }
            bands.forEach { band ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = if (band.centerHz >= 1000) "${band.centerHz / 1000}k" else "${band.centerHz}"
                    Text(label, color = Color.Gray, fontSize = 11.sp, modifier = Modifier.width(44.dp))
                    Slider(
                        value = band.levelMb.toFloat(),
                        valueRange = band.minMb.toFloat()..band.maxMb.toFloat(),
                        onValueChange = { v ->
                            eq.setEqBand(band.index, v.toInt())
                            preset = -1
                            bands = eq.eqBands()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Text("${band.levelMb / 100} dB", color = Color.Gray, fontSize = 11.sp, modifier = Modifier.width(48.dp))
                }
            }
        }
    }
}

/** How one song goes into the next, and how long it takes. */
@Composable
fun SongJoinSection() {
    val audio = LocalAppServices.current.audioSettings
    val web = LocalAppPlatform.current.kind == com.varuna.rustify.ui.AppPlatform.Kind.WEB
    var join by remember { mutableStateOf(audio.songJoin()) }
    var seconds by remember { mutableIntStateOf(audio.fadeSeconds()) }
    val names = listOf(
        SongJoin.GAPLESS to stringResource(Res.string.song_join_gapless),
        SongJoin.FADE to stringResource(Res.string.song_join_fade),
        SongJoin.OVERLAP to stringResource(Res.string.song_join_overlap),
        SongJoin.MIX to stringResource(Res.string.song_join_mix),
    ).filter { !web || it.first == SongJoin.GAPLESS || it.first == SongJoin.FADE }
    SettingsCard {
        SettingChoice(stringResource(Res.string.song_join), names, join) {
            join = it
            audio.setSongJoin(it)
            seconds = audio.fadeSeconds()
        }
        if (join == SongJoin.FADE || join == SongJoin.OVERLAP) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Slider(
                    value = seconds.toFloat(),
                    onValueChange = { seconds = it.toInt() },
                    onValueChangeFinished = { audio.setFadeSeconds(seconds) },
                    valueRange = 1f..EffectsConfig.MAX_FADE_BETWEEN_SECONDS.toFloat(),
                    steps = EffectsConfig.MAX_FADE_BETWEEN_SECONDS - 2,
                    colors = SliderDefaults.colors(thumbColor = AccentColor, activeTrackColor = AccentColor),
                    modifier = Modifier.weight(1f),
                )
                Text("$seconds s", color = Color.Gray, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp))
            }
        }
        if (join == SongJoin.MIX) {
            var style by remember { mutableStateOf(audio.transitionStyle()) }
            SettingChoice(stringResource(Res.string.transition_style), TransitionStyle.entries.map { it to stringResource(it.title) }, style) {
                style = it
                audio.setTransitionStyle(it)
            }
        }
        Hint(stringResource(when (join) {
            SongJoin.GAPLESS -> Res.string.song_join_gapless_desc
            SongJoin.FADE -> Res.string.song_join_fade_desc
            SongJoin.OVERLAP -> Res.string.song_join_overlap_desc
            SongJoin.MIX -> Res.string.song_join_mix_desc
        }))
    }
}

/** Listening to each song once, for its tempo, key, chords and waveform. */
@Composable
fun SongInsightsSection() {
    val prefs = LocalAppPlatform.current.prefs()
    var on by remember { mutableStateOf(SongInsights.enabled(prefs)) }
    AudioSwitchCard(Res.string.song_insights, Res.string.song_insights_desc, on) {
        on = it
        SongInsights.setEnabled(prefs, it)
    }
}

/** One setting that is a switch with its explanation under it, in its own card. */
@Composable
private fun AudioSwitchCard(title: StringResource, description: StringResource, checked: Boolean, onChange: (Boolean) -> Unit) {
    SettingsCard {
        SettingSwitchRow(stringResource(title), stringResource(description), checked, onChange)
    }
}

/** What "previous" does well into a song (4.9) — see `player::Action::PreviousTrack` in the core. */
@Composable
fun PreviousButtonSection() {
    val audio = LocalAppServices.current.audioSettings
    var always by remember { mutableStateOf(audio.previousAlways()) }
    AudioSwitchCard(Res.string.settings_previous_always, Res.string.settings_previous_always_desc, always) { on ->
        always = on
        audio.setPreviousAlways(on)
    }
}

/** A short fade on pause and resume (4.10). */
@Composable
fun PauseFadeSection() {
    val prefs = LocalAppServices.current.audioSettings.prefs
    var on by remember { mutableStateOf(prefs.getBoolean(EffectsConfig.KEY_PAUSE_FADE, true)) }
    AudioSwitchCard(Res.string.settings_pause_fade, Res.string.settings_pause_fade_desc, on) { v ->
        on = v
        prefs.putBoolean(EffectsConfig.KEY_PAUSE_FADE, v)
    }
}

/** Skipping silence (`18`). */
@Composable
fun SkipSilenceSection() {
    val audio = LocalAppServices.current.audioSettings
    var on by remember { mutableStateOf(audio.skipSilence()) }
    AudioSwitchCard(Res.string.settings_skip_silence, Res.string.settings_skip_silence_desc, on) { v ->
        on = v
        audio.setSkipSilence(v)
    }
}

/** Skipping what of a video is not its song ([com.varuna.rustify.player.MusicOnly]). */
@Composable
fun MusicOnlySection() {
    val prefs = LocalAppServices.current.audioSettings.prefs
    var on by remember { mutableStateOf(prefs.getBoolean(com.varuna.rustify.player.MusicOnly.ENABLED, false)) }
    AudioSwitchCard(Res.string.settings_music_only, Res.string.settings_music_only_desc, on) { v ->
        on = v
        prefs.putBoolean(com.varuna.rustify.player.MusicOnly.ENABLED, v)
    }
}

/** Shuffle song by song, or album by album (4.10, [AlbumShuffle]). */
@Composable
fun ShuffleSection() {
    val prefs = LocalAppServices.current.audioSettings.prefs
    var byAlbum by remember { mutableStateOf(AlbumShuffle.enabled(prefs)) }
    AudioSwitchCard(Res.string.settings_shuffle_albums, Res.string.settings_shuffle_albums_desc, byAlbum) { on ->
        byAlbum = on
        AlbumShuffle.setEnabled(prefs, on)
    }
    var fair by remember { mutableStateOf(com.varuna.rustify.player.FairShuffle.enabled(prefs)) }
    if (!byAlbum) AudioSwitchCard(Res.string.shuffle_fair, Res.string.shuffle_fair_desc, fair) { on ->
        fair = on
        com.varuna.rustify.player.FairShuffle.setEnabled(prefs, on)
    }
    if (LocalAppServices.current.pulse != null) {
        val pulse by com.varuna.rustify.player.BeatPulse.on.collectAsState()
        AudioSwitchCard(Res.string.beat_pulse, Res.string.beat_pulse_desc, pulse) { com.varuna.rustify.player.BeatPulse.choose(prefs, it) }
    }
}

/**
 * AutoEq per output device (`21`): find the headphones in AutoEq's index, and their correction is
 * applied whenever music goes to this output. One profile per device.
 */
@Composable
fun AutoEqSection() {
    val ae = LocalAppServices.current.audioSettings
    val platform = LocalAppPlatform.current
    var device by remember { mutableStateOf(ae.currentOutput()) }
    var profiles by remember { mutableStateOf(AutoEqProfiles.all(ae.prefs)) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<AutoEqEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val failed = stringResource(Res.string.settings_autoeq_failed)
    val fromFile = stringResource(Res.string.autoeq_from_file)
    val notOne = stringResource(Res.string.autoeq_not_one)
    LaunchedEffect(Unit) {
        ae.refreshOutput()
        device = ae.currentOutput()
    }
    SettingsCard {
        SettingName(stringResource(Res.string.settings_autoeq))
        Hint(stringResource(Res.string.settings_autoeq_desc))
        Spacer(Modifier.height(8.dp))
        val d = device
        if (d == null) {
            Text(stringResource(Res.string.settings_autoeq_no_device), color = Color(0xFFFFB74D), fontSize = 13.sp)
        } else {
            val key = d.key
            val current = profiles[key]
            Text(stringResource(Res.string.settings_autoeq_device, d.name), color = Color.White, fontSize = 14.sp)
            if (current != null) {
                Text(stringResource(Res.string.settings_autoeq_using, current.name, current.source), color = AccentColor, fontSize = 13.sp)
                androidx.compose.material3.TextButton(onClick = {
                    ae.setAutoEqProfile(key, null); profiles = AutoEqProfiles.all(ae.prefs)
                }) { Text(stringResource(Res.string.settings_autoeq_remove), color = Color(0xFFCC2200)) }
            }
            androidx.compose.material3.OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text(stringResource(Res.string.settings_autoeq_search)) },
                modifier = Modifier.fillMaxWidth()
            )
            androidx.compose.material3.TextButton(enabled = query.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch { results = AutoEqProfiles.search(query); busy = false }
            }) { Text(stringResource(Res.string.settings_autoeq_find), color = AccentColor) }
            val open = rememberOpenFile(listOf("text/plain", "application/octet-stream"), read = { name, bytes ->
                AutoEqProfile(name?.substringBeforeLast('.').orEmpty(), fromFile, "", CoreRequests.eqRead(bytes.decodeToString()))
            }) { read ->
                val p = read?.getOrNull()
                if (p != null) { ae.setAutoEqProfile(key, p); profiles = AutoEqProfiles.all(ae.prefs) } else if (read != null) platform.toast(notOne)
            }
            androidx.compose.material3.TextButton(onClick = open) { Text(stringResource(Res.string.autoeq_open), color = AccentColor) }
            Hint(stringResource(Res.string.autoeq_open_desc))
            results.forEach { entry ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable(enabled = !busy) {
                        busy = true
                        scope.launch {
                            val p = AutoEqProfiles.download(entry)
                            busy = false
                            if (p == null) platform.toast(failed)
                            else { ae.setAutoEqProfile(key, p); profiles = AutoEqProfiles.all(ae.prefs); results = emptyList(); query = "" }
                        }
                    }.padding(vertical = 6.dp)
                ) {
                    Column {
                        Text(entry.name, color = Color.White, fontSize = 14.sp)
                        Text(entry.source, color = Color.Gray, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

/** A room, or a pair of headphones, taken from a recording of how it answers (`convolve.rs`). */
@Composable
fun ImpulseSection() {
    val ae = LocalAppServices.current.audioSettings
    val platform = LocalAppPlatform.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var name by remember { mutableStateOf(ae.impulse()) }
    var about by remember { mutableStateOf<Impulse?>(null) }
    val notOne = stringResource(Res.string.impulse_not_one)
    val open = rememberOpenFile(listOf("audio/wav", "audio/x-wav", "audio/vnd.wave", "application/octet-stream"), read = { picked, bytes ->
        ae.setImpulse(platform.filesDir, picked ?: "WAV", bytes)
    }) { read ->
        if (read?.isFailure == true) platform.toast(notOne) else if (read != null) { about = read.getOrNull(); name = ae.impulse() }
    }
    SettingsCard {
        SettingName(stringResource(Res.string.impulse))
        Hint(stringResource(Res.string.impulse_desc))
        name?.let { n ->
            Text(about?.let { stringResource(Res.string.impulse_about, n, it.ms, it.channels) } ?: n, color = AccentColor, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            androidx.compose.material3.TextButton(onClick = { scope.launch { ae.setImpulse(platform.filesDir, "", null); name = null } }) {
                Text(stringResource(Res.string.impulse_remove), color = Color(0xFFCC2200))
            }
        }
        androidx.compose.material3.TextButton(onClick = open) { Text(stringResource(Res.string.impulse_open), color = AccentColor) }
    }
}

/** What the user blocked (`23` §2), to look at and take back. See [Blocklist]. */
@Composable
fun BlocklistSection() {
    val prefs = LocalAppServices.current.audioSettings.prefs
    val bl = Blocklist
    LaunchedEffect(Unit) { bl.current(prefs) }
    val lists by bl.lists.collectAsState()
    SettingsCard {
        SettingName(stringResource(Res.string.settings_blocklist))
        Hint(stringResource(Res.string.settings_blocklist_desc))
        val now = com.varuna.rustify.platform.currentTimeMillis()
        lists.resting.filter { it.until > now }.forEach { t ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(t.name, color = Color.White, fontSize = 14.sp)
                    Text(stringResource(Res.string.rest_days_left, ((t.until - now + 86_399_999L) / 86_400_000L).toInt()), color = Color.Gray, fontSize = 12.sp)
                }
                androidx.compose.material3.TextButton(onClick = { bl.toggleRest(prefs, FullTrack(id = t.id, name = t.name)) }) {
                    Text(stringResource(Res.string.settings_blocklist_unblock), color = AccentColor)
                }
            }
        }
        lists.fewer.filter { it.until > now }.forEach { a ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.fewer_of, a.name), color = Color.White, fontSize = 14.sp)
                    Text(stringResource(Res.string.rest_days_left, ((a.until - now + 86_399_999L) / 86_400_000L).toInt()), color = Color.Gray, fontSize = 12.sp)
                }
                androidx.compose.material3.TextButton(onClick = { bl.asBefore(prefs, a) }) { Text(stringResource(Res.string.settings_blocklist_unblock), color = AccentColor) }
            }
        }
        if (lists.tracks.isEmpty() && lists.artists.isEmpty() && lists.resting.none { it.until > now } && lists.fewer.none { it.until > now }) {
            Hint(stringResource(Res.string.settings_blocklist_empty), Modifier.padding(top = 8.dp))
        }
        lists.artists.forEach { a ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.settings_blocklist_artist, a.name), color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                androidx.compose.material3.TextButton(onClick = { bl.toggleArtist(prefs, a.id, a.name) }) {
                    Text(stringResource(Res.string.settings_blocklist_unblock), color = AccentColor)
                }
            }
        }
        lists.tracks.forEach { t ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(t.name, color = Color.White, fontSize = 14.sp)
                    if (t.detail.isNotBlank()) Text(t.detail, color = Color.Gray, fontSize = 12.sp)
                }
                androidx.compose.material3.TextButton(onClick = {
                    bl.toggleTrack(prefs, FullTrack(id = t.id, name = t.name))
                }) {
                    Text(stringResource(Res.string.settings_blocklist_unblock), color = AccentColor)
                }
            }
        }
        SettingSwitchRow(stringResource(Res.string.no_explicit), stringResource(Res.string.no_explicit_desc), lists.noExplicit) { bl.setNoExplicit(prefs, it) }
        AiArtistsChoice()
    }
}

/** What to do with the artists of a public list of music made by machines. */
@Composable
private fun AiArtistsChoice() {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val ai = AiArtists
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var what by remember { mutableStateOf(ai.chosen(platform)) }
    var failed by remember { mutableStateOf(false) }
    val ids by ai.ids.collectAsState()
    SettingChoice(
        stringResource(Res.string.ai_music), listOf(
            AiArtists.Do.NOTHING to stringResource(Res.string.ai_music_nothing), AiArtists.Do.MARK to stringResource(Res.string.ai_music_mark), AiArtists.Do.SKIP to stringResource(Res.string.ai_music_skip),
        ), what,
    ) {
        what = it
        failed = false
        scope.launch { failed = !ai.choose(platform, it) }
    }
    Hint(stringResource(Res.string.ai_music_desc))
    if (what != AiArtists.Do.NOTHING) {
        if (ids.isNotEmpty()) Hint(stringResource(Res.string.ai_music_count, ids.size))
        else if (failed) Text(stringResource(Res.string.ai_music_failed), color = Color(0xFFFFB74D), fontSize = 12.sp)
        androidx.compose.material3.TextButton({ platform.openUrl(ai.HOME) }) { Text(stringResource(Res.string.ai_music_whose), color = AccentColor, fontSize = 12.sp) }
    }
}

/** Crossfeed, balance, mono and voice reduction (`22` §7). */
@Composable
fun StereoToolsSection() {
    val st = LocalAppServices.current.audioSettings
    var s by remember { mutableStateOf(st.stereo()) }
    fun update(n: StereoConfig) {
        s = n
        st.setStereo(n)
    }
    @Composable
    fun toggle(label: StringResource, desc: StringResource, on: Boolean, set: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(label), color = Color.White, fontSize = 14.sp)
                Hint(stringResource(desc))
            }
            Switch(checked = on, onCheckedChange = set, colors = RustifySwitch.colors())
        }
        Spacer(Modifier.height(6.dp))
    }
    SettingsCard {
        SettingName(stringResource(Res.string.settings_stereo))
        Hint(stringResource(Res.string.settings_stereo_desc))
        Spacer(Modifier.height(8.dp))
        toggle(Res.string.settings_stereo_crossfeed, Res.string.settings_stereo_crossfeed_desc, s.crossfeed) { update(s.copy(crossfeed = it)) }
        toggle(Res.string.settings_stereo_mono, Res.string.settings_stereo_mono_desc, s.mono) { update(s.copy(mono = it)) }
        toggle(Res.string.settings_stereo_voice, Res.string.settings_stereo_voice_desc, s.voiceReduction) { update(s.copy(voiceReduction = it)) }
        Text(stringResource(Res.string.settings_stereo_balance, s.balance), color = Color.White, fontSize = 14.sp)
        Slider(
            value = s.balance.toFloat(),
            onValueChange = { update(s.copy(balance = (it / 5).toInt() * 5)) },
            valueRange = -100f..100f,
            colors = SliderDefaults.colors(thumbColor = AccentColor, activeTrackColor = AccentColor)
        )
    }
}
