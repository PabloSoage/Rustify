// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/Feeds.kt
package com.varuna.rustify.bridge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.varuna.rustify.audio.AudioHttp
import com.varuna.rustify.platform.IO
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileExists
import com.varuna.rustify.ui.fullPath
import com.varuna.rustify.ui.makeDirs
import com.varuna.rustify.ui.renameToFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What is followed of the radio and the podcasts, as the screens show it. The core keeps it
 * (`feeds`); this is its answer, in snapshot state so a heart changes everywhere at once.
 */
object Feeds {
    var stations by mutableStateOf<List<FeedItem>>(emptyList())
        private set
    var shows by mutableStateOf<List<FeedItem>>(emptyList())
        private set

    /** What the station playing says is on; empty when it does not say. */
    var onAir by mutableStateOf("")

    /** Android's player reads the title from the stream itself, and says so here. */
    var playerTellsTitle = false

    suspend fun load() {
        stations = CoreRequests.follows(TrackRef.PREFIX_RADIO)
        shows = CoreRequests.follows(PODCAST)
    }

    fun follows(id: String): Boolean = stations.any { it.id == id } || shows.any { it.id == id }

    /** Follows it, or stops; answers which it ended up as. */
    suspend fun toggle(item: FeedItem): Boolean {
        CoreRequests.follow(item, on = !follows(item.id))
        load()
        return follows(item.id)
    }

    const val PODCAST = "podcast:"
}

fun FeedItem.toFullTrack(): FullTrack = streamTrack(id, title, subtitle, image, 0)

fun Episode.toFullTrack(): FullTrack = streamTrack(id, title, show.title, image, durationMs)

private fun streamTrack(id: String, name: String, by: String, image: String, durationMs: Long) = FullTrack(
    id = id,
    name = name,
    externalUri = TrackRef.streamUrlOf(id).orEmpty(),
    durationMs = durationMs.toInt(),
    artists = listOf(SimpleArtist("", by, "", null)),
    album = SimpleAlbum(
        id = "", name = by, externalUri = "", releaseDate = null, releaseDatePrecision = null,
        images = if (image.isBlank()) emptyList() else listOf(SpotifyImage(image, 640, 640)),
        artists = emptyList(), albumType = null,
    ),
)

/** The episodes downloaded to hear with no network: the app's own copies, one file each. */
object EpisodeFiles {
    private fun file(platform: AppPlatform, id: String): AppFile {
        // Two hashes of the address: the name only has to be the same every time, and one of a file.
        val name = id.hashCode().toUInt().toString(16) + id.reversed().hashCode().toUInt().toString(16)
        return platform.filesDir.child("episodes").child("$name.audio")
    }

    fun of(platform: AppPlatform, id: String): AppFile? = file(platform, id).takeIf { it.fileExists() }

    suspend fun download(platform: AppPlatform, id: String, onProgress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val url = TrackRef.streamUrlOf(id) ?: return@withContext
        val whole = file(platform, id)
        val folder = platform.filesDir.child("episodes").also { it.makeDirs() }
        val part = folder.child(whole.fullPath.substringAfterLast('/').substringAfterLast('\\') + ".part")
        try {
            AudioHttp.download(url, part, onProgress)
            part.renameToFile(whole)
        } finally {
            if (part.fileExists()) part.deleteFile()
        }
        Unit
    }

    fun delete(platform: AppPlatform, id: String) {
        of(platform, id)?.deleteFile()
    }
}

/** What another screen asks Search to look for; Search takes it and clears it. */
object SearchFor {
    var text by mutableStateOf("")
}
