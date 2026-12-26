package com.varuna.rustify.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.Microphone
import com.varuna.rustify.ui.resources.*
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource

private const val TRIES = 3
private const val EACH_MS = 7_000

/** Listens and asks what song it is; [onFound] gets the artist and the title to search for. */
@Composable
fun WhatSongDialog(microphone: Microphone, onFound: (String) -> Unit, onDismiss: () -> Unit) {
    var again by remember { mutableIntStateOf(0) }
    // Null while it listens.
    var ended by remember(again) { mutableStateOf<org.jetbrains.compose.resources.StringResource?>(null) }
    LaunchedEffect(again) {
        try {
            repeat(TRIES) {
                val sound = microphone.record(EACH_MS) ?: run { ended = Res.string.what_song_no_mic; return@LaunchedEffect }
                CoreRequests.recognize(sound.at16k())?.let { song -> onFound("${song.artist} ${song.title}"); return@LaunchedEffect }
            }
            ended = Res.string.what_song_unknown
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("WhatSong", "not recognised", e)
            ended = Res.string.common_something_wrong
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        title = { Text(stringResource(Res.string.what_song), color = Color.White) },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (ended == null) CircularProgressIndicator(color = Color(0xFF1DB954))
                Text(stringResource(ended ?: Res.string.what_song_listening), color = Color.LightGray)
            }
        },
        confirmButton = { if (ended != null) TextButton(onClick = { again++ }) { Text(stringResource(Res.string.general_retry), color = Color(0xFF1DB954)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel), color = Color.LightGray) } },
    )
}
