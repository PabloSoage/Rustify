package com.varuna.rustify.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.varuna.rustify.bridge.ListenAgain
import com.varuna.rustify.bridge.RecentPlace
import com.varuna.rustify.bridge.LibraryLook
import com.varuna.rustify.bridge.RecentPlaces
import com.varuna.rustify.bridge.Shelves
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.components.ListSheet
import com.varuna.rustify.ui.relativeTimeSpan
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.util.LocalSearch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** What a recent place is, as the chips part them. */
private enum class Sort(val title: StringResource, vararg val kinds: String) {
    LISTS(Res.string.library_tab_playlists, "playlist", "liked"),
    ALBUMS(Res.string.library_tab_albums, "album"),
    SONGS(Res.string.recents_songs, "track", "radio"),
    TALK(Res.string.recents_talk, "episode", "station"),
}

/** Everything played lately in one list, the last first. */
@Composable
internal fun LibraryRecents(onOpen: (ListenAgain.Shortcut) -> Unit, searchQuery: String) {
    val prefs = LocalAppPlatform.current.prefs()
    LaunchedEffect(Unit) { RecentPlaces.load(prefs) }
    var sort by rememberSaveable { mutableStateOf<Sort?>(null) }
    var asked by remember { mutableStateOf<RecentPlace?>(null) }
    // One without a name was kept before its page had said it: it gets it the next time it plays.
    val all = remember(RecentPlaces.list) { RecentPlaces.list.filter { it.what.name.isNotBlank() } }
    val there = remember(all) { Sort.entries.filter { s -> all.any { it.what.kind in s.kinds } } }
    val ofSort = remember(all, sort) { all.filter { sort?.kinds?.contains(it.what.kind) != false } }
    val found = rememberFound(LocalSearch.RECENTS, ofSort, searchQuery, { it.key }) { listOf(it.what.name, it.what.subtitle) }
    Column(Modifier.fillMaxSize()) {
        if (there.size > 1 && searchQuery.isBlank()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (one in there) FilterChip(sort == one, { sort = if (sort == one) null else one }, { Text(stringResource(one.title)) })
        }
        if (found.isEmpty()) Text(
            stringResource(Res.string.recents_none), Modifier.fillMaxWidth().padding(32.dp).align(Alignment.CenterHorizontally), color = Color.Gray, textAlign = TextAlign.Center,
        ) else LibraryTiles(found, { place ->
            val what = place.what
            LibraryTile(
                place.key, what.name, detailOf(place), what.imageUrl, icon = if (what.kind == "liked") Icons.Default.Favorite else null,
                pinned = isPinned(what.kind, what.id), onMore = { asked = place },
            ) { onOpen(what) }
        }, Shelves.shape.look, androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp), null)
    }
    asked?.let { place ->
        ListSheet(place.what.name, { asked = null }) {
            SettingLink(stringResource(Res.string.recents_forget)) { RecentPlaces.forget(prefs, place.what); asked = null }
            SettingLink(stringResource(Res.string.recents_clear)) { RecentPlaces.clear(prefs); asked = null }
        }
    }
}

private val RecentPlace.key get() = "${what.kind}:${what.id}:${what.youtubeMusic}"

/** What it is and how long ago. */
@Composable
private fun detailOf(place: RecentPlace): String = listOf(
    stringResource(
        when (place.what.kind) {
            "playlist", "liked" -> Res.string.recents_playlist
            "album" -> Res.string.recents_album
            "radio" -> Res.string.recents_radio
            "station" -> Res.string.recents_station
            "episode" -> Res.string.recents_episode
            else -> Res.string.recents_song
        }
    ),
    place.what.subtitle, relativeTimeSpan(place.at),
).filter { it.isNotBlank() }.let { if (Shelves.shape.look == LibraryLook.COMPACT) it.takeLast(1) else it }.joinToString(" · ")
