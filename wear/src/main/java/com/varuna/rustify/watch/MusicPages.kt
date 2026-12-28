package com.varuna.rustify.watch

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.varuna.rustify.metrics.PlayEvent
import kotlinx.coroutines.launch

@Composable
private fun Listed(content: ScalingLazyListScope.() -> Unit) {
    val list = rememberScalingLazyListState()
    ScreenScaffold(list) { padding -> ScalingLazyColumn(Modifier.fillMaxSize(), list, contentPadding = padding, content = content) }
}

@Composable
private fun Folder(title: String, detail: String = "", icon: ImageVector? = null, onClick: () -> Unit) {
    FilledTonalButton(
        onClick, Modifier.fillMaxWidth(),
        secondaryLabel = if (detail.isBlank()) null else ({ Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis) }),
        icon = icon?.let { { Icon(it, contentDescription = null) } },
    ) { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun Song(song: PlayEvent, here: Boolean = true, onClick: () -> Unit) =
    FilledTonalButton(
        onClick, Modifier.fillMaxWidth(), enabled = here,
        secondaryLabel = { Text(song.artistNames.joinToString(", "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
    ) { Text(song.trackName, maxLines = 1, overflow = TextOverflow.Ellipsis) }

@Composable
private fun Said(text: String) = Text(text, Modifier.fillMaxWidth().padding(8.dp), color = Color.Gray, fontSize = 13.sp, textAlign = TextAlign.Center)

/** What is kept here, and the phone's library to bring more from. */
@Composable
internal fun MusicPage(open: (Place) -> Unit) {
    val app = WatchApplication.of(LocalContext.current)
    val kept by app.music.kept.collectAsStateWithLifecycle()
    val shelves by app.phone.shelves.collectAsStateWithLifecycle()
    val near by app.phone.near.collectAsStateWithLifecycle()
    LaunchedEffect(near) { if (near == true) app.phone.ask(ROOT) }
    Listed {
        item { ListHeader { Text(stringResource(R.string.on_watch)) } }
        item { Bringing() }
        if (kept.lists.isEmpty()) item { Said(stringResource(R.string.nothing_kept)) }
        items(kept.lists) { list ->
            Folder(list.title, stringResource(R.string.kept_of, kept.here(list).size, list.songs.size)) { open(Place.Kept(list.id)) }
        }
        item { ListHeader { Text(stringResource(R.string.on_phone)) } }
        val root = shelves[ROOT]
        when {
            near == false -> item { Said(stringResource(R.string.phone_far)) }
            root == null -> item { Said(stringResource(R.string.loading)) }
            else -> items(root.folders) { Folder(it.title) { open(Place.Shelf(it.id, it.title)) } }
        }
    }
}

/** How the songs that are coming go, and stopping or going on with them. */
@Composable
private fun Bringing() {
    val context = LocalContext.current
    val app = WatchApplication.of(context)
    val state by BringService.state.collectAsStateWithLifecycle()
    val kept by app.music.kept.collectAsStateWithLifecycle()
    val coming by app.phone.coming.collectAsStateWithLifecycle()
    val left = kept.missing.size
    if (left == 0) return
    if (state == BringService.State.RUNNING) {
        val part = coming?.let { " · ${100 * it.done / it.total.coerceAtLeast(1)} %" }.orEmpty()
        Folder(stringResource(R.string.bringing), stringResource(R.string.left, left) + part, Icons.Default.Stop) { BringService.stop(context) }
    } else {
        val why = when (state) {
            BringService.State.FULL -> stringResource(R.string.full)
            BringService.State.PHONE_FAR -> stringResource(R.string.phone_far)
            else -> stringResource(R.string.left, left)
        }
        Folder(stringResource(R.string.go_on), why, Icons.Default.Download) { BringService.start(context) }
    }
}

/** A folder of the phone's library. */
@Composable
internal fun ShelfPage(place: Place.Shelf, open: (Place) -> Unit) {
    val context = LocalContext.current
    val app = WatchApplication.of(context)
    val scope = rememberCoroutineScope()
    val shelves by app.phone.shelves.collectAsStateWithLifecycle()
    val kept by app.music.kept.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(place.id) { app.phone.ask(place.id) }
    val shelf = shelves[place.id]
    Listed {
        item { ListHeader { Text(place.title, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) } }
        when {
            shelf == null -> item { Said(stringResource(R.string.loading)) }
            shelf.folders.isEmpty() && shelf.songs.isEmpty() -> item { Said(stringResource(R.string.empty)) }
            shelf.folders.isNotEmpty() -> items(shelf.folders) { Folder(it.title, it.subtitle) { open(Place.Shelf(it.id, it.title)) } }
            else -> {
                item {
                    val here = kept.lists.any { it.id == place.id }
                    Button(
                        {
                            asking = true
                            scope.launch {
                                app.phone.whole(place.id)?.let { all ->
                                    app.music.keep(WatchMusic.KeptList(place.id, place.title, all.songs.distinctBy { it.trackId }))
                                    if (app.music.kept.value.missing.isNotEmpty()) BringService.start(context)
                                }
                                asking = false
                            }
                        },
                        Modifier.fillMaxWidth(), enabled = !asking,
                        icon = { Icon(if (here) Icons.Default.Check else Icons.Default.Download, contentDescription = null) },
                    ) { Text(stringResource(if (here) R.string.keep_new else R.string.keep)) }
                }
                item { Folder(stringResource(R.string.play_on_phone), icon = Icons.Default.Smartphone) { app.phone.tell(WatchDo.PLAY_SHELF, 0, place.id) } }
                itemsIndexed(shelf.songs) { i, song -> Song(song) { app.phone.tell(WatchDo.PLAY_SHELF, i.toLong(), place.id) } }
            }
        }
    }
}

/** A list kept on the watch. */
@Composable
internal fun KeptPage(place: Place.Kept, onGone: () -> Unit) {
    val context = LocalContext.current
    val app = WatchApplication.of(context)
    val scope = rememberCoroutineScope()
    val kept by app.music.kept.collectAsStateWithLifecycle()
    val near by app.phone.near.collectAsStateWithLifecycle()
    var sure by remember { mutableStateOf(false) }
    val list = kept.lists.firstOrNull { it.id == place.id } ?: return
    val here = kept.here(list)
    Listed {
        item { ListHeader { Text(list.title, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) } }
        if (here.isNotEmpty()) {
            item {
                Button({ app.own.play(here, 0) }, Modifier.fillMaxWidth(), icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) }) { Text(stringResource(R.string.play)) }
            }
            item { Folder(stringResource(R.string.shuffle), icon = Icons.Default.Shuffle) { app.own.play(here, 0, shuffle = true) } }
        }
        item { Bringing() }
        items(list.songs) { song -> Song(song, kept.has(song.trackId)) { app.own.play(here, here.indexOf(song)) } }
        val refused = list.songs.count { kept.songs[it.trackId]?.no != null }
        if (refused > 0) item { Said(stringResource(R.string.refused, refused)) }
        if (near == true) item {
            Folder(stringResource(R.string.keep_new), icon = Icons.Default.Refresh) {
                scope.launch {
                    app.phone.whole(place.id)?.takeIf { it.songs.isNotEmpty() }?.let { all ->
                        app.music.keep(list.copy(songs = all.songs.distinctBy { it.trackId }))
                        if (app.music.kept.value.missing.isNotEmpty()) BringService.start(context)
                    }
                }
            }
        }
        item { Folder(stringResource(R.string.remove), icon = Icons.Default.Delete) { sure = true } }
    }
    AlertDialog(
        visible = sure, onDismissRequest = { sure = false }, title = { Text(stringResource(R.string.remove_sure, list.title), textAlign = TextAlign.Center) },
        confirmButton = { AlertDialogDefaults.ConfirmButton({ sure = false; app.music.drop(list.id); onGone() }) },
        dismissButton = { AlertDialogDefaults.DismissButton({ sure = false }) },
    )
}

private const val ROOT = "root"
