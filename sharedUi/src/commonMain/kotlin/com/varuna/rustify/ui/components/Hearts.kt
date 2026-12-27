package com.varuna.rustify.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackFavorites
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.LocalAppPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * A song's heart on any screen, over [TrackFavorites]: each kind of song is kept in a place of its own, and a list
 * can hold several kinds. Screens that asked Spotify about every song showed a local favourite as not one.
 */
class Hearts internal constructor(private val filesDir: AppFile, private val scope: CoroutineScope) {
    /** Read while composing: it follows the answer. */
    fun isSaved(track: FullTrack): Boolean = TrackFavorites.isSaved(filesDir, track)

    fun canSave(track: FullTrack): Boolean = TrackFavorites.canSave(track)

    fun toggle(track: FullTrack) { scope.launch { TrackFavorites.toggle(filesDir, track) } }
}

@Composable
fun rememberHearts(): Hearts {
    val filesDir = LocalAppPlatform.current.filesDir
    val scope = rememberCoroutineScope()
    return remember(filesDir, scope) { Hearts(filesDir, scope) }
}
