// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/FeedScreens.kt
@file:OptIn(ExperimentalMaterial3Api::class)

package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.Episode
import com.varuna.rustify.bridge.EpisodeFiles
import com.varuna.rustify.bridge.FeedItem
import com.varuna.rustify.bridge.Feeds
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.PodcastShow
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.AppServices
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.relativeTimeSpan
import com.varuna.rustify.ui.toast
import com.varuna.rustify.ui.rememberOpenTextFile
import com.varuna.rustify.ui.rememberSaveTextFile
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.util.defaultLanguageTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val Green get() = AccentColor
private val Dark get() = PageBackground

/** The country the device is set to, two letters, or empty when its language names none. */
private fun homeCountry(): String =
    defaultLanguageTag().split('-').drop(1).firstOrNull { part -> part.length == 2 && part.all { it in 'A'..'Z' } }.orEmpty()

/** Something asked of the network: null while it comes, and what went wrong. */
private class Asked<T>(val value: T? = null, val failed: Boolean = false)

@Composable
private fun <T> asked(vararg keys: Any?, ask: suspend () -> T): Asked<T> {
    var answer by remember(*keys) { mutableStateOf(Asked<T>()) }
    LaunchedEffect(*keys) {
        answer = try {
            Asked(ask())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Feeds", "not answered", e)
            Asked(failed = true)
        }
    }
    return answer
}

@Composable
internal fun FeedScaffold(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (Modifier) -> Unit) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = Dark,
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text(title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.settings_back), tint = Color.White)
                    }
                },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Dark),
            )
        },
    ) { content(Modifier.fillMaxSize().padding(it)) }
}

/** The text being looked for, handed over when the typing stops. */
@Composable
private fun SearchBox(hint: String, onText: (String) -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(typed) {
        delay(500)
        onText(typed.trim())
    }
    OutlinedTextField(
        typed, { typed = it }, placeholder = { Text(hint) }, singleLine = true, shape = rounded(24.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onText(typed.trim()) }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) = FilterChip(
    selected = selected, onClick = onClick, label = { Text(label) },
)

@Composable
internal fun FeedHeading(text: String) = Text(
    text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
)

@Composable
internal fun ItemRow(item: FeedItem, onClick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val followed = Feeds.follows(item.id)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SearchResultRow(item.title, item.subtitle, item.image.ifBlank { null }, onClick, Modifier.weight(1f))
        IconButton(onClick = { scope.launch { Feeds.toggle(item) } }) {
            Icon(
                if (followed) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = stringResource(if (followed) Res.string.feed_unfollow else Res.string.feed_follow),
                tint = if (followed) Green else Color.LightGray,
            )
        }
    }
}

/** What stands where a list would: that it is coming, that it did not, or that there is nothing. */
@Composable
private fun Standing(answer: Asked<out Collection<*>>) {
    when {
        answer.failed -> Text(stringResource(Res.string.common_something_wrong), color = Color.Gray, modifier = Modifier.padding(32.dp))
        answer.value == null -> CircularProgressIndicator(color = Green, modifier = Modifier.padding(32.dp))
        answer.value.isEmpty() -> Text(stringResource(Res.string.feed_nothing), color = Color.Gray, modifier = Modifier.padding(32.dp))
    }
}

private val GENRES = listOf("pop", "rock", "jazz", "classical", "electronic", "hip hop", "dance", "metal", "latin", "lofi", "ambient", "80s", "90s", "news", "sports")

/** Internet radio: the stations followed, and the directory by country, genre and name. */
@Composable
fun StationsScreen(onPlay: (List<FullTrack>, Int) -> Unit, onBack: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var genre by rememberSaveable { mutableStateOf("") }
    val services = LocalAppServices.current
    val fm = remember { services.fmRadio() }
    val home = remember { homeCountry() }
    var country by rememberSaveable { mutableStateOf(home) }
    LaunchedEffect(Unit) { runCatching { Feeds.load() } }
    // A name is looked for everywhere: whoever types it knows which station they want.
    val answer = asked(text, genre, country) { CoreRequests.radioStations(text, genre, if (text.isBlank()) country else "") }
    FeedScaffold(stringResource(Res.string.radio_stations), onBack) { modifier ->
        LazyColumn(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            item { SearchBox(stringResource(Res.string.radio_search)) { text = it } }
            if (fm != null) item {
                Column(Modifier.fillMaxWidth().clickable(onClick = fm).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(Res.string.radio_fm), color = Green, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(stringResource(Res.string.radio_fm_desc), color = Color.Gray, fontSize = 12.sp)
                }
            }
            if (text.isBlank() && genre.isEmpty() && Feeds.stations.isNotEmpty()) {
                item { FeedHeading(stringResource(Res.string.feed_following)) }
                itemsIndexed(Feeds.stations, key = { _, s -> "f" + s.id }) { i, station ->
                    ItemRow(station) { onPlay(Feeds.stations.map { it.toFullTrack() }, i) }
                }
            }
            item {
                LazyRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (home.isNotEmpty()) item { Chip(home, country.isNotEmpty()) { country = if (country.isEmpty()) home else "" } }
                    items(GENRES) { Chip(it, genre == it) { genre = if (genre == it) "" else it } }
                }
            }
            item { Standing(answer) }
            // One station, not the list: "next" from a radio is another radio only among the followed.
            items(answer.value.orEmpty(), key = { it.id }) { station -> ItemRow(station) { onPlay(listOf(station.toFullTrack()), 0) } }
        }
    }
}

/** Podcasts: what is new in the shows followed, those shows, and the directory. */
@Composable
fun PodcastsScreen(onShow: (FeedItem) -> Unit, onPlay: (List<FullTrack>, Int) -> Unit, onBack: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val country = remember { homeCountry() }
    val scope = rememberCoroutineScope()
    val platform = LocalAppPlatform.current
    LaunchedEffect(Unit) { runCatching { Feeds.load() } }
    var books by rememberSaveable { mutableStateOf(false) }
    val directory = asked(text, books) { if (books) CoreRequests.bookSearch(text) else if (text.isBlank()) CoreRequests.podcastTop(country) else CoreRequests.podcastSearch(text, country) }
    val latest = asked(Feeds.shows) { if (Feeds.shows.isEmpty()) emptyList() else CoreRequests.podcastLatest() }
    val open = rememberOpenTextFile(listOf("*/*")) { picked ->
        val opml = picked?.getOrNull()?.text ?: return@rememberOpenTextFile
        scope.launch {
            val count = runCatching { CoreRequests.opmlImport(opml).also { Feeds.load() } }.getOrDefault(0)
            platform.toast(Res.string.podcast_imported, count)
        }
    }
    val save = rememberSaveTextFile("text/x-opml") {}
    FeedScaffold(stringResource(Res.string.podcasts), onBack, actions = {
        IconButton(onClick = open) { Icon(Icons.Default.FileDownload, contentDescription = stringResource(Res.string.podcast_import), tint = Color.LightGray) }
        if (Feeds.shows.isNotEmpty()) IconButton(onClick = { scope.launch { val opml = CoreRequests.opmlExport(); save("podcasts.opml") { opml } } }) {
            Icon(Icons.Default.FileUpload, contentDescription = stringResource(Res.string.podcast_export), tint = Color.LightGray)
        }
    }) { modifier ->
        LazyColumn(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            item { SearchBox(stringResource(if (books) Res.string.books_search else Res.string.podcast_search)) { text = it } }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(stringResource(Res.string.podcasts), !books) { books = false }
                    Chip(stringResource(Res.string.books), books) { books = true }
                }
            }
            if (books) item { Text(stringResource(Res.string.books_desc), color = Color.Gray, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) }
            if (!books && text.isBlank() && Feeds.shows.isNotEmpty()) {
                item { FeedHeading(stringResource(Res.string.feed_following)) }
                items(Feeds.shows, key = { "f" + it.id }) { show -> ItemRow(show) { onShow(show) } }
                val episodes = latest.value.orEmpty().filter { !it.heard }.take(10)
                if (episodes.isNotEmpty()) {
                    item { FeedHeading(stringResource(Res.string.podcast_latest)) }
                    itemsIndexed(episodes, key = { _, e -> "e" + e.id }) { i, episode ->
                        EpisodeRow(episode, episode.show.title) { onPlay(episodes.map { it.toFullTrack() }, i) }
                    }
                }
            }
            if (text.isBlank()) item { FeedHeading(stringResource(if (books) Res.string.books_new else Res.string.podcast_top)) }
            item { Standing(directory) }
            items(directory.value.orEmpty(), key = { it.id }) { show -> ItemRow(show) { onShow(show) } }
        }
    }
}

/** One show, with its episodes. */
@Composable
fun PodcastScreen(item: FeedItem, onPlay: (List<FullTrack>, Int) -> Unit, onBack: () -> Unit) {
    val answer = asked(item.id) { CoreRequests.podcastShow(item.id.removePrefix(Feeds.PODCAST)) }
    val show: PodcastShow? = answer.value
    var find by rememberSaveable { mutableStateOf("") }
    // As the feed names it, which fills in what an OPML left out.
    val named = show?.item?.let { if (it.image.isBlank()) it.copy(image = item.image) else it } ?: item
    LaunchedEffect(named) { if (named != item && Feeds.follows(item.id)) runCatching { CoreRequests.follow(named, on = true); Feeds.load() } }
    val episodes = rememberFound(com.varuna.rustify.util.LocalSearch.EPISODES, show?.episodes.orEmpty(), find, { it.id }) { listOf(it.title, it.about) }
    FeedScaffold(named.title, onBack, { com.varuna.rustify.ui.components.PinButton(com.varuna.rustify.bridge.ListenAgain.Shortcut("show", named.id, named.title, named.subtitle, named.image)) }) { modifier ->
        LazyColumn(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            item { ItemRow(named) {} }
            if (!show?.about.isNullOrBlank()) item {
                var whole by remember { mutableStateOf(false) }
                Text(
                    show!!.about, color = Color.LightGray, fontSize = 13.sp, maxLines = if (whole) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clickable { whole = !whole }.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (show != null) item { SearchBox(stringResource(Res.string.common_search)) { find = it } }
            item { Standing(if (show == null) Asked(failed = answer.failed) else Asked(episodes)) }
            itemsIndexed(episodes, key = { _, e -> e.id }) { i, episode ->
                // From here on, oldest last as the feed has them: the next one up is the newer.
                EpisodeRow(episode, episode.about) { onPlay(episodes.map { it.toFullTrack() }, i) }
            }
        }
    }
}

@Composable
private fun EpisodeRow(episode: Episode, under: String, onPlay: () -> Unit) {
    val scope = rememberCoroutineScope()
    val platform = LocalAppPlatform.current
    val services = LocalAppServices.current
    var heard by remember(episode) { mutableStateOf(episode.heard) }
    var kept by remember(episode.id) { mutableStateOf(EpisodeFiles.of(platform, episode.id) != null) }
    var percent by remember(episode.id) { mutableIntStateOf(-1) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(episode.title, color = if (heard) Color.Gray else Color.White, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val about = listOfNotNull(
                episode.publishedAt.takeIf { it > 0 }?.let { relativeTimeSpan(it) },
                episode.durationMs.takeIf { it > 0 }?.let { formatListened(it) },
            )
            if (about.isNotEmpty()) Text(about.joinToString(" · "), color = Color.Gray, fontSize = 12.sp)
            if (under.isNotBlank()) Text(under, color = Color.LightGray, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = {
            heard = !heard
            scope.launch { runCatching { CoreRequests.episodeHeard(TrackRef.streamUrlOf(episode.id).orEmpty(), heard) } }
        }) {
            Icon(
                if (heard) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = stringResource(Res.string.podcast_heard), tint = if (heard) Green else Color.Gray,
            )
        }
        if (services.can(AppServices.Feature.DOWNLOADS)) IconButton(enabled = percent < 0, onClick = {
            if (kept) {
                EpisodeFiles.delete(platform, episode.id)
                kept = false
            } else {
                percent = 0
                scope.launch {
                    val done = runCatching { EpisodeFiles.download(platform, episode.id) { percent = it } }
                    kept = EpisodeFiles.of(platform, episode.id) != null
                    percent = -1
                    done.exceptionOrNull()?.let { if (it is CancellationException) throw it else platform.toast(Res.string.common_something_wrong) }
                }
            }
        }) {
            if (percent >= 0) CircularProgressIndicator(progress = { percent / 100f }, color = Green, modifier = Modifier.size(20.dp))
            else Icon(
                if (kept) Icons.Default.Delete else Icons.Default.Download,
                contentDescription = stringResource(if (kept) Res.string.podcast_delete else Res.string.podcast_download), tint = if (kept) Green else Color.LightGray,
            )
        }
    }
}
