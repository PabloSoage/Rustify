package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.runtime.rememberUpdatedState
import com.varuna.rustify.player.QueueRowKeys
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.varuna.rustify.ui.theme.tone
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.player.SavedQueues
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.components.AppMenu
import com.varuna.rustify.ui.components.AppMenuItem
import com.varuna.rustify.bridge.Fit
import com.varuna.rustify.bridge.ListEdits
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.components.BringUpSheet
import com.varuna.rustify.ui.components.SoundBadge
import com.varuna.rustify.ui.components.rememberSounds
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.launch
import com.varuna.rustify.player.AudioPlayerState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueBottomSheet(
    playerState: AudioPlayerState,
    audioPlayerService: PlayerController,
    /** Puts a song that was suggested into that playlist; false when it was refused. */
    onKeep: suspend (String, FullTrack) -> Boolean,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = solid(0x1E),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            // Saved queues (4.10): save this one under a name, or switch to another.
            val savedQueues by audioPlayerService.savedQueues.collectAsState()
            val activeQueue by audioPlayerService.activeSavedQueue.collectAsState()
            var showSaveQueue by remember { mutableStateOf(false) }
            var showSavedQueues by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { audioPlayerService.refreshSavedQueues() }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(Res.string.queue_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    activeQueue?.let { Text(it, color = AccentColor, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                IconButton(onClick = { showSaveQueue = true }, enabled = playerState.queue.isNotEmpty()) {
                    Icon(Icons.Default.Save, contentDescription = stringResource(Res.string.queue_save_as), tint = Color.White)
                }
                IconButton(onClick = { showSavedQueues = true }) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = stringResource(Res.string.queue_saved), tint = Color.White)
                }
                QueueShare(audioPlayerService)
                val devices by com.varuna.rustify.devices.MyDevices.ui.collectAsState()
                if (devices.on) {
                    var showDevices by remember { mutableStateOf(false) }
                    IconButton(onClick = { showDevices = true }) {
                        Icon(
                            Icons.Default.Devices,
                            contentDescription = stringResource(Res.string.my_devices),
                            tint = if (devices.others.isNotEmpty()) AccentColor else Color.White
                        )
                    }
                    if (showDevices) MyDevicesDialog(onDismiss = { showDevices = false })
                }
                // Jam (`23` §4): green while in one.
                var showJam by remember { mutableStateOf(false) }
                IconButton(onClick = { showJam = true }) {
                    Icon(
                        Icons.Default.Groups,
                        contentDescription = stringResource(Res.string.jam_title),
                        tint = if (inJam()) AccentColor else Color.White
                    )
                }
                if (showJam) JamDialog(onDismiss = { showJam = false })
            }
            if (showSaveQueue) {
                val defaultPrefix = stringResource(Res.string.queue_default_name)
                var name by remember { mutableStateOf(activeQueue.orEmpty()) }
                AlertDialog(
                    onDismissRequest = { showSaveQueue = false },
                    title = { Text(stringResource(Res.string.queue_save_as)) },
                    text = {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            singleLine = true,
                            placeholder = { Text(SavedQueues.defaultName(savedQueues, defaultPrefix)) }
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            audioPlayerService.saveQueueAs(name, defaultPrefix)
                            showSaveQueue = false
                        }) { Text(stringResource(Res.string.queue_save)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { showSaveQueue = false }) { Text(stringResource(Res.string.cancel)) }
                    }
                )
            }
            if (showSavedQueues) {
                AlertDialog(
                    onDismissRequest = { showSavedQueues = false },
                    title = { Text(stringResource(Res.string.queue_saved)) },
                    text = {
                        if (savedQueues.isEmpty()) {
                            Text(stringResource(Res.string.queue_saved_empty), color = Color.Gray)
                        } else {
                            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                                items(savedQueues.size, key = { savedQueues[it].name }) { i ->
                                    val q = savedQueues[i]
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                audioPlayerService.switchToSavedQueue(q.name)
                                                showSavedQueues = false
                                            }
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                q.name,
                                                color = if (q.name == activeQueue) AccentColor else Color.White,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                pluralStringResource(Res.plurals.track_count, q.tracks.size, q.tracks.size),
                                                color = Color.Gray, fontSize = 12.sp
                                            )
                                        }
                                        IconButton(onClick = { audioPlayerService.deleteSavedQueue(q.name) }) {
                                            Icon(Icons.Default.Delete, contentDescription = stringResource(Res.string.queue_saved_delete), tint = Color.Gray)
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showSavedQueues = false }) { Text(stringResource(Res.string.ok)) }
                    }
                )
            }

            // Current Track Section
            Text(
                text = stringResource(Res.string.queue_now_playing),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = Color.Gray,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            playerState.currentTrack?.let { current ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val imgUrl = current.album?.images?.minByOrNull { it.width ?: 999 }?.url
                    Surface(
                        modifier = Modifier.size(44.dp).clip(rounded(4.dp)),
                        color = Color.DarkGray
                    ) {
                        if (!imgUrl.isNullOrEmpty()) {
                            AsyncImage(
                                model = imgUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(current.name, fontWeight = FontWeight.SemiBold, color = AccentColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(current.artists.joinToString(", ") { it.name }, color = Color.LightGray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            val queue = playerState.queue
            // Real position, not the first id match — a repeated song would otherwise make "Next Up"
            // list tracks that already played.
            val currentIdx = audioPlayerService.currentQueuePosition(playerState)
            val nextUpTracks = if (currentIdx != -1) queue.drop(currentIdx + 1) else queue
            val nextUpStartIndex = if (currentIdx != -1) currentIdx + 1 else 0

            // Next Up Section
            val flow = rememberFlowOrder(audioPlayerService)
            var showPlayed by remember { mutableStateOf(false) }
            val prefs = LocalAppPlatform.current.prefs()
            var showSounds by remember { mutableStateOf(prefs.getBoolean(QUEUE_SOUNDS, false)) }
            val sounds = rememberSounds(nextUpTracks, showSounds)
            // Songs that came in among those of a list, and the list they could stay in.
            val why by com.varuna.rustify.player.WhySong.reasons.collectAsState()
            val listPlaying = com.varuna.rustify.bridge.ListWays.playing(audioPlayerService)?.takeIf { com.varuna.rustify.bridge.ListWays.of(it).sprinkled }
            var bringing by remember { mutableStateOf<Int?>(null) }
            // A swipe is easily one too many: a few seconds to take it back. The same for all of them at once.
            var removed by remember { mutableStateOf<String?>(null) }
            var cleared by remember { mutableStateOf<List<FullTrack>?>(null) }
            val scope = rememberCoroutineScope()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(Res.string.queue_next_up),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.Gray,
                    modifier = Modifier.weight(1f)
                )
                if (LocalAppPlatform.current.kind != AppPlatform.Kind.WEB) TextButton(onClick = { scope.launch { flow() } }) {
                    Text(stringResource(Res.string.queue_flow), color = AccentColor, fontSize = 13.sp)
                }
                Box {
                    var open by remember { mutableStateOf(false) }
                    IconButton(onClick = { open = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.cd_more_options), tint = Color.White)
                    }
                    AppMenu(open, { open = false }) {
                        AppMenuItem(stringResource(Res.string.queue_played), Icons.Default.History) { open = false; showPlayed = true }
                        AppMenuItem(stringResource(Res.string.list_sounds), if (showSounds) Icons.Default.Check else Icons.Default.GraphicEq) {
                            open = false
                            showSounds = !showSounds
                            prefs.putBoolean(QUEUE_SOUNDS, showSounds)
                        }
                        if (currentIdx != -1 && nextUpTracks.isNotEmpty()) AppMenuItem(stringResource(Res.string.queue_clear), Icons.Default.Delete) {
                            open = false
                            audioPlayerService.clearUpcoming()
                            removed = null
                            cleared = nextUpTracks
                        }
                    }
                }
            }
            if (showPlayed) PlayedDialog(
                played = queue.take(currentIdx.coerceAtLeast(0)),
                play = { index -> queue[index].id?.let { audioPlayerService.playSpecificTrackInQueue(it, queueIndex = index) }; showPlayed = false },
                onDismiss = { showPlayed = false },
            )

            bringing?.let { at ->
                val after = nextUpTracks.getOrNull(at) ?: return@let
                val found = remember(sounds, at) { ListEdits.wouldFollow(at, sounds, Fit()) }
                BringUpSheet(
                    after, found.map { nextUpTracks[it] to sounds[it] }, moves = true,
                    onBring = { audioPlayerService.moveQueueItem(nextUpStartIndex + found[it], nextUpStartIndex + at + 1) }, onDismiss = { bringing = null },
                )
            }

            LaunchedEffect(cleared) { if (cleared != null) { kotlinx.coroutines.delay(10_000); cleared = null } }
            LaunchedEffect(removed) { if (removed != null) { kotlinx.coroutines.delay(6_000); removed = null } }
            cleared?.let { were ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.queue_cleared), color = Color.LightGray, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    // What came after the clearing stays, ahead of what is brought back.
                    TextButton(onClick = { audioPlayerService.replaceAutoQueueAfterCurrent(nextUpTracks + were); cleared = null }) {
                        Text(stringResource(Res.string.undo), color = AccentColor)
                    }
                }
            }
            removed?.let { name ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.queue_removed, name), color = Color.LightGray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TextButton(onClick = { audioPlayerService.undoRemoval(); removed = null }) {
                        Text(stringResource(Res.string.undo), color = AccentColor)
                    }
                }
            }

            if (nextUpTracks.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(100.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(stringResource(Res.string.queue_empty), color = Color.Gray)
                }
            } else {
                // Drag-to-reorder (4.7), on sh.calvin.reorderable. The hand-written version lived in
                // each row's pointerInput: when the edge auto-scroll carried the dragged row out of the
                // viewport the LazyColumn disposed it, the gesture was cancelled without committing,
                // and the list jumped back to an order the queue never had; dragging the first visible
                // row also moved the list's scroll anchor. The library keeps the dragged item alive,
                // scrolls at the edges and animates the others out of the way.
                //
                // Each row keeps its key while it is the same entry (QueueRowKeys), so a song queued
                // twice still has two keys, removing one row never hands its state to another, and
                // re-seeding after a drop gives every row the key it already had — nothing animates
                // back. The move is committed once, on drop.
                var nextRowKey by remember { mutableIntStateOf(0) }
                val freshKey = { "row${nextRowKey++}" }
                var localOrder by remember { mutableStateOf(QueueRowKeys.reassign(emptyList(), nextUpTracks, freshKey)) }
                var draggingKey by remember { mutableStateOf<String?>(null) }
                var dragStartIndex by remember { mutableIntStateOf(-1) }
                LaunchedEffect(nextUpTracks) {
                    if (draggingKey == null) localOrder = QueueRowKeys.reassign(localOrder, nextUpTracks, freshKey)
                }
                val liveOrder by rememberUpdatedState(localOrder)
                val liveQueue by rememberUpdatedState(queue)
                val liveStart by rememberUpdatedState(nextUpStartIndex)

                val queueListState = rememberLazyListState()
                val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                val reorderState = rememberReorderableLazyListState(queueListState) { from, to ->
                    localOrder = localOrder.toMutableList().apply { add(to.index, removeAt(from.index)) }
                }

                LazyColumn(
                    state = queueListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    itemsIndexed(localOrder, key = { _, item -> item.first }) { idx, item ->
                        val rowKey = item.first
                        val track = item.second
                        val originalIndex = nextUpStartIndex + idx

                        val dismissState = rememberSwipeToDismissBoxState(
                            positionalThreshold = { it * 0.4f }
                        )

                        LaunchedEffect(dismissState.currentValue) {
                            if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart || dismissState.currentValue == SwipeToDismissBoxValue.StartToEnd) {
                                // Where this row is now, not where it was when the effect started, and
                                // only if that position still holds this row's song.
                                val at = liveOrder.indexOfFirst { it.first == rowKey }
                                val index = if (at >= 0) liveStart + at else -1
                                if (index in liveQueue.indices && liveQueue[index].id == track.id) {
                                    audioPlayerService.removeFromQueue(index)
                                    removed = track.name
                                }
                                dismissState.snapTo(SwipeToDismissBoxValue.Settled)
                            }
                        }

                        ReorderableItem(reorderState, key = rowKey) { isDragging ->
                            SwipeToDismissBox(
                                state = dismissState,
                                enableDismissFromStartToEnd = !isDragging,
                                enableDismissFromEndToStart = !isDragging,
                                backgroundContent = {
                                    val direction = dismissState.dismissDirection
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color(0xFFCC2200))
                                            .padding(horizontal = 20.dp),
                                        contentAlignment = if (direction == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = stringResource(Res.string.settings_remove),
                                            tint = Color.White
                                        )
                                    }
                                },
                                content = {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(solid(if (isDragging) 0x2A else 0x1E))
                                            .clickable {
                                                track.id?.let { id ->
                                                    // Pass the row's real position so tapping a repeated
                                                    // song plays that copy, not the first occurrence.
                                                    audioPlayerService.playSpecificTrackInQueue(
                                                        id, queueIndex = originalIndex
                                                    )
                                                }
                                            }
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DragHandle,
                                            contentDescription = stringResource(Res.string.cd_reorder),
                                            tint = if (isDragging) AccentColor else Color.Gray,
                                            modifier = Modifier
                                                .padding(end = 12.dp)
                                                .draggableHandle(
                                                    onDragStarted = {
                                                        draggingKey = rowKey
                                                        dragStartIndex = localOrder.indexOfFirst { it.first == rowKey }
                                                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                                    },
                                                    onDragStopped = {
                                                        val from = dragStartIndex
                                                        val to = localOrder.indexOfFirst { it.first == rowKey }
                                                        draggingKey = null
                                                        dragStartIndex = -1
                                                        if (from >= 0 && to >= 0 && from != to) {
                                                            audioPlayerService.moveQueueItem(nextUpStartIndex + from, nextUpStartIndex + to)
                                                        }
                                                    }
                                                )
                                        )

                                        val imgUrl = track.album?.images?.minByOrNull { it.width ?: 999 }?.url
                                        Surface(
                                            modifier = Modifier.size(40.dp).clip(rounded(4.dp)),
                                            color = Color.DarkGray
                                        ) {
                                            if (!imgUrl.isNullOrEmpty()) {
                                                AsyncImage(
                                                    model = imgUrl,
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(track.name, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(track.artists.joinToString(", ") { it.name }, color = Color.LightGray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (listPlaying != null && why[track.id]?.kind == com.varuna.rustify.player.WhySong.Kind.LIST) {
                                                Text(stringResource(Res.string.queue_suggested), color = AccentColor, fontSize = 11.sp)
                                            }
                                            // While a row is on its way its neighbours are not known yet.
                                            if (showSounds && draggingKey == null && nextUpTracks.getOrNull(idx)?.id == track.id) {
                                                SoundBadge(sounds.getOrNull(idx), Fit().of(sounds.getOrNull(idx), sounds.getOrNull(idx + 1))) { bringing = idx }
                                            }
                                        }
                                        // What a drag is long for, and a remote cannot do at all.
                                        Box {
                                            var open by remember { mutableStateOf(false) }
                                            // Where this row is now, if that place still holds its song.
                                            fun here(act: (Int) -> Unit) {
                                                open = false
                                                val at = liveOrder.indexOfFirst { it.first == rowKey }
                                                val index = if (at >= 0) liveStart + at else -1
                                                if (index in liveQueue.indices && liveQueue[index].id == track.id) act(index)
                                            }
                                            IconButton(onClick = { open = true }) {
                                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.cd_more_options), tint = Color.Gray)
                                            }
                                            AppMenu(open, { open = false }) {
                                                AppMenuItem(stringResource(Res.string.queue_to_first), Icons.Default.VerticalAlignTop) {
                                                    here { audioPlayerService.moveQueueItem(it, liveStart) }
                                                }
                                                AppMenuItem(stringResource(Res.string.queue_to_last), Icons.Default.VerticalAlignBottom) {
                                                    here { audioPlayerService.moveQueueItem(it, liveQueue.lastIndex) }
                                                }
                                                if (listPlaying != null && why[track.id]?.kind == com.varuna.rustify.player.WhySong.Kind.LIST) {
                                                    val platform = LocalAppPlatform.current
                                                    AppMenuItem(stringResource(Res.string.queue_keep_in_list), Icons.Default.Check) {
                                                        open = false
                                                        scope.launch {
                                                            val done = runCatching { onKeep(listPlaying, track) }.getOrDefault(false)
                                                            platform.toast(if (done) Res.string.queue_kept_in_list else Res.string.queue_not_kept)
                                                        }
                                                    }
                                                    AppMenuItem(stringResource(Res.string.queue_never_here), Icons.Default.Block) {
                                                        here { audioPlayerService.removeFromQueue(it) }
                                                        track.id?.let { id -> com.varuna.rustify.bridge.ListWays.change(listPlaying) { it.copy(refused = it.refused + id) } }
                                                    }
                                                }
                                                AppMenuItem(stringResource(Res.string.settings_remove), Icons.Default.Delete) {
                                                    here { audioPlayerService.removeFromQueue(it); removed = track.name }
                                                }
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/** What this queue has played, the last first; touching one plays it again from there. */
@Composable
private fun PlayedDialog(played: List<FullTrack>, play: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.queue_played)) },
        text = {
            if (played.isEmpty()) Text(stringResource(Res.string.queue_played_empty), color = Color.Gray)
            else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(played.size) { i ->
                    val index = played.lastIndex - i
                    Column(Modifier.fillMaxWidth().clickable { play(index) }.padding(vertical = 8.dp)) {
                        Text(played[index].name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(played[index].artists.joinToString(", ") { it.name }, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.ok)) } },
    )
}

private const val QUEUE_SOUNDS = "queue_sounds"
