// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/CompareVersions.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SameBar
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.ui.formatMinSec
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import kotlin.time.TimeSource

private const val EVERY_BARS = 4

private sealed interface Compared {
    data object Listening : Compared
    data object Unheard : Compared
    data class Ready(val songs: List<SongInsight>, val same: SameBar?) : Compared
}

/** What sounds, from where, and the moment it was asked for: another of the same starts it again. */
private data class Sounding(val which: Int, val fromMs: Long, val time: Int)

/** Two recordings of a song, one at a time: a touch goes to the other at the bar that was sounding. */
@Composable
internal fun CompareVersions(first: FullTrack, second: FullTrack, player: PlayerController) {
    val songs = remember(first.id, second.id) { listOf(first, second) }
    var state by remember(songs) { mutableStateOf<Compared>(Compared.Listening) }
    var now by remember(songs) { mutableStateOf<Sounding?>(null) }
    var atMs by remember(songs) { mutableLongStateOf(0L) }
    var alone by remember { mutableStateOf(false) }
    var started by remember(songs) { mutableStateOf<Pair<Sounding, TimeSource.Monotonic.ValueTimeMark>?>(null) }

    LaunchedEffect(songs) {
        // Where it was being heard, when it was.
        val here = player.state.value.let { if (it.currentTrack?.id == first.id) player.positionNow() else 0L }
        val heard = SongInsights.asked("compare") {
            coroutineScope {
                launch { player.prepareSamples(songs.map { it to 0L }) }
                songs.map { async { heard(it, player) } }.awaitAll()
            }
        }.orEmpty().filterNotNull()
        state = if (heard.size < 2) Compared.Unheard else Compared.Ready(heard, withContext(Dispatchers.Default) { SameBar.of(heard[0], heard[1]) })
        if (heard.size == 2) now = Sounding(0, here.takeIf { it > 0 } ?: heard[0].startsMs, 0)
    }
    DisposableEffect(songs) { onDispose { player.endSample() } }

    fun other() {
        val ready = state as? Compared.Ready ?: return
        val from = now ?: return
        val to = 1 - from.which
        val (a, b) = ready.songs[from.which] to ready.songs[to]
        val twin = ready.same?.at(atMs, ofFirst = from.which == 0)?.second
            // With no bars to go by, as far into it as this one was.
            ?: (b.startsMs + (atMs - a.startsMs).coerceAtLeast(0) * (b.endsMs - b.startsMs) / (a.endsMs - a.startsMs).coerceAtLeast(1))
        now = Sounding(to, twin.coerceIn(0, maxOf(0, b.durationMs - 1_000)), from.time + 1)
    }

    LaunchedEffect(now, alone) {
        val one = now ?: return@LaunchedEffect
        val ready = state as? Compared.Ready ?: return@LaunchedEffect
        // Only the switch was touched: what sounds goes on.
        val going = started?.takeIf { it.first == one }
        val since = going?.second ?: run {
            atMs = one.fromMs
            player.playSample(songs[one.which], one.fromMs)
            if (!player.sampleSounds()) return@LaunchedEffect
            TimeSource.Monotonic.markNow().also { started = one to it }
        }
        val until = if (alone) ready.same?.barsOn(maxOf(one.fromMs, atMs), EVERY_BARS, one.which == 0) else null
        val end = ready.songs[one.which].durationMs
        while (atMs < end) {
            delay(50)
            atMs = one.fromMs + since.elapsedNow().inWholeMilliseconds
            if (until != null && atMs >= until) return@LaunchedEffect other()
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val ready = state as? Compared.Ready
        songs.forEachIndexed { i, song ->
            val on = now?.which == i
            Surface(
                onClick = { if (!on) other() }, enabled = ready != null, color = tone(if (on) 0x33 else 0x26), contentColor = Color.White, shape = rounded(12.dp),
                border = if (on) BorderStroke(2.dp, AccentColor) else null, modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(song.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(song.artists.joinToString(", ") { it.name }, color = Color.LightGray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ready?.songs?.get(i)?.let { Text(factsOf(it), color = Color.Gray, fontSize = 12.sp) }
                }
            }
        }
        when {
            state == Compared.Listening -> {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentColor)
                Hint(stringResource(Res.string.compare_listening))
            }
            ready == null -> Hint(stringResource(Res.string.compare_unheard))
            else -> {
                val playing = now ?: return@Column
                val whole = ready.songs[playing.which].durationMs.coerceAtLeast(1)
                var dragged by remember(playing) { mutableStateOf<Float?>(null) }
                Slider(
                    dragged ?: (atMs.toFloat() / whole).coerceIn(0f, 1f), { dragged = it },
                    onValueChangeFinished = { dragged?.let { now = Sounding(playing.which, (it * whole).toLong(), playing.time + 1) } },
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button({ other() }) { Text(stringResource(Res.string.compare_other)) }
                    if (ready.same != null) FilterChip(alone, { alone = !alone }, { Text(stringResource(Res.string.compare_alone, EVERY_BARS)) })
                    Spacer(Modifier.weight(1f))
                    Text(formatMinSec(atMs / 60_000, atMs / 1000 % 60), color = Color.Gray, fontSize = 13.sp)
                }
                if (ready.same == null) Hint(stringResource(Res.string.compare_no_bars))
            }
        }
    }
}

/** What is known of [song], which is listened to now if it never was. */
private suspend fun heard(song: FullTrack, player: PlayerController): SongInsight? {
    val id = song.id ?: return null
    SongInsights.of(id)?.takeIf { it.meter != null }?.let { return it }
    val url = player.urlOf(song) ?: return null
    return SongInsights.ears.listen(id, url)?.also { SongInsights.heard(song) }
}
