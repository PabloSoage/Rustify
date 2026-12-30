package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TasteBlend
import com.varuna.rustify.bridge.TrackStubs
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.components.PlaylistHome
import com.varuna.rustify.ui.components.PlaylistPicker
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private const val NAME = "blend_name"

/**
 * A playlist for two. Each gives the other a text with what they have been playing, over whatever they talk on, and it is
 * mixed here: there is no server in between, and nothing leaves until it is shared by hand.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlendScreen(spotifyRepo: SpotifyRepository, onPlay: (List<FullTrack>, Int) -> Unit, onBack: () -> Unit) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(platform.prefs().getString(NAME).orEmpty()) }
    var theirs by rememberSaveable { mutableStateOf("") }
    var blend by remember { mutableStateOf<TasteBlend?>(null) }
    var busy by remember { mutableStateOf(false) }

    /** One thing at a time, and what goes wrong is said. */
    fun work(what: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                what()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                platform.toast(e.message ?: "Error", long = true)
            } finally {
                busy = false
            }
        }
    }

    fun share(copy: Boolean) = work {
        platform.prefs().putString(NAME, name.trim())
        val taste = CoreRequests.tasteWrite(name.trim())
        when {
            taste.songs == 0 -> platform.toast(Res.string.blend_nothing_played, long = true)
            copy || !platform.share(taste.text) -> {
                platform.copyToClipboard("Rustify", taste.text)
                platform.toast(Res.string.blend_copied)
            }
        }
    }

    fun mix(text: String) = work {
        theirs = text
        blend = CoreRequests.tasteBlend(text)
        if (blend == null) platform.toast(Res.string.blend_not_one, long = true)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = PageBackground,
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text(stringResource(Res.string.blend), color = Color.White, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { if (blend != null) blend = null else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                    }
                },
                actions = { if (busy) CircularProgressIndicator(Modifier.padding(16.dp), strokeWidth = 2.dp, color = AccentColor) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PageBackground),
            )
        },
    ) { padding ->
        val made = blend
        if (made != null) BlendOf(made, spotifyRepo, onPlay, Modifier.padding(padding))
        else LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(stringResource(Res.string.blend_desc), color = Color.Gray, fontSize = 14.sp) }
            item { Text("1. " + stringResource(Res.string.blend_give), color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp)) }
            item {
                OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.blend_name)) })
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { share(copy = false) }) { Text(stringResource(Res.string.track_menu_share)) }
                    OutlinedButton(onClick = { share(copy = true) }) { Text(stringResource(Res.string.blend_copy)) }
                }
            }
            item { Text(stringResource(Res.string.blend_what_goes), color = Color.Gray, fontSize = 12.sp) }
            item { Text("2. " + stringResource(Res.string.blend_take), color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp)) }
            item {
                OutlinedTextField(theirs, { theirs = it }, Modifier.fillMaxWidth(), maxLines = 3, label = { Text(stringResource(Res.string.blend_paste_here)) })
            }
            item {
                Button(onClick = { mix(theirs.ifBlank { platform.readClipboard().orEmpty() }) }) { Text(stringResource(Res.string.blend_make)) }
            }
        }
    }
}

@Composable
private fun BlendOf(blend: TasteBlend, spotifyRepo: SpotifyRepository, onPlay: (List<FullTrack>, Int) -> Unit, modifier: Modifier) {
    val songs = remember(blend) { blend.songs.map { TrackStubs.of(it.trackId, it.title, it.artist, it.durationMs) } }
    var adding by remember { mutableStateOf(false) }
    // A playlist is kept in one place, so what is kept is the part of the mix that most of it is from.
    val home = remember(songs) { songs.groupBy { PlaylistHome.of(it) }.maxByOrNull { it.value.size }?.value.orEmpty() }
    if (adding) PlaylistPicker(home, spotifyRepo, onDismiss = { adding = false })
    LazyColumn(modifier.fillMaxSize()) {
        item {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${blend.alike}%", color = AccentColor, fontSize = 64.sp, fontWeight = FontWeight.Black)
                Text(
                    if (blend.name.isBlank()) stringResource(Res.string.blend_alike) else stringResource(Res.string.blend_alike_with, blend.name),
                    color = Color.White, fontSize = 16.sp,
                )
                Text(
                    if (blend.artists.isEmpty()) stringResource(Res.string.blend_no_artists)
                    else stringResource(Res.string.blend_artists, blend.artists.joinToString(", ")),
                    color = Color.Gray, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp),
                )
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onPlay(songs, 0) }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Text(stringResource(Res.string.tile_play))
                    }
                    OutlinedButton(onClick = { adding = true }) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                        Text(stringResource(Res.string.track_menu_add_playlist))
                    }
                }
            }
        }
        itemsIndexed(songs) { i, song ->
            val from = blend.songs[i]
            Column {
                TrackRowItem(i + 1, song, fallbackCoverUrl = null, onClick = { onPlay(songs, i) })
                if (from.theirs) Text(
                    if (from.mine) stringResource(Res.string.blend_both) else blend.name.ifBlank { stringResource(Res.string.blend_theirs) },
                    color = AccentColor, fontSize = 11.sp, modifier = Modifier.padding(start = 116.dp, bottom = 4.dp),
                )
            }
        }
    }
}
