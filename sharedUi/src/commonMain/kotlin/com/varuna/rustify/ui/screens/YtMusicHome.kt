package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmGenre
import com.varuna.rustify.bridge.YtmHomeShelf
import com.varuna.rustify.bridge.YtmMood
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// The YouTube Music home (5.8), drawn from the shelves the core reads (`ytmusic::ytm_home`). Each
// kind of shelf has its own layout, as on YouTube Music: quick picks and the chart in columns of
// four rows that page sideways, albums and playlists as squares, artists as circles, videos 16:9.
// While nothing has arrived, grey placeholders of the same shapes stand in for a spinner.

private val Green get() = AccentColor
private val Placeholder: Color get() = tone(0x2A)
private const val ROWS_PER_PAGE = 4
private val ListRowHeight = 60.dp

/** Video ids to seed the quick picks: what is playing, then the newest favorites. */
fun ytmHomeSeeds(currentTrackId: String?, favorites: List<YtmTrack>): List<String> {
    val current = com.varuna.rustify.bridge.TrackRef.parse(currentTrackId) as? com.varuna.rustify.bridge.TrackRef.Ytm
    return (listOfNotNull(current?.videoId) + favorites.asReversed().map { it.videoId })
        .filter { it.isNotBlank() }
        .distinct()
        .take(3)
}

/** The title of a shelf the app names itself; null when YouTube Music titled it. */
fun shelfTitle(id: String): StringResource? = when (id) {
    "quick_picks" -> Res.string.ytm_home_quick_picks
    "ytm_history" -> Res.string.ytm_home_history
    "top_songs" -> Res.string.ytm_home_top_songs
    "new_albums" -> Res.string.ytm_home_new_albums
    "top_artists" -> Res.string.ytm_home_top_artists
    "trending" -> Res.string.ytm_home_trending
    "new_videos" -> Res.string.ytm_home_new_videos
    "chart_playlists" -> Res.string.ytm_home_chart_playlists
    else -> null
}

@Composable
internal fun YtmHomeFeed(
    repo: YtMusicRepository,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onOpenAlbum: (browseId: String, title: String) -> Unit,
    onOpenArtist: (channelId: String, name: String) -> Unit,
    onOpenPlaylist: (playlistId: String, title: String) -> Unit,
    currentTrackId: String?
) {
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var openMood by remember { mutableStateOf<YtmMood?>(null) }
    val seeds = remember(currentTrackId, repo.favorites.size) { ytmHomeSeeds(currentTrackId, repo.favorites) }
    LaunchedEffect(Unit) {
        repo.ensureHome(seeds)
        loaded = true
    }

    val mood = openMood
    if (mood != null) {
        YtmGenreView(mood, repo, onOpenPlaylist, onBack = { openMood = null })
        return
    }

    val home = repo.home
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 100.dp)) {
        item(key = "moods") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 12.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(home?.moods.orEmpty(), key = { it.id }) { m -> MoodChip(m) { openMood = m } }
                    if (home == null) items(6) { PlaceholderBox(Modifier.width(88.dp).height(34.dp), RoundedCornerShape(8.dp)) }
                }
                IconButton(
                    enabled = !refreshing,
                    onClick = { scope.launch { refreshing = true; repo.ensureHome(seeds, force = true); refreshing = false } }
                ) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = stringResource(Res.string.ytm_home_refresh),
                        tint = if (refreshing) Color.Gray else Green
                    )
                }
            }
        }
        when {
            home != null -> items(home.shelves, key = { it.id }) { shelf ->
                YtmShelf(shelf, currentTrackId, onTrackClick, onOpenAlbum, onOpenArtist, onOpenPlaylist)
            }
            loaded && !refreshing -> item(key = "failed") {
                Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(Res.string.ytm_home_load_failed), color = Color.Gray, fontSize = 14.sp)
                    TextButton(onClick = { scope.launch { refreshing = true; repo.ensureHome(seeds, force = true); refreshing = false } }) {
                        Text(stringResource(Res.string.general_retry), color = Green)
                    }
                }
            }
            else -> items(3, key = { "ghost$it" }) { ShelfPlaceholder(listRows = it == 0) }
        }
    }
}

@Composable
private fun MoodChip(mood: YtmMood, onClick: () -> Unit) {
    // YouTube Music's own colour for the mood, as a stripe on a dark chip so the text stays legible.
    val accent = if (mood.color != 0L) Color(mood.color.toInt()) else Green
    Row(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(tone(0x24))
            .clickable(onClick = onClick)
            .height(34.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(4.dp).height(34.dp).background(accent))
        Text(
            mood.name,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
    }
}

@Composable
private fun ShelfHeader(text: String) {
    Text(
        text,
        color = Color.White,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 10.dp)
    )
}

@Composable
internal fun YtmShelf(
    shelf: YtmHomeShelf,
    currentTrackId: String?,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onOpenAlbum: (String, String) -> Unit,
    onOpenArtist: (String, String) -> Unit,
    onOpenPlaylist: (String, String) -> Unit
) {
    val title = shelfTitle(shelf.id)?.let { stringResource(it) } ?: shelf.title
    val full = remember(shelf) { shelf.tracks.map { it.toFullTrack() } }
    Column {
        ShelfHeader(title)
        when (shelf.kind) {
            "quick_picks", "ranked" -> TrackPages(shelf.tracks, ranked = shelf.kind == "ranked", currentTrackId) { onTrackClick(full, it) }
            "videos" -> LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(shelf.tracks, key = { i, t -> "${t.videoId}$i" }) { i, t ->
                    Card(t.thumbnailUrl, t.title, t.artists.joinToString(", ") { it.name }, width = 240.dp, aspect = 16f / 9f) { onTrackClick(full, i) }
                }
            }
            "tracks" -> LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(shelf.tracks, key = { i, t -> "${t.videoId}$i" }) { i, t ->
                    val playing = currentTrackId == "ytm:${t.videoId}"
                    Card(t.thumbnailUrl, t.title, t.artists.joinToString(", ") { it.name }, highlight = playing) { onTrackClick(full, i) }
                }
            }
            "albums" -> LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(shelf.albums, key = { it.browseId }) { a ->
                    Card(a.thumbnailUrl, a.title, a.year?.toString().orEmpty()) { onOpenAlbum(a.browseId, a.title) }
                }
            }
            "playlists" -> LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(shelf.playlists, key = { it.playlistId }) { p ->
                    Card(p.thumbnailUrl, p.title, p.author.orEmpty()) { onOpenPlaylist(p.playlistId, p.title) }
                }
            }
            "artists" -> LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                items(shelf.artists, key = { it.id }) { a ->
                    Column(
                        Modifier.width(112.dp).clickable { onOpenArtist(a.id, a.name) },
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Cover(a.thumbnailUrl, Modifier.size(112.dp).clip(CircleShape), px = 336)
                        Spacer(Modifier.height(6.dp))
                        Text(a.name, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/**
 * Tracks in columns of [ROWS_PER_PAGE] rows that page sideways, the next column peeking in so it
 * reads as scrollable; numbered when [ranked].
 */
@Composable
private fun TrackPages(tracks: List<YtmTrack>, ranked: Boolean, currentTrackId: String?, onClick: (Int) -> Unit) {
    val state = rememberLazyGridState()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columnWidth = maxWidth * 0.86f
        LazyHorizontalGrid(
            rows = GridCells.Fixed(ROWS_PER_PAGE),
            state = state,
            flingBehavior = rememberSnapFlingBehavior(lazyGridState = state),
            contentPadding = PaddingValues(horizontal = 8.dp),
            modifier = Modifier.fillMaxWidth().height(ListRowHeight * ROWS_PER_PAGE)
        ) {
            itemsIndexed(tracks, key = { i, t -> "${t.videoId}$i" }) { i, t ->
                TrackRow(t, rank = if (ranked) i + 1 else null, playing = currentTrackId == "ytm:${t.videoId}", width = columnWidth) { onClick(i) }
            }
        }
    }
}

@Composable
private fun TrackRow(track: YtmTrack, rank: Int?, playing: Boolean, width: Dp, onClick: () -> Unit) {
    Row(
        Modifier.width(width).height(ListRowHeight).clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Cover(track.thumbnailUrl, Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)), px = 144)
        if (rank != null) {
            Text(
                "$rank",
                color = if (rank <= 3) Green else Color.LightGray,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                modifier = Modifier.width(36.dp).padding(start = 12.dp)
            )
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(track.title, color = if (playing) Green else Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artists.joinToString(", ") { it.name }, color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Card(
    image: String,
    title: String,
    subtitle: String,
    width: Dp = 152.dp,
    aspect: Float = 1f,
    highlight: Boolean = false,
    onClick: () -> Unit
) {
    Column(Modifier.width(width).clickable(onClick = onClick)) {
        Cover(image, Modifier.fillMaxWidth().aspectRatio(aspect).clip(RoundedCornerShape(8.dp)), px = 456)
        Spacer(Modifier.height(6.dp))
        Text(title, color = if (highlight) Green else Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotBlank()) {
            Text(subtitle, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Cover(url: String, modifier: Modifier, px: Int) {
    AsyncImage(
        model = ImageRequest.Builder(coil3.compose.LocalPlatformContext.current).data(url).crossfade(true).size(px).build(),
        contentDescription = null,
        modifier = modifier.background(Placeholder),
        contentScale = ContentScale.Crop
    )
}

@Composable
private fun PlaceholderBox(modifier: Modifier, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp)) {
    val pulse by rememberInfiniteTransition(label = "ghost").animateFloat(
        initialValue = 0.45f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "ghostAlpha"
    )
    Box(modifier.alpha(pulse).clip(shape).background(Placeholder))
}

/** A shelf's shape before its content: a title bar, then rows or squares. */
@Composable
internal fun ShelfPlaceholder(listRows: Boolean) {
    Column(Modifier.padding(top = 18.dp)) {
        PlaceholderBox(Modifier.padding(start = 16.dp, bottom = 12.dp).width(160.dp).height(20.dp), RoundedCornerShape(4.dp))
        if (listRows) {
            repeat(ROWS_PER_PAGE) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlaceholderBox(Modifier.size(48.dp), RoundedCornerShape(4.dp))
                    Column(Modifier.padding(start = 12.dp)) {
                        PlaceholderBox(Modifier.width(180.dp).height(14.dp), RoundedCornerShape(3.dp))
                        Spacer(Modifier.height(6.dp))
                        PlaceholderBox(Modifier.width(110.dp).height(12.dp), RoundedCornerShape(3.dp))
                    }
                }
            }
        } else {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(3) { PlaceholderBox(Modifier.size(152.dp)) }
            }
        }
    }
}

/** A mood or genre opened from its chip: its sections, each a row of playlists. */
@Composable
private fun YtmGenreView(
    mood: YtmMood,
    repo: YtMusicRepository,
    onOpenPlaylist: (String, String) -> Unit,
    onBack: () -> Unit
) {
    var genre by remember(mood.id) { mutableStateOf<YtmGenre?>(null) }
    var loaded by remember(mood.id) { mutableStateOf(false) }
    LaunchedEffect(mood.id) {
        genre = repo.genre(mood.id)
        loaded = true
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 100.dp)) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.ytm_home_back), tint = Color.White)
                }
                Text(mood.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            }
        }
        val g = genre
        when {
            g != null -> items(g.shelves, key = { it.id }) { shelf ->
                YtmShelf(shelf, null, { _, _ -> }, { _, _ -> }, { _, _ -> }, onOpenPlaylist)
            }
            loaded -> item(key = "failed") {
                Text(stringResource(Res.string.ytm_home_load_failed), color = Color.Gray, modifier = Modifier.padding(24.dp))
            }
            else -> items(3, key = { "ghost$it" }) { ShelfPlaceholder(listRows = false) }
        }
    }
}
