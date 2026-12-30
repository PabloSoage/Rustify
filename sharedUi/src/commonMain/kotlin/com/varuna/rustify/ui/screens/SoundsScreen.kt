package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SetShape
import com.varuna.rustify.bridge.WishGranted
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.engine.SongJoin
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.player.LibraryEar
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.launch
import kotlin.random.Random
import org.jetbrains.compose.resources.stringResource

/** The parts of [SoundsScreen]. */
enum class SoundsTab { ASK, SESSION, MAP }

/**
 * One's own music by how it sounds: asked for in one's own words, as a session that lasts what one says, or on a map.
 * All of it on the device, from what was heard of each song ([SongInsights]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SoundsScreen(player: PlayerController, first: SoundsTab, onBack: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(first) }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = PageBackground,
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text(stringResource(Res.string.sounds), color = Color.White, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PageBackground),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    SoundsTab.ASK to Res.string.sounds_ask,
                    SoundsTab.SESSION to Res.string.sounds_session,
                    SoundsTab.MAP to Res.string.sounds_map,
                ).forEach { (one, name) -> FilterChip(tab == one, { tab = one }, { Text(stringResource(name)) }) }
            }
            ListenAhead()
            when (tab) {
                SoundsTab.ASK -> AskTab(player)
                SoundsTab.SESSION -> SessionTab(player)
                SoundsTab.MAP -> SoundsMapView(player, Modifier.weight(1f))
            }
        }
    }
}

/** The songs of the device not listened to yet, and listening to them now. */
@Composable
private fun ListenAhead() {
    val platform = LocalAppPlatform.current
    val progress by LibraryEar.progress.collectAsState()
    var missing by remember { mutableIntStateOf(0) }
    LaunchedEffect(progress.running) { if (!progress.running) missing = LibraryEar.missing(platform).size }
    if (!progress.running && missing == 0) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (progress.running) stringResource(Res.string.sounds_listening, progress.done, progress.total)
                else stringResource(Res.string.sounds_unheard, missing),
                color = Color.Gray, fontSize = 13.sp, modifier = Modifier.weight(1f),
            )
            TextButton({ if (progress.running) LibraryEar.stop() else LibraryEar.start(platform) }) {
                Text(stringResource(if (progress.running) Res.string.sounds_stop else Res.string.sounds_listen_now), color = AccentColor)
            }
        }
        if (progress.running) LinearProgressIndicator({ progress.done.toFloat() / progress.total.coerceAtLeast(1) }, Modifier.fillMaxWidth(), color = AccentColor)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskTab(player: PlayerController) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var granted by remember { mutableStateOf<WishGranted?>(null) }
    fun ask(what: String = text) {
        if (what.isBlank() || busy) return
        text = what
        focus.clearFocus()
        busy = true
        scope.launch {
            granted = SongInsights.asked("soundsWish") { CoreRequests.soundsWish(what, LibraryEar.likedSongs(), WISH_SONGS, Random.nextInt(Int.MAX_VALUE).toLong()) }
                ?: WishGranted()
            busy = false
        }
    }
    val songs = granted?.songs.orEmpty()
    SongsFound(
        player, songs,
        before = {
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text(stringResource(Res.string.sounds_ask_hint), color = Color.Gray) },
                trailingIcon = {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = AccentColor)
                    else IconButton({ ask() }) { Icon(Icons.Default.Search, contentDescription = stringResource(Res.string.sounds_ask), tint = AccentColor) }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { ask() }),
            )
            val wish = granted?.wish
            when {
                granted == null -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Res.string.sounds_example_night, Res.string.sounds_example_run, Res.string.sounds_example_party, Res.string.sounds_example_piano).forEach {
                        val example = stringResource(it)
                        SuggestionChip({ ask(example) }, { Text(example) })
                    }
                }
                wish != null -> {
                    if (wish.understood.isNotEmpty()) Text(
                        stringResource(Res.string.sounds_understood, wish.understood.joinToString(" · ")), color = AccentColor, fontSize = 13.sp,
                    )
                    else if (wish.unknown == null) Text(stringResource(Res.string.sounds_not_understood), color = Color.LightGray, fontSize = 14.sp)
                    wish.unknown?.let { Text(stringResource(Res.string.sounds_unknown_artist, it), color = Color.LightGray, fontSize = 13.sp) }
                    if (songs.isEmpty() && wish.understood.isNotEmpty()) NothingHeard()
                }
            }
        },
        again = { ask() },
    )
}

@Composable
private fun NothingHeard() = Text(stringResource(Res.string.sounds_none), color = Color.LightGray, fontSize = 14.sp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionTab(player: PlayerController) {
    val scope = rememberCoroutineScope()
    val platform = LocalAppPlatform.current
    val audio = LocalAppServices.current.audioSettings
    val playing = player.state.collectAsState().value.currentTrack
    var minutes by rememberSaveable { mutableIntStateOf(45) }
    var shape by rememberSaveable { mutableStateOf(SetShape.UP) }
    var fromThis by rememberSaveable { mutableStateOf(false) }
    // A browser plays one song at a time.
    val mixes = platform.kind != AppPlatform.Kind.WEB
    var mixed by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var songs by remember { mutableStateOf<List<PlayEvent>?>(null) }
    fun plan() {
        if (busy) return
        busy = true
        scope.launch {
            songs = SongInsights.asked("soundsSession") {
                CoreRequests.soundsSession(minutes, shape, playing?.id?.takeIf { fromThis }, LibraryEar.likedSongs(), Random.nextInt(Int.MAX_VALUE).toLong())
            }.orEmpty()
            busy = false
        }
    }
    SongsFound(
        player, songs.orEmpty(),
        before = {
            Text(stringResource(Res.string.sounds_session_desc), color = Color.Gray, fontSize = 13.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.sounds_minutes, minutes), color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.width(84.dp))
                Slider(minutes.toFloat(), { minutes = (it / 5).toInt() * 5 }, valueRange = 10f..180f, modifier = Modifier.weight(1f))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    SetShape.UP to Res.string.sounds_shape_up, SetShape.DOWN to Res.string.sounds_shape_down,
                    SetShape.WAVE to Res.string.sounds_shape_wave, SetShape.STEADY to Res.string.sounds_shape_steady,
                ).forEach { (one, name) -> FilterChip(shape == one, { shape = one }, { Text(stringResource(name)) }) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                playing?.takeIf { it.id != null }?.let { FilterChip(fromThis, { fromThis = !fromThis }, { Text(stringResource(Res.string.sounds_from, it.name), maxLines = 1) }) }
                if (mixes) FilterChip(mixed, { mixed = !mixed }, { Text(stringResource(Res.string.song_join_mix)) })
            }
            Button({ plan() }, enabled = !busy) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.Black)
                else Text(stringResource(Res.string.sounds_plan))
            }
            songs?.let { made ->
                if (made.isEmpty()) NothingHeard()
                else Text(
                    stringResource(Res.string.sounds_session_made, made.size, (made.sumOf { it.durationMs } / 60_000).toInt()),
                    color = AccentColor, fontSize = 13.sp,
                )
            }
        },
        again = { plan() },
        onPlay = { if (mixes && mixed && audio.songJoin() != SongJoin.MIX) audio.setSongJoin(SongJoin.MIX) },
    )
}

/** [songs] with what can be done with them, under [before]. */
@Composable
private fun SongsFound(player: PlayerController, songs: List<PlayEvent>, before: @Composable () -> Unit, again: () -> Unit, onPlay: () -> Unit = {}) {
    val platform = LocalAppPlatform.current
    val tracks = remember(songs) { songs.map { it.toFullTrack() } }
    val playing = player.state.collectAsState().value.currentTrack?.id
    LazyColumn(Modifier.fillMaxSize()) {
        item { Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { before() } }
        if (tracks.isNotEmpty()) item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ onPlay(); player.loadPlaylist(tracks, 0) }) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(Res.string.sounds_play))
                }
                OutlinedButton(again) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(Res.string.sounds_again))
                }
                IconButton({ player.enqueueAll(tracks); platform.toast(Res.string.selection_queued, tracks.size) }) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = stringResource(Res.string.goes_with_all), tint = Color.White)
                }
            }
        }
        itemsIndexed(tracks) { i, track: FullTrack ->
            TrackRowItem(i + 1, track, fallbackCoverUrl = null, onClick = { onPlay(); player.loadPlaylist(tracks, i) }, isCurrentTrack = playing != null && playing == track.id)
        }
        item { Spacer(Modifier.padding(bottom = 100.dp)) }
    }
}

private const val WISH_SONGS = 40
