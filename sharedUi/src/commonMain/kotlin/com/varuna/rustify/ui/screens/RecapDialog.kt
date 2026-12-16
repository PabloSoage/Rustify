package com.varuna.rustify.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.metrics.ListenerType
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.metrics.Recap
import com.varuna.rustify.metrics.RecapBuilder
import com.varuna.rustify.metrics.RecapMusic
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.delay
import com.varuna.rustify.metrics.TopRow
import kotlinx.coroutines.Dispatchers
import com.varuna.rustify.platform.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.varuna.rustify.ui.formatCount
import com.varuna.rustify.ui.monthName
import com.varuna.rustify.ui.shareFile
import com.varuna.rustify.ui.startOfYearMillis
import com.varuna.rustify.ui.toPngBytes
import com.varuna.rustify.ui.weekdayName

/**
 * "Your year" (4.7): the listening history of one year as cards you swipe through — minutes, top
 * artist, top song, when you listen — each shareable as an image. See [RecapBuilder].
 */
@Composable
fun RecapDialog(year: Int, onDismiss: () -> Unit) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    var recap by remember(year) { mutableStateOf<Recap?>(null) }
    var loaded by remember(year) { mutableStateOf(false) }
    LaunchedEffect(year) {
        val from = startOfYearMillis(year)
        val to = startOfYearMillis(year + 1)
        recap = runCatching { RecapBuilder.build(year, ListeningTracker.stats(platform, from, to)) }.getOrNull()
        loaded = true
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xFF121212))) {
            val r = recap
            when {
                !loaded -> CircularProgressIndicator(color = Color(0xFF1DB954), modifier = Modifier.align(Alignment.Center))
                r == null -> Text(
                    stringResource(Res.string.recap_empty, year), color = Color.Gray,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp), textAlign = TextAlign.Center
                )
                else -> RecapPager(r)
            }
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(top = 40.dp, end = 8.dp)) {
                Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.settings_close), tint = Color.White)
            }
        }
    }
}

private val gradients = listOf(
    listOf(Color(0xFF1DB954), Color(0xFF0B3D20)),
    listOf(Color(0xFF7B2FF7), Color(0xFF1B0A3C)),
    listOf(Color(0xFFFF6B35), Color(0xFF3D1205)),
    listOf(Color(0xFF00B4D8), Color(0xFF032B3A)),
    listOf(Color(0xFFE63946), Color(0xFF3A0A0E)),
)

@Composable
private fun RecapPager(r: Recap) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    // Started from the dialog's activity, as before the move: the recap is a PNG with no caption.
    val shareImage = com.varuna.rustify.ui.rememberShareImage()
    val scope = rememberCoroutineScope()
    val player = com.varuna.rustify.player.LocalPlayer.current
    // Which song plays behind each page, in the same order as the pages below.
    val songs = buildList {
        add(RecapMusic.songFor(RecapMusic.Card.MINUTES, r))
        if (r.topArtist != null) add(RecapMusic.songFor(RecapMusic.Card.TOP_ARTIST, r))
        if (r.topTrack != null) add(RecapMusic.songFor(RecapMusic.Card.TOP_TRACK, r))
        add(RecapMusic.songFor(RecapMusic.Card.WHEN, r))
    }
    val pages = buildList<@Composable () -> Unit> {
        add { BigNumberCard(stringResource(Res.string.recap_minutes_title, r.year), formatCount(r.minutes), pluralStringResource(Res.plurals.recap_minutes_sub, r.plays, formatCount(r.plays.toLong()), r.distinctArtists)) }
        r.topArtist?.let { a -> add { TopCard(stringResource(Res.string.recap_top_artist), a, pluralStringResource(Res.plurals.recap_plays, a.plays, a.plays), r.topArtists) } }
        r.topTrack?.let { t -> add { TopCard(stringResource(Res.string.recap_top_track), t, pluralStringResource(Res.plurals.recap_plays, t.plays, t.plays), r.topTracks) } }
        add {
            val type = when (r.listener) {
                ListenerType.NIGHT_OWL -> Res.string.recap_type_night
                ListenerType.EARLY_BIRD -> Res.string.recap_type_early
                ListenerType.DAYTIME -> Res.string.recap_type_day
                ListenerType.EVENING -> Res.string.recap_type_evening
                ListenerType.NONE -> Res.string.recap_type_day
            }
            val month = r.peakMonth?.let { monthName(it).replaceFirstChar { c -> c.uppercase() } } ?: "—"
            val day = r.peakWeekday?.let { weekdayName(it).replaceFirstChar { c -> c.uppercase() } } ?: "—"
            BigNumberCard(
                stringResource(Res.string.recap_when_title), stringResource(type),
                pluralStringResource(Res.plurals.recap_when_sub, r.longestStreakDays, month, day, r.longestStreakDays)
            )
        }
    }
    val pagerState = rememberPagerState { pages.size }
    var soundOn by remember { mutableStateOf(true) }
    // The cards move on by themselves, as Spotify's do; a swipe restarts the count.
    LaunchedEffect(pagerState.currentPage) {
        delay(RecapMusic.CARD_MS)
        if (pagerState.currentPage < pages.size - 1) pagerState.animateScrollToPage(pagerState.currentPage + 1)
    }
    // A song behind each card; the same song across two cards keeps playing. Whatever was playing
    // before resumes when the recap closes.
    val song = songs.getOrNull(pagerState.currentPage)
    LaunchedEffect(song?.key, soundOn) {
        val track = song?.let { RecapMusic.trackOf(it) }
        if (soundOn && track != null) player.playSample(track, RecapMusic.startMs(song)) else player.endSample()
    }
    DisposableEffect(Unit) { onDispose { player.endSample() } }
    // One layer per visible page is enough: what is shared is the page on screen.
    val layer = rememberGraphicsLayer()
    Column(Modifier.fillMaxSize()) {
        HorizontalPager(state = pagerState, modifier = Modifier.weight(1f)) { page ->
            val captured = if (page == pagerState.currentPage) Modifier.drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            } else Modifier
            Box(
                captured.fillMaxSize().background(Brush.verticalGradient(gradients[page % gradients.size])).padding(28.dp),
                contentAlignment = Alignment.Center
            ) { pages[page]() }
        }
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(pages.size) { i ->
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (i == pagerState.currentPage) Color.White else Color.DarkGray))
                }
            }
            IconButton(onClick = { soundOn = !soundOn }) {
                Icon(
                    if (soundOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    contentDescription = stringResource(Res.string.recap_sound), tint = Color.White
                )
            }
            IconButton(onClick = {
                scope.launch {
                    val bitmap = layer.toImageBitmap()
                    // cacheDir/share is what Android's FileProvider exposes (file_paths.xml).
                    val file = withContext(Dispatchers.IO) {
                        platform.shareFile("rustify_recap_${r.year}.png", bitmap.toPngBytes())
                    }
                    shareImage(file, "", "image/png")
                }
            }) {
                Icon(Icons.Default.Share, contentDescription = stringResource(Res.string.recap_share), tint = Color.White)
            }
        }
    }
}

@Composable
private fun BigNumberCard(title: String, big: String, sub: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        Text(big, color = Color.White, fontSize = 56.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, lineHeight = 60.sp)
        Spacer(Modifier.height(24.dp))
        Text(sub, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        Text("Rustify", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TopCard(title: String, top: TopRow, sub: String, rest: List<TopRow>) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(20.dp))
        if (top.imageUrl.isNotBlank()) {
            AsyncImage(
                model = top.imageUrl, contentDescription = null,
                modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp))
            )
            Spacer(Modifier.height(16.dp))
        }
        Text(top.name, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (top.subtitle.isNotBlank()) Text(top.subtitle, color = Color.White.copy(alpha = 0.8f), fontSize = 15.sp)
        Text(sub, color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp)
        Spacer(Modifier.height(24.dp))
        rest.drop(1).forEachIndexed { i, row ->
            Text("${i + 2}. ${row.name}", color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(24.dp))
        Text("Rustify", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}
