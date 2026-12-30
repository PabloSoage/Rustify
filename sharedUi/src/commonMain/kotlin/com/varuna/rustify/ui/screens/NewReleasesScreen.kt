package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.SimpleAlbum
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.ui.LocalAppPlatform
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items

/**
 * Dedicated, paginated "New Releases" list (SpotifyRepository.getNewReleases).
 * YouTube Music's own new albums go first: they need no account, and until 5.9 this screen had nothing
 * without a Spotify one.
 * Reached from the Home top bar; Home itself only shows the browse-section preview.
 */
@Composable
fun NewReleasesScreen(
    spotifyRepo: SpotifyRepository,
    ytmRepo: YtMusicRepository,
    onBackClick: () -> Unit,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
    onYtmAlbumClick: (id: String, title: String) -> Unit
) {
    val albums = remember { mutableStateListOf<SimpleAlbum>() }
    val withYtm = LocalAppPlatform.current.prefs().let { prefs -> remember { prefs.getBoolean("enable_ytm_music", true) } }
    val ytmAlbums = if (withYtm) ytmRepo.home?.shelves?.firstOrNull { it.id == "new_albums" }?.albums.orEmpty() else emptyList()
    var ytmLoading by remember { mutableStateOf(withYtm) }
    LaunchedEffect(Unit) {
        // The same seeds YouTube Music's own Home uses: what comes back is kept for it too.
        try { if (withYtm) ytmRepo.ensureHome(ytmHomeSeeds(null, ytmRepo.favorites)) } finally { ytmLoading = false }
    }
    // What the followed artists have announced. MusicBrainz is who knows it, so their names go there: only when asked to.
    val prefs = LocalAppPlatform.current.prefs()
    var withSoon by remember { mutableStateOf(prefs.getBoolean(K_SOON, false)) }
    var soon by remember { mutableStateOf<List<com.varuna.rustify.bridge.AlbumSoon>?>(null) }
    val followed = (spotifyRepo.followedArtists.map { it.name } + ytmRepo.savedArtists.map { it.name }).filter { it.isNotBlank() }.distinct()
    LaunchedEffect(withSoon, followed) {
        if (!withSoon || followed.isEmpty()) return@LaunchedEffect
        soon = com.varuna.rustify.player.SongInsights.asked("albumsSoon") { com.varuna.rustify.bridge.CoreRequests.albumsSoon(followed) }
    }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var nextOffset by remember { mutableStateOf<Int?>(0) }
    var hasMore by remember { mutableStateOf(true) }
    val gridState = rememberLazyGridState()

    // Recomputed when the list grows, not on a clock: "today" only changes at midnight, and a grid
    // that regroups itself while you scroll is worse than one that is a few hours stale.
    val groups = remember(albums.size) {
        com.varuna.rustify.util.ReleaseCalendar.group(albums.toList(), com.varuna.rustify.platform.currentTimeMillis())
    }

    suspend fun fetch(offset: Int) {
        val page = spotifyRepo.getNewReleases(limit = 20, offset = offset)
        albums.addAll(page.items)
        nextOffset = page.nextOffset
        hasMore = page.hasMore && page.nextOffset != null
    }

    // Why the list is empty, when it is: it used to be a blank screen whatever went wrong. The feed is
    // personal (it follows the artists you follow), so without an account there is nothing to show.
    var failure by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        isLoading = true
        try { fetch(0) } catch (e: Exception) { hasMore = false; failure = e.message } finally { isLoading = false }
    }

    // Load the next page when the user nears the end of the grid.
    LaunchedEffect(gridState, hasMore) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .collect { last ->
                if (last != null && hasMore && !isLoadingMore && last >= albums.size - 4) {
                    val off = nextOffset ?: return@collect
                    isLoadingMore = true
                    try { fetch(off) } catch (_: Exception) { hasMore = false } finally { isLoadingMore = false }
                }
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PageBackground)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 40.dp, start = 8.dp, end = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackClick) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(Res.string.new_releases_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Color.White
            )
        }

        if ((isLoading || ytmLoading) && albums.isEmpty() && ytmAlbums.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AccentColor)
            }
        } else if (albums.isEmpty() && ytmAlbums.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                val signedIn = remember { spotifyRepo.hasSavedSession() }
                Text(
                    text = when {
                        !signedIn -> stringResource(Res.string.new_releases_signed_out)
                        failure != null -> failure!!
                        else -> stringResource(Res.string.new_releases_empty)
                    },
                    color = Color.Gray,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = gridState,
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                if (ytmAlbums.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column {
                            GroupTitle("YouTube Music")
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(ytmAlbums) { album ->
                                    AlbumCard(
                                        name = album.title,
                                        artists = album.year?.toString().orEmpty(),
                                        image = album.thumbnailUrl,
                                        modifier = Modifier.width(140.dp),
                                    ) { onYtmAlbumClick(album.browseId, album.title) }
                                }
                            }
                        }
                    }
                }
                if (followed.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Soon(withSoon, soon) { withSoon = it; prefs.putBoolean(K_SOON, it) }
                }
                // Grouped by when they came out — point K. The dates come in three precisions and
                // the core is what knows the difference; this only draws the headings.
                for (group in groups) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        GroupTitle(stringResource(group.titleRes))
                    }
                    items(group.albums) { album ->
                        AlbumCard(album.name, album.artists.joinToString(", ") { it.name }, album.images.firstOrNull()?.url) {
                            onAlbumClick(album.id, album.name, album.images)
                        }
                    }
                }
            }
        }
    }
}

private const val K_SOON = "albums_soon"

@Composable
private fun Soon(on: Boolean, found: List<com.varuna.rustify.bridge.AlbumSoon>?, onChange: (Boolean) -> Unit) = Column {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { GroupTitle(stringResource(Res.string.albums_soon)) }
        androidx.compose.material3.Switch(on, onChange, colors = com.varuna.rustify.ui.theme.RustifySwitch.colors())
    }
    if (!on || found.isNullOrEmpty()) {
        val note = if (!on) Res.string.albums_soon_desc else if (found == null) Res.string.albums_soon_asking else Res.string.albums_soon_none
        Text(stringResource(note), color = Color.Gray, style = MaterialTheme.typography.bodySmall)
    } else found.forEach { album ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(album.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(album.artist, album.kind).filter { it.isNotEmpty() }.joinToString(" · "), color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            Text(album.date, color = AccentColor, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
        color = AccentColor,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
    )
}

@Composable
private fun AlbumCard(name: String, artists: String, image: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier = modifier.clickable(onClick = onClick)) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(rounded(6.dp)),
            color = Color.DarkGray
        ) {
            if (!image.isNullOrEmpty()) {
                AsyncImage(model = image, contentDescription = name, contentScale = ContentScale.Crop)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = name,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = artists,
            color = Color.Gray,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
