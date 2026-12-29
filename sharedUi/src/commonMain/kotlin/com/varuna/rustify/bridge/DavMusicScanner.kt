// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/DavMusicScanner.kt
@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package com.varuna.rustify.bridge

import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.fileExists
import com.varuna.rustify.ui.fileUri
import com.varuna.rustify.ui.writeAllBytes
import kotlinx.coroutines.CancellationException
import kotlin.io.encoding.Base64

/** The songs of the [DavMusic] folder, as [FileTreeMusicScanner] gives those of a folder here. */
object DavMusicScanner {
    /** Null when the folder could not be read: what was known of it stands. */
    suspend fun scan(door: DavMusic.Door, request: LocalScanRequest): List<FullTrack>? {
        val before = request.existing.values.filter { DavMusic.isHere(TrackRef.localUriOf(it.id)) }.associateBy { it.id }
        val known = if (request.resplit) emptyMap() else before.values.associate { TrackRef.localUriOf(it.id)!!.removePrefix(DavMusic.SCHEME) to it.addedAt.orEmpty() }
        val excluded = request.excludedFolders.filter { it.startsWith(DavMusic.FOLDER + "/") }.map { it.removePrefix(DavMusic.FOLDER) }
        val songs = try {
            CoreRequests.davScan(door, excluded, known)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("DavMusic", "the folder could not be read", e)
            return null
        }
        val covers = HashMap<String, String>()
        return songs.map { song ->
            val id = DavMusic.idOf(song.path)
            val tags = song.tags ?: before[id]?.let { return@map it } ?: LocalTags()
            val key = LocalAlbums.coverKey(tags)
            val cover = covers.getOrPut(key) { if (tags.hasCover) coverOf(door, song.path, key, request) else "" }
            LocalAlbums.track(id, song.path.substringAfterLast('/'), tags, song.stamp, cover, request.separators)
        }
    }

    private suspend fun coverOf(door: DavMusic.Door, path: String, key: String, request: LocalScanRequest): String {
        val file = request.coversDir.child("$key.jpg")
        if (!file.fileExists()) {
            try {
                file.writeAllBytes(Base64.decode((CoreRequests.davCover(door, path) ?: return "").data))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("DavMusic", "no cover", e)
                return ""
            }
        }
        return file.fileUri()
    }
}
