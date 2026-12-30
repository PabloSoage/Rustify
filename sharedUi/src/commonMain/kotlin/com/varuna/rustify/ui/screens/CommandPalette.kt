package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.JoinInner
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.varuna.rustify.Screen
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SearchFor
import com.varuna.rustify.engine.PrivateSession
import com.varuna.rustify.player.SongFlow
import com.varuna.rustify.ui.AppShell
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import com.varuna.rustify.util.LocalSearch
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** What is drawn over whatever screen is open. Main thread only. */
object Overlays {
    var palette by mutableStateOf(false)
    var visualizer by mutableStateOf(false)

    /** The song playing on a stand, and the tuner. */
    var practise by mutableStateOf(false)
    var tuner by mutableStateOf(false)

    /** The big buttons for the car. */
    var car by mutableStateOf(false)

    /** The song to show what goes well with. */
    var goesWith by mutableStateOf<FullTrack?>(null)

    /** The long recording to see the songs of. */
    var session by mutableStateOf<FullTrack?>(null)

    /** The song to put over another. */
    var mashup by mutableStateOf<FullTrack?>(null)

    /** The song to say how it is to be heard, and the one to find other versions of. */
    var way by mutableStateOf<FullTrack?>(null)
    var versions by mutableStateOf<FullTrack?>(null)

    /** The song to tell the story of. */
    var story by mutableStateOf<FullTrack?>(null)

    /** What to choose a friend for. */
    var sendTo by mutableStateOf<com.varuna.rustify.friends.Friends.ToSend?>(null)

    /** The day of the calendar to show, in days since 1970. */
    var day by mutableStateOf<Long?>(null)

    /** The setting to show when its category opens; see [LocalSettingsTarget]. */
    var setting by mutableStateOf<String?>(null)
}

/** A screen over whatever there is, which does not go dark while it is used. */
@Composable
private fun WholeScreen(onDismiss: () -> Unit, content: @Composable () -> Unit) =
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(AppBackground).keepScreenOn().safeDrawingPadding()) { content() }
    }

@Composable
fun AppOverlays(shell: AppShell, host: ShellHost) {
    if (KidsMode.on) return WholeScreen({}) { KidsScreen(host.player) }
    ServerInvitation()
    FriendInvitation(host)
    if (Overlays.palette) CommandPalette(shell, host) { Overlays.palette = false }
    Overlays.goesWith?.let { GoesWithSheet(it, host.player) { Overlays.goesWith = null } }
    Overlays.session?.let { SessionSheet(it, host.player) { Overlays.session = null } }
    Overlays.mashup?.let { MashupSheet(it, host.player) { Overlays.mashup = null } }
    Overlays.way?.let { SongWaySheet(it, host.player) { Overlays.way = null } }
    Overlays.versions?.let { VersionsSheet(it, host.spotifyRepo, host.player) { Overlays.versions = null } }
    Overlays.story?.let { SongStorySheet(it) { Overlays.story = null } }
    Overlays.sendTo?.let { SendToFriend(it) { Overlays.sendTo = null } }
    Overlays.day?.let { ListeningDaySheet(it, host.player) { Overlays.day = null } }
    if (Overlays.visualizer) Visualizer(host.player) { Overlays.visualizer = false }
    if (Overlays.practise) WholeScreen({ Overlays.practise = false }) { PractiseScreen(host.player, { Overlays.tuner = true }) { Overlays.practise = false } }
    if (Overlays.car) WholeScreen({ Overlays.car = false }) { CarScreen(host) { Overlays.car = false } }
    if (Overlays.tuner) WholeScreen({ Overlays.tuner = false }) { TunerScreen(host.player) { Overlays.tuner = false } }
}

private class Command(val name: String, val detail: String, val icon: ImageVector, val run: () -> Unit)

/**
 * Everything the app can do, by name (Ctrl+K, or a held press on Search): the player's buttons, every screen,
 * every setting and what is in the library. What none of them is called is searched for.
 */
@Composable
private fun CommandPalette(shell: AppShell, host: ShellHost, onDismiss: () -> Unit) {
    val commands = commandsOf(shell, host)
    var query by remember { mutableStateOf("") }
    var chosen by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val searchFor = stringResource(Res.string.palette_search_for, query.trim())
    // By their names, not how many: on the web the texts arrive a moment after the first draw.
    val found = remember(query, commands.map { it.name }) {
        if (query.isBlank()) return@remember commands.take(START)
        val all = commands.withIndex().toList()
        LocalSearch.index(INDEX, all, { "${it.index}" }) { listOf(it.value.name, it.value.detail) }
        LocalSearch.filter(INDEX, all, query) { "${it.index}" }.map { it.value }.take(MOST) + Command(searchFor, "", Icons.Default.Search) {
            SearchFor.text = query.trim()
            host.navigate(Screen.Search)
        }
    }
    DisposableEffect(Unit) { onDispose { LocalSearch.forget(INDEX) } }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(found) { chosen = 0 }
    LaunchedEffect(chosen) { if (found.isNotEmpty()) list.animateScrollToItem((chosen - 3).coerceAtLeast(0)) }
    fun run(command: Command?) {
        command ?: return
        onDismiss()
        command.run()
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.padding(16.dp).widthIn(max = 620.dp).fillMaxWidth().clip(rounded(20.dp)).background(tone(0x1C))
                .onPreviewKeyEvent {
                    if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (it.key) {
                        Key.DirectionDown -> chosen = (chosen + 1).coerceAtMost(found.lastIndex)
                        Key.DirectionUp -> chosen = (chosen - 1).coerceAtLeast(0)
                        Key.Enter, Key.NumPadEnter -> run(found.getOrNull(chosen))
                        Key.Escape -> onDismiss()
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }
        ) {
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth().padding(10.dp).focusRequester(focus), singleLine = true,
                placeholder = { Text(stringResource(Res.string.palette_hint), color = Color.Gray) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color.Gray) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { run(found.getOrNull(chosen)) }),
                colors = TextFieldDefaults.colors(
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = AccentColor,
                ),
            )
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(bottom = 10.dp), list) {
                itemsIndexed(found) { i, command ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp).clip(rounded(12.dp))
                            .background(if (i == chosen) Color.White.copy(alpha = 0.09f) else Color.Transparent)
                            .clickable { run(command) }.padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(command.icon, contentDescription = null, tint = AccentColor, modifier = Modifier.size(20.dp))
                        Text(
                            command.name, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 14.dp).weight(1f),
                        )
                        Text(command.detail, color = Color.Gray, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** In the order they are offered before anything is typed. */
@Composable
private fun commandsOf(shell: AppShell, host: ShellHost): List<Command> {
    val player = host.player
    val platform = LocalAppPlatform.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val settings = stringResource(Res.string.settings_title)
    val flow = rememberFlowOrder(player)
    val names = settingNames(shell)
    // Nothing listens to the song in a browser.
    val listens = platform.kind != com.varuna.rustify.ui.AppPlatform.Kind.WEB
    val playing = listOfNotNull(
        Command(stringResource(Res.string.palette_play_pause), "", Icons.Default.PlayArrow) { player.togglePlayPause() },
        Command(stringResource(Res.string.settings_headset_next), "", Icons.Default.PlayArrow) { player.skipToNext() },
        Command(stringResource(Res.string.settings_headset_previous), "", Icons.Default.PlayArrow) { player.skipToPrevious() },
        Command(stringResource(Res.string.visualizer), "", Icons.Default.GraphicEq) { Overlays.visualizer = true }.takeIf { listens },
        Command(stringResource(Res.string.practise), stringResource(Res.string.practise_what), Icons.Default.MusicNote) { Overlays.practise = true },
        host.player.state.value.currentTrack?.let { song -> Command(stringResource(Res.string.mashup), song.name, Icons.Default.JoinInner) { Overlays.mashup = song } },
        host.player.state.value.currentTrack?.takeIf(::isLongRecording)?.let { song -> Command(stringResource(Res.string.session_title), song.name, Icons.Default.Album) { Overlays.session = song } },
        host.player.state.value.currentTrack?.let { song -> Command(stringResource(Res.string.way), song.name, Icons.Default.Tune) { Overlays.way = song } },
        Command(stringResource(Res.string.tuner), "", Icons.Default.Tune) { Overlays.tuner = true },
        Command(stringResource(Res.string.car), stringResource(Res.string.car_what), Icons.Default.DirectionsCar) { Overlays.car = true },
        Command(stringResource(Res.string.private_session), stringResource(Res.string.private_session_what), Icons.Default.VisibilityOff) { PrivateSession.set(!PrivateSession.on.value) },
        Command(stringResource(Res.string.queue_flow), stringResource(Res.string.queue_title), Icons.AutoMirrored.Filled.QueueMusic) { scope.launch { flow() } }.takeIf { listens },
    )
    val screens = listOf(
        Res.string.nav_home to Screen.Home, Res.string.nav_library to Screen.Library, Res.string.nav_search to Screen.Search,
        Res.string.dj_title to Screen.Dj, Res.string.metrics_title to Screen.Metrics, Res.string.home_downloads to Screen.Downloads,
        Res.string.new_releases_title to Screen.NewReleases, Res.string.smart_playlists to Screen.SmartPlaylists, Res.string.blend to Screen.Blend, Res.string.friends to Screen.Friends(),
        Res.string.sounds_home to Screen.Sounds(), Res.string.sounds_session to Screen.Sounds(SoundsTab.SESSION), Res.string.sounds_map to Screen.Sounds(SoundsTab.MAP),
        Res.string.radio_stations to Screen.Stations, Res.string.podcasts to Screen.Podcasts, Res.string.what_song to Screen.WhatSong(),
        Res.string.import_playlist to Screen.ImportPlaylist, Res.string.minigames to Screen.Minigames, Res.string.tools to Screen.Tools(),
        Res.string.travel_title to Screen.Travel, Res.string.log_viewer_title to Screen.LogViewer, Res.string.settings_title to Screen.Settings,
    ).map { (name, screen) -> Command(stringResource(name), "", Icons.Default.Home) { host.navigate(screen) } } +
        Tool.entries.map { Command(stringResource(it.title), stringResource(it.what), it.icon) { host.navigate(Screen.Tools(it)) } }
    val repo = host.spotifyRepo
    val playlists = stringResource(Res.string.library_tab_playlists)
    val albums = stringResource(Res.string.library_tab_albums)
    val artists = stringResource(Res.string.library_tab_artists)
    val library = repo.localPlaylists.map { Command(it.name, playlists, Icons.Default.LibraryMusic) { host.navigate(Screen.PlaylistDetail(it.id, it.name, emptyList())) } } +
        repo.savedPlaylists.map { Command(it.name, playlists, Icons.Default.LibraryMusic) { host.navigate(Screen.PlaylistDetail(it.id, it.name, it.images)) } } +
        repo.savedAlbums.map { Command(it.name, albums, Icons.Default.Album) { host.navigate(Screen.AlbumDetail(it.id, it.name, it.images)) } } +
        repo.followedArtists.map { Command(it.name, artists, Icons.Default.Person) { host.navigate(Screen.ArtistDetail(it.id)) } }
    return playing + screens + library + names.map { (name, slot) ->
        Command(name, settings, Icons.Default.Settings) {
            Overlays.setting = name
            host.onSettingsCategory(slot.name)
            host.navigate(Screen.Settings)
        }
    }
}

/** Puts what comes next in the order it flows best, and says how it went. */
@Composable
internal fun rememberFlowOrder(player: com.varuna.rustify.player.PlayerController): suspend () -> Unit {
    val platform = LocalAppPlatform.current
    return remember(player, platform) {
        {
            val result = SongFlow.order(player)
            when {
                result == null || result.placed < 2 -> platform.toast(Res.string.queue_flow_unknown)
                else -> platform.toast(Res.string.queue_flow_done, result.placed, result.ahead)
            }
        }
    }
}

private const val INDEX = "palette"
private const val START = 12
private const val MOST = 40
