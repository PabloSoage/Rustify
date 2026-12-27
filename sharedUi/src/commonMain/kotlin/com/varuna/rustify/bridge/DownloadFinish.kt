package com.varuna.rustify.bridge

import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.fileName
import com.varuna.rustify.ui.fullPath
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.isSuccess
import kotlin.io.encoding.Base64

/** What every platform does with a song that has come down: its tags, and its folder among the local music. */
object DownloadFinish {
    private const val TAG = "Downloads"
    private const val LOCAL_DIRS = "local_music_directories"
    private const val OFFERED_DIRS = "download_dirs_added_to_local_music"
    private const val MAX_COVER_BYTES = 8 shl 20
    private val http by lazy { httpClient { install(HttpTimeout) } }

    /** The song's tags and its album's cover, written into [file] by the core. Best effort. */
    suspend fun writeTags(file: AppFile, track: FullTrack) {
        val cover = track.album?.images?.largest()?.url?.takeIf { it.startsWith("http") }?.let { coverBytes(it) }
        val tags = TagsToWrite(
            title = track.name.ifBlank { null },
            artists = track.artists.map { it.name }.filter { it.isNotBlank() },
            album = track.album?.name?.ifBlank { null },
            albumArtist = track.album?.artists?.firstOrNull()?.name?.ifBlank { null },
            isrc = track.isrc.ifBlank { null },
            year = track.album?.releaseDate?.take(4)?.toIntOrNull(),
            cover = cover?.let { Base64.encode(it) },
        )
        val answer = NativeEngine.writeTags(file.fullPath, RustifyJson.encodeToString(TagsToWrite.serializer(), tags))
        if (!answer.contains("\"success\":true")) Log.w(TAG, "tags not written into ${file.fileName}: $answer")
    }

    private suspend fun coverBytes(url: String): ByteArray? = runCatching {
        val response = http.get(url) { timeout { connectTimeoutMillis = 15_000; socketTimeoutMillis = 30_000 } }
        if (response.status.isSuccess()) response.bodyAsBytes().takeIf { it.size in 1..MAX_COVER_BYTES } else null
    }.getOrNull()

    /**
     * Adds [folder] to the local music folders the first time it is downloaded into, and rescans. Once: a folder the user then
     * removes in Settings stays removed.
     */
    fun intoLocalMusic(prefs: KeyValueStore, folder: String) {
        val dirs = prefs.getStringSet(LOCAL_DIRS, emptySet())
        val offered = prefs.getStringSet(OFFERED_DIRS, emptySet())
        if (folder !in offered) {
            prefs.putStringSet(OFFERED_DIRS, offered + folder)
            if (dirs.none { isUnder(folder, it) }) {
                prefs.putStringSet(LOCAL_DIRS, dirs + folder)
                Log.i(TAG, "added the download folder to the local music folders: $folder")
            }
        }
        SpotifyRepository.instance?.scanLocalMusic()
    }

    /** A path, or a phone's tree URI, where the folders are separated by an escaped slash. */
    internal fun isUnder(folder: String, parent: String): Boolean {
        fun plain(s: String) = if (s.startsWith("content://")) s.replace("%2F", "/", ignoreCase = true) else s.replace('\\', '/')
        return LocalFolders.isUnder(plain(folder), plain(parent))
    }
}
