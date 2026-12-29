package com.varuna.rustify.ui

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsChain
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.platform.IO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val lyricsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val oneByOne = Mutex()

/** A download to the user's [folder], and its lyrics with it: they are for when there is no connection. */
fun AppServices.download(track: FullTrack, folder: String) {
    val id = track.id ?: return
    enqueueDownload(id, track.name, track.artists.joinToString(", ") { it.name }, folder, track)
    // A long playlist is not a burst of requests to a service that is free.
    lyricsScope.launch { oneByOne.withLock { lyrics.bring(track) } }
}

/** [tracks] to the folder picked in Settings; false when none is. */
fun AppServices.downloadToFolder(tracks: List<FullTrack>, platform: AppPlatform): Boolean {
    val folder = platform.prefs().getString("download_directory")?.takeIf { it.isNotBlank() } ?: return false
    tracks.forEach { download(it, folder) }
    return true
}

/** Has the lyrics of [track] on this device, asking for them if they never were. */
suspend fun LyricsChain.bring(track: FullTrack) {
    val id = track.id?.takeUnless { TrackRef.isStream(it) } ?: return
    getLyrics(id, track.artists.joinToString(", ") { it.name }, track.name, track.durationMs / 1000)
}
