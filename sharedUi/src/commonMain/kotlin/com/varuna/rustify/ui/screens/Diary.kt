package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SongStory
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.platform.Log
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.components.TrackRowItem
import com.varuna.rustify.ui.formatDateTime
import com.varuna.rustify.ui.formatIsoDateMedium
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.util.deviceZoneOffsetsJson
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

private fun dateOf(epochMs: Long): String {
    val iso = Instant.fromEpochMilliseconds(epochMs).toString()
    return formatIsoDateMedium(iso) ?: iso.take(10)
}

/** What a song has been to whoever listens here: the history's word, from this device. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongStorySheet(track: FullTrack, onDismiss: () -> Unit) {
    val artist = track.artists.firstOrNull()?.name.orEmpty()
    var told by remember(track.id) { mutableStateOf<SongStory?>(null) }
    LaunchedEffect(track.id) {
        told = runCatching { CoreRequests.songStory(deviceZoneOffsetsJson(), track.name, artist) }
            .onFailure { Log.w("SongStory", "no story", it) }.getOrDefault(SongStory())
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(Res.string.story_title), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(listOf(track.name, artist).filter { it.isNotBlank() }.joinToString(" · "), color = Color.Gray, fontSize = 13.sp, maxLines = 2)
            val story = told
            when {
                story == null -> CircularProgressIndicator(Modifier.padding(32.dp).align(Alignment.CenterHorizontally), color = AccentColor)
                story.plays == 0 -> Text(stringResource(Res.string.story_never), Modifier.padding(vertical = 16.dp), color = Color.LightGray)
                else -> StoryBody(story, artist)
            }
        }
    }
}

@Composable
private fun StoryBody(story: SongStory, artist: String) {
    StatGrid(
        listOf(
            Triple(story.plays.toString(), stringResource(Res.string.story_plays), AccentColor),
            Triple(formatListened(story.listenedMs), stringResource(Res.string.story_time), Color(0xFF64B5F6)),
            Triple("#${story.place}", stringResource(Res.string.story_place), Color(0xFFFFD54F)),
        )
    )
    if (story.years.size > 1) YearBars(story.years)
    val lines = buildList {
        add(stringResource(Res.string.story_first, dateOf(story.first)))
        add(stringResource(Res.string.story_last, dateOf(story.last)))
        if (story.bestDayPlays > 1) add(stringResource(Res.string.story_best_day, story.bestDayPlays, dateOf(story.bestDay * DAY_MS)))
        if (story.plays > 2) add(stringResource(Res.string.story_hour, story.hour.toString().padStart(2, '0') + ":00"))
        if (story.ofArtist > 1) add(stringResource(Res.string.story_of_artist, artist, story.ofArtist))
    }
    Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        lines.forEach { Text(it, color = Color.LightGray, fontSize = 14.sp) }
    }
}

/** Plays a year, the last twelve at most: each bar says its number, so there is no axis. */
@Composable
private fun YearBars(years: List<List<Long>>) {
    val shown = years.filter { it.size == 2 }.takeLast(12)
    val most = shown.maxOf { it[1] }.coerceAtLeast(1)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        shown.forEach { (year, plays) ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(plays.toString(), color = Color.White, fontSize = 11.sp)
                Box(Modifier.fillMaxWidth().height((72f * plays / most).coerceAtLeast(2f).dp).background(AccentColor, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)))
                Text(if (shown.size > 7) "’" + (year % 100).toString().padStart(2, '0') else year.toString(), color = Color.Gray, fontSize = 11.sp)
            }
        }
    }
}

/** "n:" is a song known by its name only, from an imported history: listed, and there is nothing to play. */
private val PlayEvent.isPlayable: Boolean get() = trackId.isNotBlank() && !trackId.startsWith("n:")

private const val DAY_MS = 86_400_000L

/** The songs of one [day] of the calendar, to look at or to play again as it was. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListeningDaySheet(day: Long, player: PlayerController, onDismiss: () -> Unit) {
    var heard by remember(day) { mutableStateOf<List<PlayEvent>?>(null) }
    LaunchedEffect(day) {
        heard = runCatching { CoreRequests.listeningDay(deviceZoneOffsetsJson(), day) }
            .onFailure { Log.w("ListeningDay", "the day could not be read", it) }.getOrDefault(emptyList())
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = solid(0x1E), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(dateOf(day * DAY_MS), Modifier.padding(horizontal = 16.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            val events = heard
            if (events == null) {
                CircularProgressIndicator(Modifier.padding(32.dp).align(Alignment.CenterHorizontally), color = AccentColor)
                return@Column
            }
            val songs = remember(events) { events.filter { it.isPlayable }.map { it.toFullTrack() } }
            fun play(from: Int) {
                player.loadPlaylist(songs, from)
                onDismiss()
            }
            if (songs.isNotEmpty()) TextButton(onClick = { play(0) }, Modifier.padding(horizontal = 4.dp)) {
                Text(stringResource(Res.string.day_play), color = AccentColor)
            }
            LazyColumn(Modifier.fillMaxHeight(0.6f)) {
                itemsIndexed(events) { i, event ->
                    val song = remember(event) { event.toFullTrack() }
                    Column {
                        TrackRowItem(i + 1, song, fallbackCoverUrl = null, onClick = { if (event.isPlayable) play(events.take(i).count { it.isPlayable }) })
                        Text(formatDateTime(event.startedAt), Modifier.padding(start = 108.dp, bottom = 4.dp), color = Color.Gray, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}
