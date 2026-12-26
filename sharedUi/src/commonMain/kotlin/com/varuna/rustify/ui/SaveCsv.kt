package com.varuna.rustify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.ListedSong
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Asks for a place and leaves there a playlist's songs as a CSV, which other services' importers read. */
@Composable
fun rememberSaveCsv(): (name: String, songs: suspend () -> List<FullTrack>) -> Unit {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    val save = rememberSaveTextFile("text/csv") { result ->
        if (result != null) platform.toast(if (result.isSuccess) Res.string.m3u_exported else Res.string.m3u_export_failed)
    }
    return { name, songs ->
        scope.launch {
            try {
                // Made before the picker opens, which creates the file: a failure must not leave an empty one.
                val csv = CoreRequests.playlistCsv(songs().map { t ->
                    ListedSong(t.name, t.artists.map { it.name }, t.album?.name.orEmpty(), t.durationMs, t.isrc)
                })
                save("${name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "playlist" }}.csv") { csv }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SaveCsv", "not exported", e)
                platform.toast(Res.string.m3u_export_failed)
            }
        }
    }
}
