package com.varuna.rustify.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.ContinueListening
import com.varuna.rustify.bridge.DownloadStatus
import com.varuna.rustify.bridge.LibraryFilter
import com.varuna.rustify.bridge.LibraryLook
import com.varuna.rustify.bridge.ListHistory
import com.varuna.rustify.bridge.ListWays
import com.varuna.rustify.bridge.Pins
import com.varuna.rustify.bridge.Shelves
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.Suitcase
import com.varuna.rustify.platform.IO
import com.varuna.rustify.player.RecentContexts
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.components.ListSheet
import com.varuna.rustify.ui.components.rowClickable
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Something of the library, whichever way it is drawn. With [fixed] it is not one of one's things, and is not moved. */
class LibraryTile(
    val id: String, val name: String, val detail: String, val image: String? = null, val icon: ImageVector? = null,
    val round: Boolean = false, val pinned: Boolean = false, val fixed: Boolean = false, val onMore: (() -> Unit)? = null, val onClick: () -> Unit,
)

internal val ALBUM_FILTERS = setOf(LibraryFilter.DOWNLOADED, LibraryFilter.UNPLAYED, LibraryFilter.UNDERWAY, LibraryFilter.FINISHED)

internal fun isPinned(kind: String, id: String): Boolean = Pins.list.any { it.kind == kind && it.id == id && !it.youtubeMusic }

/** What the filters and the orders ask of each list. */
internal class LibraryFacts(
    private val me: String?, private val played: Set<String>, private val underway: Set<String>, private val finished: Set<String>, private val downloaded: Set<String>,
    val updated: Map<String, Long>, private val wire: (String) -> String,
) {
    fun isSo(filter: LibraryFilter, id: String, owner: String?): Boolean = when (filter) {
        LibraryFilter.MINE -> owner == null || owner == me
        LibraryFilter.SPOTIFYS -> owner == "spotify"
        LibraryFilter.FOLDERS -> false
        LibraryFilter.MIXED -> ListWays.of(id).mixed
        LibraryFilter.DOWNLOADED -> id in downloaded
        LibraryFilter.UNPLAYED -> wire(id) !in played
        LibraryFilter.UNDERWAY -> wire(id) in underway
        LibraryFilter.FINISHED -> wire(id) in finished && wire(id) !in underway
    }
}

/** Read again when a filter goes on; what costs reading files, only when it is asked for. */
@Composable
internal fun rememberFacts(repo: SpotifyRepository, ids: List<String>, updated: Boolean, wire: (String) -> String): LibraryFacts {
    val platform = LocalAppPlatform.current
    val tasks = LocalAppServices.current.downloads
    val on = Shelves.shape.on
    var facts by remember { mutableStateOf(LibraryFacts(null, emptySet(), emptySet(), emptySet(), emptySet(), emptyMap(), wire)) }
    LaunchedEffect(on, updated, ids) {
        val prefs = platform.prefs()
        val me = if (LibraryFilter.MINE in on) prefs.getString(ME) ?: try {
            repo.getMe().id.also { prefs.putString(ME, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } else null
        val underway = if (LibraryFilter.UNDERWAY in on || LibraryFilter.FINISHED in on) ContinueListening.list().mapTo(HashSet()) { it.id } else emptySet()
        facts = withContext(Dispatchers.IO) {
            val past = if (updated || LibraryFilter.DOWNLOADED in on) ids.associateWith { ListHistory.of(platform.filesDir, it).versions.lastOrNull() } else emptyMap()
            val files = if (LibraryFilter.DOWNLOADED in on) tasks.value.filter { it.status == DownloadStatus.COMPLETE }.mapTo(HashSet()) { it.id } else emptySet()
            val downloaded = past.filterValues { version -> version != null && version.ids.isNotEmpty() && version.ids.all { it in files || Suitcase.packed(platform, it) != null } }.keys
            LibraryFacts(
                me, RecentContexts.read(prefs).keys, underway, RecentContexts.finished(prefs).keys, downloaded,
                past.mapNotNull { (id, version) -> version?.let { id to it.at } }.toMap(), wire,
            )
        }
    }
    return facts
}

private const val ME = "library_me"

@Composable
internal fun filterName(filter: LibraryFilter): String = stringResource(
    when (filter) {
        LibraryFilter.MINE -> Res.string.filter_mine
        LibraryFilter.SPOTIFYS -> Res.string.filter_spotifys
        LibraryFilter.FOLDERS -> Res.string.filter_folders
        LibraryFilter.MIXED -> Res.string.filter_mixed
        LibraryFilter.DOWNLOADED -> Res.string.filter_downloaded
        LibraryFilter.UNPLAYED -> Res.string.filter_unplayed
        LibraryFilter.UNDERWAY -> Res.string.filter_underway
        LibraryFilter.FINISHED -> Res.string.filter_finished
    }
)

@Composable
internal fun LibraryFilterChips(of: List<LibraryFilter>) {
    val shape = Shelves.shape
    val offered = shape.offered.filter { it in of }
    if (offered.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Those that are on first, to be turned off without looking for them.
        offered.sortedByDescending { it in shape.on }.forEach { one ->
            FilterChip(one in shape.on, { Shelves.change { it.copy(on = if (one in it.on) it.on - one else it.on + one) } }, { Text(filterName(one)) })
        }
    }
}

/** How the library is drawn, which filters it offers and in what order. */
@Composable
fun LibraryShapeSheet(onDismiss: () -> Unit) {
    val shape = Shelves.shape
    ListSheet(stringResource(Res.string.library_view), onDismiss) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(LibraryLook.LIST to Res.string.library_list, LibraryLook.COMPACT to Res.string.library_compact, LibraryLook.GRID to Res.string.library_grid).forEach { (look, name) ->
                FilterChip(shape.look == look, { Shelves.change { it.copy(look = look) } }, { Text(stringResource(name)) })
            }
        }
        SettingSwitchRow(stringResource(Res.string.library_pinned_first), "", shape.pinnedFirst) { on -> Shelves.change { it.copy(pinnedFirst = on) } }
        SettingSwitchRow(stringResource(Res.string.library_keep_filters), "", shape.remembers) { on -> Shelves.change { it.copy(remembers = on) } }
        Text(stringResource(Res.string.library_filters), color = Color.Gray, fontSize = 13.sp)
        val rows = shape.offered + (LibraryFilter.entries - shape.offered.toSet())
        rows.forEach { one ->
            val at = shape.offered.indexOf(one)
            fun to(place: Int) = Shelves.change { s -> s.copy(offered = s.offered.toMutableList().apply { add(place, removeAt(at)) }) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(at >= 0, { on -> Shelves.change { s -> s.copy(offered = if (on) s.offered + one else s.offered - one, on = s.on - one) } })
                Text(filterName(one), Modifier.weight(1f))
                IconButton({ to(at - 1) }, enabled = at > 0) { Icon(Icons.Default.KeyboardArrowUp, stringResource(Res.string.move_up)) }
                IconButton({ to(at + 1) }, enabled = at >= 0 && at < shape.offered.lastIndex) { Icon(Icons.Default.KeyboardArrowDown, stringResource(Res.string.move_down)) }
            }
        }
    }
}

@Composable
internal fun <T> LibraryTiles(items: List<T>, tile: @Composable (T) -> LibraryTile, look: LibraryLook, padding: PaddingValues, onMove: ((List<String>, Int, Int) -> Unit)?) {
    val tiles = items.map { tile(it) }.distinctBy { it.id }
    if (look == LibraryLook.GRID) {
        LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.fillMaxSize().padding(horizontal = 12.dp), contentPadding = padding, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tiles, key = { it.id }) { one ->
                Column(Modifier.rowClickable(one.onClick, one.onMore).padding(4.dp)) {
                    Picture(one, Modifier.fillMaxWidth().aspectRatio(1f))
                    Name(one, Modifier.padding(top = 6.dp))
                    if (one.detail.isNotEmpty()) Text(one.detail, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        return
    }
    val state = rememberLazyListState()
    val order = rememberReorderableLazyListState(state) { from, to ->
        // What is not one's own stays at its end, and does not count for the places.
        val ids = tiles.filterNot { it.fixed }.map { it.id }
        onMove?.invoke(ids, ids.indexOf(from.key), ids.indexOf(to.key))
    }
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = padding) {
        items(tiles, key = { it.id }) { one ->
            ReorderableItem(order, key = one.id, enabled = onMove != null && !one.fixed) { dragging ->
                Row(
                    Modifier.fillMaxWidth().then(if (dragging) Modifier.background(tone(0x2A)) else Modifier).rowClickable(one.onClick, one.onMore.takeIf { onMove == null })
                        .heightIn(min = 44.dp).padding(start = 16.dp, end = 4.dp, top = if (look == LibraryLook.LIST) 8.dp else 2.dp, bottom = if (look == LibraryLook.LIST) 8.dp else 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (look == LibraryLook.LIST) {
                        Picture(one, Modifier.size(56.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                            Name(one)
                            if (one.detail.isNotEmpty()) Text(one.detail, color = Color.LightGray, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        if (one.icon != null) Icon(one.icon, null, Modifier.padding(end = 10.dp).size(20.dp), tint = AccentColor)
                        Name(one, Modifier.weight(3f))
                        Text(one.detail, Modifier.weight(2f).padding(start = 8.dp, end = 12.dp), color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    one.onMore?.let { more -> IconButton(more) { Icon(Icons.Default.MoreVert, stringResource(Res.string.cd_more_options), tint = Color.LightGray) } }
                    if (onMove != null && !one.fixed) Icon(Icons.Default.DragHandle, stringResource(Res.string.cd_reorder), Modifier.draggableHandle().padding(12.dp), tint = Color.Gray)
                }
            }
        }
    }
}

@Composable
private fun Name(one: LibraryTile, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    if (one.pinned) Icon(Icons.Default.PushPin, null, Modifier.padding(end = 4.dp).size(14.dp), tint = AccentColor)
    Text(one.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Picture(one: LibraryTile, modifier: Modifier) = Box(modifier.clip(if (one.round) CircleShape else rounded(4.dp)).background(tone(0x2A)), contentAlignment = Alignment.Center) {
    when {
        one.icon != null -> Icon(one.icon, null, tint = AccentColor)
        one.image.isNullOrEmpty() -> Text(one.name.take(1).uppercase(), color = Color.White)
        else -> AsyncImage(one.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
