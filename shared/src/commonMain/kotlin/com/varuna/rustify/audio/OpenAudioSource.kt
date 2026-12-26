package com.varuna.rustify.audio

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.platform.IO
import com.varuna.rustify.ui.AppFile
import com.varuna.rustify.ui.byteSize
import com.varuna.rustify.ui.deleteFile
import com.varuna.rustify.ui.fileExists
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A service with an open API that gives whole recordings to anyone: Audius, the Internet Archive's
 * free collections or Wikimedia Commons (`open_sources` in the core, which finds and checks the
 * song). Off until switched on, and behind YouTube: most of a catalogue is not on them, and a song
 * they lack goes on to the next source.
 */
class OpenAudioSource(private val service: String) : AudioSourceProvider {

    override val capabilities = AudioSourceCapabilities(id = service, canStream = true, canDownload = true, resolveTimeoutMs = 12_000)

    override suspend fun isAvailableFor(track: FullTrack): Boolean =
        when (TrackRef.parse(track.id)) {
            is TrackRef.Spotify, is TrackRef.Ytm -> track.artists.isNotEmpty() && track.durationMs > 0
            else -> false
        }

    private suspend fun find(track: FullTrack): String =
        CoreRequests.openStream(service, track.name, track.artists.map { it.name }, track.durationMs.toLong(), track.isrc)
            ?: error("not on $service")

    override suspend fun resolveStreamUrl(track: FullTrack, hint: String?): Result<StreamInfo> = withContext(Dispatchers.IO) {
        runCatching { find(track).let { StreamInfo(uri = it, cache = CacheHint(upstreamUrl = it)) } }
    }

    override suspend fun downloadTo(track: FullTrack, dst: AppFile, onProgress: (Int) -> Unit): Result<AppFile> = withContext(Dispatchers.IO) {
        runCatching {
            val url = find(track)
            if (dst.fileExists()) dst.deleteFile()
            AudioHttp.download(url, dst, onProgress)
            require(dst.fileExists() && dst.byteSize() > 0) { "download produced empty file" }
            dst
        }
    }

    companion object {
        const val AUDIUS = "audius"
        const val ARCHIVE = "archive"
        const val COMMONS = "commons"
        val ALL = listOf(AUDIUS, ARCHIVE, COMMONS)
    }
}
