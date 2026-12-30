// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SmartPlaylistsScreen.kt
@file:OptIn(ExperimentalMaterial3Api::class)

package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SmartOrder
import com.varuna.rustify.bridge.SmartPlaylist
import com.varuna.rustify.bridge.SmartPlaylists
import com.varuna.rustify.bridge.SmartRules
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val Green get() = AccentColor

/** The playlists made of rules: the list, one open, and the editor. */
@Composable
fun SmartPlaylistsScreen(
    spotifyRepo: SpotifyRepository,
    onPlay: (List<FullTrack>, Int) -> Unit,
    onShuffle: (List<FullTrack>) -> Unit,
    onBack: () -> Unit,
) {
    val prefs = LocalAppPlatform.current.prefs()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val ready = listOf(
        SmartPlaylist(stringResource(Res.string.smart_ready_top), SmartRules(playedWithin = 30)),
        SmartPlaylist(stringResource(Res.string.smart_ready_new), SmartRules(foundWithin = 30, order = SmartOrder.Newest)),
        SmartPlaylist(stringResource(Res.string.smart_ready_once), SmartRules(maxPlays = 1, noSkipped = true, order = SmartOrder.Shuffled)),
        SmartPlaylist(stringResource(Res.string.smart_ready_rested), SmartRules(minPlays = 5, notPlayedFor = 60, order = SmartOrder.Oldest)),
        SmartPlaylist(stringResource(Res.string.smart_ready_long), SmartRules(shortestMin = 7)),
    )
    var mine by remember { mutableStateOf(SmartPlaylists.read(prefs)) }
    LaunchedEffect(Unit) { if (SmartPlaylists.makeDue(prefs) { spotifyRepo.likedIds() }) mine = SmartPlaylists.read(prefs) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<SmartPlaylist?>(null) }
    var replacing by remember { mutableStateOf<String?>(null) }
    val shown = (mine + ready).firstOrNull { it.name == open }
    val newName = stringResource(Res.string.smart_new)

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        containerColor = PageBackground,
        topBar = {
            TopAppBar(
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                title = { Text(shown?.name ?: stringResource(Res.string.smart_playlists), color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = { if (shown != null) open = null else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                    }
                },
                actions = {
                    if (shown == null) IconButton(onClick = { replacing = null; editing = SmartPlaylist("", SmartRules()) }) {
                        Icon(Icons.Default.Add, contentDescription = newName, tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PageBackground),
            )
        },
    ) { padding ->
        if (shown != null) SmartSongs(shown, spotifyRepo, onPlay, onShuffle, Modifier.padding(padding))
        else LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item { Text(stringResource(Res.string.smart_playlists_desc), color = Color.Gray, fontSize = 13.sp, modifier = Modifier.padding(16.dp)) }
            items(mine, key = { "m" + it.name }) { playlist ->
                Row(Modifier.fillMaxWidth().clickable { open = playlist.name }.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(playlist.name, color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { replacing = playlist.name; editing = playlist }) {
                        Icon(Icons.Default.Edit, contentDescription = stringResource(Res.string.playlist_edit_title), tint = Color.LightGray)
                    }
                    IconButton(onClick = { SmartPlaylists.delete(prefs, playlist.name); mine = SmartPlaylists.read(prefs) }) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(Res.string.smart_delete), tint = Color.LightGray)
                    }
                }
            }
            items(ready, key = { "r" + it.name }) { playlist ->
                Text(
                    playlist.name, color = Color.White, fontSize = 16.sp,
                    modifier = Modifier.fillMaxWidth().clickable { open = playlist.name }.padding(16.dp),
                )
            }
        }
    }
    editing?.let { start ->
        SmartEditor(start, taken = (mine + ready).map { it.name } - setOfNotNull(replacing), onDismiss = { editing = null }) {
            SmartPlaylists.save(prefs, it, replacing)
            mine = SmartPlaylists.read(prefs)
            editing = null
            if (it.said.isNotEmpty()) scope.launch { SmartPlaylists.makeDue(prefs) { spotifyRepo.likedIds() }; mine = SmartPlaylists.read(prefs) }
        }
    }
}

@Composable
private fun SmartSongs(
    playlist: SmartPlaylist, spotifyRepo: SpotifyRepository, onPlay: (List<FullTrack>, Int) -> Unit, onShuffle: (List<FullTrack>) -> Unit,
    modifier: Modifier,
) {
    val rules = playlist.rules
    var songs by remember(playlist) { mutableStateOf<List<FullTrack>?>(null) }
    var failed by remember(playlist) { mutableStateOf<String?>(null) }
    LaunchedEffect(playlist) {
        try {
            songs = if (playlist.said.isNotEmpty()) playlist.songs.map { it.toFullTrack() } else CoreRequests.smartPlaylist(rules, if (rules.likedOnly) spotifyRepo.likedIds() else emptyList()).map { it.toFullTrack() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = e.message ?: "Error"
        }
    }
    val found = songs
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (playlist.said.isNotEmpty()) Text(
            "«${playlist.said.joinToString("» «")}»\n" + stringResource(Res.string.said_next, com.varuna.rustify.ui.formatDateTime(playlist.next)),
            color = Color.Gray, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        when {
            failed != null -> Text(failed!!, color = Color.Gray, modifier = Modifier.padding(32.dp))
            found == null -> CircularProgressIndicator(color = Green, modifier = Modifier.padding(32.dp))
            found.isEmpty() -> Text(stringResource(Res.string.smart_nothing), color = Color.Gray, modifier = Modifier.padding(32.dp))
            else -> {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${found.size}", color = Color.Gray, modifier = Modifier.weight(1f))
                    IconButton(onClick = { onShuffle(found) }) { Icon(Icons.Default.Shuffle, contentDescription = stringResource(Res.string.cd_shuffle_play), tint = Color.White) }
                    IconButton(onClick = { onPlay(found, 0) }) { Icon(Icons.Default.PlayArrow, contentDescription = stringResource(Res.string.travel_play), tint = Green) }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(found) { i, song ->
                        SearchResultRow(
                            title = song.name, subtitle = song.artists.joinToString(", ") { it.name },
                            imageUrl = song.album?.images?.firstOrNull()?.url, onClick = { onPlay(found, i) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartEditor(start: SmartPlaylist, taken: List<String>, onDismiss: () -> Unit, onSave: (SmartPlaylist) -> Unit) {
    var name by remember { mutableStateOf(start.name) }
    var rules by remember { mutableStateOf(start.rules) }
    var keep by remember { mutableStateOf(start.keep) }
    var said by remember { mutableStateOf(start.said.joinToString("\n")) }
    val wasSaid = start.said.isNotEmpty()
    val orders = listOf(
        SmartOrder.MostPlayed to Res.string.smart_order_most, SmartOrder.Recent to Res.string.smart_order_recent,
        SmartOrder.Oldest to Res.string.smart_order_oldest, SmartOrder.Newest to Res.string.smart_order_newest,
        SmartOrder.Shuffled to Res.string.smart_order_shuffled,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = solid(0x1E),
        title = { Text(stringResource(Res.string.smart_new), color = Color.White) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(Res.string.common_name)) }, singleLine = true)
                if (wasSaid) {
                    OutlinedTextField(said, { said = it }, label = { Text(stringResource(Res.string.said_words)) })
                    com.varuna.rustify.ui.components.KeptBySelfEditor(keep) { keep = it }
                    NumberRule(stringResource(Res.string.smart_most), keep.most) { keep = keep.copy(most = it.coerceIn(1, SmartPlaylists.LONGEST)) }
                    Text(stringResource(Res.string.said_rules), color = Color.Gray, fontSize = 13.sp)
                }
                NumberRule(stringResource(Res.string.smart_min_plays), rules.minPlays) { rules = rules.copy(minPlays = it) }
                NumberRule(stringResource(Res.string.smart_max_plays), rules.maxPlays) { rules = rules.copy(maxPlays = it) }
                NumberRule(stringResource(Res.string.smart_played_within), rules.playedWithin) { rules = rules.copy(playedWithin = it) }
                NumberRule(stringResource(Res.string.smart_not_played_for), rules.notPlayedFor) { rules = rules.copy(notPlayedFor = it) }
                NumberRule(stringResource(Res.string.smart_found_within), rules.foundWithin) { rules = rules.copy(foundWithin = it) }
                NumberRule(stringResource(Res.string.smart_shortest), rules.shortestMin) { rules = rules.copy(shortestMin = it) }
                NumberRule(stringResource(Res.string.smart_longest), rules.longestMin) { rules = rules.copy(longestMin = it) }
                OutlinedTextField(rules.artists, { rules = rules.copy(artists = it) }, label = { Text(stringResource(Res.string.smart_artists)) }, singleLine = true)
                if (!wasSaid) NumberRule(stringResource(Res.string.smart_most), rules.most) { rules = rules.copy(most = it) }
                SettingSwitchRow(stringResource(Res.string.smart_liked_only), "", rules.likedOnly) { rules = rules.copy(likedOnly = it) }
                SettingSwitchRow(stringResource(Res.string.smart_no_skipped), "", rules.noSkipped) { rules = rules.copy(noSkipped = it) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    orders.forEach { (order, label) ->
                        FilterChip(
                            selected = rules.order == order, onClick = { rules = rules.copy(order = order) }, label = { Text(stringResource(label)) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && name.trim() !in taken, onClick = {
                val words = said.lines().map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { start.said }
                // Made again at once with what changed.
                onSave(start.copy(name = name.trim(), rules = rules, said = words, keep = keep, next = 0))
            }) {
                Text(stringResource(Res.string.ytm_save), color = if (name.isNotBlank() && name.trim() !in taken) Green else Color.Gray)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel), color = Color.LightGray) } },
    )
}

/** A number of a rule; empty is 0, which is "no such rule". */
@Composable
private fun NumberRule(label: String, value: Int, onChange: (Int) -> Unit) {
    OutlinedTextField(
        if (value == 0) "" else value.toString(), { text -> onChange(text.filter { it in '0'..'9' }.take(5).toIntOrNull() ?: 0) },
        label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}
