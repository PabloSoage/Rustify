package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmAlbum
import com.varuna.rustify.bridge.YtmAlbumSlim
import com.varuna.rustify.bridge.YtmArtist
import com.varuna.rustify.bridge.YtmArtistRef
import com.varuna.rustify.bridge.YtmPlaylist
import com.varuna.rustify.bridge.YtmSearchResults
import com.varuna.rustify.bridge.YtmTrack
import com.varuna.rustify.bridge.ytmLinkedTrack
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.util.ShareUtils
import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.util.canonicalUrl
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// =============================================================================
// YouTube Music top-level screens (standalone NavHost destinations).
//
// Each screen owns a single system TopAppBar (with a real back button), reuses
// TrackRowItem and the app theme (spotify green 0xFF1DB954), and localizes via
// stringResource. Playback is delegated to the existing `ytm:` pipeline via
// onTrackClick + YtmTrack.toFullTrack(), without AudioPlayerService changes.
// =============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtMusicSearchScreen(
    repo: YtMusicRepository,
    onBack: () -> Unit,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onAlbum: (browseId: String, title: String) -> Unit,
    onArtist: (channelId: String, name: String) -> Unit,
    onPlaylist: (playlistId: String, title: String) -> Unit,
    currentTrackId: String?
) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<YtmSearchResults?>(null) }
    var searching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    // Paste a YTM link from the clipboard and navigate (mirror of Spotify's "+" button).
    fun pasteYtmLink() {
        val pasted = platform.readClipboard()
        if (pasted.isNullOrBlank()) {
            platform.toast(Res.string.paste_clipboard_empty)
            return
        }
        when (val link = LinkTarget.parse(pasted)) {
            is LinkTarget.YtmTrack -> scope.launch { onTrackClick(listOf(ytmLinkedTrack(link.id)), 0) }
            is LinkTarget.YtmAlbum -> onAlbum(link.id, "")
            is LinkTarget.YtmArtist -> onArtist(link.id, "")
            is LinkTarget.YtmPlaylist -> onPlaylist(link.id, "")
            // A Spotify link is a link, just not one this screen can open.
            else -> platform.toast(Res.string.paste_no_ytm_link)
        }
    }

    fun runSearch(q: String) {
        searchJob?.cancel()
        if (q.isBlank()) { results = null; searching = false; return }
        searchJob = scope.launch {
            searching = true
            delay(400)
            results = repo.search(q)
            searching = false
        }
    }

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        containerColor = YtmDark,
        topBar = {
            TopAppBar(
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                title = { Text(stringResource(Res.string.ytm_title), color = Color.White, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = YtmDark)
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; runSearch(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                shape = rounded(24.dp),
                placeholder = { Text(stringResource(Res.string.ytm_search_placeholder), color = Color.Gray) },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = Color.White) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = ""; runSearch("") }) {
                            Icon(Icons.Default.Clear, stringResource(Res.string.downloads_clear), tint = Color.White)
                        }
                    } else {
                        // Paste a YTM link from the clipboard.
                        IconButton(onClick = { pasteYtmLink() }) {
                            Icon(Icons.Default.Add, stringResource(Res.string.ytm_paste_link), tint = Color.White)
                        }
                    }
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = tone(0x24),
                    unfocusedContainerColor = tone(0x24),
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = YtmGreen
                ),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { runSearch(query) })
            )

            when {
                searching -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator(color = YtmGreen)
                }
                results == null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(stringResource(Res.string.ytm_search_empty), color = Color.Gray,
                        modifier = Modifier.padding(24.dp))
                }
                results!!.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(stringResource(Res.string.ytm_no_results), color = Color.Gray)
                }
                else -> {
                    val r = results!!
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 100.dp)) {
                        if (r.tracks.isNotEmpty()) {
                            item { YtmSectionHeader(stringResource(Res.string.ytm_section_tracks)) }
                            itemsIndexed(r.tracks) { i, t ->
                                YtmTrackListItem(
                                    track = t, index = i, currentTrackId = currentTrackId,
                                    isFavorite = repo.isFavorite(t.videoId),
                                    onFavoriteToggle = { repo.toggleFavorite(t) },
                                    onClick = { onTrackClick(r.tracks.toFullTracks(), i) }
                                )
                            }
                        }
                        if (r.albums.isNotEmpty()) {
                            item { YtmSectionHeader(stringResource(Res.string.ytm_section_albums)) }
                            items(r.albums) { a ->
                                YtmResultRow(a.title, a.year?.toString() ?: "", a.thumbnailUrl, false) {
                                    onAlbum(a.browseId, a.title)
                                }
                            }
                        }
                        if (r.artists.isNotEmpty()) {
                            item { YtmSectionHeader(stringResource(Res.string.ytm_section_artists)) }
                            items(r.artists) { a ->
                                YtmResultRow(a.name, stringResource(Res.string.ytm_artist_detail), null, true) {
                                    onArtist(a.id, a.name)
                                }
                            }
                        }
                        if (r.playlists.isNotEmpty()) {
                            item { YtmSectionHeader(stringResource(Res.string.ytm_section_playlists)) }
                            items(r.playlists) { p ->
                                YtmResultRow(p.title, p.author ?: "", p.thumbnailUrl, false) {
                                    onPlaylist(p.playlistId, p.title)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun YtmSearchResults.isEmpty() =
    tracks.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty()

// -----------------------------------------------------------------------------
// Album detail
// -----------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtMusicAlbumScreen(
    repo: YtMusicRepository,
    browseId: String,
    title: String,
    onBack: () -> Unit,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    currentTrackId: String?
) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    var data by remember { mutableStateOf<YtmAlbum?>(null) }
    var loading by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(browseId, attempt) { loading = true; data = repo.getAlbum(browseId); loading = false }

    YtmDetailScaffold(title, onBack, pin = com.varuna.rustify.bridge.ListenAgain.Shortcut("album", browseId, title.ifBlank { data?.title.orEmpty() }, "", data?.thumbnailUrl.orEmpty(), youtubeMusic = true), onShare = {
        ShareUtils.shareYtmLink(platform, LinkTarget.YtmAlbum(browseId).canonicalUrl)
    }) { padding ->
        when {
            loading -> YtmLoading(padding)
            data == null -> YtmError(padding) { attempt++ }
            else -> {
                val d = data!!
                LazyColumn(Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(bottom = 100.dp)) {
                    item {
                        YtmDetailHeader(
                            thumbnail = d.thumbnailUrl, title = d.title, isCircle = false,
                            info1 = d.artists.joinToString(", ") { it.name },
                            info2 = d.year?.toString(),
                            isSaved = repo.isAlbumSaved(browseId),
                            onSave = {
                                val wasSaved = repo.isAlbumSaved(browseId)
                                repo.toggleSavedAlbum(YtmAlbumSlim(browseId, d.title, d.year, d.thumbnailUrl))
                                platform.ytmToast(if (wasSaved) Res.string.ytm_removed_album else Res.string.ytm_saved_album)
                            },
                            onPlayAll = { onTrackClick(d.tracks.toFullTracks(), 0) }
                        )
                    }
                    itemsIndexed(d.tracks) { i, t ->
                        YtmTrackListItem(
                            track = t, index = i, currentTrackId = currentTrackId,
                            isFavorite = repo.isFavorite(t.videoId),
                            onFavoriteToggle = { repo.toggleFavorite(t) },
                            onClick = { onTrackClick(d.tracks.toFullTracks(), i) }
                        )
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Artist detail
// -----------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtMusicArtistScreen(
    repo: YtMusicRepository,
    channelId: String,
    name: String,
    onBack: () -> Unit,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onAlbum: (browseId: String, title: String) -> Unit,
    currentTrackId: String?
) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    var data by remember { mutableStateOf<YtmArtist?>(null) }
    var loading by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(channelId, attempt) { loading = true; data = repo.getArtist(channelId); loading = false }

    YtmDetailScaffold(name, onBack, pin = com.varuna.rustify.bridge.ListenAgain.Shortcut("artist", channelId, name.ifBlank { data?.name.orEmpty() }, "", data?.thumbnailUrl.orEmpty(), youtubeMusic = true), onShare = {
        ShareUtils.shareYtmLink(platform, LinkTarget.YtmArtist(channelId).canonicalUrl)
    }) { padding ->
        when {
            loading -> YtmLoading(padding)
            data == null -> YtmError(padding) { attempt++ }
            else -> {
                val d = data!!
                LazyColumn(Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(bottom = 100.dp)) {
                    item {
                        YtmDetailHeader(
                            thumbnail = d.thumbnailUrl, title = d.name, isCircle = true,
                            info1 = null, info2 = null,
                            isSaved = repo.isArtistSaved(channelId),
                            onSave = {
                                val wasSaved = repo.isArtistSaved(channelId)
                                repo.toggleSavedArtist(YtmArtistRef(channelId, d.name))
                                platform.ytmToast(if (wasSaved) Res.string.ytm_removed_artist else Res.string.ytm_saved_artist)
                            },
                            onPlayAll = if (d.topTracks.isNotEmpty()) {
                                { onTrackClick(d.topTracks.toFullTracks(), 0) }
                            } else null
                        )
                    }
                    if (d.topTracks.isNotEmpty()) {
                        item { YtmSectionHeader(stringResource(Res.string.ytm_top_tracks)) }
                        itemsIndexed(d.topTracks) { i, t ->
                            YtmTrackListItem(
                                track = t, index = i, currentTrackId = currentTrackId,
                                isFavorite = repo.isFavorite(t.videoId),
                                onFavoriteToggle = { repo.toggleFavorite(t) },
                                onClick = { onTrackClick(d.topTracks.toFullTracks(), i) }
                            )
                        }
                    }
                    if (d.albums.isNotEmpty()) {
                        item { YtmSectionHeader(stringResource(Res.string.ytm_section_albums)) }
                        items(d.albums) { a ->
                            YtmResultRow(a.title, a.year?.toString() ?: "", a.thumbnailUrl, false) {
                                onAlbum(a.browseId, a.title)
                            }
                        }
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Remote playlist detail
// -----------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtMusicPlaylistScreen(
    repo: YtMusicRepository,
    playlistId: String,
    title: String,
    onBack: () -> Unit,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    currentTrackId: String?
) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    var data by remember { mutableStateOf<YtmPlaylist?>(null) }
    var loading by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(playlistId, attempt) { loading = true; data = repo.getPlaylist(playlistId); loading = false }

    YtmDetailScaffold(title, onBack, pin = com.varuna.rustify.bridge.ListenAgain.Shortcut("playlist", playlistId, title.ifBlank { data?.title.orEmpty() }, "", data?.thumbnailUrl.orEmpty(), youtubeMusic = true), onShare = {
        ShareUtils.shareYtmLink(platform, LinkTarget.YtmPlaylist(playlistId).canonicalUrl)
    }) { padding ->
        when {
            loading -> YtmLoading(padding)
            data == null -> YtmError(padding) { attempt++ }
            else -> {
                val d = data!!
                LazyColumn(Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(bottom = 100.dp)) {
                    item {
                        YtmDetailHeader(
                            thumbnail = d.thumbnailUrl, title = d.title, isCircle = false,
                            info1 = d.author, info2 = "${d.tracks.size}",
                            isSaved = null, onSave = null,
                            onPlayAll = { onTrackClick(d.tracks.toFullTracks(), 0) }
                        )
                    }
                    itemsIndexed(d.tracks) { i, t ->
                        YtmTrackListItem(
                            track = t, index = i, currentTrackId = currentTrackId,
                            isFavorite = repo.isFavorite(t.videoId),
                            onFavoriteToggle = { repo.toggleFavorite(t) },
                            onClick = { onTrackClick(d.tracks.toFullTracks(), i) }
                        )
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Local (saved) playlist detail
// -----------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtMusicLocalPlaylistScreen(
    repo: YtMusicRepository,
    localId: String,
    onBack: () -> Unit,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    currentTrackId: String?
) {
    // Read the reactive list so add/remove recomposes.
    val pl = repo.playlists.firstOrNull { it.localId == localId }

    val exportCsv = com.varuna.rustify.ui.rememberSaveCsv()
    YtmDetailScaffold(pl?.name ?: "", onBack, onCsv = pl?.let { list -> { exportCsv(list.name) { list.items.toFullTracks() } } }) { padding ->
        if (pl == null) {
            YtmNotFound(padding)
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 100.dp)) {
                item {
                    YtmDetailHeader(
                        thumbnail = pl.items.firstOrNull()?.thumbnailUrl ?: "",
                        title = pl.name, isCircle = false,
                        info1 = null, info2 = "${pl.items.size}",
                        isSaved = null, onSave = null,
                        onPlayAll = if (pl.items.isNotEmpty()) {
                            { onTrackClick(pl.items.toFullTracks(), 0) }
                        } else null
                    )
                }
                itemsIndexed(pl.items) { i, t ->
                    YtmTrackListItem(
                        track = t, index = i, currentTrackId = currentTrackId,
                        isFavorite = repo.isFavorite(t.videoId),
                        onFavoriteToggle = { repo.toggleFavorite(t) },
                        onClick = { onTrackClick(pl.items.toFullTracks(), i) }
                    )
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Shared components
// -----------------------------------------------------------------------------
