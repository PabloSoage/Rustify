// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/DjSheets.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GetApp
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.player.DjFormat
import com.varuna.rustify.player.GivenMixes
import com.varuna.rustify.player.Karaoke
import com.varuna.rustify.player.MixSet
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.appFileAt
import com.varuna.rustify.ui.components.AppMenu
import com.varuna.rustify.ui.components.AppMenuItem
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.fileUri
import com.varuna.rustify.ui.rememberOpenFile
import com.varuna.rustify.ui.rememberSaveFile
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** The queue to hand over: as a set with its mixes, or as a list for a DJ's own program. */
@Composable
internal fun QueueShare(player: PlayerController) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    val songs = player.shownState().value.queue
    val name = player.activeSavedQueue.collectAsState().value ?: "Rustify"
    var open by remember { mutableStateOf(false) }
    val save = rememberSaveFile("application/octet-stream") { r -> if (r != null) platform.toast(if (r.isSuccess) Res.string.practise_exported else Res.string.practise_export_failed) }
    val read = rememberOpenFile(listOf("application/json", "application/octet-stream", "*/*"), { _, bytes -> checkNotNull(MixSet.read(bytes.decodeToString())) }) { r ->
        r?.onSuccess { set ->
            GivenMixes.keep(platform.filesDir, set)
            player.loadPlaylist(set.songs)
        }?.onFailure { platform.toast(Res.string.set_not_one) }
    }
    Box {
        IconButton({ open = true }) { Icon(Icons.Default.IosShare, stringResource(Res.string.set_share), tint = Color.White) }
        AppMenu(open, { open = false }) {
            if (songs.isNotEmpty()) AppMenuItem(stringResource(Res.string.set_save), Icons.Default.GetApp) {
                open = false
                scope.launch {
                    val text = MixSet.of(name, songs).write()
                    save("${name.replace(Regex("[\\\\/:*?\"<>|]"), "_")}.rustify-set.json") { it.write(text.encodeToByteArray()) }
                }
            }
            AppMenuItem(stringResource(Res.string.set_open), Icons.Default.FileOpen) { open = false; read() }
            if (songs.isNotEmpty()) DjFormat.entries.forEach { format ->
                AppMenuItem(format.title, Icons.Default.Album) {
                    open = false
                    scope.launch {
                        val text = SongInsights.asked("djExport") { format.write(name, songs, platform) } ?: return@launch platform.toast(Res.string.practise_export_failed)
                        save("${name.replace(Regex("[\\\\/:*?\"<>|]"), "_")}.${format.ending}") { it.write(text.encodeToByteArray()) }
                    }
                }
            }
        }
    }
}

private sealed interface Making {
    data class Apart(val which: FullTrack, val state: Karaoke.State) : Making
    data class Mixing(val part: Float) : Making
    data class Failed(val why: String) : Making
}

/** The voice of [track] over another song's music, or the other way round. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MashupSheet(track: FullTrack, player: PlayerController, onDismiss: () -> Unit) {
    val platform = LocalAppPlatform.current
    var voiceOfThis by remember { mutableStateOf(true) }
    var other by remember { mutableStateOf<FullTrack?>(null) }
    var making by remember { mutableStateOf<Making?>(null) }
    var songs by remember { mutableStateOf<List<FullTrack>>(emptyList()) }
    val queue = player.shownState().value.queue
    LaunchedEffect(track.id) {
        val goes = SongInsights.asked("songGoesWith") { CoreRequests.songGoesWith(track.id.orEmpty(), 60) }.orEmpty().map { it.song.toFullTrack() }
        songs = (goes + queue).filter { it.id != track.id && Karaoke.worthIt(it) }.distinctBy { it.id }
    }
    LaunchedEffect(other) {
        val with = other ?: return@LaunchedEffect
        val (voice, base) = if (voiceOfThis) track to with else with to track
        try {
            for (one in listOf(voice, base)) {
                making = Making.Apart(one, Karaoke.State.Working(0f))
                val url = player.urlOf(one)
                val there = url != null && Karaoke.prepare(one, url, platform.prefs()) { making = Making.Apart(one, it) }
                if (!there) {
                    if ((making as? Making.Apart)?.state is Karaoke.State.Working) making = Making.Failed("")
                    other = null
                    return@LaunchedEffect
                }
                // Its beats are needed too, and it may never have been listened to.
                if (SongInsights.of(one.id!!)?.meter == null) SongInsights.ears.listen(one.id!!, url)?.let { SongInsights.heard(one) }
            }
            while (true) {
                val now = CoreRequests.mashup(Karaoke.folder.orEmpty(), voice.id!!, base.id!!)
                val path = now.path
                if (path != null) {
                    val made = FullTrack(
                        id = TrackRef.PREFIX_LOCAL + appFileAt(path).fileUri(), name = "${voice.name} × ${base.name}",
                        artists = voice.artists + base.artists, album = base.album, durationMs = base.durationMs,
                    )
                    player.loadAndPlay(made)
                    onDismiss()
                    return@LaunchedEffect
                }
                making = Making.Mixing(now.part)
                delay(300)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            making = Making.Failed(e.message.orEmpty())
            other = null
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(stringResource(if (voiceOfThis) Res.string.mashup_voice_of else Res.string.mashup_music_of, track.name), Modifier.padding(horizontal = 16.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            Text(stringResource(if (voiceOfThis) Res.string.mashup_pick_music else Res.string.mashup_pick_voice), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Color.Gray, fontSize = 13.sp)
            TextButton({ voiceOfThis = !voiceOfThis }, Modifier.padding(horizontal = 4.dp), enabled = other == null) { Text(stringResource(Res.string.mashup_swap), color = AccentColor) }
            val said = when (val now = making) {
                null -> null
                is Making.Apart -> "${now.which.name}: ${karaokeSaid(now.state).orEmpty()}"
                is Making.Mixing -> stringResource(Res.string.mashup_mixing)
                is Making.Failed -> stringResource(if ("tempo" in now.why) Res.string.mashup_tempos else if ("beat" in now.why || "bars" in now.why) Res.string.practise_no_beat else Res.string.common_something_wrong)
            }
            said?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Color.LightGray, fontSize = 13.sp) }
            val part = when (val now = making) {
                is Making.Apart -> (now.state as? Karaoke.State.Working)?.part
                is Making.Mixing -> now.part
                else -> null
            }
            if (part != null) LinearProgressIndicator({ part }, Modifier.fillMaxWidth().padding(16.dp), color = AccentColor)
            if (songs.isEmpty()) Text(stringResource(Res.string.mashup_queue), Modifier.padding(16.dp), color = Color.Gray)
            if (other == null) LazyColumn(Modifier.fillMaxHeight(0.6f)) {
                itemsIndexed(songs) { i, song -> TrackRowItem(i + 1, song, fallbackCoverUrl = null, onClick = { other = song }) }
            }
        }
    }
}
