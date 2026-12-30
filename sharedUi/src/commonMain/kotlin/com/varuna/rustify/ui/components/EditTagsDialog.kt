package com.varuna.rustify.ui.components

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.varuna.rustify.bridge.LocalTags
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.TagsToWrite
import com.varuna.rustify.bridge.decodeCheckedWire
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.stringResource

/** What a file of the device says it is, and changing it in the file itself. An empty box leaves what there was. */
@Composable
fun EditTagsDialog(trackId: String, onSaved: () -> Unit, onDismiss: () -> Unit) {
    val services = LocalAppServices.current
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    var tags by remember { mutableStateOf<TagsToWrite?>(null) }
    var saving by remember { mutableStateOf(false) }

    suspend fun attempt(what: suspend () -> Unit) {
        try {
            what()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("EditTags", "not done", e)
            platform.toast(Res.string.tags_failed, long = true)
            onDismiss()
        }
    }
    LaunchedEffect(trackId) {
        attempt {
            services.withLocalFile(trackId, writes = false) { path ->
                val had = decodeCheckedWire<LocalTags>(NativeEngine.readTags(path))
                tags = TagsToWrite(had.title, had.artists, had.album, had.albumArtist, had.trackNumber, had.discNumber, had.isrc, had.year)
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = solid(0x1E),
        title = { Text(stringResource(Res.string.tags_edit), color = Color.White) },
        text = {
            val t = tags
            if (t == null) CircularProgressIndicator() else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(stringResource(Res.string.tags_title), t.title.orEmpty()) { tags = t.copy(title = it) }
                Box(stringResource(Res.string.tags_artists), t.artists.joinToString(";")) { tags = t.copy(artists = it.split(";")) }
                Box(stringResource(Res.string.tags_album), t.album.orEmpty()) { tags = t.copy(album = it) }
                Box(stringResource(Res.string.tags_album_artist), t.albumArtist.orEmpty()) { tags = t.copy(albumArtist = it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Number(stringResource(Res.string.tags_track), t.trackNumber, Modifier.weight(1f)) { tags = t.copy(trackNumber = it) }
                    Number(stringResource(Res.string.tags_disc), t.discNumber, Modifier.weight(1f)) { tags = t.copy(discNumber = it) }
                    Number(stringResource(Res.string.tags_year), t.year, Modifier.weight(1.3f)) { tags = t.copy(year = it) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = tags != null && !saving, onClick = {
                val chosen = tags ?: return@TextButton
                saving = true
                scope.launch {
                    attempt {
                        services.withLocalFile(trackId, writes = true) { path ->
                            decodeCheckedWire<JsonObject>(NativeEngine.writeTags(path, RustifyJson.encodeToString(TagsToWrite.serializer(), chosen)))
                        }
                        platform.toast(Res.string.tags_saved)
                        onSaved()
                        onDismiss()
                    }
                }
            }) { Text(stringResource(Res.string.tags_save)) }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text(stringResource(Res.string.cancel)) } },
    )
}

@Composable
private fun Box(label: String, value: String, onChange: (String) -> Unit) =
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) })

@Composable
private fun Number(label: String, value: Int?, modifier: Modifier, onChange: (Int?) -> Unit) = OutlinedTextField(
    value?.toString().orEmpty(), { typed -> onChange(typed.filter { it in '0'..'9' }.take(4).toIntOrNull()) }, modifier, singleLine = true,
    label = { Text(label, maxLines = 1) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
)
