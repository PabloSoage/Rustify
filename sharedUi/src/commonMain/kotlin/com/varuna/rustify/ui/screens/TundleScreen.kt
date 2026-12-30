// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/TundleScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.components.Choice
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.OwnTundle
import com.varuna.rustify.bridge.Tundle
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.rememberShareImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.shareFile
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toPngBytes
import com.varuna.rustify.util.deviceZoneOffsetsJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

private val Green get() = AccentColor

/** The games: one song a day for everybody, and the ones of your own. */
@Composable
fun MinigamesScreen(onTundle: () -> Unit, onGuess: () -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(PageBackground).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GameHeader(stringResource(Res.string.minigames), onBack)
        listOf(
            Triple("Tundle", stringResource(Res.string.tundle_desc), onTundle),
            Triple(stringResource(Res.string.guess_title), stringResource(Res.string.guess_desc), onGuess),
        ).forEach { (name, what, open) ->
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(rounded(14.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF1B5E3A), tone(0x1E)))).clickable(onClick = open).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(what, color = Color.LightGray, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun GameHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White) }
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

private const val HELP = "tundle_help"

/** [Tundle]: the song of the day, from its beginning; or one of the player's own, as many as they like. */
@Composable
fun TundleScreen(ytmRepo: YtMusicRepository, onPlay: (FullTrack) -> Unit, onBack: () -> Unit) {
    val player = LocalPlayer.current
    val prefs = LocalAppPlatform.current.prefs()
    val scope = rememberCoroutineScope()
    var mine by remember { mutableStateOf(false) }
    var own by remember { mutableStateOf<OwnTundle?>(null) }
    val heard = remember { mutableStateListOf<String>() }
    var game by remember { mutableStateOf<Tundle?>(null) }
    var song by remember { mutableStateOf<FullTrack?>(null) }
    var failed by remember { mutableStateOf(false) }
    var tooFew by remember { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    var typed by remember { mutableStateOf("") }
    var suggested by remember { mutableStateOf(emptyList<String>()) }
    var clip by remember { mutableStateOf<Job?>(null) }
    var sounding by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(prefs.getBoolean(HELP, false)) }

    LaunchedEffect(again, mine) {
        failed = false; tooFew = false; game = null; song = null; own = null; typed = ""
        player.endSample()
        try {
            val track = if (mine) {
                val next = CoreRequests.tundleOwn(heard)
                if (next == null) { tooFew = true; return@LaunchedEffect }
                heard += next.song.trackId
                own = next
                game = CoreRequests.tundleOwnPlay(next, emptyList(), false)
                next.song.toFullTrack()
            } else {
                val today = CoreRequests.tundle(deviceZoneOffsetsJson())
                game = today
                val found = ytmRepo.search("${today.title} ${today.artist}").tracks
                (found.firstOrNull { it.title.contains(today.title, ignoreCase = true) } ?: found.firstOrNull())?.toFullTrack()
            }
            if (track != null) player.prepareSamples(listOf(track to 0L))
            song = track
            failed = track == null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Tundle", "no song", e)
            failed = true
        }
    }
    DisposableEffect(Unit) { onDispose { player.endSample() } }

    LaunchedEffect(typed, own) { suggested = runCatching { CoreRequests.tundleSuggest(typed, own?.names) }.getOrDefault(emptyList()) }

    fun answer(guess: String?) {
        val now = game ?: return
        clip?.cancel()
        typed = ""
        scope.launch {
            val next = own?.let { CoreRequests.tundleOwnPlay(it, now.tries + guess, now.helped || help) } ?: CoreRequests.tundlePlay(now.day, guess, help)
            game = next
            if (next.over) player.endSample()
        }
    }
    Column(
        Modifier.fillMaxSize().background(PageBackground).verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val now = game
        GameHeader(if (now == null || mine) "Tundle" else "Tundle #${now.number}", onBack)
        Choice(listOf(stringResource(Res.string.tundle_day), stringResource(Res.string.tundle_mine)), if (mine) 1 else 0) { mine = it == 1 }
        val track = song
        when {
            tooFew -> Text(stringResource(Res.string.guess_too_few), color = Color.Gray, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
            failed && now?.over != true -> {
                Text(stringResource(if (mine) Res.string.tundle_silent else Res.string.tundle_failed), color = Color.Gray, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
                TextButton(onClick = { again++ }) { Text(stringResource(if (mine) Res.string.tundle_another else Res.string.tundle_retry), color = Green) }
            }
            now == null || (track == null && !now.over) -> CircularProgressIndicator(color = Green, modifier = Modifier.padding(48.dp))
            now.over -> TundleOver(now, track, onPlay, another = if (mine) ({ again++ }) else null)
            else -> {
                Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    now.marks.indices.forEach { i ->
                        val tried = i < now.tries.size
                        Text(
                            if (tried) now.tries[i] ?: stringResource(Res.string.tundle_skipped) else "",
                            color = if (tried && now.tries[i] != null) Color(0xFFE57373) else Color.Gray, maxLines = 1, fontSize = 14.sp,
                            modifier = Modifier.fillMaxWidth().clip(rounded(8.dp))
                                .background(if (i == now.tries.size) tone(0x3A) else tone(0x1E)).padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                val length = now.clipMs
                Box(
                    Modifier.size(76.dp).clip(CircleShape).background(Green).clickable(enabled = track != null && !sounding) {
                        clip = scope.launch {
                            sounding = true
                            try { if (!player.playClip(track!!, 0, length)) failed = true } finally { sounding = false }
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    if (sounding) CircularProgressIndicator(color = Color.Black, modifier = Modifier.size(32.dp))
                    else Icon(Icons.Default.PlayArrow, contentDescription = stringResource(Res.string.tundle_listen, (length / 1000).toInt()), tint = Color.Black, modifier = Modifier.size(40.dp))
                }
                Text(stringResource(Res.string.tundle_listen, (length / 1000).toInt()), color = Color.Gray, fontSize = 13.sp)
                if (help) {
                    now.options.forEach { name -> Name(name, enabled = name !in now.tries) { answer(name) } }
                } else {
                    OutlinedTextField(
                        typed, { typed = it }, Modifier.widthIn(max = 480.dp).fillMaxWidth(), singleLine = true,
                        placeholder = { Text(stringResource(Res.string.tundle_type), color = Color.Gray) },
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                            focusedContainerColor = tone(0x2A), unfocusedContainerColor = tone(0x2A),
                        ),
                    )
                    suggested.forEach { name -> Name(name) { answer(name) } }
                }
                Column(Modifier.widthIn(max = 480.dp)) {
                    SettingSwitchRow(stringResource(Res.string.tundle_help), stringResource(Res.string.tundle_help_desc), help) { help = it; prefs.putBoolean(HELP, it) }
                }
                TextButton(onClick = { answer(null) }) { Text(stringResource(Res.string.tundle_skip), color = Color.LightGray) }
            }
        }
    }
}

@Composable
private fun Name(name: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        name, color = if (enabled) Color.White else Color.Gray, textDecoration = if (enabled) null else TextDecoration.LineThrough,
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().clip(rounded(10.dp)).background(tone(0x2A))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp),
    )
}

@Composable
private fun TundleOver(game: Tundle, track: FullTrack?, onPlay: (FullTrack) -> Unit, another: (() -> Unit)?) {
    val platform = LocalAppPlatform.current
    val share = rememberShareImage()
    val scope = rememberCoroutineScope()
    val layer = rememberGraphicsLayer()
    // The answer stays out of the card: whoever gets it may still be to play.
    AsyncImage(
        model = track?.effectiveCoverUrl(), contentDescription = null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(160.dp).clip(rounded(12.dp)).background(tone(0x2A)),
    )
    Text("${game.title} — ${game.artist}", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    if (track != null) TextButton(onClick = { onPlay(track) }) { Text(stringResource(Res.string.tundle_whole), color = Green) }
    Box(
        Modifier.widthIn(max = 380.dp).fillMaxWidth().drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }
    ) {
        Column(
            Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(AccentColor, Color(0xFF0B3D2E)))).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(if (another == null) "Tundle #${game.number}" else "Tundle", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
            Text("${if (game.won) "${game.tries.size}" else "X"}/${game.marks.size}", color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Black)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                // Drawn, not written: an emoji may have no glyph where this is a picture.
                game.marks.forEachIndexed { i, mark ->
                    val colour = when (mark) {
                        Tundle.Mark.Unused -> Color.White.copy(alpha = 0.25f)
                        Tundle.Mark.Right -> Color(0xFF7CFFB2)
                        Tundle.Mark.Skipped -> tone(0x1A)
                        Tundle.Mark.Wrong -> Color(0xFFE25555)
                    }
                    Box(Modifier.size(width = 26.dp, height = (18 + i * 7).dp).clip(rounded(5.dp)).background(colour))
                }
            }
            if (another == null) Text(stringResource(Res.string.tundle_streak, game.streak, game.longest), color = Color.White, fontSize = 15.sp)
            Text("Rustify", color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
    Button(
        colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.Black),
        onClick = {
            scope.launch {
                val picture = layer.toImageBitmap()
                val file = withContext(Dispatchers.IO) { platform.shareFile("rustify_tundle_${game.number}.png", picture.toPngBytes()) }
                share(file, game.share, "image/png")
            }
        },
    ) { Text(stringResource(Res.string.recap_share)) }
    if (another == null) Text(stringResource(Res.string.tundle_tomorrow), color = Color.Gray, fontSize = 13.sp)
    else TextButton(onClick = another) { Text(stringResource(Res.string.tundle_another), color = Green, fontWeight = FontWeight.Bold) }
}

