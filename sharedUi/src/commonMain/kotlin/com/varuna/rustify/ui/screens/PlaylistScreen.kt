package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.pageTop
import com.varuna.rustify.ui.theme.solid
import androidx.compose.material.icons.filled.TableChart
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import com.varuna.rustify.bridge.PlaylistRef
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.bridge.FullPlaylist
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimplePlaylist
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.ui.components.EntityOptionsMenuBottomSheet
import com.varuna.rustify.ui.components.LocalPlaylistCover
import com.varuna.rustify.bridge.ListSort
import com.varuna.rustify.bridge.ListWays
import com.varuna.rustify.bridge.Sounding
import com.varuna.rustify.ui.components.BringUpSheet
import com.varuna.rustify.ui.components.FolderPicker
import com.varuna.rustify.ui.components.ListEditor
import com.varuna.rustify.ui.components.ListHistorySheet
import com.varuna.rustify.ui.components.ListNoteDialog
import com.varuna.rustify.ui.components.ListPeopleSheet
import com.varuna.rustify.ui.components.ListWayChips
import com.varuna.rustify.ui.components.ListWaySheet
import com.varuna.rustify.ui.components.MenuEntry
import com.varuna.rustify.ui.components.SoundBadge
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Tune
import com.varuna.rustify.ui.components.SongMenu
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.util.bouncingMarquee
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(
    playlistId: String,
    playlistName: String,
    playlistImages: List<SpotifyImage>,
    spotifyRepo: SpotifyRepository,
    onBackClick: () -> Unit,
    onTrackClick: (List<FullTrack>, Int) -> Unit,
    onAddToQueue: (FullTrack) -> Unit,
    onGoToQueue: () -> Unit,
    onAlbumClick: (String, String, List<SpotifyImage>) -> Unit,
    onArtistClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    onGoToRadio: ((String, String) -> Unit)? = null,
    onShufflePlay: (List<FullTrack>) -> Unit = {},
    currentTrackId: String?
) {
    val platform = com.varuna.rustify.ui.LocalAppPlatform.current
    // Local playlist: the id already carries the "localpl:" prefix resolved by routing.
    val isLocal = PlaylistRef.isLocal(playlistId)
    val localPlaylist = if (isLocal) spotifyRepo.localPlaylists.firstOrNull { it.id == playlistId } else null
    var playlistDetails by remember { mutableStateOf<FullPlaylist?>(null) }
    // Spotify playlists use the repository's live list (it survives screen recreation such as
    // opening/closing the miniplayer and loads fully in the background). Local playlists use local state.
    var localTracksState by remember { mutableStateOf<List<FullTrack>>(emptyList()) }
    val spotifyTracks = if (!isLocal) spotifyRepo.playlistTracksLive(playlistId) else null
    val own: List<FullTrack> = (if (isLocal) localTracksState else spotifyTracks!!).toList()
    val way = ListWays.of(playlistId)
    val ownSounds = com.varuna.rustify.ui.components.rememberSounds(own, way.sounds || way.sort == ListSort.TEMPO || way.sort == ListSort.KEY)
    // As it is shown is as it is played: [places] is where each one is in the list itself.
    val places = remember(own, ownSounds, way.sort, way.backwards) { com.varuna.rustify.bridge.ListEdits.sorted(own, way.sort, way.backwards, ownSounds) }
    val tracks: List<FullTrack> = remember(own, places) { places.map(own::get) }
    val sounds = remember(ownSounds, places) { places.map(ownSounds::get) }

    // Find in this playlist (issue #2). The repo loads every page in the background, so once it is
    // done the index holds the whole playlist, not the part scrolled into view; it is rebuilt each
    // time the list grows. Ids are positions, so a song the playlist repeats is found at each place.
    var findQuery by remember(playlistId) { mutableStateOf("") }
    // Its own index name per screen: with one shared name, opening another playlist on top and
    // coming back left this one searching an index the other had replaced and then forgotten.
    val findIndex = remember(playlistId) { "${com.varuna.rustify.util.LocalSearch.PLAYLIST}:${kotlin.uuid.Uuid.random()}" }
    // A copy as the key: for a Spotify playlist `tracks` is the repo's live list, one object that
    // grows as pages arrive, so keying on it froze the index at the moment it was still empty.
    val trackSnapshot = tracks
    val indexedTracks = remember(trackSnapshot) { trackSnapshot.withIndex().toList() }
    var kind by remember(playlistId) { mutableStateOf<String?>(null) }
    val kinds = com.varuna.rustify.ui.components.rememberKinds(trackSnapshot)
    val ofKind = remember(kinds, kind) { kinds.firstOrNull { it.kind == kind }?.ids?.toSet() }
    val foundTracks = rememberFound(findIndex, indexedTracks, findQuery, { it.index.toString() }) { (_, t) ->
        listOf(t.name) + t.artists.map { a -> a.name } + listOf(t.album?.name.orEmpty())
    }
    val shownTracks = remember(foundTracks, ofKind) { if (ofKind == null) foundTracks else foundTracks.filter { it.value.id in ofKind } }
    // Cut down to a kind of song, that is what plays.
    val playable = remember(tracks, ofKind) { if (ofKind == null) tracks else tracks.filter { it.id in ofKind } }
    androidx.compose.runtime.DisposableEffect(playlistId) {
        onDispose { com.varuna.rustify.util.LocalSearch.forget(findIndex) }
    }

    // Which of these have been heard through — point I. A row with no id gets a positional stand-in
    // rather than being dropped: dropping it would shift every tick after it onto the wrong song.
    // This is the list where the bitfield's realignment earns its keep, because playlists are the
    // ones that get edited.
    val listened = com.varuna.rustify.bridge.rememberListened(
        contextId = com.varuna.rustify.player.ContextRef.Playlist(playlistId).wire,
        trackIds = tracks.mapIndexed { position, t -> t.id?.takeIf { it.isNotBlank() } ?: "#$position" },
        refreshKey = currentTrackId
    )

    var selectedTrackForMenu by remember { mutableStateOf<FullTrack?>(null) }
    var showEntityMenu by remember { mutableStateOf(false) }
    var showWay by remember { mutableStateOf(false) }
    var saying by remember { mutableStateOf(false) }
    var toSave by remember { mutableStateOf<List<FullTrack>?>(null) }
    var editing by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showPeople by remember { mutableStateOf(false) }
    var showFolders by remember { mutableStateOf(false) }
    var bringing by remember { mutableStateOf<Int?>(null) }
    var noting by remember { mutableStateOf<FullTrack?>(null) }
    var pacing by remember { mutableStateOf<FullTrack?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showRepeated by remember { mutableStateOf(false) }
    var showDeleteLocalDialog by remember { mutableStateOf(false) }
    val exportM3u = com.varuna.rustify.ui.rememberSaveTextFile("audio/x-mpegurl") { result ->
        if (result != null) platform.toast(if (result.isSuccess) Res.string.m3u_exported else Res.string.m3u_export_failed)
    }
    val exportCsv = com.varuna.rustify.ui.rememberSaveCsv()
    var showRenameLocalDialog by remember { mutableStateOf(false) }
    var meId by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val coroutineScope = rememberCoroutineScope()
    val hearts = com.varuna.rustify.ui.components.rememberHearts()
    val lazyListState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Spinner: for local playlists it is driven by isLoading; for Spotify by the repo's observable
    // flag (plus the initial isLoading to avoid flashing "no tracks" before loading starts).
    val loadingNow = if (isLocal) isLoading else (isLoading || spotifyRepo.isPlaylistLoading(playlistId))

    LaunchedEffect(Unit) { runCatching { meId = spotifyRepo.getMe().id } }

    // Recommended tracks under the playlist. Each "refresh" skips what was already offered as well
    // as what is in the playlist, so it brings different ones instead of the same ten again.
    var recommended by remember(playlistId) { mutableStateOf<List<FullTrack>>(emptyList()) }
    var recommendRound by remember(playlistId) { mutableStateOf(0) }
    val offered = remember(playlistId) { mutableSetOf<String>() }
    val playlistLoaded = !isLocal && !spotifyRepo.isPlaylistLoading(playlistId) && tracks.isNotEmpty()
    LaunchedEffect(playlistId, playlistLoaded, recommendRound) {
        if (!playlistLoaded) return@LaunchedEffect
        val skip = own.mapNotNull { it.id } + offered + ListWays.of(playlistId).refused
        val next = runCatching { spotifyRepo.extendPlaylist(playlistId, skip.distinct(), 10) }.getOrDefault(emptyList())
        if (next.isNotEmpty()) {
            next.mapNotNullTo(offered) { it.id }
            recommended = next
        }
    }

    LaunchedEffect(playlistId) {
        errorMessage = null
        if (isLocal) {
            isLoading = true
            try {
                // Purely local playlist: resolve "local:" ids against localTracks.
                localTracksState = spotifyRepo.localPlaylistTracks(playlistId)
                SpotifyRepository.localPlaylistTracksCache[playlistId] = localTracksState
            } catch (e: Exception) {
                errorMessage = e.message ?: "Failed to load details"
            } finally {
                isLoading = false
            }
        } else {
            // Load all pages in the background into the repo's live list (idempotent), before the
            // header: with no network that one takes its retries, and the kept songs need not wait.
            spotifyRepo.loadFullPlaylist(playlistId)
            isLoading = false   // from here on the repo's observable flag takes over
            // Header metadata is best-effort.
            runCatching { playlistDetails = spotifyRepo.getPlaylist(playlistId) }
                .onFailure { if (spotifyTracks!!.isEmpty()) errorMessage = it.message }
        }
    }

    val mine = meId != null && playlistDetails?.owner?.id == meId
    val editable = isLocal || mine || (meId != null && playlistDetails?.collaborative == true)

    /** The list as [ids] say, on the device or on Spotify; false when it was refused, and it says why. */
    suspend fun rewrite(ids: List<String>): Boolean {
        val done = try {
            spotifyRepo.rewritePlaylist(playlistId, ids)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            com.varuna.rustify.bridge.OperationResult(success = false, error = e.message)
        }
        if (isLocal) localTracksState = spotifyRepo.localPlaylistTracks(playlistId) else spotifyRepo.loadFullPlaylist(playlistId, force = true)
        if (!done.success) platform.toast(Res.string.list_save_failed, done.error.orEmpty(), long = true)
        return done.success
    }

    val primaryImageUrl = playlistImages.maxByOrNull { it.width ?: 0 }?.url
        ?: playlistDetails?.images?.maxByOrNull { it.width ?: 0 }?.url

    val spotifyGreen = AccentColor
    val darkBackground = PageBackground
    val gradientColor = pageTop()

    Scaffold(
        containerColor = darkBackground,
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(gradientColor, darkBackground)
                        )
                    )
            )

            if (loadingNow && tracks.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = spotifyGreen)
                }
            } else if (errorMessage != null && tracks.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = stringResource(Res.string.common_something_wrong), 
                        style = MaterialTheme.typography.titleLarge, 
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMessage ?: stringResource(Res.string.ytm_load_error), 
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = {
                            coroutineScope.launch {
                                errorMessage = null
                                if (isLocal) {
                                    isLoading = true
                                    try {
                                        localTracksState = spotifyRepo.localPlaylistTracks(playlistId)
                                    } catch (e: Exception) {
                                        errorMessage = e.message
                                    } finally {
                                        isLoading = false
                                    }
                                } else {
                                    runCatching { playlistDetails = spotifyRepo.getPlaylist(playlistId) }
                                    spotifyRepo.loadFullPlaylist(playlistId, force = true)
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = spotifyGreen)
                    ) {
                        Text(stringResource(Res.string.general_retry), color = Color.White)
                    }
                }
            } else {
                // Pull-to-refresh, the same gesture the library's playlist list already has. Inside a
                // playlist the list is served from the repository's cached live list, so a playlist
                // edited elsewhere (or one left short by a failed page) had no way to be re-fetched
                // without leaving the screen. `force` is what makes it a real re-read rather than the
                // idempotent no-op loadFullPlaylist normally is.
                PullToRefreshBox(
                    isRefreshing = if (isLocal) isLoading else spotifyRepo.isPlaylistLoading(playlistId),
                    onRefresh = {
                        coroutineScope.launch {
                            if (isLocal) {
                                isLoading = true
                                try {
                                    localTracksState = spotifyRepo.localPlaylistTracks(playlistId)
                                    SpotifyRepository.localPlaylistTracksCache[playlistId] = localTracksState
                                } catch (e: Exception) {
                                    errorMessage = e.message
                                } finally {
                                    isLoading = false
                                }
                            } else {
                                runCatching { playlistDetails = spotifyRepo.getPlaylist(playlistId) }
                                spotifyRepo.loadFullPlaylist(playlistId, force = true)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                ) {
                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 80.dp, bottom = 32.dp)
                ) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (isLocal) {
                                // 2x2 mosaic of the covers of the first four local tracks.
                                LocalPlaylistCover(
                                    tracks = tracks,
                                    modifier = Modifier
                                        .size(200.dp)
                                        .shadow(16.dp, rounded(12.dp)),
                                    shape = rounded(12.dp),
                                    placeholderFontSize = 64.sp
                                )
                            } else {
                                Surface(
                                    modifier = Modifier
                                        .size(200.dp)
                                        .shadow(16.dp, rounded(12.dp))
                                        .clip(rounded(12.dp)),
                                    color = MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    if (!primaryImageUrl.isNullOrEmpty()) {
                                        AsyncImage(
                                            model = primaryImageUrl,
                                            contentDescription = null,
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color.DarkGray),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = playlistName.take(1).uppercase(),
                                                style = MaterialTheme.typography.headlineLarge,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.Start
                            ) {
                                Text(
                                    text = if (isLocal) stringResource(Res.string.local_playlist_label).uppercase() else "PLAYLIST",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.2.sp
                                    ),
                                    color = spotifyGreen
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (isLocal)
                                        (spotifyRepo.localPlaylists.firstOrNull { it.id == playlistId }?.name
                                            ?: localPlaylist?.name ?: playlistName)
                                    else playlistName.ifBlank { playlistDetails?.name.orEmpty() },
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        fontWeight = FontWeight.ExtraBold
                                    ),
                                    color = Color.White,
                                    maxLines = 1,
                                    modifier = Modifier.bouncingMarquee()
                                )
                                way.from?.let { Text(stringResource(Res.string.list_from, it.name), color = Color.Gray, fontSize = 12.sp, maxLines = 1) }
                                if (isLocal) {
                                    // Use a dedicated subtitle instead of "Spotify Playlist" / owner "Spotify".
                                    Spacer(modifier = Modifier.height(8.dp))
                                    val count = tracks.size
                                    Text(
                                        text = stringResource(Res.string.local_playlist_label) + " · " + pluralStringResource(Res.plurals.track_count, count, count),
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                        color = Color.LightGray
                                    )
                                } else {
                                    Spacer(modifier = Modifier.height(8.dp))

                                    val descriptionText = playlistDetails?.description ?: "Spotify Playlist"

                                    Text(
                                        text = descriptionText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.LightGray,
                                        maxLines = 1,
                                        modifier = Modifier.bouncingMarquee()
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val subtitleText = playlistDetails?.owner?.name ?: "Spotify"
                                        if (subtitleText.isNotEmpty()) {
                                            Text(
                                                text = subtitleText,
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                color = Color.White
                                            )
                                            Text(
                                                text = " • ",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.Gray
                                            )
                                        }
                                        Text(
                                            text = (playlistDetails?.totalTracks ?: tracks.size).let { n -> pluralStringResource(Res.plurals.track_count, n, n) },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.Gray
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Surface(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clickable {
                                        if (playable.isNotEmpty()) {
                                            onTrackClick(playable, 0)
                                        }
                                    },
                                shape = CircleShape,
                                color = spotifyGreen
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = stringResource(Res.string.match_play),
                                        tint = Color.Black,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                            }

                            Surface(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clickable {
                                        if (playable.isNotEmpty()) {
                                            onShufflePlay(playable)
                                        }
                                    },
                                shape = CircleShape,
                                color = spotifyGreen
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Shuffle,
                                        contentDescription = stringResource(Res.string.cd_shuffle_play),
                                        tint = Color.Black,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (!isLocal) ListWays.invitations[playlistId]?.let { key ->
                        item(key = "invitation") {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).background(tone(0x24), rounded(12.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(Res.string.list_join_hint), Modifier.weight(1f), color = Color.White, fontSize = 13.sp)
                                TextButton({
                                    coroutineScope.launch {
                                        val done = spotifyRepo.acceptPlaylistInvitation(playlistId, key)
                                        if (done.success) {
                                            ListWays.invitations -= playlistId
                                            platform.toast(Res.string.list_joined)
                                            runCatching { playlistDetails = spotifyRepo.getPlaylist(playlistId) }
                                        } else platform.toast(Res.string.list_save_failed, done.error.orEmpty(), long = true)
                                    }
                                }) { Text(stringResource(Res.string.list_join), color = AccentColor) }
                            }
                        }
                    }
                    if (own.size > 1) item(key = "list_ways") { ListWayChips(playlistId, onMore = { showWay = true }, onEdit = if (editable && !loadingNow) ({ editing = true }) else null) }

                    if (tracks.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (isLocal)
                                        stringResource(Res.string.local_playlist_empty)
                                    else "No tracks found",
                                    color = Color.Gray
                                )
                            }
                        }
                    } else {
                        if (tracks.size > 1) {
                            item(key = "find_in_playlist") {
                                FindInPlaylistField(
                                    query = findQuery,
                                    onQueryChange = { findQuery = it },
                                    searchedOf = if (loadingNow) tracks.size else null
                                )
                            }
                        }
                        if (kinds.isNotEmpty()) item(key = "kinds") { com.varuna.rustify.ui.components.KindChips(kinds, kind) { kind = it } }
                        if (shownTracks.isEmpty() && findQuery.isNotBlank()) {
                            item(key = "find_no_results") {
                                Text(
                                    stringResource(Res.string.playlist_find_none, findQuery),
                                    color = Color.Gray,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp)
                                )
                            }
                        }
                        // `index` stays the song's place in the whole playlist: playing from a result
                        // plays the playlist from there, and the listened ticks line up.
                        items(shownTracks, key = { (index, track) -> track.id?.takeIf { it.isNotBlank() }?.let { "$it@$index" } ?: "local_${index}_${track.name.hashCode()}" }) { (index, track) ->
                            // No scroll pagination: the repo loads all pages in the background
                            // (loadFullPlaylist), so the list is already complete here.
                            val dismissState = rememberSwipeToDismissBoxState(
                                positionalThreshold = { it * 0.4f }
                            )

                            LaunchedEffect(dismissState.currentValue) {
                                if (dismissState.currentValue == SwipeToDismissBoxValue.StartToEnd) {
                                    onAddToQueue(track)
                                    platform.toast(Res.string.added_to_queue)
                                    dismissState.snapTo(SwipeToDismissBoxValue.Settled)
                                }
                            }

                            SwipeToDismissBox(
                                state = dismissState,
                                backgroundContent = {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(if (dismissState.targetValue == SwipeToDismissBoxValue.StartToEnd) AccentColor else Color.Transparent)
                                            .padding(horizontal = 20.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        if (dismissState.targetValue == SwipeToDismissBoxValue.StartToEnd) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                                contentDescription = stringResource(Res.string.track_menu_add_queue),
                                                tint = Color.White
                                            )
                                        }
                                    }
                                },
                                enableDismissFromEndToStart = false,
                                content = {
                                    TrackRowItem(
                                        index = index + 1,
                                        track = track,
                                        fallbackCoverUrl = playlistImages.firstOrNull()?.url,
                                        onClick = { if (ofKind == null) onTrackClick(tracks, index) else onTrackClick(playable, tracks.take(index).count { it.id in ofKind }) },
                                        isLiked = hearts.isSaved(track),
                                        isCurrentTrack = track.id == currentTrackId,
                                        isListened = listened.getOrElse(index) { false },
                                        onLikeToggle = { hearts.toggle(track) },
                                        onMoreClick = { selectedTrackForMenu = track },
                                        under = {
                                            if (way.sounds) SoundBadge(sounds.getOrNull(index), way.fit.of(sounds.getOrNull(index), sounds.getOrNull(index + 1))) { bringing = index }
                                            way.notes[track.id]?.let { Text(it, color = Color(0xFFBDB76B), fontSize = 12.sp, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                                        },
                                    )
                                }
                            )
                        }
                        
                        // "Loading more" footer while the repo finishes fetching pages in the background.
                        if (!isLocal && spotifyRepo.isPlaylistLoading(playlistId)) {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(color = spotifyGreen, modifier = Modifier.size(24.dp))
                                }
                            }
                        }

                        // "Recommended" (4.6): Spotify's playlist extender, which answers without an
                        // account. Asked once the whole playlist is in, so what is already there is skipped.
                        if (!isLocal && !spotifyRepo.isPlaylistLoading(playlistId) && recommended.isNotEmpty()) {
                            item(key = "recommended_header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 24.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(stringResource(Res.string.playlist_recommended), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                        Text(stringResource(Res.string.playlist_recommended_hint), color = Color.Gray, fontSize = 12.sp)
                                    }
                                    androidx.compose.material3.TextButton(onClick = { recommendRound++ }) {
                                        Text(stringResource(Res.string.playlist_recommended_more), color = spotifyGreen)
                                    }
                                }
                            }
                            itemsIndexed(recommended, key = { _, t -> "rec_" + (t.id ?: t.name) }) { index, track ->
                                TrackRowItem(
                                    index = index + 1,
                                    track = track,
                                    fallbackCoverUrl = null,
                                    onClick = { onTrackClick(recommended, index) },
                                    isLiked = hearts.isSaved(track),
                                    isCurrentTrack = track.id == currentTrackId,
                                    isListened = false,
                                    onLikeToggle = { hearts.toggle(track) },
                                    onMoreClick = { selectedTrackForMenu = track },
                                    under = {
                                        Row {
                                            fun gone() { recommended = recommended - track }
                                            if (editable) Text(stringResource(Res.string.list_add_here), Modifier.clickable {
                                                coroutineScope.launch {
                                                    val done = spotifyRepo.addTracksToPlaylist(playlistId, listOfNotNull(track.id))
                                                    if (done.success) { gone(); spotifyRepo.loadFullPlaylist(playlistId, force = true) }
                                                    else platform.toast(Res.string.list_save_failed, done.error.orEmpty(), long = true)
                                                }
                                            }.padding(end = 16.dp, top = 4.dp, bottom = 4.dp), color = AccentColor, fontSize = 12.sp)
                                            Text(stringResource(Res.string.list_refuse), Modifier.clickable {
                                                track.id?.let { id -> ListWays.change(playlistId) { it.copy(refused = it.refused + id) } }
                                                gone()
                                            }.padding(vertical = 4.dp), color = Color.Gray, fontSize = 12.sp)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                }
            }

            // Draggable scrollbar with tooltip (as in Liked Songs), shown only for long lists.
            if (tracks.size > 25) {
                VerticalScrollbarWithTooltip(
                    lazyListState = lazyListState,
                    itemsCount = tracks.size + 2, // +2 for the LazyColumn headers (cover + buttons)
                    getDateForItem = { idx ->
                        val ti = idx - 2
                        tracks.getOrNull(ti)?.let { t -> t.artists.firstOrNull()?.name?.take(14) ?: "${ti + 1}" } ?: ""
                    },
                    onDragStateChanged = {},
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = 80.dp, bottom = 32.dp, end = 2.dp)
                )
            }

            // Custom floating top bar. Over a fade, not bare: scrolled, its icons sat straight on top of
            // the rows below and were hard to tell apart from them (4.7).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(AppBackground, Color(0xEB121212), Color.Transparent)
                        )
                    )
                    .padding(top = 40.dp, start = 8.dp, end = 8.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBackClick) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isLocal) {
                        IconButton(onClick = {
                            val name = spotifyRepo.localPlaylists.firstOrNull { it.id == playlistId }?.name ?: playlistName
                            // Made before the picker opens, since the picker creates the file: a
                            // playlist that is gone must not leave an empty one reported as exported.
                            val m3u = spotifyRepo.exportM3u(playlistId) ?: return@IconButton
                            exportM3u("${name.replace(Regex("[\\\\/:*?\"<>|]"), "_")}.m3u8") { m3u }
                        }) {
                            Icon(Icons.Default.IosShare, contentDescription = stringResource(Res.string.m3u_export), tint = Color.White)
                        }
                        IconButton(onClick = { showRenameLocalDialog = true }) {
                            Icon(Icons.Default.Edit, contentDescription = stringResource(Res.string.local_playlist_rename), tint = Color.White)
                        }
                        IconButton(onClick = { showDeleteLocalDialog = true }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(Res.string.local_playlist_delete), tint = Color.White)
                        }
                    }
                    // Edit/Follow are Spotify-only: they appear only when playlistDetails is present
                    // (null for local playlists), so they are hidden automatically.
                    if (!isLocal && meId != null && playlistDetails?.owner?.id == meId) {
                        IconButton(onClick = { showEditDialog = true }) {
                            Icon(Icons.Default.Edit, contentDescription = stringResource(Res.string.cd_edit_playlist), tint = Color.White)
                        }
                    }
                    playlistDetails?.let { pl ->
                        val followed = spotifyRepo.isPlaylistFollowed(pl.id)
                        IconButton(onClick = {
                            coroutineScope.launch {
                                spotifyRepo.toggleFollowPlaylist(
                                    SimplePlaylist(pl.id, pl.name, pl.description, pl.images, pl.externalUri, pl.owner, pl.tracks)
                                )
                            }
                        }) {
                            Icon(
                                imageVector = if (followed) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = stringResource(Res.string.cd_follow_playlist),
                                tint = if (followed) AccentColor else Color.White
                            )
                        }
                    }
                    val csvName = localPlaylist?.name ?: playlistDetails?.name ?: playlistName
                    // The whole list, not the part of it loaded so far.
                    IconButton(onClick = { exportCsv(csvName) { if (isLocal) tracks else spotifyRepo.getAllPlaylistTracks(playlistId) } }) {
                        Icon(Icons.Default.TableChart, contentDescription = stringResource(Res.string.export_csv), tint = Color.White)
                    }
                    // Where removing can work: a local playlist or one you own.
                    if (isLocal || (meId != null && playlistDetails?.owner?.id == meId)) IconButton(onClick = { showRepeated = true }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = stringResource(Res.string.repeated_title), tint = Color.White)
                    }
                    IconButton(onClick = { showEntityMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.cd_more_options), tint = Color.White)
                    }
                }
            }
        }
    }

    if (showRepeated) RepeatedSongsDialog(
        load = { if (isLocal) tracks else spotifyRepo.getAllPlaylistTracks(playlistId) },
        onRemove = { ids ->
            showRepeated = false
            coroutineScope.launch {
                if (isLocal) {
                    ids.forEach { spotifyRepo.removeFromLocalPlaylist(playlistId, it) }
                    localTracksState = spotifyRepo.localPlaylistTracks(playlistId)
                } else if (spotifyRepo.removeTracksFromPlaylist(playlistId, ids).success) {
                    spotifyRepo.loadFullPlaylist(playlistId, force = true)
                }
            }
        },
        onDismiss = { showRepeated = false },
    )

    if (showEditDialog) {
        val pl = playlistDetails
        var editName by remember(pl?.id) { mutableStateOf(pl?.name ?: "") }
        var editDesc by remember(pl?.id) { mutableStateOf(pl?.description ?: "") }
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            containerColor = solid(0x1E),
            title = { Text(stringResource(Res.string.playlist_edit_title), color = Color.White) },
            text = {
                Column {
                    androidx.compose.material3.OutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it },
                        label = { Text(stringResource(Res.string.common_name)) },
                        singleLine = true
                    )
                    Spacer(Modifier.height(8.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = editDesc,
                        onValueChange = { editDesc = it },
                        label = { Text(stringResource(Res.string.common_description)) }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = pl?.id
                    showEditDialog = false
                    if (id != null && editName.isNotBlank()) {
                        coroutineScope.launch {
                            val res = spotifyRepo.updatePlaylist(id, editName, editDesc)
                            if (res.success) {
                                playlistDetails = playlistDetails?.copy(name = editName, description = editDesc)
                            }
                        }
                    }
                }) { Text(stringResource(Res.string.ytm_save), color = AccentColor) }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) {
                    Text(stringResource(Res.string.common_cancel), color = Color.Gray)
                }
            }
        )
    }

    LaunchedEffect(playlistDetails) { com.varuna.rustify.player.PageNames.tell(com.varuna.rustify.player.ContextRef.Playlist(playlistId), playlistDetails?.name, playlistDetails?.images) }
    val shownName = localPlaylist?.name ?: playlistName.ifBlank { playlistDetails?.name.orEmpty() }
    if (showEntityMenu) {
        EntityOptionsMenuBottomSheet(
            entityType = "playlist",
            entityId = playlistId,
            entityName = playlistName.ifBlank { playlistDetails?.name.orEmpty() },
            coverUrl = playlistDetails?.images?.firstOrNull()?.url,
            primaryArtistId = null,
            tracks = tracks,
            onDismiss = { showEntityMenu = false },
            onGoToArtist = onArtistClick,
            // `tracks` here is a list that fills in from the network while you look at it, so acting
            // on it is acting on however far it got. Waiting for the background load would not fix
            // it either: that load keeps whatever it managed on a network error, so a short list and
            // a finished list are indistinguishable afterwards — which is the same silence that made
            // this a bug. Fetched outright instead. A local playlist is whole by construction.
            loadAllTracks = if (isLocal) null else {
                { spotifyRepo.getAllPlaylistTracks(playlistId) }
            },
            onOrder = if (isLocal) { ids ->
                spotifyRepo.orderLocalPlaylist(playlistId, ids)
                localTracksState = spotifyRepo.localPlaylistTracks(playlistId)
            } else if (editable) { ids -> coroutineScope.launch { rewrite(ids) } } else null,
            more = listOfNotNull(
                if (editable && !loadingNow && own.isNotEmpty()) MenuEntry(Icons.Default.Edit, stringResource(Res.string.list_edit)) { editing = true } else null,
                if (own.isNotEmpty() && !loadingNow) MenuEntry(Icons.Default.AutoAwesome, stringResource(Res.string.said_edit)) { saying = true } else null,
                MenuEntry(Icons.Default.Tune, stringResource(Res.string.list_options)) { showWay = true },
                MenuEntry(Icons.Default.History, stringResource(Res.string.list_history)) { showHistory = true },
                if (!isLocal && editable) MenuEntry(Icons.Default.Group, stringResource(Res.string.list_people)) { showPeople = true } else null,
                MenuEntry(Icons.Default.Folder, stringResource(Res.string.list_into_folder)) { showFolders = true },
                if (isLocal || meId != null) stringResource(Res.string.list_copy_name, shownName).let { copy ->
                    MenuEntry(Icons.Default.ContentCopy, stringResource(Res.string.list_duplicate)) {
                        coroutineScope.launch {
                            runCatching { spotifyRepo.copyPlaylist(playlistId, shownName, copy) }
                                .onSuccess { platform.toast(Res.string.list_copied, copy) }
                                .onFailure { platform.toast(Res.string.list_save_failed, it.message.orEmpty(), long = true) }
                        }
                    }
                } else null,
            ),
        )
    }

    if (showWay) ListWaySheet(playlistId) { showWay = false }
    if (saying) com.varuna.rustify.ui.components.SaidListSheet(
        shownName, own, onReplace = if (editable) ({ songs -> rewrite(songs.mapNotNull { it.id }) }) else null, onSaveNew = { toSave = it },
    ) { saying = false }
    toSave?.let { com.varuna.rustify.ui.components.PlaylistPicker(it, spotifyRepo, onDismiss = { toSave = null }, onAdded = { saying = false }) }
    if (editing) ListEditor(shownName, own, onSave = { left -> rewrite(left.mapNotNull { it.id }) }) { editing = false }
    if (showHistory) ListHistorySheet(playlistId, onRestore = if (editable) ({ ids -> coroutineScope.launch { rewrite(ids) } }) else null) { showHistory = false }
    if (showPeople) meId?.let { me -> ListPeopleSheet(playlistId, shownName, me, mine, spotifyRepo, onLeft = { showPeople = false; onBackClick() }) { showPeople = false } }
    if (showFolders) FolderPicker(list = playlistId) { showFolders = false }
    noting?.let { ListNoteDialog(playlistId, it) { noting = null } }
    pacing?.let { com.varuna.rustify.ui.components.ListSpeedDialog(playlistId, it) { pacing = null } }
    bringing?.let { at ->
        val after = tracks.getOrNull(at) ?: return@let
        val found = remember(at, sounds, way.fit) { com.varuna.rustify.bridge.ListEdits.wouldFollow(at, sounds, way.fit).take(30) }
        val moves = editable && way.sort == ListSort.OWN && !way.backwards && !loadingNow
        BringUpSheet(after, found.map { tracks[it] to sounds[it] }, moves, onBring = { i ->
            val from = found[i]
            if (moves) coroutineScope.launch { rewrite(own.toMutableList().apply { add(at + 1, removeAt(from)) }.mapNotNull { it.id }) }
            else onAddToQueue(tracks[from])
        }) { bringing = null }
    }

    if (showRenameLocalDialog) {
        val currentName = spotifyRepo.localPlaylists.firstOrNull { it.id == playlistId }?.name
            ?: (localPlaylist?.name ?: playlistName)
        var renameText by remember(playlistId, showRenameLocalDialog) { mutableStateOf(currentName) }
        AlertDialog(
            onDismissRequest = { showRenameLocalDialog = false },
            containerColor = solid(0x1E),
            title = { Text(stringResource(Res.string.local_playlist_rename), color = Color.White) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(Res.string.local_playlist_name_hint)) }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRenameLocalDialog = false
                        spotifyRepo.renameLocalPlaylist(playlistId, renameText.trim())
                    },
                    enabled = renameText.isNotBlank()
                ) { Text(stringResource(Res.string.local_playlist_create_confirm), color = AccentColor) }
            },
            dismissButton = {
                TextButton(onClick = { showRenameLocalDialog = false }) {
                    Text(stringResource(Res.string.cancel), color = Color.Gray)
                }
            }
        )
    }

    if (showDeleteLocalDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteLocalDialog = false },
            title = { Text(stringResource(Res.string.local_playlist_delete), color = Color.White) },
            text = { Text(stringResource(Res.string.local_playlist_delete_msg), color = Color.LightGray) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteLocalDialog = false
                    spotifyRepo.deleteLocalPlaylist(playlistId)
                    platform.toast(Res.string.local_playlist_deleted)
                    onBackClick()
                }) { Text(stringResource(Res.string.local_playlist_delete_confirm), color = Color(0xFFCC2200)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteLocalDialog = false }) {
                    Text(stringResource(Res.string.cancel), color = Color.Gray)
                }
            }
        )
    }

    selectedTrackForMenu?.let { track ->
        SongMenu(
            track, spotifyRepo, { selectedTrackForMenu = null }, onAddToQueue, onGoToQueue, onAlbumClick, onArtistClick, onGoToRadio,
            // Only for a row that is in the playlist, and only where removing can work: a local playlist
            // or one you own. It was offered everywhere — for Spotify's own playlists, signed out, and
            // for the recommended tracks below the list, which are not in it (seen in 4.6).
            onRemove = if (track in own && editable) ({
                coroutineScope.launch {
                    track.id?.let { tid ->
                        if (PlaylistRef.isLocal(playlistId)) {
                            spotifyRepo.removeFromLocalPlaylist(playlistId, tid)
                            localTracksState = spotifyRepo.localPlaylistTracks(playlistId)
                        } else {
                            // That entry alone: the same song may be there again further down.
                            val uid = track.inList?.uid
                            val res = if (uid != null) spotifyRepo.removeEntries(playlistId, listOf(uid)) else spotifyRepo.removeTracksFromPlaylist(playlistId, listOf(tid))
                            if (res.success) spotifyRepo.loadFullPlaylist(playlistId, force = true)
                        }
                    }
                }
            }) else null,
            ofTheList = if (track in own) listOfNotNull(
                MenuEntry(Icons.Default.EditNote, stringResource(Res.string.list_note)) { noting = track },
                if (com.varuna.rustify.player.LocalPlayer.current.can(com.varuna.rustify.player.PlayerFeature.SPEED))
                    MenuEntry(Icons.Default.Speed, stringResource(Res.string.list_speed)) { pacing = track } else null,
            ) else emptyList(),
        )
    }
}


/**
 * The "find in playlist" box (issue #2), also an album's. [searchedOf] is how many songs are loaded
 * yet, while loading.
 */
@Composable
internal fun FindInPlaylistField(
    query: String,
    onQueryChange: (String) -> Unit,
    searchedOf: Int?,
    hint: org.jetbrains.compose.resources.StringResource = Res.string.playlist_find_hint
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            placeholder = { Text(stringResource(hint), color = Color.Gray) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color.Gray) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Default.Clear, contentDescription = stringResource(Res.string.playlist_find_clear), tint = Color.Gray)
                    }
                }
            },
            shape = rounded(12.dp),
            colors = androidx.compose.material3.TextFieldDefaults.colors(
                focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                focusedContainerColor = tone(0x24), unfocusedContainerColor = tone(0x24),
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                cursorColor = AccentColor
            ),
            modifier = Modifier.fillMaxWidth()
        )
        if (searchedOf != null && query.isNotBlank()) {
            Text(stringResource(Res.string.playlist_find_loading, searchedOf), color = Color.Gray, fontSize = 12.sp)
        }
    }
}
