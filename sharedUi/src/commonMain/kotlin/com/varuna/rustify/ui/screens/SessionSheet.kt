// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SessionSheet.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.Chapter
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.LocalAlbums
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SessionAsk
import com.varuna.rustify.bridge.SessionProgress
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.components.formatDuration
import com.varuna.rustify.ui.rememberOpenTextFile
import com.varuna.rustify.ui.rememberSaveTextFile
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

/** From here on, a recording may be of several songs. */
private const val LONG_MS = 10 * 60_000

fun isLongRecording(track: FullTrack): Boolean = track.durationMs >= LONG_MS && TrackRef.parse(track.id).let { it != null && it !is TrackRef.Radio }

/** The songs of a long recording: to find out which they are, go to each, and cut it into them (`session.rs` in the core). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionSheet(track: FullTrack, player: PlayerController, onDismiss: () -> Unit) {
    val platform = LocalAppPlatform.current
    val services = LocalAppServices.current
    val scope = rememberCoroutineScope()
    val id = track.id.orEmpty()
    var chapters by remember(id) { mutableStateOf<List<Chapter>>(emptyList()) }
    var now by remember(id) { mutableStateOf(SessionProgress()) }
    // Raised to look at how it goes again.
    var asked by remember(id) { mutableStateOf(0) }
    var said by remember(id) { mutableStateOf<String?>(null) }
    val state by player.shownState()
    val here = state.currentTrack?.id == id

    fun keep(new: List<Chapter>) {
        chapters = new
        scope.launch { SongInsights.asked("chaptersKeep") { CoreRequests.chaptersKeep(id, new) } }
    }
    val episode = TrackRef.isStream(id)
    LaunchedEffect(id) { chapters = chaptersOf(track, player) }
    LaunchedEffect(id, asked) {
        // What was started goes on with the sheet closed; opened again, it is seen where it is.
        var seen = false
        var waited = 0
        while (true) {
            now = SongInsights.asked("sessionState") { CoreRequests.sessionState(id) } ?: break
            if (now.running) seen = true
            else if (seen || asked == 0 || now.error != null || ++waited > 40) break
            delay(500)
        }
        if (seen && now.error == null && now.files.isEmpty()) chapters = SongInsights.asked("chapters") { CoreRequests.chapters(id) }.orEmpty()
    }
    fun start(cuts: List<Chapter>, dir: String) {
        said = null
        now = SessionProgress(running = true)
        scope.launch {
            val url = player.urlOf(track)
            if (url == null) { now = SessionProgress(error = "?"); return@launch }
            val begun = SongInsights.asked("sessionStart") { SongInsights.ears.session(SessionAsk(id, track.album?.name?.takeUnless { it == LocalAlbums.UNKNOWN } ?: track.name, dir, cuts), url); true }
            if (begun == true) asked++ else now = SessionProgress(error = "?")
        }
    }
    LaunchedEffect(now.files) {
        if (now.files.isNotEmpty()) said = if (services.moveIn(now.files)) "ok" else "bad"
    }
    val open = rememberOpenTextFile(listOf("application/x-cue", "text/plain", "application/octet-stream", "*/*")) { r ->
        r?.onSuccess { file ->
            scope.launch {
                val read = SongInsights.asked("cueRead") { CoreRequests.cueRead(file.text) }.orEmpty()
                if (read.isEmpty()) platform.toast(Res.string.session_cue_empty) else keep(read)
            }
        }
    }
    val save = rememberSaveTextFile("application/x-cue") { r -> if (r != null) platform.toast(if (r.isSuccess) Res.string.practise_exported else Res.string.practise_export_failed) }
    fun go(to: Chapter) = scope.launch {
        if (!here) {
            player.loadAndPlay(track)
            withTimeoutOrNull(20_000) { player.state.first { it.currentTrack?.id == id && it.isPlaying } } ?: return@launch
        }
        player.seekTo(to.startMs)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(stringResource(if (episode) Res.string.chapters else Res.string.session_title), Modifier.padding(horizontal = 16.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(track.name, Modifier.padding(horizontal = 16.dp), color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val shown = if (now.running && now.chapters.isNotEmpty()) now.chapters else chapters
            if (now.running) {
                val part = if (track.durationMs > 0) (now.doneMs.toFloat() / track.durationMs).coerceIn(0f, 1f) else 0f
                LinearProgressIndicator({ part }, Modifier.fillMaxWidth().padding(16.dp), color = AccentColor)
                TextButton({ scope.launch { SongInsights.asked("sessionStop") { CoreRequests.sessionStop() } } }, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(Res.string.session_stop), color = AccentColor) }
            } else {
                // It would put them over the ones the episode came with.
                if (!episode || chapters.isEmpty()) TextButton({ start(emptyList(), "") }, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(Res.string.session_recognise), color = AccentColor) }
                Row(Modifier.padding(horizontal = 4.dp)) {
                    TextButton(open) { Text(stringResource(Res.string.session_cue_open), color = AccentColor) }
                    if (chapters.isNotEmpty()) TextButton({
                        scope.launch {
                            val file = SmartName.of(track)
                            val text = SongInsights.asked("cueWrite") { CoreRequests.cueWrite("$file.wav", track.name, chapters) } ?: return@launch
                            save("$file.cue") { text }
                        }
                    }) { Text(stringResource(Res.string.session_cue_save), color = AccentColor) }
                }
                if (chapters.size > 1) TextButton({
                    val into = services.writeFolder(SmartName.of(track))
                    if (into == null) said = "nowhere" else start(chapters, into)
                }, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(Res.string.session_cut), color = AccentColor) }
            }
            val word = when {
                now.error != null -> stringResource(Res.string.common_something_wrong)
                said == "ok" -> stringResource(Res.string.session_cut_done, now.files.size)
                said == "bad" -> stringResource(Res.string.practise_export_failed)
                said == "nowhere" -> stringResource(Res.string.session_no_folder)
                shown.isEmpty() && !now.running -> stringResource(Res.string.session_hint)
                else -> null
            }
            word?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Color.LightGray, fontSize = 13.sp) }
            val at = if (here) shown.indexOfLast { it.startMs <= state.positionMs } else -1
            LazyColumn(Modifier.fillMaxHeight(0.6f)) {
                itemsIndexed(shown) { i, one ->
                    Row(Modifier.fillMaxWidth().clickable { go(one) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(formatDuration(one.startMs.toInt()), Modifier.width(72.dp), color = if (i == at) AccentColor else Color.Gray, fontSize = 13.sp)
                        Column(Modifier.weight(1f)) {
                            Text(one.title.ifEmpty { stringResource(Res.string.session_unknown, i + 1) }, color = if (i == at) AccentColor else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (one.artist.isNotEmpty()) Text(one.artist, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

private object SmartName {
    fun of(track: FullTrack): String = track.name.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim(' ', '.').take(100).ifBlank { "Rustify" }
}
