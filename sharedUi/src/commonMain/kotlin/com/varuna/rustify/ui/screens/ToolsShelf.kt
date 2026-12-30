// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ToolsShelf.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Event
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.*
import com.varuna.rustify.metrics.LastFm
import com.varuna.rustify.metrics.ListenBrainz
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.shownState
import com.varuna.rustify.studio.Ics
import com.varuna.rustify.studio.Study
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

/** What [work] answers; null and a line in the log when it fails. */
private suspend fun <T> tried(what: String, work: suspend () -> T): T? = try {
    work()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.w("Tools", "$what: ${e.message}")
    null
}

// ── The past, from where it was kept ────────────────────────────────────────────────────────────

@Composable
internal fun ColumnScope.PastTool() {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var from by remember { mutableStateOf(PastFrom.LAST_FM) }
    var user by remember { mutableStateOf(LastFm.user(platform).orEmpty()) }
    var key by remember { mutableStateOf(LastFm.apiKey(platform)) }
    var progress by remember { mutableStateOf(PastProgress()) }
    var asked by remember { mutableIntStateOf(0) }
    LaunchedEffect(asked) {
        while (true) {
            progress = tried("scrobblesState") { CoreRequests.scrobblesState() } ?: break
            if (!progress.running) break
            delay(700)
        }
    }
    SettingsCard {
        Hint(stringResource(Res.string.past_desc))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(from == PastFrom.LAST_FM, { from = PastFrom.LAST_FM; user = LastFm.user(platform).orEmpty() }, { Text("Last.fm") }, enabled = !progress.running)
            FilterChip(from == PastFrom.LISTEN_BRAINZ, { from = PastFrom.LISTEN_BRAINZ; user = platform.prefs().getString(ListenBrainz.PREF_USER).orEmpty() }, { Text("ListenBrainz") }, enabled = !progress.running)
        }
        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.settings_lastfm_user)) })
        if (from == PastFrom.LAST_FM) OutlinedTextField(
            key, { key = it }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
            label = { Text(stringResource(Res.string.settings_lastfm_api_key)) },
        )
        Spacer(Modifier.height(8.dp))
        if (progress.running) {
            LinearProgressIndicator({ if (progress.total > 0) progress.read.toFloat() / progress.total else 0f }, Modifier.fillMaxWidth(), color = AccentColor)
            Text(stringResource(Res.string.past_reading, progress.read, progress.total), color = Color.LightGray, fontSize = 13.sp)
            TextButton({ scope.launch { tried("scrobblesStop") { CoreRequests.scrobblesStop() } } }) { Text(stringResource(Res.string.session_stop), color = AccentColor) }
        } else {
            Button({
                scope.launch {
                    tried("scrobblesBring") { CoreRequests.scrobblesBring(from, user.trim(), key.trim()) }
                    asked++
                }
            }, enabled = user.isNotBlank() && (from == PastFrom.LISTEN_BRAINZ || key.isNotBlank())) { Text(stringResource(Res.string.past_bring)) }
            if (progress.done || progress.added > 0) Text(stringResource(Res.string.past_done, progress.added, progress.duplicates), color = Color.LightGray, fontSize = 13.sp)
        }
        progress.error?.let { Text(it, color = Color(0xFFE57373), fontSize = 12.sp) }
    }
}

// ── Concerts ────────────────────────────────────────────────────────────────────────────────────

private const val KEY_SETLIST = "setlistfm_api_key"

private class Show(val artist: FullArtist, val concert: Concert)

@Composable
internal fun ColumnScope.ConcertsTool(host: ShellHost) {
    val platform = LocalAppPlatform.current
    val prefs = platform.prefs()
    val repo = host.spotifyRepo
    var shows by remember { mutableStateOf<List<Show>>(emptyList()) }
    var asked by remember { mutableIntStateOf(0) }
    var city by remember { mutableStateOf(prefs.getString("concerts_city").orEmpty()) }
    var key by remember { mutableStateOf(prefs.getString(KEY_SETLIST).orEmpty()) }
    var usual by remember { mutableStateOf<Pair<FullArtist, UsualSetlist?>?>(null) }
    val artists = remember { repo.followedArtists.toList().take(300) }
    val scope = rememberCoroutineScope()
    val save = rememberSaveTextFile("text/calendar") { it?.onFailure { platform.toast(Res.string.practise_export_failed) } }

    LaunchedEffect(Unit) {
        val turns = Semaphore(4)
        coroutineScope {
            artists.forEach { artist ->
                launch {
                    val about = turns.withPermit { tried("concerts") { repo.getArtistAbout(artist.id) } }
                    asked++
                    shows = (shows + about?.concerts.orEmpty().map { Show(artist, it) }).distinctBy { it.concert }.sortedBy { it.concert.startsAt }
                }
            }
        }
    }
    val words = city.trim().lowercase()
    val shown = if (words.isEmpty()) shows else shows.filter { words in "${it.concert.city} ${it.concert.venue}".lowercase() }
    SettingsCard {
        if (artists.isEmpty()) Hint(stringResource(Res.string.concerts_none_followed))
        else {
            OutlinedTextField(city, { city = it; prefs.putString("concerts_city", it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.concerts_city)) })
            if (asked < artists.size) LinearProgressIndicator({ asked / artists.size.toFloat() }, Modifier.fillMaxWidth().padding(top = 8.dp), color = AccentColor)
            else if (shown.isEmpty()) Text(stringResource(Res.string.concerts_none), Modifier.padding(top = 8.dp), color = Color.Gray)
            if (shown.isNotEmpty()) TextButton({
                val stamp = Instant.fromEpochMilliseconds(currentTimeMillis()).toString().take(19).replace("-", "").replace(":", "") + "Z"
                save("concerts.ics") { Ics.of(shown.map { Ics.Show("${it.artist.name}: ${it.concert.title}", "${it.concert.venue}, ${it.concert.city}", it.concert.startsAt) }, stamp) }
            }) {
                Icon(Icons.Default.Event, null, tint = AccentColor)
                Text(stringResource(Res.string.concerts_calendar), Modifier.padding(start = 8.dp), color = AccentColor)
            }
        }
    }
    if (shown.isNotEmpty()) SettingLinks {
        shown.take(200).forEach { show ->
            val at = show.concert.startsAt.take(16).replace('T', ' ')
            SettingLink("${show.artist.name} · ${show.concert.city}", detail = "$at · ${show.concert.venue}") {
                usual = show.artist to null
                if (key.isNotBlank()) scope.launch {
                    val found = tried("usualSetlist") { CoreRequests.usualSetlist(show.artist.name, key.trim()) } ?: UsualSetlist()
                    if (usual?.first == show.artist) usual = show.artist to found
                }
            }
        }
    }
    usual?.let { (artist, set) ->
        AlertDialog(
            onDismissRequest = { usual = null }, containerColor = solid(0x1E),
            title = { Text(stringResource(Res.string.setlist_usual, artist.name)) },
            text = {
                Column {
                    if (key.isBlank()) Text(stringResource(Res.string.setlist_need_key), color = Color.LightGray)
                    else if (set == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentColor)
                    else if (set.songs.isEmpty()) Text(stringResource(Res.string.setlist_none), color = Color.LightGray)
                    else {
                        Text(stringResource(Res.string.setlist_from, set.concerts), color = Color.Gray, fontSize = 12.sp)
                        set.songs.take(30).forEach { Text("${it.title}  ·  ${it.times}/${set.concerts}", color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            },
            confirmButton = {
                val songs = set?.songs.orEmpty()
                if (songs.isNotEmpty()) TextButton({
                    usual = null
                    scope.launch {
                        val found = songs.take(30).mapNotNull { song ->
                            tried("setlist search") { repo.searchTracks("track:${song.title} artist:${artist.name}", 1).items.firstOrNull() }
                        }
                        if (found.isEmpty()) platform.toast(Res.string.setlist_none) else host.player.loadPlaylist(found, 0)
                    }
                }) { Text(stringResource(Res.string.setlist_play), color = AccentColor) }
            },
            dismissButton = { TextButton({ usual = null }) { Text(stringResource(Res.string.cancel), color = Color.Gray) } },
        )
    }
    SettingsFold("setlist.fm", open = false) {
        Hint(stringResource(Res.string.setlist_desc))
        OutlinedTextField(
            key, { key = it; prefs.putString(KEY_SETLIST, it.trim()) }, Modifier.fillMaxWidth(), singleLine = true,
            visualTransformation = PasswordVisualTransformation(), label = { Text(stringResource(Res.string.settings_lastfm_api_key)) },
        )
        TextButton({ platform.openUrl("https://www.setlist.fm/settings/api") }) { Text("setlist.fm/settings/api", color = AccentColor) }
    }
}

// ── The records on the shelf ────────────────────────────────────────────────────────────────────

private const val SHELF = "collection.json"

@Composable
internal fun ColumnScope.RecordsTool(host: ShellHost) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    val file = remember { platform.filesDir.child(SHELF) }
    var records by remember { mutableStateOf<List<ShelfRecord>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<ShelfRecord?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        records = withContext(Dispatchers.IO) { runCatching { file.readTextOrNull()?.let { RustifyJson.decodeFromString<List<ShelfRecord>>(it) } }.getOrNull() }.orEmpty()
    }
    val none = stringResource(Res.string.records_not_that_file)
    val open = rememberOpenFile(listOf("text/csv", "text/comma-separated-values", "text/plain"), read = { _, bytes ->
        CoreRequests.collectionRead(bytes.decodeToString()).also { if (it.isNotEmpty()) file.writeTextAtomically(RustifyJson.encodeToString(it)) }
    }) { result ->
        val read = result?.getOrNull()
        if (!read.isNullOrEmpty()) { records = read; said = null } else if (result != null) said = none
    }
    val notFound = stringResource(Res.string.records_not_found)
    val turnOver = stringResource(Res.string.records_turn)

    /** The album, a side at a time: the needle comes up at the end of each. */
    suspend fun play(record: ShelfRecord) {
        val name = record.artist.replace(Regex(" \\(\\d+\\)$"), "")
        val album = tried("album") { host.spotifyRepo.searchAlbums("album:${record.title} artist:$name", 1).items.firstOrNull() }
        val songs = album?.let { tried("its songs") { host.spotifyRepo.getAllAlbumTracks(it.id) } }.orEmpty()
        if (songs.isEmpty()) { said = notFound; return }
        val sides = tried("recordSides") { CoreRequests.recordSides(record.releaseId) }.orEmpty()
        host.player.loadPlaylist(songs, 0)
        val first = sides.firstOrNull() ?: 0
        said = null
        if (first in 1 until songs.size) {
            RecordSides.of = songs.mapNotNull { it.id } to sides
            host.player.setSleepAfterTracks(first)
            said = turnOver
        }
    }
    SettingsCard {
        Hint(stringResource(Res.string.records_desc))
        TextButton(open) { Text(stringResource(Res.string.records_open), color = AccentColor) }
        said?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
        if (records.isNotEmpty()) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.nav_search)) })
            TextButton({ val one = records.random(); busy = one; scope.launch { play(one); busy = null } }, enabled = busy == null) {
                Text(stringResource(Res.string.records_any), color = AccentColor)
            }
        }
    }
    val found = rememberFound("shelf", records, query, { "${it.releaseId} ${it.title}" }) { listOf(it.artist, it.title) }
    if (found.isNotEmpty()) SettingLinks {
        found.take(300).forEach { record ->
            val about = listOfNotNull(record.format.ifBlank { null }, record.year.takeIf { it > 0 }?.toString(), "★".repeat(record.rating).ifEmpty { null }).joinToString(" · ")
            SettingLink("${record.artist} – ${record.title}" + if (busy == record) " …" else "", detail = about) {
                if (busy == null) { busy = record; scope.launch { play(record); busy = null } }
            }
        }
    }
}

/** The record being played, for the other side to stop at its end too. Main thread only. */
internal object RecordSides {
    var of: Pair<List<String>, List<Int>>? = null

    /** How many songs are left of the side [track] is on; null when it is not that record's, or it is the last side. */
    fun left(track: String?): Int? {
        val (songs, sides) = of ?: return null
        val at = songs.indexOf(track).takeIf { it >= 0 } ?: return null
        var end = 0
        for (side in sides.dropLast(1)) {
            end += side
            if (at < end) return end - at
        }
        return null
    }

    /** Playing again after a side's end is having turned it over: on to the next song, and to the end of that side. */
    suspend fun follow(player: PlayerController) {
        player.state.map { it.isPlaying }.distinctUntilChanged().collect { playing ->
            if (!playing || of == null || player.sleepTimer.value != null) return@collect
            val now = player.state.value
            var left = left(now.currentTrack?.id) ?: return@collect
            if (left == 1 && now.durationMs > 0 && now.positionMs > now.durationMs - 2_500) {
                val next = now.queue.getOrNull(player.currentQueuePosition(now) + 1)
                player.skipToNext()
                left = left(next?.id) ?: return@collect
            }
            player.setSleepAfterTracks(left)
        }
    }
}

// ── A language, song by song ────────────────────────────────────────────────────────────────────

@Composable
internal fun ColumnScope.StudyTool(player: PlayerController) {
    val services = LocalAppServices.current
    val platform = LocalAppPlatform.current
    val state by player.shownState()
    val track = state.currentTrack
    val id = track?.id
    var lines by remember(id) { mutableStateOf<List<LyricLine>?>(null) }
    var meant by remember(id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var translating by remember(id) { mutableStateOf(false) }
    var cannot by remember(id) { mutableStateOf(false) }
    var turn by remember(id) { mutableIntStateOf(0) }
    var typed by remember(id, turn) { mutableStateOf("") }
    var checked by remember(id, turn) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val save = rememberSaveTextFile("text/tab-separated-values") { it?.let { r -> platform.toast(if (r.isSuccess) Res.string.practise_exported else Res.string.practise_export_failed) } }
    LaunchedEffect(id) {
        val song = track ?: return@LaunchedEffect
        val found = tried("lyrics") { services.lyrics.getLyrics(id.orEmpty(), song.artists.firstOrNull()?.name.orEmpty(), song.name, song.durationMs / 1000) }
        lines = found?.synced?.ifEmpty { null } ?: found?.plain?.lines()?.map { LyricLine(-1, it) }.orEmpty()
    }
    val said = lines?.filter { it.text.isNotBlank() }
    SettingsCard {
        Hint(stringResource(Res.string.study_desc))
        when {
            track == null -> Text(stringResource(Res.string.practise_nothing), color = Color.Gray)
            said == null -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentColor)
            said.isEmpty() -> Text(stringResource(Res.string.study_no_lyrics), color = Color.Gray)
            else -> Text(track.name, color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
    if (said.isNullOrEmpty() || track == null) return

    val timed = said.first().timeMs >= 0
    val here = if (timed) said.indexOfLast { it.timeMs <= state.positionMs }.coerceAtLeast(0) else turn.mod(said.size)
    if (timed) SettingsCard {
        Text(said[here].text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        val ab by player.abRepeat.collectAsState()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(ab.isLooping, {
                if (ab.isLooping) player.setAbRepeat(null, null)
                else player.setAbRepeat(said[here].timeMs, said.getOrNull(here + 1)?.timeMs ?: (said[here].timeMs + 5_000))
            }, { Text(stringResource(Res.string.study_repeat)) })
        }
    }
    val gaps = remember(said) { said.distinctBy { it.text }.mapIndexedNotNull { i, line -> Study.gap(line.text, i)?.let { line to it } } }
    if (gaps.isNotEmpty()) {
        SettingsTitle(stringResource(Res.string.study_gaps))
        SettingsCard {
            val (line, gap) = gaps[turn.mod(gaps.size)]
            Text(if (checked) line.text else gap.first, color = Color.White, fontSize = 16.sp)
            OutlinedTextField(typed, { typed = it; checked = false }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(Res.string.study_missing)) })
            if (checked) {
                val right = Study.right(typed, gap.second)
                Text(if (right) stringResource(Res.string.study_right) else stringResource(Res.string.study_was, gap.second), color = if (right) AccentColor else Color(0xFFFFB74D))
            }
            Row {
                TextButton({ checked = true }) { Text(stringResource(Res.string.study_check), color = AccentColor) }
                if (line.timeMs >= 0) TextButton({ player.seekTo(line.timeMs); player.play() }) { Text(stringResource(Res.string.study_listen), color = AccentColor) }
                TextButton({ turn++ }) { Text(stringResource(Res.string.study_next), color = AccentColor) }
            }
        }
    }
    val words = remember(said) { if (Study.canSplit(said)) Study.words(said).take(60) else emptyList() }
    SettingsTitle(stringResource(Res.string.study_words))
    SettingsCard {
        if (words.isEmpty()) Hint(stringResource(Res.string.study_no_words))
        else {
            Row {
                TextButton({
                    translating = true
                    cannot = false
                    scope.launch {
                        val answer = tried("words") { services.translateLyrics("words#$id", words.map { it.word }, 0) {} } as? LyricsTranslation.Translated
                        if (answer != null && answer.lines.size == words.size) meant = words.map { it.word }.zip(answer.lines).toMap() else cannot = true
                        translating = false
                    }
                }, enabled = !translating && meant.isEmpty()) { Text(stringResource(Res.string.study_translate), color = AccentColor) }
                TextButton({ save("${track.name.filter { it !in "\\/:*?\"<>|" }}.txt") { Study.anki(track.name, words.map { it to meant[it.word].orEmpty() }) } }) {
                    Text(stringResource(Res.string.study_anki), color = AccentColor)
                }
            }
            if (translating) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentColor)
            if (cannot) Text(stringResource(Res.string.study_cannot_translate), color = Color(0xFFFFB74D), fontSize = 12.sp)
            words.forEach { word ->
                val at = said.firstOrNull { it.text.trim() == word.line }?.timeMs ?: -1
                Row(Modifier.fillMaxWidth().clickable(enabled = at >= 0) { player.seekTo(at); player.play() }.padding(vertical = 5.dp)) {
                    Text(word.word, Modifier.weight(1f), color = Color.White, fontSize = 15.sp)
                    Text(meant[word.word] ?: word.line, Modifier.weight(1.4f), color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
