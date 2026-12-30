package com.varuna.rustify.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.varuna.rustify.ui.playPauseLabel
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LrcLibProvider
import com.varuna.rustify.bridge.LyricTiming
import com.varuna.rustify.bridge.LyricsChain
import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.bridge.toLrc
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.formatMinSec
import com.varuna.rustify.player.shownState
import com.varuna.rustify.ui.rememberSaveTextFile
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * A song's lyrics written and timed by hand, for the ones nobody has or that run ahead: the text first, then a tap as each line
 * starts. They are kept on this device as one more source ([LyricsChain.MINE]) and can be taken out as a `.lrc`.
 */
@Composable
internal fun LyricsTimer(track: FullTrack, lyrics: LyricsResult?, player: PlayerController, onChanged: (LyricsResult?) -> Unit, onDismiss: () -> Unit) {
    val trackId = track.id ?: return
    val artist = track.artists.firstOrNull()?.name.orEmpty()
    val platform = LocalAppPlatform.current
    val chain = LocalAppServices.current.lyrics
    val scope = rememberCoroutineScope()
    // The furthest the times got, for coming back to them after a look at the text.
    var reached by remember { mutableStateOf(Draft.timing.takeIf { Draft.trackId == trackId } ?: LyricTiming.of(lyrics)) }
    var text by remember { mutableStateOf(Draft.text.takeIf { Draft.trackId == trackId } ?: reached.lines.joinToString("\n") { it.text }) }
    var timing by remember { mutableStateOf<LyricTiming?>(null) }
    SideEffect { Draft.trackId = trackId; Draft.text = text; Draft.timing = reached }
    val state by player.shownState()
    val position = rememberSmoothPosition(state.positionMs, state.isPlaying)

    fun leaveWith(change: suspend () -> LyricsResult?) {
        scope.launch {
            try {
                onChanged(change())
                onDismiss()
                Draft.trackId = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LyricsTimer", "not kept", e)
                platform.toast(e.message.orEmpty())
            }
        }
    }
    // What was asked to be published, while it is being confirmed; and whether it is on its way.
    var giving by remember { mutableStateOf<LyricsResult?>(null) }
    var sending by remember { mutableStateOf(false) }
    giving?.let { given ->
        AlertDialog(
            onDismissRequest = { giving = null },
            title = { Text(stringResource(Res.string.lyrics_give)) },
            text = { Text(stringResource(Res.string.lyrics_give_what, track.name, artist)) },
            confirmButton = {
                TextButton(onClick = {
                    giving = null
                    sending = true
                    scope.launch {
                        try {
                            LrcLibProvider.publish(track.name, artist, track.album?.name.orEmpty(), track.durationMs / 1000, given)
                            platform.toast(Res.string.lyrics_give_done)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("LyricsTimer", "not published", e)
                            platform.toast("LRCLIB: ${e.message}")
                        } finally {
                            sending = false
                        }
                    }
                }) { Text(stringResource(Res.string.lyrics_give_yes)) }
            },
            dismissButton = { TextButton(onClick = { giving = null }) { Text(stringResource(Res.string.update_cancel)) } },
        )
    }
    val export = rememberSaveTextFile("application/octet-stream") { result ->
        if (result != null) platform.toast(if (result.isSuccess) Res.string.m3u_exported else Res.string.m3u_export_failed)
    }

    Dialog(onDismissRequest = { if (timing != null) timing = null else onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Column(
            Modifier.fillMaxSize().background(com.varuna.rustify.ui.theme.AppBackground).safeDrawingPadding().imePadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(Res.string.lyrics_time), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("${track.name} · $artist", color = Color.Gray, fontSize = 12.sp, maxLines = 1)
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(Res.string.settings_close), tint = Color.White) }
            }
            val now = timing
            if (now == null) {
                Text(stringResource(Res.string.lyrics_time_text), color = Color.Gray, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                OutlinedTextField(text, { text = it }, Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (lyrics?.providerId == LyricsChain.MINE) TextButton(onClick = {
                        leaveWith {
                            chain.dropMine(trackId)
                            chain.getLyrics(trackId, artist, track.name, track.durationMs / 1000)
                        }
                    }) { Text(stringResource(Res.string.lyrics_time_drop), color = Color(0xFFE57373)) }
                    else TextButton(enabled = text.isNotBlank(), onClick = {
                        leaveWith { LyricTiming.of(text).result().also { chain.saveMine(trackId, track.name, artist, it) } }
                    }) { Text(stringResource(Res.string.lyrics_time_text_only)) }
                    Button(enabled = text.isNotBlank(), onClick = {
                        // The times there were still count while the lines are the same ones.
                        val typed = LyricTiming.of(text)
                        if (typed.lines.map { it.text } != reached.lines.map { it.text.trim() }) reached = typed
                        timing = reached
                        player.seekTo(((reached.lines.getOrNull(reached.at - 1)?.timeMs ?: 0) - 3_000).coerceAtLeast(0))
                        player.play()
                    }) { Text(stringResource(Res.string.lyrics_time_start)) }
                }
            } else {
                Timing(now, { timing = it; reached = it }, { position.value }, Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = { player.seekTo((position.value - 5_000).coerceAtLeast(0)) }) { Icon(Icons.Default.Replay5, "-5 s", tint = Color.White) }
                    IconButton(onClick = { player.togglePlayPause() }) {
                        Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, playPauseLabel(state.isPlaying), tint = Color.White)
                    }
                    TextButton(enabled = now.at > 0, onClick = {
                        val back = now.back()
                        timing = back
                        reached = back
                        // A little before the line, to hear it coming.
                        player.seekTo(((now.lines[back.at].timeMs ?: position.value) - 3_000).coerceAtLeast(0))
                    }) { Text(stringResource(Res.string.lyrics_time_back)) }
                }
                Button(
                    enabled = now.at < now.lines.size,
                    onClick = { now.tap(position.value).let { timing = it; reached = it } },
                    modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().height(96.dp),
                ) { Text(stringResource(Res.string.lyrics_time_tap), fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { timing = null }) { Text(stringResource(Res.string.lyrics_time_edit)) }
                    TextButton(enabled = now.isDone, onClick = {
                        export("${"$artist - ${track.name}".replace(Regex("[\\\\/:*?\"<>|]"), "_")}.lrc") { now.result().toLrc(track.name, artist) }
                    }) { Text(".lrc") }
                    TextButton(enabled = now.isDone && !sending && track.durationMs > 0 && artist.isNotBlank(), onClick = { giving = now.result() }) {
                        Text(if (sending) "…" else "LRCLIB")
                    }
                    Button(enabled = now.isDone, onClick = { leaveWith { now.result().also { chain.saveMine(trackId, track.name, artist, it) } } }) {
                        Text(if (now.isDone) stringResource(Res.string.lyrics_time_save) else "${now.timed}/${now.lines.size}")
                    }
                }
            }
        }
    }
}

/** What was being written, so that going back by mistake does not lose it. */
private object Draft {
    var trackId: String? = null
    var text = ""
    var timing: LyricTiming? = null
}

@Composable
private fun Timing(timing: LyricTiming, onChange: (LyricTiming) -> Unit, position: () -> Long, modifier: Modifier) {
    val list = rememberLazyListState()
    LaunchedEffect(timing.at) { list.animateScrollToItem((timing.at - 3).coerceAtLeast(0)) }
    LazyColumn(modifier.fillMaxWidth().padding(vertical = 8.dp), state = list) {
        itemsIndexed(timing.lines) { i, line ->
            val next = i == timing.at
            Row(
                Modifier.fillMaxWidth().clickable { onChange(timing.goTo(i)) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    line.timeMs?.let { stamp(it) } ?: "–:––",
                    color = if (line.timeMs != null) AccentColor else Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(end = 12.dp),
                )
                Text(
                    line.text, color = if (next) Color.White else if (line.timeMs != null) Color.LightGray else Color.Gray,
                    fontSize = if (next) 20.sp else 15.sp, fontWeight = if (next) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f),
                )
                if (line.timeMs != null && i == timing.at - 1) {
                    TextButton(onClick = { onChange(timing.nudge(i, -100)) }) { Text("−0.1") }
                    TextButton(onClick = { onChange(timing.nudge(i, 100)) }) { Text("+0.1") }
                }
            }
        }
    }
    Text(stamp(position()), color = Color.Gray, fontSize = 12.sp)
}

private fun stamp(ms: Long): String = formatMinSec(ms / 60_000, ms / 1000 % 60) + "." + (ms / 100 % 10)
