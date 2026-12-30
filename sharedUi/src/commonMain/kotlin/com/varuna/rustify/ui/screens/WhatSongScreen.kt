package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FeedItem
import com.varuna.rustify.bridge.KnownSongs
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** What each recording lasts, and how many are tried before giving up. */
private const val EACH_MS = 7_000
private const val TRIES = 3

/**
 * "What song is this?": listens and names it. What was recognised is kept, newest first; what was
 * heard with no network waits as a fingerprint and is asked about the next time this opens.
 */
@Composable
fun WhatSongScreen(listenNow: Boolean, onFind: (String) -> Unit, onBack: () -> Unit) {
    val microphone = LocalAppServices.current.rememberMicrophone()
    val scope = rememberCoroutineScope()
    var known by remember { mutableStateOf(KnownSongs()) }
    var listening by rememberSaveable { mutableStateOf(listenNow) }
    var nonStop by rememberSaveable { mutableStateOf(false) }
    var says by remember { mutableStateOf<StringResource?>(null) }

    suspend fun reload(retry: Boolean) {
        runCatching { CoreRequests.recognized(retry) }.onSuccess { known = it }.onFailure { if (it is CancellationException) throw it }
    }
    LaunchedEffect(Unit) { reload(retry = false); if (known.waiting > 0) reload(retry = true) }

    LaunchedEffect(listening) {
        if (!listening || microphone == null) return@LaunchedEffect
        says = null
        try {
            var tries = 0
            while (true) {
                val sound = microphone.record(EACH_MS)
                if (sound == null) { says = Res.string.what_song_no_mic; break }
                val answer = CoreRequests.recognize(sound.at16k(), keep = true)
                if (answer.song != null || answer.waiting) reload(retry = false)
                if (nonStop) continue
                tries++
                if (answer.song != null) break
                if (answer.waiting) { says = Res.string.what_song_waiting; break }
                if (tries >= TRIES) { says = Res.string.what_song_unknown; break }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("WhatSong", "not recognised", e)
            says = Res.string.common_something_wrong
        }
        listening = false
    }

    FeedScaffold(stringResource(Res.string.what_song), onBack) { modifier ->
        LazyColumn(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            if (microphone != null) item {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                        if (listening) CircularProgressIndicator(Modifier.size(136.dp), color = AccentColor)
                        FilledIconButton(
                            onClick = { listening = !listening }, modifier = Modifier.size(120.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentColor, contentColor = Color.Black),
                        ) {
                            Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, contentDescription = stringResource(Res.string.what_song), modifier = Modifier.size(56.dp))
                        }
                    }
                    Text(stringResource(says ?: Res.string.what_song_listening), color = Color.LightGray, fontSize = 13.sp, textAlign = TextAlign.Center)
                    Row(Modifier.clickable { nonStop = !nonStop }, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(Res.string.what_song_non_stop), color = Color.White, modifier = Modifier.padding(end = 12.dp))
                        Switch(checked = nonStop, onCheckedChange = { nonStop = it }, colors = com.varuna.rustify.ui.theme.RustifySwitch.colors())
                    }
                }
            }
            if (known.waiting > 0) item {
                Text(stringResource(Res.string.what_song_pending, known.waiting), color = Color.Gray, modifier = Modifier.fillMaxWidth().padding(16.dp))
            }
            if (known.songs.isNotEmpty()) item { FeedHeading(stringResource(Res.string.what_song_history)) }
            items(known.songs, key = { it.id }) { song ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                        ItemRow(FeedItem(song.id, song.title, "${song.artist} · ${com.varuna.rustify.ui.relativeTimeSpan(song.at)}", song.image)) { onFind("${song.artist} ${song.title}") }
                    }
                    IconButton(onClick = { scope.launch { runCatching { CoreRequests.forgetSong(song.id) }; reload(retry = false) } }) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(Res.string.what_song_forget), tint = Color.Gray)
                    }
                }
            }
        }
    }
}
