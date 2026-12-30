package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Radio
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.AssistChip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import coil3.compose.AsyncImage
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.util.Recent
import org.jetbrains.compose.resources.StringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.varuna.rustify.ui.resources.*

/**
 * A category on the empty Search screen: the label is translated, the query stays in English
 * because that is what Spotify's editorial playlists are named after.
 */
data class SearchCategory(val label: StringResource, val query: String, val color: Color)

val searchCategories = listOf(
    SearchCategory(Res.string.search_cat_pop, "pop", Color(0xFFE8115B)),
    SearchCategory(Res.string.search_cat_rock, "rock", Color(0xFFBA5D07)),
    SearchCategory(Res.string.search_cat_hiphop, "hip hop", Color(0xFF8D67AB)),
    SearchCategory(Res.string.search_cat_latin, "latin", Color(0xFFE1118C)),
    SearchCategory(Res.string.search_cat_electronic, "electronic", Color(0xFF0D73EC)),
    SearchCategory(Res.string.search_cat_indie, "indie", Color(0xFF608108)),
    SearchCategory(Res.string.search_cat_rnb, "r&b", Color(0xFFDC148C)),
    SearchCategory(Res.string.search_cat_jazz, "jazz", Color(0xFF477D95)),
    SearchCategory(Res.string.search_cat_classical, "classical", Color(0xFF7D4B32)),
    SearchCategory(Res.string.search_cat_metal, "metal", Color(0xFF503750)),
    SearchCategory(Res.string.search_cat_chill, "chill", Color(0xFF1E3264)),
    SearchCategory(Res.string.search_cat_focus, "focus", Color(0xFF503750)),
    SearchCategory(Res.string.search_cat_workout, "workout", Color(0xFF777777)),
    SearchCategory(Res.string.search_cat_party, "party", Color(0xFFAF2896)),
    SearchCategory(Res.string.search_cat_sleep, "sleep", Color(0xFF1E3264)),
    SearchCategory(Res.string.search_cat_decades, "80s", Color(0xFFBA5D07)),
)

/**
 * What Search shows before anything is typed (4.7): the recent searches, then categories to
 * browse. It used to be one line of grey text in the middle of an empty screen.
 */
@Composable
fun SearchEmptyState(
    recent: List<Recent>,
    onRecentClick: (Recent) -> Unit,
    onRecentRemove: (Recent) -> Unit,
    onClearRecent: () -> Unit,
    onCategoryClick: (SearchCategory) -> Unit,
    onStations: () -> Unit,
    onPodcasts: () -> Unit,
    onMinigames: () -> Unit,
    onTools: () -> Unit,
    bottomPadding: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier
) {
    val columns = (com.varuna.rustify.ui.windowWidthDp() / 180).coerceIn(2, 6)
    LazyColumn(modifier = modifier, contentPadding = PaddingValues(bottom = bottomPadding)) {
        if (recent.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(Res.string.search_recent),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onClearRecent) {
                        Text(stringResource(Res.string.search_recent_clear), color = Color.LightGray)
                    }
                }
            }
            items(recent, key = { "recent:${it.kind}:${it.id}:${it.name}" }) { item ->
                RecentRow(item, { onRecentClick(item) }, { onRecentRemove(item) }, Modifier.animateItem())
            }
            item { Spacer(Modifier.height(12.dp)) }
        }

        item {
            Text(
                stringResource(Res.string.search_browse),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Place(stringResource(Res.string.radio_stations), Icons.Default.Radio, onStations)
                Place(stringResource(Res.string.podcasts), Icons.Default.Podcasts, onPodcasts)
                Place(stringResource(Res.string.minigames), Icons.Default.SportsEsports, onMinigames)
                Place(stringResource(Res.string.tools), Icons.Default.Construction, onTools)
            }
        }
        // Rows of tiles, as many as fit at ~180 dp (two on a phone, five or six on a tablet in
        // landscape, where two stretched into bars). A nested grid cannot live inside a LazyColumn.
        items(searchCategories.chunked(columns)) { pair ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                pair.forEach { cat -> CategoryTile(cat, onCategoryClick, Modifier.weight(1f)) }
                repeat(columns - pair.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun CategoryTile(cat: SearchCategory, onClick: (SearchCategory) -> Unit, modifier: Modifier) {
    Box(
        modifier = modifier
            .height(76.dp)
            .clip(rounded(8.dp))
            .background(Brush.linearGradient(listOf(cat.color, cat.color.copy(alpha = 0.55f))))
            .clickable { onClick(cat) }
            .padding(12.dp)
    ) {
        Text(
            stringResource(cat.label),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopStart)
        )
    }
}

@Composable
private fun RecentRow(item: Recent, onClick: () -> Unit, onRemove: () -> Unit, modifier: Modifier) {
    val query = item.kind == Recent.Kind.QUERY
    val shape = if (query || item.kind == Recent.Kind.ARTIST) CircleShape else rounded(6.dp)
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(50.dp).clip(shape).background(tone(0x2A)), contentAlignment = Alignment.Center) {
            Icon(if (query) Icons.Default.History else Icons.Default.MusicNote, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(22.dp))
            if (item.image.isNotEmpty()) AsyncImage(item.image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!query) Text(
                when (item.kind) {
                    Recent.Kind.TRACK -> stringResource(Res.string.search_subtitle_track, item.by)
                    Recent.Kind.ALBUM -> stringResource(Res.string.search_subtitle_album, item.by)
                    Recent.Kind.PLAYLIST -> stringResource(Res.string.search_subtitle_playlist, item.by)
                    else -> stringResource(Res.string.search_subtitle_artist)
                },
                color = Color.Gray, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.search_recent_remove, item.name), tint = Color.Gray, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun Place(name: String, icon: ImageVector, onClick: () -> Unit) = AssistChip(
    onClick = onClick,
    label = { Text(name, color = Color.White) },
    leadingIcon = { Icon(icon, contentDescription = null, tint = AccentColor, modifier = Modifier.size(18.dp)) },
)
