// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ToolsTogether.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.shownState
import com.varuna.rustify.sync.MyServer
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

// ── A party's votes ─────────────────────────────────────────────────────────────────────────────

@Composable
internal fun ColumnScope.PartyTool() {
    val services = LocalAppServices.current
    val platform = LocalAppPlatform.current
    val player = LocalPlayer.current
    val party by Party.state.collectAsState()
    val failed by Party.failed.collectAsState()
    SettingsCard(horizontalAlignment = Alignment.CenterHorizontally) {
        Hint(stringResource(if (platform.kind == AppPlatform.Kind.WEB) Res.string.party_desc else Res.string.party_web_only))
        if (platform.kind != AppPlatform.Kind.WEB) {
            MyServer.place(platform.prefs())?.address?.let { mine -> TextButton({ platform.openUrl(mine) }) { Text(mine, color = AccentColor) } }
            return@SettingsCard
        }
        Spacer(Modifier.height(10.dp))
        val code = party.code
        if (party.open && code != null) {
            DrawnCode(code, stringResource(Res.string.party_code))
        }
        if (party.open) {
            party.address?.let { TextButton({ platform.copyToClipboard("Rustify", it); platform.toast(Res.string.party_copied) }) { Text(it, color = AccentColor, fontSize = 12.sp) } }
            OnlyHere(party.address)
            OutlinedButton({ Party.end(services) }) { Text(stringResource(Res.string.party_end)) }
        } else Button({ Party.open(player, services) }) { Text(stringResource(Res.string.party_start)) }
        if (failed) Text(stringResource(Res.string.common_something_wrong), color = Color(0xFFE57373), fontSize = 12.sp)
    }
    if (party.open) {
        SettingsTitle(stringResource(Res.string.party_wanted))
        SettingsCard {
            if (party.songs.isEmpty()) Text(stringResource(Res.string.party_nothing), color = Color.Gray)
            party.songs.forEach { wish ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(wish.song.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(wish.song.artist, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("${wish.votes}", color = AccentColor, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** A code for a camera, of which each row is ones and zeros. */
@Composable
internal fun DrawnCode(code: List<String>, name: String) =
    Canvas(Modifier.size(220.dp).clip(rounded(12.dp)).background(Color.White).padding(14.dp).semantics { contentDescription = name }) {
        val one = size.width / code.size.coerceAtLeast(1)
        code.forEachIndexed { y, row ->
            row.forEachIndexed { x, c -> if (c == '1') drawRect(Color.Black, Offset(x * one, y * one), Size(one + 0.5f, one + 0.5f)) }
        }
    }

// ── Children ────────────────────────────────────────────────────────────────────────────────────

/** The app with nothing but a few big covers, until who set it says so. It keeps a child in the app's music, not in the app. */
internal object KidsMode {
    private const val KEY_ON = "kids_on"
    private const val KEY_PIN = "kids_pin"
    private const val KEY_MINUTES = "kids_minutes"
    private const val KEY_UNTIL = "kids_until"
    private const val FILE = "kids_songs.json"

    var on by mutableStateOf(false)
        private set
    var songs by mutableStateOf<List<FullTrack>>(emptyList())
        private set

    /** When the music ends, ms since the epoch; 0 for never. */
    var until by mutableLongStateOf(0L)
        private set

    fun minutes(prefs: KeyValueStore) = prefs.getLong(KEY_MINUTES, 0).toInt()
    fun setMinutes(prefs: KeyValueStore, minutes: Int) = prefs.putLong(KEY_MINUTES, minutes.toLong())

    suspend fun load(platform: AppPlatform) {
        songs = withContext(Dispatchers.IO) { runCatching { platform.filesDir.child(FILE).readTextOrNull()?.let { RustifyJson.decodeFromString<List<FullTrack>>(it) } }.getOrNull() }.orEmpty()
        until = platform.prefs().getLong(KEY_UNTIL, 0)
        on = songs.isNotEmpty() && platform.prefs().getBoolean(KEY_ON, false)
    }

    suspend fun start(platform: AppPlatform, tracks: List<FullTrack>, pin: String) {
        val prefs = platform.prefs()
        withContext(Dispatchers.IO) { platform.filesDir.child(FILE).writeTextAtomically(RustifyJson.encodeToString(tracks)) }
        songs = tracks
        until = minutes(prefs).let { if (it > 0) currentTimeMillis() + it * 60_000L else 0 }
        prefs.putString(KEY_PIN, pin)
        prefs.putLong(KEY_UNTIL, until)
        prefs.putBoolean(KEY_ON, true)
        on = true
    }

    /** False when that is not the number. */
    fun leave(prefs: KeyValueStore, pin: String): Boolean {
        if (pin != prefs.getString(KEY_PIN).orEmpty()) return false
        prefs.putBoolean(KEY_ON, false)
        prefs.remove(KEY_PIN)
        on = false
        return true
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.KidsTool(host: ShellHost) {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val repo = host.spotifyRepo
    val scope = rememberCoroutineScope()
    var chosen by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pin by remember { mutableStateOf("") }
    var minutes by remember { mutableIntStateOf(KidsMode.minutes(prefs)) }
    var starting by remember { mutableStateOf(false) }
    var none by remember { mutableStateOf(false) }
    val lists = repo.localPlaylists.map { it.id to it.name } + repo.savedPlaylists.map { it.id to it.name }
    val own = repo.localPlaylists.mapTo(HashSet()) { it.id }
    SettingsCard {
        Hint(stringResource(Res.string.kids_desc))
        if (lists.isEmpty()) Text(stringResource(Res.string.kids_no_lists), color = Color.Gray)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            lists.take(60).forEach { (id, name) -> FilterChip(id in chosen, { chosen = if (id in chosen) chosen - id else chosen + id }, { Text(name, maxLines = 1) }) }
        }
        SettingChoice(stringResource(Res.string.kids_time), listOf(0, 15, 30, 45, 60, 90).map { it to if (it == 0) stringResource(Res.string.kids_no_limit) else stringResource(Res.string.sleep_timer_minutes, it) }, minutes) {
            minutes = it
            KidsMode.setMinutes(prefs, it)
        }
        PinField(pin, stringResource(Res.string.kids_pin)) { pin = it }
        Button({
            starting = true
            none = false
            scope.launch {
                val songs = chosen.flatMap { id ->
                    try {
                        if (id in own) repo.localPlaylistTracks(id) else repo.playlistToPlay(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("Kids", "a list could not be read", e)
                        emptyList()
                    }
                }.filter { it.id != null && !it.explicit }.distinctBy { it.id }.take(300)
                if (songs.isEmpty()) none = true else KidsMode.start(platform, songs, pin)
                starting = false
            }
        }, Modifier.padding(top = 8.dp), enabled = !starting && chosen.isNotEmpty() && pin.length == 4) { Text(stringResource(Res.string.kids_start)) }
        if (none) Text(stringResource(Res.string.kids_none), color = Color(0xFFFFB74D), fontSize = 12.sp)
    }
}

@Composable
private fun PinField(pin: String, label: String, onChange: (String) -> Unit) = OutlinedTextField(
    pin, { typed -> onChange(typed.filter(Char::isDigit).take(4)) }, singleLine = true, label = { Text(label) },
    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
)

@Composable
internal fun KidsScreen(player: PlayerController) {
    val platform = LocalAppPlatform.current
    val state by player.shownState()
    var leaving by remember { mutableStateOf(false) }
    var over by remember { mutableStateOf(false) }
    val songs = KidsMode.songs
    LaunchedEffect(KidsMode.until) {
        val until = KidsMode.until
        if (until <= 0) return@LaunchedEffect
        delay((until - currentTimeMillis()).coerceAtLeast(0))
        over = true
        player.pause()
    }
    Column(Modifier.fillMaxSize().background(PageBackground).padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (over) stringResource(Res.string.kids_over) else state.currentTrack?.takeIf { now -> songs.any { it.id == now.id } }?.name.orEmpty(), Modifier.weight(1f), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton({ leaving = true }) { Icon(Icons.Default.Lock, stringResource(Res.string.kids_leave), tint = Color.Gray) }
        }
        if (!over) {
            LazyVerticalGrid(GridCells.Adaptive(140.dp), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(songs) { i, song ->
                    Column(Modifier.clip(rounded(18.dp)).background(if (song.id == state.currentTrack?.id) AccentColor.copy(alpha = 0.35f) else tone(0x1E)).clickable { player.loadPlaylist(songs, i) }) {
                        AsyncImage(song.effectiveCoverUrl(), null, Modifier.fillMaxWidth().aspectRatio(1f), contentScale = ContentScale.Crop)
                        Text(song.name, Modifier.padding(8.dp), color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
                FilledIconButton({ player.togglePlayPause() }, Modifier.size(76.dp)) {
                    Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, stringResource(if (state.isPlaying) Res.string.kids_pause else Res.string.kids_play), Modifier.size(44.dp))
                }
                FilledIconButton({ player.skipToNext() }, Modifier.size(76.dp)) { Icon(Icons.Default.SkipNext, stringResource(Res.string.kids_next), Modifier.size(44.dp)) }
            }
        }
    }
    if (leaving) {
        var pin by remember { mutableStateOf("") }
        var wrong by remember { mutableIntStateOf(0) }
        // Ten thousand numbers are soon tried by small fingers.
        var waiting by remember { mutableStateOf(false) }
        LaunchedEffect(wrong) { if (wrong >= 3) { waiting = true; delay(10_000L * (wrong - 2)); waiting = false } }
        AlertDialog(
            onDismissRequest = { leaving = false }, containerColor = solid(0x1E),
            title = { Text(stringResource(Res.string.kids_leave)) },
            text = { Column { PinField(pin, stringResource(Res.string.kids_pin)) { pin = it }; if (wrong > 0) Text(stringResource(Res.string.kids_wrong), color = Color(0xFFE57373), fontSize = 12.sp) } },
            confirmButton = { TextButton({ if (KidsMode.leave(platform.prefs(), pin)) leaving = false else { wrong++; pin = "" } }, enabled = pin.length == 4 && !waiting) { Text(stringResource(Res.string.ok), color = AccentColor) } },
            dismissButton = { TextButton({ leaving = false }) { Text(stringResource(Res.string.cancel), color = Color.Gray) } },
        )
    }
}
