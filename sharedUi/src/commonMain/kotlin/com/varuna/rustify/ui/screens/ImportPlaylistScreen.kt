package com.varuna.rustify.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.ListedSong
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.rememberOpenTextFile
import com.varuna.rustify.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Songs looked for at a time. */
private const val AT_ONCE = 4

/**
 * A playlist from elsewhere: a link, a file or its lines, each song looked for on YouTube Music and
 * the ones found kept as a playlist of this app. The ones not found are named, not passed over.
 */
@Composable
fun ImportPlaylistScreen(repo: YtMusicRepository, onOpen: (id: String, name: String) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var done by remember { mutableStateOf(0) }
    var total by remember { mutableStateOf(0) }
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var missing by remember { mutableStateOf<List<ListedSong>>(emptyList()) }
    var made by remember { mutableStateOf<Pair<String, String>?>(null) }
    val untitled = stringResource(Res.string.import_untitled)

    fun start(source: String) {
        if (working || source.isBlank()) return
        working = true; failed = false; made = null; missing = emptyList(); done = 0; total = 0
        scope.launch {
            try {
                val list = CoreRequests.playlistRead(source)
                total = list.songs.size
                if (list.songs.isEmpty()) { failed = true; return@launch }
                val found = ArrayList<YtmTrack>()
                val lost = ArrayList<ListedSong>()
                for (some in list.songs.chunked(AT_ONCE)) {
                    val answers = coroutineScope { some.map { song -> async { song to CoreRequests.playlistFind(song) } }.awaitAll() }
                    for ((song, track) in answers) if (track != null) found += track else lost += song
                    done += some.size
                    missing = lost.toList()
                }
                if (found.isEmpty()) return@launch
                val playlist = repo.createPlaylist(name.trim().ifEmpty { list.name.ifEmpty { untitled } })
                found.forEach { repo.addToPlaylist(playlist.localId, it) }
                made = playlist.localId to playlist.name
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ImportPlaylist", "not imported", e)
                failed = true
            } finally {
                working = false
            }
        }
    }
    val open = rememberOpenTextFile(listOf("*/*")) { picked ->
        picked?.fold(
            onSuccess = { file -> if (name.isBlank()) name = file.name.substringBeforeLast('.'); start(file.text) },
            onFailure = { failed = true },
        )
    }

    FeedScaffold(stringResource(Res.string.import_playlist), onBack) { modifier ->
        LazyColumn(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(Res.string.import_playlist_desc), color = Color.LightGray, fontSize = 13.sp) }
            item {
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 8, enabled = !working,
                    placeholder = { Text("https://www.deezer.com/playlist/…\nhttps://music.apple.com/…\nQueen - Killer Queen", color = Color.Gray) },
                )
            }
            // Easter egg: a list to try it with, the songs the stands of one part are named after.
            if (!working && callsStands(text)) item {
                Column(Modifier.fillMaxWidth()) {
                    Text("「スタンド」 ゴゴゴゴ", color = Color(0xFFFFD700), fontSize = 20.sp, fontWeight = FontWeight.Black)
                    for (part in STAND_PARTS) TextButton(onClick = { text = part.songs; name = part.name }) {
                        Text("${part.number}  ${part.name}", color = Color(0xFFCE93D8), fontWeight = FontWeight.Bold)
                    }
                }
            }
            item { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !working, label = { Text(stringResource(Res.string.import_name)) }) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { start(text) }, enabled = !working && text.isNotBlank()) { Text(stringResource(Res.string.import_go)) }
                    TextButton(onClick = open, enabled = !working) { Text(stringResource(Res.string.import_file)) }
                }
            }
            if (working) item {
                Text(if (total == 0) stringResource(Res.string.import_reading) else stringResource(Res.string.import_progress, done, total), color = Color.LightGray)
                if (total > 0) LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            }
            if (failed) item { Text(stringResource(Res.string.import_failed), color = Color(0xFFE57373)) }
            made?.let { (id, title) ->
                item { Button(onClick = { onOpen(id, title) }) { Text(stringResource(Res.string.import_done, title, total - missing.size)) } }
            }
            if (missing.isNotEmpty()) {
                item { FeedHeading(stringResource(Res.string.import_missing, missing.size)) }
                items(missing) { song -> Text((song.artists + song.title).joinToString(" - "), color = Color.Gray, fontSize = 13.sp) }
            }
        }
    }
}
