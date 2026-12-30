package com.varuna.rustify.ui

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.varuna.rustify.bridge.ArtistSeparators
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LocalScanRequest
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** What was dropped on the window: files and folders, or a link. */
internal class Dropped(val files: List<File>, val link: String?) {
    val folders get() = files.filter { it.isDirectory }

    companion object {
        /** Null when there is nothing in it for Rustify. A browser gives a link as text, and as a file of its own too. */
        fun of(given: Transferable): Dropped? {
            fun <T> read(flavor: DataFlavor): T? = runCatching {
                @Suppress("UNCHECKED_CAST")
                if (given.isDataFlavorSupported(flavor)) given.getTransferData(flavor) as? T else null
            }.getOrNull()
            val link = read<String>(DataFlavor.stringFlavor)?.lineSequence()?.map { it.trim() }?.firstOrNull { "://" in it || it.startsWith("spotify:") }
            if (link != null && !link.startsWith("file:")) return Dropped(emptyList(), link)
            val files = read<List<File>>(DataFlavor.javaFileListFlavor).orEmpty()
            return if (files.isEmpty()) null else Dropped(files, null)
        }
    }
}

private enum class Place(val words: StringResource) { PLAY(Res.string.drop_play), QUEUE(Res.string.drop_queue), LIBRARY(Res.string.drop_library) }

/** Over everything, seen only while something is dragged over the window: play it, queue it, or keep the folder in one's music. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun BoxScope.DropHere(repo: SpotifyRepository, player: PlayerController) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var over by remember { mutableStateOf<Place?>(null) }
    val none = rememberUpdatedState(stringResource(Res.string.drop_nothing))
    val queued = rememberUpdatedState(stringResource(Res.string.drop_queued, "%N"))

    suspend fun take(dropped: Dropped, place: Place) {
        dropped.link?.let {
            DesktopLinks.offer(it)
            return
        }
        val lists = dropped.files.filter { it.extension.lowercase() in setOf("m3u", "m3u8") }
        lists.forEach { file -> runCatching { repo.importM3u(file.nameWithoutExtension, file.readText()) }.onFailure { Log.w("DroppedMusic", "a list could not be read", it) } }
        if (place == Place.LIBRARY && dropped.folders.isNotEmpty()) {
            val prefs = platform.prefs()
            prefs.putStringSet("local_music_directories", prefs.getStringSet("local_music_directories", emptySet()) + dropped.folders.map { it.absolutePath })
            repo.scanLocalMusic()
            return
        }
        val request = LocalScanRequest(
            dirs = emptySet(),
            existing = repo.localTracks.associateBy { it.id },
            excludedFolders = emptySet(),
            separators = platform.prefs().getString(ArtistSeparators.PREF) ?: ArtistSeparators.DEFAULT,
            resplit = false,
            coversDir = platform.filesDir.child("covers").also { it.makeDirs() },
            coversFullRes = platform.prefs().getBoolean("settings_local_covers_full_res", true),
        )
        val songs: List<FullTrack> = desktopFileScanner().songsIn(dropped.files, request)
        when {
            songs.isEmpty() -> if (lists.isEmpty()) platform.toast(none.value)
            place == Place.QUEUE && player.state.value.currentTrack != null -> {
                player.enqueueAll(songs)
                platform.toast(queued.value.replace("%N", "${songs.size}"))
            }
            else -> player.loadPlaylist(songs, 0)
        }
    }

    @Composable
    fun target(place: Place) = remember(place) {
        object : DragAndDropTarget {
            override fun onStarted(event: DragAndDropEvent) { dragging = true }
            override fun onEntered(event: DragAndDropEvent) { over = place }
            override fun onExited(event: DragAndDropEvent) { if (over == place) over = null }
            override fun onEnded(event: DragAndDropEvent) { dragging = false; over = null }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val dropped = Dropped.of(event.awtTransferable) ?: return false
                scope.launch { take(dropped, place) }
                return true
            }
        }
    }
    Row(
        Modifier.matchParentSize().alpha(if (dragging) 1f else 0f).background(Color.Black.copy(alpha = 0.75f)).padding(24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        for (place in Place.entries) {
            val here = over == place
            Box(
                Modifier.weight(1f).fillMaxHeight().dragAndDropTarget({ true }, target(place))
                    .clip(rounded(24.dp))
                    .background(if (here) AccentColor.copy(alpha = 0.25f) else tone(0x1E))
                    .border(2.dp, if (here) AccentColor else tone(0x3A), rounded(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val icon = when (place) {
                        Place.PLAY -> Icons.Default.PlayArrow
                        Place.QUEUE -> Icons.AutoMirrored.Filled.QueueMusic
                        Place.LIBRARY -> Icons.Default.LibraryAdd
                    }
                    Icon(icon, null, Modifier.size(48.dp), tint = if (here) AccentColor else Color.White)
                    Text(stringResource(place.words), color = Color.White)
                }
            }
        }
    }
}
