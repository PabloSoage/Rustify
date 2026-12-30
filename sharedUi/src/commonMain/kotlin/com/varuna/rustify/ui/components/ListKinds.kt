package com.varuna.rustify.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.ListEdits
import com.varuna.rustify.bridge.SoundKind
import com.varuna.rustify.bridge.SoundKinds
import com.varuna.rustify.player.SaidList
import com.varuna.rustify.player.SongInsights
import com.varuna.rustify.player.toSong
import com.varuna.rustify.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

private const val FEWEST = 5

/** What [songs] can be cut down to: what they are like, and the decades they are from. */
@Composable
fun rememberKinds(songs: List<FullTrack>): List<SoundKind> {
    var found by remember { mutableStateOf(SoundKinds()) }
    LaunchedEffect(songs) {
        // A long list arrives by pages.
        delay(400)
        if (songs.size < FEWEST) return@LaunchedEffect
        SaidList.describe(songs)
        found = SongInsights.asked("soundsKinds") { CoreRequests.soundsKinds(songs.mapNotNull { it.toSong() }) } ?: SoundKinds()
    }
    return remember(songs, found) { if (songs.size < FEWEST) emptyList() else found.kinds + ListEdits.decades(songs, found.years) }
}

@Composable
fun KindChips(kinds: List<SoundKind>, chosen: String?, onChoose: (String?) -> Unit) =
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        for (one in kinds) FilterChip(one.kind == chosen, { onChoose(one.kind.takeIf { it != chosen }) }, { Text("${one.name ?: kindName(one.kind)} · ${one.ids.size}") })
    }

/** Most styles are called the same everywhere. */
@Composable
private fun kindName(kind: String): String = when (kind) {
    "calm" -> stringResource(Res.string.kind_calm)
    "lively" -> stringResource(Res.string.kind_lively)
    "happy" -> stringResource(Res.string.kind_happy)
    "sad" -> stringResource(Res.string.kind_sad)
    "party" -> stringResource(Res.string.kind_party)
    "romantic" -> stringResource(Res.string.kind_romantic)
    "electronic" -> stringResource(Res.string.kind_electronic)
    "classical" -> stringResource(Res.string.kind_classical)
    "acoustic" -> stringResource(Res.string.kind_acoustic)
    "instrumental" -> stringResource(Res.string.kind_instrumental)
    "hiphop" -> "Hip-hop"
    else -> kind.replaceFirstChar { it.uppercase() }
}
