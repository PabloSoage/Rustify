// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/RepeatedSongs.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource

/**
 * What can be taken out of a group of the same song: every one but the first, by its id. Removing goes by
 * id and takes every copy with it, so one with the first's own id cannot go without the first.
 */
internal fun removable(group: List<FullTrack>): List<FullTrack> =
    group.drop(1).filter { it.id != null && it.id != group.first().id }.distinctBy { it.id }

/** The songs a playlist has more than once; the ones ticked are taken out. */
@Composable
fun RepeatedSongsDialog(load: suspend () -> List<FullTrack>, onRemove: (List<String>) -> Unit, onDismiss: () -> Unit) {
    var groups by remember { mutableStateOf<List<List<FullTrack>>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var ticked by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(Unit) {
        try {
            val tracks = load()
            val found = CoreRequests.repeatedSongs(tracks.map { it.name to it.artists.firstOrNull()?.name.orEmpty() }).map { places -> places.map(tracks::get) }
            ticked = found.flatMap(::removable).mapNotNull { it.id }.toSet()
            groups = found
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = e.message ?: "Error"
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = solid(0x1E),
        title = { Text(stringResource(Res.string.repeated_title), color = Color.White) },
        text = {
            val found = groups
            when {
                failed != null -> Text(failed!!, color = Color.Gray)
                found == null -> CircularProgressIndicator(color = AccentColor)
                found.isEmpty() -> Text(stringResource(Res.string.repeated_none), color = Color.LightGray)
                else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(found) { group ->
                        val out = removable(group)
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text("${group.first().name} (×${group.size})", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(group.first().artists.joinToString(", ") { it.name } + about(group.first()), color = Color.Gray, fontSize = 12.sp)
                            if (out.isEmpty()) Text(stringResource(Res.string.repeated_same), color = Color(0xFFFFB74D), fontSize = 12.sp)
                            out.forEach { song ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        song.id in ticked, { on -> ticked = if (on) ticked + song.id!! else ticked - song.id!! },
                                        colors = CheckboxDefaults.colors(checkedColor = AccentColor),
                                    )
                                    Text(song.name + about(song), color = Color.LightGray, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (ticked.isNotEmpty()) TextButton(onClick = { onRemove(ticked.toList()) }) {
                Text(stringResource(Res.string.repeated_remove, ticked.size), color = Color(0xFFE57373))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel), color = Color.LightGray) } },
    )
}

private fun about(song: FullTrack): String = song.album?.name?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
