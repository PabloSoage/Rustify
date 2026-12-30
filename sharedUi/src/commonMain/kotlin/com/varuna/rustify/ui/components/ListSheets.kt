package com.varuna.rustify.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.varuna.rustify.bridge.Fit
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.ListHistory
import com.varuna.rustify.bridge.ListMember
import com.varuna.rustify.bridge.ListPast
import com.varuna.rustify.bridge.ListSort
import com.varuna.rustify.bridge.ListWays
import com.varuna.rustify.bridge.Sounding
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.relativeTimeSpan
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.screens.Hint
import com.varuna.rustify.ui.screens.SettingChoice
import com.varuna.rustify.ui.screens.SettingLink
import com.varuna.rustify.ui.screens.SettingSwitchRow
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private val Warning = Color(0xFFE0A030)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListSheet(title: String, onDismiss: () -> Unit, scrolls: Boolean = true, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = solid(0x1E), contentColor = Color.White) {
        Column(
            Modifier.fillMaxWidth().then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            content()
            Spacer(Modifier.height(20.dp))
        }
    }

/** How one has a playlist: mixed, with its songs' key and tempo, out of one's taste, out of sight. */
@Composable
fun ListWaySheet(id: String, onDismiss: () -> Unit) {
    val way = ListWays.of(id)
    ListSheet(stringResource(Res.string.list_options), onDismiss) {
        // The page's own player joins songs its own way.
        if (LocalAppPlatform.current.kind != com.varuna.rustify.ui.AppPlatform.Kind.WEB) {
            SettingSwitchRow(stringResource(Res.string.list_mixed), stringResource(Res.string.list_mixed_hint), way.mixed) { on -> ListWays.change(id) { it.copy(mixed = on) } }
        }
        SettingSwitchRow(stringResource(Res.string.list_sounds), stringResource(Res.string.list_sounds_hint), way.sounds) { on -> ListWays.change(id) { it.copy(sounds = on) } }
        if (way.sounds) {
            val same = stringResource(Res.string.list_fit_same)
            SettingChoice(stringResource(Res.string.list_fit_key), Fit.STEPS.map { it to if (it == 0) same else "±$it" }, way.fit.steps) { n -> ListWays.change(id) { it.copy(fit = it.fit.copy(steps = n)) } }
            SettingChoice(stringResource(Res.string.list_fit_tempo), Fit.PERCENTS.map { it to "±$it %" }, way.fit.percent) { n -> ListWays.change(id) { it.copy(fit = it.fit.copy(percent = n)) } }
        }
        if (!com.varuna.rustify.bridge.PlaylistRef.isLocal(id)) {
            SettingSwitchRow(stringResource(Res.string.list_sprinkle), stringResource(Res.string.list_sprinkle_hint), way.sprinkled) { on -> ListWays.change(id) { it.copy(sprinkled = on) } }
        }
        SettingSwitchRow(stringResource(Res.string.list_apart), stringResource(Res.string.list_apart_hint), way.apart) { on -> ListWays.change(id) { it.copy(apart = on) } }
        SettingSwitchRow(stringResource(Res.string.list_hide), stringResource(Res.string.list_hide_hint), way.hiddenAt != null) { ListWays.hide(id, it) }
    }
}

private val SORTS = listOf(
    ListSort.OWN to Res.string.list_sort_own, ListSort.TITLE to Res.string.list_sort_title, ListSort.ARTIST to Res.string.list_sort_artist,
    ListSort.ALBUM to Res.string.list_sort_album, ListSort.ADDED to Res.string.list_sort_added, ListSort.BY to Res.string.list_sort_by,
    ListSort.DURATION to Res.string.list_sort_duration, ListSort.TEMPO to Res.string.list_sort_tempo, ListSort.KEY to Res.string.list_sort_key,
)

/** How fast [track] goes while it plays from that list. */
@Composable
fun ListSpeedDialog(id: String, track: FullTrack, onDismiss: () -> Unit) {
    val song = track.id ?: return
    var speed by remember { mutableStateOf(ListWays.of(id).speeds[song] ?: 1f) }
    val pace = com.varuna.rustify.player.PlaybackSpeed
    AlertDialog(
        onDismiss, title = { Text(stringResource(Res.string.list_speed)) },
        text = {
            Column {
                Text(track.name, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(Res.string.playback_speed_value, com.varuna.rustify.ui.screens.formatSpeed(speed)), Modifier.padding(top = 8.dp), color = AccentColor)
                androidx.compose.material3.Slider(speed, { speed = pace.step(it) }, valueRange = pace.MIN_SPEED..pace.MAX_SPEED)
            }
        },
        confirmButton = { TextButton({ ListWays.change(id) { it.copy(speeds = if (speed == 1f) it.speeds - song else it.speeds + (song to speed)) }; onDismiss() }) { Text(stringResource(Res.string.ytm_save), color = AccentColor) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(Res.string.common_cancel), color = Color.Gray) } },
    )
}

/** Over a list: what it is in order of, whether it is mixed, and the way to change it. */
@Composable
fun ListWayChips(id: String, onMore: () -> Unit, onEdit: (() -> Unit)?) {
    val way = ListWays.of(id)
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box {
            val plain = way.sort == ListSort.OWN && !way.backwards
            FilterChip(!plain, { open = true }, { Text(stringResource(SORTS.first { it.first == way.sort }.second) + if (way.backwards) " ↑" else "") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(18.dp)) })
            AppMenu(open, { open = false }) {
                for ((sort, label) in SORTS) AppMenuItem(stringResource(label), chosen = way.sort == sort) { open = false; ListWays.change(id) { it.copy(sort = sort) } }
                AppMenuDivider()
                AppMenuItem(stringResource(Res.string.list_backwards), Icons.Default.SwapVert, way.backwards) { open = false; ListWays.change(id) { it.copy(backwards = !it.backwards) } }
            }
        }
        if (LocalAppPlatform.current.kind != com.varuna.rustify.ui.AppPlatform.Kind.WEB) {
            FilterChip(way.mixed, { ListWays.change(id) { it.copy(mixed = !it.mixed) } }, { Text(stringResource(Res.string.list_mixed)) })
        }
        FilterChip(way.sounds, { ListWays.change(id) { it.copy(sounds = !it.sounds) } }, { Text(stringResource(Res.string.list_sounds)) })
        if (onEdit != null) FilterChip(false, onEdit, { Text(stringResource(Res.string.list_edit)) })
        FilterChip(false, onMore, { Text(stringResource(Res.string.list_options)) })
    }
}

/** How each of [songs] sounds, asked only while [wanted]. What has been heard of a song says more of it than what the service says. */
@Composable
fun rememberSounds(songs: List<FullTrack>, wanted: Boolean): List<Sounding?> {
    var heard by remember { mutableStateOf<Map<String, Sounding>>(emptyMap()) }
    LaunchedEffect(songs, wanted) {
        val ids = songs.mapNotNull { it.id }.distinct()
        if (!wanted || ids.isEmpty()) return@LaunchedEffect
        val told = com.varuna.rustify.player.SongInsights.asked("songsSound") { com.varuna.rustify.bridge.CoreRequests.songsSound(ids) }.orEmpty()
        heard = ids.zip(told).filter { (_, s) -> s.bpm != null || s.key != null }.associate { (id, s) -> id to Sounding(s.bpm, s.key) }
    }
    return remember(songs, heard) { songs.map { t -> heard[t.id] ?: t.inList?.let { Sounding(it.bpm, it.key) } } }
}

/** Under a song: its key and tempo, and whether it goes well into the next one. A tap shows what else would. */
@Composable
fun SoundBadge(sound: Sounding?, fits: Boolean?, onClick: () -> Unit) {
    val told = sound?.told.orEmpty()
    if (told.isEmpty()) return
    Row(Modifier.clickable(onClick = onClick).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(told, color = if (fits == true) AccentColor else Color.Gray, fontSize = 11.sp)
        if (fits != null) Icon(
            if (fits) Icons.Default.Check else Icons.Default.Close, stringResource(if (fits) Res.string.list_fits else Res.string.list_fits_not),
            Modifier.padding(start = 4.dp).size(12.dp), tint = if (fits) AccentColor else Warning,
        )
    }
}

/** The songs further down that would go well after [after]. [onBring] puts one there, or right after what plays where the list is not one's own. */
@Composable
fun BringUpSheet(after: FullTrack, found: List<Pair<FullTrack, Sounding?>>, moves: Boolean, onBring: (Int) -> Unit, onDismiss: () -> Unit) =
    ListSheet(stringResource(Res.string.list_bring), onDismiss, scrolls = false) {
        Text(after.name, color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (found.isEmpty()) Text(stringResource(Res.string.list_bring_none), color = Color.LightGray)
        LazyColumn(Modifier.weight(1f, fill = false)) {
            itemsIndexed(found) { i, (track, sound) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SongLine(track, Modifier.weight(1f), sound?.told.orEmpty())
                    TextButton({ onBring(i); onDismiss() }) {
                        Text(stringResource(if (moves) Res.string.list_bring_up else Res.string.track_menu_add_queue), color = AccentColor)
                    }
                }
            }
        }
    }

@Composable
private fun SongLine(track: FullTrack, modifier: Modifier = Modifier, told: String = "") = Column(modifier) {
    Text(track.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = Color.White)
    Text(
        listOf(track.artists.joinToString(", ") { it.name }, told).filter { it.isNotEmpty() }.joinToString(" · "),
        color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp,
    )
}

/** A list being put in order by hand, with every step there to be undone. Rows go by a name of their own: a song may be there twice. */
internal class ListDraft(songs: List<FullTrack>) {
    data class Entry(val key: Int, val track: FullTrack)

    private val first = songs.mapIndexed(::Entry)
    var now by mutableStateOf(first)
        private set
    var chosen by mutableStateOf(emptySet<Int>())
        private set
    private var before by mutableStateOf(emptyList<List<Entry>>())
    private var after by mutableStateOf(emptyList<List<Entry>>())
    val canUndo get() = before.isNotEmpty()
    val canRedo get() = after.isNotEmpty()
    val changed get() = now != first

    fun choose(key: Int) { chosen = if (key in chosen) chosen - key else chosen + key }

    /** While a row is dragged: where it goes is a step only when it is let go ([dropped]). */
    fun drag(from: Int, to: Int) { now = now.toMutableList().apply { add(to, removeAt(from)) } }

    fun dropped(was: List<Entry>) { if (was != now) { before = before + listOf(was); after = emptyList() } }

    private fun step(next: List<Entry>) { val was = now; now = next; dropped(was) }

    private fun split() = now.partition { it.key in chosen }

    fun toTop() = split().let { (some, rest) -> step(some + rest) }
    fun toBottom() = split().let { (some, rest) -> step(rest + some) }
    fun remove() { step(split().second); chosen = emptySet() }

    fun undo() { val was = before.lastOrNull() ?: return; before = before.dropLast(1); after = after + listOf(now); now = was }
    fun redo() { val next = after.lastOrNull() ?: return; after = after.dropLast(1); before = before + listOf(now); now = next }
}

/** [songs] to be dragged, sent up or down or taken out, several at once. Nothing is changed until it is kept; [onSave] answers whether it was. */
@Composable
fun ListEditor(name: String, songs: List<FullTrack>, onSave: suspend (List<FullTrack>) -> Boolean, onClose: () -> Unit) {
    val draft = remember { ListDraft(songs) }
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    var asking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val leave = { if (saving) Unit else if (draft.changed) asking = true else onClose() }
    Dialog(leave, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Column(Modifier.fillMaxSize().background(AppBackground).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(leave) { Icon(Icons.Default.Close, stringResource(Res.string.common_cancel), tint = Color.White) }
                Text(name, Modifier.weight(1f).padding(horizontal = 4.dp), color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(draft::undo, enabled = draft.canUndo && !saving) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(Res.string.undo), tint = if (draft.canUndo) Color.White else Color.DarkGray) }
                IconButton(draft::redo, enabled = draft.canRedo && !saving) { Icon(Icons.AutoMirrored.Filled.Redo, stringResource(Res.string.list_redo), tint = if (draft.canRedo) Color.White else Color.DarkGray) }
                if (saving) CircularProgressIndicator(Modifier.padding(horizontal = 16.dp).size(20.dp), strokeWidth = 2.dp, color = AccentColor)
                else TextButton({
                    saving = true
                    scope.launch { if (onSave(draft.now.map { it.track })) onClose() else saving = false }
                }, enabled = draft.changed) { Text(stringResource(Res.string.ytm_save), color = if (draft.changed) AccentColor else Color.DarkGray) }
            }
            val state = rememberLazyListState()
            var was by remember { mutableStateOf(draft.now) }
            val order = rememberReorderableLazyListState(state) { from, to -> draft.drag(from.index, to.index) }
            LazyColumn(Modifier.weight(1f), state) {
                items(draft.now, key = { it.key }) { entry ->
                    ReorderableItem(order, key = entry.key) { dragging ->
                        val chosen = entry.key in draft.chosen
                        Row(
                            Modifier.fillMaxWidth().background(if (dragging) tone(0x2A) else if (chosen) AccentColor.copy(alpha = 0.14f) else Color.Transparent)
                                .clickable(enabled = !saving) { draft.choose(entry.key) }.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(if (chosen) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, Modifier.size(22.dp), tint = if (chosen) AccentColor else Color.Gray)
                            SongLine(entry.track, Modifier.weight(1f).padding(horizontal = 12.dp))
                            Icon(
                                Icons.Default.DragHandle, stringResource(Res.string.cd_reorder), tint = if (dragging) AccentColor else Color.Gray,
                                modifier = Modifier.draggableHandle(
                                    enabled = !saving,
                                    onDragStarted = { was = draft.now; touch.performHapticFeedback(HapticFeedbackType.LongPress) },
                                    onDragStopped = { draft.dropped(was) },
                                ).padding(8.dp),
                            )
                        }
                    }
                }
            }
            if (draft.chosen.isNotEmpty() && !saving) Row(Modifier.fillMaxWidth().background(tone(0x24)).padding(8.dp), Arrangement.SpaceEvenly) {
                Act(Icons.Default.VerticalAlignTop, stringResource(Res.string.list_to_top), draft::toTop)
                Act(Icons.Default.VerticalAlignBottom, stringResource(Res.string.list_to_bottom), draft::toBottom)
                Act(Icons.Default.Delete, stringResource(Res.string.settings_remove), draft::remove)
            }
        }
        if (asking) AlertDialog(
            { asking = false }, title = { Text(stringResource(Res.string.list_discard_ask)) },
            confirmButton = { TextButton({ asking = false; onClose() }) { Text(stringResource(Res.string.list_discard), color = AccentColor) } },
            dismissButton = { TextButton({ asking = false }) { Text(stringResource(Res.string.common_cancel), color = Color.Gray) } },
        )
    }
}

@Composable
private fun Act(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) =
    Column(Modifier.clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = Color.White)
        Text(label, color = Color.LightGray, fontSize = 12.sp)
    }

/** How the list has been, the last first: what each change brought and took, the songs it left, and a way back when [onRestore] is given. */
@Composable
fun ListHistorySheet(id: String, onRestore: ((List<String>) -> Unit)?, onDismiss: () -> Unit) {
    val dir = LocalAppPlatform.current.filesDir
    var past by remember { mutableStateOf<ListPast?>(null) }
    var open by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(id) { past = ListHistory.of(dir, id) }
    ListSheet(stringResource(Res.string.list_history), onDismiss, scrolls = false) {
        val all = past ?: return@ListSheet CircularProgressIndicator(color = AccentColor)
        if (all.versions.size < 2) Text(stringResource(Res.string.list_history_none), color = Color.LightGray)
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (i in all.versions.indices.reversed()) {
                val version = all.versions[i]
                item(key = "v$i") {
                    val change = remember(all, i) { all.change(i) }
                    Column(Modifier.fillMaxWidth().background(tone(0x24), com.varuna.rustify.ui.theme.rounded(12.dp)).clickable { open = if (open == i) null else i }.padding(12.dp)) {
                        Text(
                            when (i) {
                                0 -> stringResource(Res.string.list_first)
                                else -> listOfNotNull(
                                    change.added.size.takeIf { it > 0 }?.let { stringResource(Res.string.list_added_n, it) },
                                    change.removed.size.takeIf { it > 0 }?.let { stringResource(Res.string.list_removed_n, it) },
                                    if (change.moved) stringResource(Res.string.list_moved) else null,
                                ).joinToString(" · ")
                            }, fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            listOfNotNull(
                                relativeTimeSpan(version.at), version.by.takeIf { it.isNotEmpty() }?.joinToString(", "),
                                if (version.changes > 1) stringResource(Res.string.list_together, version.changes) else null,
                                if (i == all.versions.lastIndex) stringResource(Res.string.list_now) else null,
                            ).joinToString(" · "), color = Color.Gray, fontSize = 12.sp,
                        )
                        if (i > 0) {
                            for (name in change.added.take(SOME)) Text("+ $name", color = AccentColor, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            for (name in change.removed.take(SOME)) Text("− $name", color = Warning, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val more = change.added.size + change.removed.size - minOf(change.added.size, SOME) - minOf(change.removed.size, SOME)
                            if (more > 0) Text("… $more", color = Color.Gray, fontSize = 12.sp)
                        }
                        if (open == i && i < all.versions.lastIndex && onRestore != null) {
                            Button({ onRestore(version.ids); onDismiss() }, Modifier.padding(top = 8.dp)) { Text(stringResource(Res.string.list_restore)) }
                        }
                    }
                }
                if (open == i) itemsIndexed(version.ids) { n, song ->
                    Text("${n + 1}. ${all.name(song)}", Modifier.padding(horizontal = 12.dp), color = Color.LightGray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Of a change with many songs, how many are named without asking. */
private const val SOME = 4

/** Who can open one's playlist and who puts songs in it. Everything is asked of Spotify here and now. */
@Composable
fun ListPeopleSheet(id: String, name: String, meId: String, mine: Boolean, repo: SpotifyRepository, onLeft: () -> Unit, onDismiss: () -> Unit) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf<String?>(null) }
    var members by remember { mutableStateOf<List<ListMember>?>(null) }
    var busy by remember { mutableStateOf(true) }

    fun act(what: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                what()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                platform.toast(Res.string.list_save_failed, e.message.orEmpty(), long = true)
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(id) { act { if (mine) access = repo.playlistAccess(id); members = repo.playlistMembers(id) } }
    ListSheet(stringResource(Res.string.list_people), onDismiss) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = AccentColor)
        if (mine && access != null) SettingSwitchRow(stringResource(Res.string.list_public), stringResource(Res.string.list_public_hint), access != "BLOCKED") { on ->
            if (!busy) act { repo.setPlaylistAccess(id, if (on) "VIEWER" else "BLOCKED").orThrow(); access = repo.playlistAccess(id) }
        }
        if (mine) SettingLink(stringResource(Res.string.list_invite), Icons.Default.PersonAdd, stringResource(Res.string.list_invite_hint)) {
            if (!busy) act { val link = repo.playlistInvitation(id); if (!platform.share("$name\n$link")) platform.copyToClipboard(name, link) }
        }
        members?.forEach { member ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(member.userId, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (mine && member.userId != meId) TextButton({ if (!busy) act { repo.removePlaylistMember(id, member.userId).orThrow(); members = repo.playlistMembers(id) } }) {
                    Text(stringResource(Res.string.settings_remove), color = Warning)
                }
            }
        }
        if (!mine) Button({ if (!busy) act { repo.removePlaylistMember(id, meId).orThrow(); onLeft() } }) { Text(stringResource(Res.string.list_leave)) }
    }
}

private fun com.varuna.rustify.bridge.OperationResult.orThrow() { if (!success) throw IllegalStateException(error ?: kind ?: "?") }

/** What one writes about a song of a list, for oneself. */
@Composable
fun ListNoteDialog(id: String, track: FullTrack, onDismiss: () -> Unit) {
    val song = track.id ?: return
    var text by remember { mutableStateOf(ListWays.of(id).notes[song].orEmpty()) }
    AlertDialog(
        onDismiss, title = { Text(stringResource(Res.string.list_note)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(track.name, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                OutlinedTextField(text, { text = it.take(500) }, maxLines = 6)
            }
        },
        confirmButton = {
            TextButton({
                ListWays.change(id) { it.copy(notes = if (text.isBlank()) it.notes - song else it.notes + (song to text.trim())) }
                onDismiss()
            }) { Text(stringResource(Res.string.ytm_save), color = AccentColor) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(Res.string.common_cancel), color = Color.Gray) } },
    )
}

/** The folder a playlist, or another folder, is to be in. */
@Composable
fun FolderPicker(list: String? = null, folder: String? = null, onDismiss: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    fun put(into: String?) {
        if (list != null) ListWays.put(list, into)
        if (folder != null) ListWays.putFolder(folder, into)
        onDismiss()
    }
    val within = folder?.let(ListWays::within).orEmpty()
    val now = if (folder != null) ListWays.folders.firstOrNull { it.id == folder }?.inside else ListWays.folders.firstOrNull { list in it.lists }?.id
    if (naming) FolderNameDialog("", { naming = false }) { put(ListWays.newFolder(it).id) }
    ListSheet(stringResource(Res.string.list_into_folder), onDismiss) {
        FolderRow(stringResource(Res.string.list_new_folder), Icons.Default.CreateNewFolder, false) { naming = true }
        FolderRow(stringResource(Res.string.list_no_folder), Icons.AutoMirrored.Filled.QueueMusic, now == null) { put(null) }
        for (one in ListWays.folders) if (one.id !in within) FolderRow(ListWays.path(one.id), Icons.Default.Folder, now == one.id) { put(one.id) }
    }
}

@Composable
private fun FolderRow(name: String, icon: androidx.compose.ui.graphics.vector.ImageVector, chosen: Boolean, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (chosen) AccentColor else Color.White)
        Text(name, Modifier.weight(1f).padding(horizontal = 16.dp), color = if (chosen) AccentColor else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (chosen) Icon(Icons.Default.Check, null, tint = AccentColor)
    }

@Composable
fun FolderNameDialog(was: String, onDismiss: () -> Unit, onName: (String) -> Unit) {
    var name by remember { mutableStateOf(was) }
    AlertDialog(
        onDismiss, title = { Text(stringResource(if (was.isEmpty()) Res.string.list_new_folder else Res.string.list_rename_folder)) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(Res.string.common_name)) }) },
        confirmButton = { TextButton({ onName(name); onDismiss() }, enabled = name.isNotBlank()) { Text(stringResource(Res.string.ytm_save), color = AccentColor) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(Res.string.common_cancel), color = Color.Gray) } },
    )
}
