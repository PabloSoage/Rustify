package com.varuna.rustify.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.metrics.ListenerType
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.metrics.Recap
import com.varuna.rustify.metrics.RecapArt
import com.varuna.rustify.metrics.RecapBuilder
import com.varuna.rustify.metrics.RecapMusic
import com.varuna.rustify.metrics.TopRow
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.formatCount
import com.varuna.rustify.ui.monthName
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.shareFile
import com.varuna.rustify.ui.startOfYearMillis
import com.varuna.rustify.ui.toPngBytes
import com.varuna.rustify.ui.weekdayName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** How long the opening may wait for the first song and the pictures; then it goes on without them. */
private const val OPENING_MAX_MS = 15_000L

/** And how long it stays even when everything was ready. */
private const val OPENING_MIN_MS = 1_800L

/**
 * "Your year" (4.7, redone in 5.9.0): the listening history of one year told as Spotify's Wrapped is,
 * full-screen cards over the year's own covers and photos, a song behind each, moving on by
 * themselves; every one shareable as an image. See [RecapBuilder], [RecapArt] and [RecapMusic].
 *
 * The opening is what hides the wait: while it shows, the first song is made ready to sound and the
 * pictures are fetched, so the first card comes in with its music instead of a silence and a jump.
 * A tap goes on without waiting.
 */
@Composable
fun RecapDialog(year: Int, spotifyRepo: SpotifyRepository, onDismiss: () -> Unit) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val player = com.varuna.rustify.player.LocalPlayer.current
    val images = LocalPlatformContext.current
    var recap by remember(year) { mutableStateOf<Recap?>(null) }
    var loaded by remember(year) { mutableStateOf(false) }
    var ready by remember(year) { mutableStateOf(false) }
    var hurried by remember(year) { mutableStateOf(false) }
    var gathered by remember(year) { mutableStateOf(false) }

    LaunchedEffect(year) {
        val from = startOfYearMillis(year)
        val to = startOfYearMillis(year + 1)
        val told = runCatching { RecapBuilder.build(year, ListeningTracker.stats(platform, from, to)) }.getOrNull()
        recap = told
        loaded = true
        if (told == null) return@LaunchedEffect
        val opened = currentTimeMillis()
        // It outlives the opening: what arrives late takes its place on the cards.
        val gathering = launch {
            val songs = RecapArt.songs(told, spotifyRepo)
            recap = songs
            coroutineScope {
                val song = async { player.prepareSamples(RecapMusic.samples(songs).take(1)) }
                val full = RecapArt.complete(songs, spotifyRepo)
                recap = full
                (full.topTracks + full.topArtists + full.topAlbums).map { it.imageUrl }.filter { it.isNotBlank() }.distinct().forEach {
                    SingletonImageLoader.get(images).enqueue(ImageRequest.Builder(images).data(it).build())
                }
                song.await()
            }
        }
        gathering.invokeOnCompletion { gathered = true }
        withTimeoutOrNull(OPENING_MAX_MS) { snapshotFlow { hurried || gathered }.first { it } }
        if (!hurried) delay((OPENING_MIN_MS - (currentTimeMillis() - opened)).coerceAtLeast(0L))
        ready = true
        gathering.join()
        // The other songs while the first card is on screen.
        recap?.let { player.prepareSamples(RecapMusic.samples(it)) }
    }
    DisposableEffect(Unit) { onDispose { player.endSample() } }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xFF0B0B0B))) {
            val r = recap
            when {
                !loaded -> CircularProgressIndicator(color = Color(0xFF1DB954), modifier = Modifier.align(Alignment.Center))
                r == null -> Text(
                    stringResource(Res.string.recap_empty, year), color = Color.Gray,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp), textAlign = TextAlign.Center
                )
                else -> Crossfade(ready, animationSpec = tween(700)) { if (it) RecapStory(r, onDismiss) else Opening(r) { hurried = true } }
            }
            if (r == null || !ready) IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)) {
                Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.settings_close), tint = Color.White)
            }
        }
    }
}

/** A card's own two colours, for what its cover leaves uncovered. */
private val palettes = mapOf(
    RecapMusic.Card.MINUTES to (Color(0xFF1DB954) to Color(0xFF06280F)),
    RecapMusic.Card.TOP_TRACK to (Color(0xFFFF4D8D) to Color(0xFF33051A)),
    RecapMusic.Card.TOP_TRACKS to (Color(0xFF7B2FF7) to Color(0xFF16062F)),
    RecapMusic.Card.TOP_ARTIST to (Color(0xFFFF6B35) to Color(0xFF351004)),
    RecapMusic.Card.TOP_ARTISTS to (Color(0xFF00B4D8) to Color(0xFF02242F)),
    RecapMusic.Card.TOP_ALBUMS to (Color(0xFFFFC400) to Color(0xFF332600)),
    RecapMusic.Card.WHEN to (Color(0xFF4361EE) to Color(0xFF0A1036)),
    RecapMusic.Card.SUMMARY to (Color(0xFFE63946) to Color(0xFF2C060A)),
)

@Composable
private fun RecapStory(r: Recap, onDismiss: () -> Unit) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    // Started from the dialog's activity, as before the move: the recap is a PNG with no caption.
    val shareImage = com.varuna.rustify.ui.rememberShareImage()
    val scope = rememberCoroutineScope()
    val player = com.varuna.rustify.player.LocalPlayer.current
    val cards = remember(r) { RecapMusic.cards(r) }
    val pagerState = rememberPagerState { cards.size }
    val page = pagerState.currentPage
    var soundOn by remember { mutableStateOf(true) }
    var held by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var timed by remember { mutableIntStateOf(-1) }

    // The cards move on by themselves; a finger held down stops the clock. Counted by hand and not
    // with an animation, which a phone with animations turned off would finish at once.
    LaunchedEffect(page, held) {
        if (timed != page) {
            timed = page
            progress = 0f
        }
        var before = currentTimeMillis()
        while (!held && progress < 1f) {
            delay(TICK_MS)
            val now = currentTimeMillis()
            progress = (progress + (now - before).toFloat() / RecapMusic.CARD_MS).coerceAtMost(1f)
            before = now
        }
        // Not from here: the page changes half way through the move, which restarts this effect and
        // would leave the two cards side by side.
        if (progress >= 1f && page < cards.lastIndex) scope.launch { pagerState.animateScrollToPage(page + 1) }
    }

    // A song behind each card; the same song across two cards keeps playing. Whatever was playing
    // before resumes when the recap closes.
    val song = cards.getOrNull(page)?.let { RecapMusic.songFor(it, r) }
    LaunchedEffect(song?.key, soundOn) {
        val track = song?.let { RecapMusic.trackOf(it) }
        if (soundOn && track != null) player.playSample(track, RecapMusic.startMs(song)) else if (!soundOn) player.endSample()
    }

    // Muting lets go of every sample; the ones to come are made ready again with the sound.
    var muted by remember { mutableStateOf(false) }
    LaunchedEffect(soundOn) {
        if (soundOn && muted) player.prepareSamples(RecapMusic.samples(r))
        muted = !soundOn
    }

    // One layer is enough: what is shared is the card on screen, without the bars and buttons.
    val layer = rememberGraphicsLayer()
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize().pointerInput(cards.size) {
                detectTapGestures(
                    onPress = {
                        held = true
                        tryAwaitRelease()
                        held = false
                    },
                    onLongPress = {},
                    onTap = { at ->
                        val to = pagerState.currentPage + if (at.x < size.width / 3f) -1 else 1
                        if (to in cards.indices) scope.launch { pagerState.animateScrollToPage(to) }
                    },
                )
            },
        ) { index ->
            val captured = if (index == page) Modifier.drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            } else Modifier
            Box(captured.fillMaxSize()) { RecapCard(cards[index], r, active = index == page) }
        }
        Column(Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                cards.indices.forEach { i ->
                    val done = if (i < page) 1f else if (i == page) progress else 0f
                    Box(Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(done).background(Color.White))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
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
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.settings_close), tint = Color.White)
                }
            }
        }
    }
}

private const val TICK_MS = 50L

/** The year's covers, drifting, while the first song and the pictures arrive. */
@Composable
private fun Opening(r: Recap, onTap: () -> Unit) {
    val covers = remember(r) { coversOf(r) }
    val breath by rememberInfiniteTransition().animateFloat(
        1f, 1.12f, infiniteRepeatable(tween(4_000, easing = LinearEasing), RepeatMode.Reverse)
    )
    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF1DB954), Color(0xFF06280F))))
            .pointerInput(Unit) { detectTapGestures { onTap() } }
    ) {
        CoverWall(covers, Modifier.fillMaxSize().graphicsLayer { scaleX = breath; scaleY = breath; alpha = 0.55f })
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.85f)))))
        Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(Res.string.recap_open, r.year), color = Color.White, fontSize = 44.sp, lineHeight = 48.sp,
                fontWeight = FontWeight.Black, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))
            Text(stringResource(Res.string.recap_loading), color = Color.White.copy(alpha = 0.8f), fontSize = 15.sp)
        }
    }
}

private fun coversOf(r: Recap): List<String> =
    (r.topAlbums + r.topTracks + r.topArtists).map { it.imageUrl }.filter { it.isNotBlank() }.distinct()

/** Covers side by side until the space is full, repeating when there are few. */
@Composable
private fun CoverWall(covers: List<String>, modifier: Modifier) {
    if (covers.isEmpty()) return
    BoxWithConstraints(modifier.clip(RoundedCornerShape(0.dp))) {
        val columns = if (maxWidth > 600.dp) 6 else 3
        val rows = (maxHeight / (maxWidth / columns)).toInt() + 1
        Column {
            repeat(rows) { y ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(columns) { x ->
                        Picture(covers[(y * (columns + 1) + x) % covers.size], Modifier.weight(1f).aspectRatio(1f), RoundedCornerShape(0.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Picture(url: String, modifier: Modifier, shape: Shape) {
    Box(modifier.clip(shape).background(Color.White.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        if (url.isBlank()) Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.White.copy(alpha = 0.5f))
        else AsyncImage(
            model = ImageRequest.Builder(LocalPlatformContext.current).data(url).crossfade(true).build(),
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
        )
    }
}

/** A card: its colours, the cover it is about spread out of focus behind, and what it says. */
@Composable
private fun RecapCard(card: RecapMusic.Card, r: Recap, active: Boolean) {
    val (bright, dark) = palettes.getValue(card)
    val behind = when (card) {
        RecapMusic.Card.TOP_ARTIST, RecapMusic.Card.TOP_ARTISTS -> r.topArtist?.imageUrl
        RecapMusic.Card.TOP_ALBUMS -> r.topAlbum?.imageUrl
        RecapMusic.Card.TOP_TRACK, RecapMusic.Card.TOP_TRACKS -> r.topTrack?.imageUrl
        else -> null
    }.orEmpty()
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(bright, dark)))) {
        when {
            behind.isNotBlank() -> AsyncImage(
                // Asked for tiny, so stretched it is soft even where Modifier.blur does nothing (Android < 12).
                model = ImageRequest.Builder(LocalPlatformContext.current).data(behind).size(48).build(),
                contentDescription = null, contentScale = ContentScale.Crop, alpha = 0.6f,
                modifier = Modifier.fillMaxSize().blur(40.dp)
            )
            card == RecapMusic.Card.MINUTES -> CoverWall(remember(r) { coversOf(r) }, Modifier.fillMaxSize().graphicsLayer { alpha = 0.22f })
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.25f), dark.copy(alpha = 0.85f)))))
        BoxWithConstraints(
            Modifier.fillMaxSize().safeDrawingPadding().padding(start = 24.dp, end = 24.dp, top = 68.dp, bottom = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            // The tallest picture that leaves room for the text, on a phone held either way or a window.
            val picture = min(maxWidth * 0.82f, maxHeight * 0.44f)
            val song = RecapMusic.songShown(card, r)
            val row = min(maxHeight / (if (song == null) 7.5f else 8.8f), 76.dp)
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when (card) {
                    RecapMusic.Card.MINUTES -> Minutes(r, active)
                    RecapMusic.Card.TOP_TRACK -> r.topTrack?.let { TheOne(stringResource(Res.string.recap_top_track), it, picture, RoundedCornerShape(14.dp), active) }
                    RecapMusic.Card.TOP_ARTIST -> r.topArtist?.let { TheOne(stringResource(Res.string.recap_top_artist), it, if (song == null) picture else picture * 0.85f, CircleShape, active) }
                    RecapMusic.Card.TOP_TRACKS -> TopFive(stringResource(Res.string.recap_top_tracks), r.topTracks, row, RoundedCornerShape(8.dp), active)
                    RecapMusic.Card.TOP_ARTISTS -> TopFive(stringResource(Res.string.recap_top_artists), r.topArtists, row, CircleShape, active)
                    RecapMusic.Card.TOP_ALBUMS -> Albums(r.topAlbums, if (song == null) picture else picture * 0.85f, active)
                    RecapMusic.Card.WHEN -> When(r, active)
                    RecapMusic.Card.SUMMARY -> Summary(r, picture * 0.72f, active)
                }
                if (song != null) {
                    Spacer(Modifier.height(14.dp))
                    Entering(active, 6) { Sounding(song) }
                }
                Spacer(Modifier.height(18.dp))
                Text("Rustify", color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The song that sounds behind a card about artists or albums, which would not say it otherwise. */
@Composable
private fun Sounding(song: TopRow) {
    Row(
        Modifier.clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.16f)).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Picture(song.imageUrl, Modifier.size(42.dp), RoundedCornerShape(8.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(song.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val plays = pluralStringResource(Res.plurals.recap_plays, song.plays, song.plays)
            Text(
                if (song.subtitle.isBlank()) plays else "${song.subtitle} · $plays",
                color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(10.dp))
        Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

/** Comes up from below when its card is the one on screen, [order] steps after the first. */
@Composable
private fun Entering(active: Boolean, order: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shown by animateFloatAsState(
        if (active) 1f else 0f,
        if (active) tween(550, delayMillis = 120 + order * 130, easing = FastOutSlowInEasing) else tween(0)
    )
    Box(modifier.graphicsLayer { alpha = shown; translationY = (1f - shown) * 60.dp.toPx() }) { content() }
}

@Composable
private fun Heading(text: String) = Text(
    text, color = Color.White, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center
)

@Composable
private fun Minutes(r: Recap, active: Boolean) {
    val counted by animateFloatAsState(if (active) 1f else 0f, if (active) tween(1_600, easing = FastOutSlowInEasing) else tween(0))
    Entering(active, 0) { Heading(stringResource(Res.string.recap_minutes_title, r.year)) }
    Spacer(Modifier.height(20.dp))
    Text(
        formatCount((r.minutes * counted.toDouble()).toLong()), color = Color.White, fontSize = 76.sp, lineHeight = 80.sp,
        fontWeight = FontWeight.Black, textAlign = TextAlign.Center, maxLines = 1
    )
    Spacer(Modifier.height(16.dp))
    Entering(active, 2) {
        Text(
            pluralStringResource(Res.plurals.recap_minutes_sub, r.plays, formatCount(r.plays.toLong()), r.distinctArtists),
            color = Color.White.copy(alpha = 0.9f), fontSize = 17.sp, textAlign = TextAlign.Center
        )
    }
    val days = r.minutes / (24 * 60)
    if (days >= 2) {
        Spacer(Modifier.height(10.dp))
        Entering(active, 4) {
            Text(stringResource(Res.string.recap_days, formatCount(days)), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun TheOne(title: String, top: TopRow, picture: Dp, shape: Shape, active: Boolean) {
    val grown by animateFloatAsState(if (active) 1f else 0.8f, if (active) tween(900, easing = FastOutSlowInEasing) else tween(0))
    Entering(active, 0) { Heading(title) }
    Spacer(Modifier.height(24.dp))
    Picture(top.imageUrl, Modifier.size(picture).graphicsLayer { scaleX = grown; scaleY = grown }, shape)
    Spacer(Modifier.height(24.dp))
    Entering(active, 2) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                top.name, color = Color.White, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (top.subtitle.isNotBlank()) Text(
                top.subtitle, color = Color.White.copy(alpha = 0.85f), fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    Entering(active, 4) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(pluralStringResource(Res.plurals.recap_plays, top.plays, top.plays), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(Res.string.recap_together, formatCount(top.ms / 60_000)), color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp)
        }
    }
}

@Composable
private fun TopFive(title: String, rows: List<TopRow>, height: Dp, shape: Shape, active: Boolean) {
    Entering(active, 0) { Heading(title) }
    Spacer(Modifier.height(18.dp))
    rows.forEachIndexed { i, row ->
        Entering(active, i + 1, Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().height(height + 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black, modifier = Modifier.width(34.dp))
                Picture(row.imageUrl, Modifier.size(height), shape)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(row.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val plays = pluralStringResource(Res.plurals.recap_plays, row.plays, row.plays)
                    Text(
                        if (row.subtitle.isBlank()) plays else "${row.subtitle} · $plays",
                        color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun Albums(rows: List<TopRow>, picture: Dp, active: Boolean) {
    val first = rows.firstOrNull() ?: return
    Entering(active, 0) { Heading(stringResource(Res.string.recap_top_albums)) }
    Spacer(Modifier.height(20.dp))
    Entering(active, 1) { Picture(first.imageUrl, Modifier.size(picture * 0.85f), RoundedCornerShape(12.dp)) }
    Spacer(Modifier.height(12.dp))
    Entering(active, 2) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(first.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (first.subtitle.isNotBlank()) Text(first.subtitle, color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (rows.size > 1) {
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
            rows.drop(1).forEachIndexed { i, row ->
                Entering(active, i + 3, Modifier.weight(1f, fill = false).widthIn(max = 110.dp)) {
                    Column {
                        Picture(row.imageUrl, Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(8.dp))
                        Text(row.name, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun listenerName(r: Recap): String = stringResource(
    when (r.listener) {
        ListenerType.NIGHT_OWL -> Res.string.recap_type_night
        ListenerType.EARLY_BIRD -> Res.string.recap_type_early
        ListenerType.EVENING -> Res.string.recap_type_evening
        ListenerType.DAYTIME, ListenerType.NONE -> Res.string.recap_type_day
    }
)

/** The hours of the day as bars, the busiest in white, and what kind of listener that makes. */
@Composable
private fun When(r: Recap, active: Boolean) {
    val grown by animateFloatAsState(if (active) 1f else 0f, if (active) tween(1_100, delayMillis = 300, easing = FastOutSlowInEasing) else tween(0))
    Entering(active, 0) { Heading(stringResource(Res.string.recap_when_title)) }
    Entering(active, 1) {
        Text(listenerName(r), color = Color.White, fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
    }
    Spacer(Modifier.height(30.dp))
    val hours = r.playsByHour
    val most = hours.maxOrNull() ?: 0
    if (hours.size == 24 && most > 0) {
        Canvas(Modifier.fillMaxWidth().height(150.dp)) {
            val slot = size.width / 24
            hours.forEachIndexed { h, plays ->
                val tall = (size.height * plays / most * grown).coerceAtLeast(slot * 0.3f)
                drawRoundRect(
                    Color.White.copy(alpha = if (plays == most) 1f else 0.45f),
                    topLeft = Offset(h * slot + slot * 0.15f, size.height - tall), size = Size(slot * 0.7f, tall),
                    cornerRadius = CornerRadius(slot * 0.35f)
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("0", "6", "12", "18", "24").forEach { Text(it, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp) }
        }
    }
    Spacer(Modifier.height(24.dp))
    val month = r.peakMonth?.let { monthName(it).replaceFirstChar { c -> c.uppercase() } } ?: "—"
    val day = r.peakWeekday?.let { weekdayName(it).replaceFirstChar { c -> c.uppercase() } } ?: "—"
    Entering(active, 3) {
        Text(
            pluralStringResource(Res.plurals.recap_when_sub, r.longestStreakDays, month, day, r.longestStreakDays),
            color = Color.White.copy(alpha = 0.92f), fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center
        )
    }
}

/** The whole year on one card, the one made to be shared. */
@Composable
private fun Summary(r: Recap, picture: Dp, active: Boolean) {
    Entering(active, 0) { Heading(stringResource(Res.string.recap_yours, r.year)) }
    Spacer(Modifier.height(16.dp))
    val face = r.topArtist?.imageUrl?.takeIf { it.isNotBlank() } ?: r.topTrack?.imageUrl.orEmpty()
    Entering(active, 1) { Picture(face, Modifier.size(picture), RoundedCornerShape(12.dp)) }
    Spacer(Modifier.height(18.dp))
    Entering(active, 2) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Ranking(stringResource(Res.string.recap_top_artists), r.topArtists, Modifier.weight(1f))
            Ranking(stringResource(Res.string.recap_top_tracks), r.topTracks, Modifier.weight(1f))
        }
    }
    Spacer(Modifier.height(16.dp))
    Entering(active, 3) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Figure(stringResource(Res.string.recap_minutes), formatCount(r.minutes), Modifier.weight(1f))
            Figure(stringResource(Res.string.recap_clock), listenerName(r).replaceFirstChar { it.uppercase() }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Ranking(title: String, rows: List<TopRow>, modifier: Modifier) = Column(modifier) {
    Text(title, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    rows.forEachIndexed { i, row ->
        Text(
            "${i + 1}  ${row.name}", color = Color.White, fontSize = 15.sp, lineHeight = 21.sp,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun Figure(title: String, value: String, modifier: Modifier) = Column(modifier) {
    Text(title, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
    Text(value, color = Color.White, fontSize = 22.sp, lineHeight = 25.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
}
