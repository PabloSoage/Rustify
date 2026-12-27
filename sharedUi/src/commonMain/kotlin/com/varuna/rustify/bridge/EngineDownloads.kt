// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/EngineDownloads.kt
@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package com.varuna.rustify.bridge

import com.varuna.rustify.engine.StreamResolver
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.appString
import com.varuna.rustify.ui.appendAllBytes
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileExists
import com.varuna.rustify.ui.fileName
import com.varuna.rustify.ui.isFolder
import com.varuna.rustify.ui.makeDirs
import com.varuna.rustify.ui.readHeadBytes
import com.varuna.rustify.ui.renameToFile
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.track_menu_download_error
import com.varuna.rustify.ui.resources.track_menu_downloaded_toast
import com.varuna.rustify.ui.resources.track_menu_url_not_found
import com.varuna.rustify.ui.toast
import com.varuna.rustify.ui.writeAllBytes
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.io.IOException

/**
 * Downloads where the engine plays (the desktop, iOS), for the shared Downloads screen and the track
 * menus: the phone's `DownloadManager`, over these platforms' own pieces.
 *
 * A track is resolved by the player's [StreamResolver], so the file is the recording that plays, and
 * fetched in ranges ([RangeFetcher]). The bytes are saved as they come, in the container the stream
 * has (M4A for the AAC the engine asks for), into the folder chosen in Settings (`download_directory`,
 * which [folderOf] makes a file of), with the track's tags and cover written in by the core. The folder
 * is added to the local music folders if it is not under one already, so what was downloaded is in the
 * Library's local tab next time it is scanned, which this starts.
 *
 * The queue, its states and their order are the phone's: [DownloadTask] in [downloads], one entry per
 * track, re-queued when asked again after finishing or failing.
 */
class EngineDownloads(
    private val platform: AppPlatform,
    // The player's sources, the phone's chain, so the file is what plays.
    private val resolver: StreamResolver,
    /** A setting's folder as a file; null when it can be no folder here (a phone's tree URI). */
    private val folderOf: (String) -> AppFile?,
    /** What becomes of a finished file before it is tagged; the file it answers is the download. */
    private val finish: (AppFile) -> AppFile = { it },
) {
    private val http by lazy { httpClient { install(HttpTimeout) } }
    private val fetcher by lazy { RangeFetcher(http) }

    private val queue = DownloadQueue(platform.filesDir.child("downloads_pending.json"), { it.message ?: appString(Res.string.track_menu_download_error) }, ::process)
    val downloads: StateFlow<List<DownloadTask>> get() = queue.tasks
    val activeDownloadCount: StateFlow<Int> get() = queue.active

    fun enqueue(trackId: String, trackName: String, trackArtist: String, folder: String, track: FullTrack?) =
        queue.add(DownloadOrder(trackId, trackName, trackArtist, folder, track))

    fun cancel(trackId: String) = queue.cancel(trackId)
    fun clearCompleted() = queue.clearEnded()

    /** What the closing of the app cut short. */
    fun resume() = queue.resume()

    private suspend fun process(order: DownloadOrder, progress: (Int) -> Unit) {
        val track = order.song()
        val dir = folderOf(order.folder)
        // A folder named in another device's settings (a phone's tree URI) is no folder here.
        if (dir == null || !(dir.isFolder() || dir.makeDirs())) {
            Log.w(TAG, "the download folder is not a folder on this device: ${order.folder}")
            throw IOException(appString(Res.string.track_menu_download_error))
        }
        // A local file is already one; the menus do not offer it, and nothing is resolved for it.
        val stream = (if (TrackRef.isLocal(order.id)) null else resolver.resolve(track))
            ?: throw IOException(appString(Res.string.track_menu_url_not_found))
        progress(0)
        val baseName = safeFileName("${order.artist} - ${order.title}")
        val temp = dir.child("$baseName.download")
        val target: AppFile
        try {
            fetcher.fetchTo(stream.url, temp, stream.contentLength, progress)
            // The bytes decide the extension, as on the phone; the stream's type is the fallback.
            target = freeName(dir, baseName, audioExtensionOf(temp.readHeadBytes(16), stream.mimeType))
            if (!temp.renameToFile(target)) throw IOException("could not move the download to ${target.fileName}")
        } finally {
            if (temp.fileExists()) runCatching { temp.deleteFile() }
        }
        DownloadFinish.writeTags(finish(target), track)
        // The file is there: what is left cannot turn it into a failed download.
        runCatching {
            platform.toast(Res.string.track_menu_downloaded_toast, order.title)
            DownloadFinish.intoLocalMusic(platform.prefs(), order.folder)
        }.onFailure { Log.w(TAG, "downloaded ${order.id}, but could not announce it", it) }
    }

    /** [base].[ext] in [dir], or "base (2).ext" and on when that is taken, as the phone's picker names it. */
    private fun freeName(dir: AppFile, base: String, ext: String): AppFile {
        var candidate = dir.child("$base.$ext")
        var n = 2
        while (candidate.fileExists()) candidate = dir.child("$base (${n++}).$ext")
        return candidate
    }

    private companion object {
        const val TAG = "Downloads"
    }
}

/**
 * Fetches a URL into a file in ranges of [CHUNK], as the engine reads it: googlevideo sends a
 * whole-file request at about twice the bitrate and a range at full speed (`engine/source.rs`).
 */
internal class RangeFetcher(private val http: HttpClient) {
    /** One range's outcome: bytes appended (with the total, when the server says it), or the end. */
    private sealed class Range {
        data class Got(val bytes: Long, val total: Long?, val whole: Boolean) : Range()
        data object End : Range()
    }

    /**
     * Fetches [url] into [out], replacing it. A server that ignores `Range` answers the whole body at
     * once, which is taken as it is. [knownTotal] is the size YouTube gave, when it gave one.
     */
    suspend fun fetchTo(url: String, out: AppFile, knownTotal: Long?, onProgress: (Int) -> Unit) {
        var total = knownTotal?.takeIf { it > 0 }
        var have = 0L
        out.writeAllBytes(ByteArray(0))
        while (true) {
            val size = total
            if (size != null && have >= size) break
            val end = have + CHUNK - 1
            val to = if (size != null) minOf(end, size - 1) else end
            when (val r = range(url, have, to, out)) {
                Range.End -> break
                is Range.Got -> {
                    have += r.bytes
                    if (total == null) total = r.total
                    // Without a total, a range shorter than asked was the last one.
                    if (r.whole || r.bytes == 0L || (r.total == null && r.bytes < to - (have - r.bytes) + 1)) break
                }
            }
            total?.let { onProgress((have * 100 / it).toInt().coerceIn(0, 99)) }
        }
        val size = total
        if (have == 0L) throw IOException("the stream was empty")
        if (size != null && have < size) throw IOException("the download stopped at $have of $size bytes")
    }

    /**
     * Asks for bytes [from]..[to] and appends them to [sink], trying [RANGE_TRIES] times. A range is
     * read whole before it is written, so a try that broke off halfway leaves nothing to undo.
     */
    private suspend fun range(url: String, from: Long, to: Long, sink: AppFile): Range {
        var last: Exception? = null
        repeat(RANGE_TRIES) {
            try {
                val response = http.get(url) {
                    header(HttpHeaders.Range, "bytes=$from-$to")
                    timeout { connectTimeoutMillis = 15_000; socketTimeoutMillis = 30_000 }
                }
                val code = response.status.value
                when {
                    code == 206 -> {
                        val total = response.headers[HttpHeaders.ContentRange]?.substringAfterLast('/')?.trim()?.toLongOrNull()
                        val bytes = response.bodyAsBytes()
                        sink.appendAllBytes(bytes)
                        return Range.Got(bytes.size.toLong(), total, whole = false)
                    }
                    // Past the end, when the end was not known.
                    code == 416 -> return Range.End
                    response.status.isSuccess() && from == 0L -> {
                        val bytes = response.bodyAsBytes()
                        sink.appendAllBytes(bytes)
                        return Range.Got(bytes.size.toLong(), bytes.size.toLong(), whole = true)
                    }
                    else -> last = IOException("range answered HTTP $code")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IOException("the download failed")
    }

    private companion object {
        const val CHUNK = 1L shl 20
        const val RANGE_TRIES = 3
    }
}

/** "Artist - Title" as a file name every system takes: no separators, no reserved characters. */
internal fun safeFileName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F\\u007F]"), "_").trim().trimEnd('.').take(180).ifBlank { "download" }

/** What the first bytes say the file is; the stream's MIME type when they say nothing known. */
internal fun audioExtensionOf(head: ByteArray, mimeType: String): String {
    fun at(offset: Int, ascii: String) =
        head.size >= offset + ascii.length && ascii.indices.all { head[offset + it] == ascii[it].code.toByte() }
    val ebml = head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
        head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()
    val mpegFrame = head.size >= 2 && head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0
    return when {
        at(4, "ftyp") -> "m4a"
        ebml -> "webm"
        at(0, "fLaC") -> "flac"
        at(0, "OggS") -> "ogg"
        at(0, "ID3") || mpegFrame -> "mp3"
        at(0, "RIFF") -> "wav"
        else -> when (mimeType.substringBefore(';').trim().lowercase()) {
            "audio/webm" -> "webm"
            "audio/mpeg" -> "mp3"
            "audio/flac" -> "flac"
            "audio/ogg" -> "ogg"
            else -> "m4a"
        }
    }
}
