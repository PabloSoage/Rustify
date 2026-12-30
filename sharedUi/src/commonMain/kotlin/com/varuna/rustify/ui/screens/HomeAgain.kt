// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/HomeAgain.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.HomeMixes
import com.varuna.rustify.bridge.Pins
import com.varuna.rustify.bridge.sameAs
import com.varuna.rustify.bridge.ListenAgain
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.home_listen_again
import com.varuna.rustify.ui.resources.home_local_music
import com.varuna.rustify.ui.resources.home_mix_discoveries
import com.varuna.rustify.ui.resources.home_mix_forgotten
import com.varuna.rustify.ui.resources.home_mix_this_week
import com.varuna.rustify.ui.resources.home_this_day
import com.varuna.rustify.ui.resources.home_this_day_one
import com.varuna.rustify.ui.resources.home_mix_yours
import com.varuna.rustify.ui.resources.home_mixes
import com.varuna.rustify.ui.resources.home_moment_0
import com.varuna.rustify.ui.resources.home_moment_1
import com.varuna.rustify.ui.resources.home_moment_2
import com.varuna.rustify.ui.resources.home_moment_3
import com.varuna.rustify.ui.resources.library_tab_liked_tracks
import com.varuna.rustify.ui.resources.sounds_home
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource

/** What Home's own rows open: everything in them comes from the history on this device. */
class HomeAgainActions(
    val onPlay: (songs: List<PlayEvent>, index: Int) -> Unit,
    val onOpen: (ListenAgain.Shortcut) -> Unit,
    /** Null where there is none to open: no account, no local music. */
    val onLiked: (() -> Unit)?,
    val onLocalMusic: (() -> Unit)?,
    val onPlayTracks: (List<FullTrack>) -> Unit,
)

private class Tile(val name: String, val image: String?, val icon: ImageVector?, val round: Boolean, val open: () -> Unit)

/** The places gone back to most, as small tiles: liked songs, local music, then albums and artists. */
@Composable
fun QuickAccess(shortcuts: List<ListenAgain.Shortcut>, actions: HomeAgainActions) {
    val liked = stringResource(Res.string.library_tab_liked_tracks)
    val local = stringResource(Res.string.home_local_music)
    val tiles = buildList {
        actions.onLiked?.let { add(Tile(liked, null, Icons.Default.Favorite, false, it)) }
        actions.onLocalMusic?.let { add(Tile(local, null, Icons.Default.LibraryMusic, false, it)) }
        // What was pinned goes first, and is not there twice.
        val chosen = Pins.list
        (chosen + shortcuts.filter { s -> chosen.none { it.sameAs(s) } }).forEach { s -> add(Tile(s.name, s.imageUrl.ifBlank { null }, when (s.kind) { "folder" -> Icons.Default.Folder; "dj" -> Icons.Default.Headphones; else -> null }, s.kind == "artist") { actions.onOpen(s) }) }
    }.take(maxOf(8, Pins.list.size + 2))
    if (tiles.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        val columns = (maxWidth / 220.dp).toInt().coerceIn(2, 4)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Whole rows only, so the last one is never a lone tile (unless it is all there is).
            tiles.chunked(columns).filterIndexed { i, row -> i == 0 || row.size == columns }.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { QuickTile(it, Modifier.weight(1f)) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** Where one asks for music in one's own words ([SoundsScreen]). */
@Composable
fun AskForSound(onClick: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(rounded(24.dp)).background(tone(0x2A))
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = AccentColor, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(stringResource(Res.string.sounds_home), color = Color.LightGray, fontSize = 15.sp)
    }
}

@Composable
private fun QuickTile(tile: Tile, modifier: Modifier) {
    Row(
        modifier.height(56.dp).clip(rounded(6.dp)).background(tone(0x2A)).clickable(onClick = tile.open),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (tile.icon != null) {
            Box(Modifier.size(56.dp).background(AccentColor), contentAlignment = Alignment.Center) {
                Icon(tile.icon, contentDescription = null, tint = Color.White)
            }
        } else {
            val shape = if (tile.round) CircleShape else RoundedCornerShape(0.dp)
            AsyncImage(
                model = tile.image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.padding(if (tile.round) 6.dp else 0.dp).size(if (tile.round) 44.dp else 56.dp).clip(shape)
                    .background(Color(0xFF404040)),
            )
        }
        Text(
            tile.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp),
        )
    }
}

/** Songs worth another listen; a tap plays the row from there. */
@Composable
fun ListenAgainRow(songs: List<PlayEvent>, actions: HomeAgainActions) {
    if (songs.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(
            stringResource(Res.string.home_listen_again),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = Color.White),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(songs, key = { _, song -> song.trackId }) { i, song ->
                Column(Modifier.width(120.dp).clickable { actions.onPlay(songs, i) }) {
                    AsyncImage(
                        model = song.imageUrl.ifBlank { null },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(120.dp).clip(rounded(8.dp)).background(tone(0x2A)),
                    )
                    Text(
                        song.trackName, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        song.artistNames.joinToString(", "), color = Color(0xFF9E9E9E), fontSize = 11.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val MOMENTS = listOf(Res.string.home_moment_0, Res.string.home_moment_1, Res.string.home_moment_2, Res.string.home_moment_3)

/** The day's mixes ([com.varuna.rustify.bridge.HomeMixes]); nothing until there are some. */
@Composable
fun MixesRow(mixes: HomeMixes.Mixes, actions: HomeAgainActions) {
    val moment = HomeMixes.moment
    val shown = listOf(
        stringResource(MOMENTS[moment?.part?.coerceIn(0, 3) ?: 0]) to moment?.songs.orEmpty().map { it.toFullTrack() },
        stringResource(Res.string.home_mix_yours) to mixes.yours,
        stringResource(Res.string.home_mix_this_week, mixes.thisWeekSince.toInt()) to mixes.thisWeek,
        stringResource(Res.string.home_mix_forgotten) to mixes.forgotten,
        stringResource(Res.string.home_mix_discoveries) to mixes.discoveries,
    ).plus(mixes.thisDay.map { day -> (if (day.years == 1) stringResource(Res.string.home_this_day_one) else stringResource(Res.string.home_this_day, day.years)) to day.songs })
        .filter { it.second.isNotEmpty() }
    if (shown.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(
            stringResource(Res.string.home_mixes),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = Color.White),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(shown) { _, (title, tracks) ->
                Column(Modifier.width(150.dp).clickable { actions.onPlayTracks(tracks) }) {
                    val covers = tracks.distinctBy { it.artists.firstOrNull()?.name }.mapNotNull { it.album?.images?.firstOrNull()?.url?.ifBlank { null } }.distinct().take(4)
                    Column(Modifier.size(150.dp).clip(rounded(8.dp)).background(tone(0x2A))) {
                        covers.chunked(2).take(2).forEach { pair ->
                            Row { pair.forEach { AsyncImage(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(75.dp)) } }
                        }
                    }
                    Text(
                        title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        tracks.mapNotNull { it.artists.firstOrNull()?.name }.distinct().take(3).joinToString(", "),
                        color = Color(0xFF9E9E9E), fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
