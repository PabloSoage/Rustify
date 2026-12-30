package com.varuna.rustify.player

import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.varuna.rustify.audio.AudioSourceRegistry
import com.varuna.rustify.audio.StreamRouting
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.SmartDownloads
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * The recap's samples and the games' clips, on players of their own, so the main one keeps its track, its position and its
 * listening session; it is only paused, and resumed by [end]. One per song, prepared and paused at its start, so moving to the
 * next card is a fade and not a silence. No cache: a sample is not a reason to keep the song's bytes.
 */
internal class SamplePlayers(
    private val context: Context,
    private val scope: CoroutineScope,
    private val dataSourceFactory: DataSource.Factory,
    private val platform: AppPlatform,
    private val host: Host,
) {
    /** The main player, as far as a sample needs it. */
    interface Host {
        val isPlaying: Boolean
        fun pause()
        fun play()

        /** The song from this device, or null. */
        suspend fun fileFor(track: FullTrack): String?

        /** An address it was found at before, or null. */
        fun addressFor(trackId: String): String?
    }

    private val players = mutableMapOf<String, Deferred<ExoPlayer?>>()
    private var current: String? = null
    private var job: Job? = null
    private var ahead: Job? = null
    private var resumeAfter = false

    private fun playerFor(track: FullTrack, startMs: Long): Deferred<ExoPlayer?> =
        players.getOrPut(track.id.orEmpty()) {
            scope.async {
                // What was at hand may no longer be good (an address that expired early): found anew, once.
                val here = hereNow(track)
                here?.let { readySample(track, it, startMs) } ?: foundElsewhere(track)?.let { readySample(track, it, startMs) }
            }
        }

    /** A player with [uri] ready and silent at [startMs]; null when it cannot be opened. */
    private suspend fun readySample(track: FullTrack, uri: String, startMs: Long): ExoPlayer? {
        val player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
        try {
            player.volume = 0f
            player.setMediaItem(MediaItem.fromUri(uri), startMs)
            player.prepare()
            withTimeoutOrNull(READY_MS) {
                while (player.playbackState == Player.STATE_BUFFERING) delay(50.milliseconds)
            }
            val failed = player.playerError
            Log.d("SamplePlayers", "sample ${if (failed == null) "found" else "failed"}: ${track.name}", failed)
            if (failed == null) return player
            player.release()
            return null
        } catch (e: CancellationException) {
            player.release()
            throw e
        }
    }

    suspend fun urlOf(track: FullTrack): String? = hereNow(track) ?: foundElsewhere(track)

    private suspend fun hereNow(track: FullTrack): String? = withContext(Dispatchers.IO) {
        val trackId = track.id ?: return@withContext null
        (TrackRef.parse(trackId) as? TrackRef.Local)?.let { return@withContext com.varuna.rustify.bridge.DavMusic.playable(it.uri) }
        // The year's favourites are the songs most likely to be here already, and finding one again
        // is seconds of silence: a file, the stream cache, or an address that is still good.
        runCatching {
            host.fileFor(track)
                ?: SmartDownloads.streamFor(platform, track)?.url
                ?: StreamRouting.cachedUrlFor(context, trackId)
                ?: host.addressFor(trackId)?.takeIf { url ->
                    val until = android.net.Uri.parse(url).getQueryParameter("expire")?.toLongOrNull()
                    until != null && until * 1000 > System.currentTimeMillis() + 10 * 60_000
                }
        }.getOrNull()
    }

    private suspend fun foundElsewhere(track: FullTrack): String? = withContext(Dispatchers.IO) {
        val trackId = track.id ?: return@withContext null
        // A file that is not there any more: what YouTube has for its name is some other song.
        if (TrackRef.isLocal(trackId)) return@withContext null
        TrackRef.streamUrlOf(trackId)?.let { return@withContext it }
        if (!TrackRef.isYtm(trackId)) {
            val artistsJson = "[" + track.artists.joinToString(",") { "\"" + it.name.replace("\"", "\\\"") + "\"" } + "]"
            NativeEngine.registerTrackMetadataNative(trackId, track.name, artistsJson, track.durationMs, track.isrc)
        }
        runCatching {
            AudioSourceRegistry.streamChain().resolveStreamUrl(track, hint = null).getOrNull()?.second?.uri
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    suspend fun prepare(samples: List<Pair<FullTrack, Long>>) {
        val (track, startMs) = samples.firstOrNull() ?: return
        withContext(Dispatchers.Main) {
            playerFor(track, startMs).await()
            ahead?.cancel()
            // One at a time, in the order they will be heard: never a burst at a provider.
            ahead = scope.launch { samples.drop(1).forEach { (t, at) -> playerFor(t, at).await() } }
        }
    }

    fun play(track: FullTrack, startMs: Long) {
        val trackId = track.id ?: return
        val before = current
        if (before == null) {
            resumeAfter = host.isPlaying
            if (resumeAfter) host.pause()
        }
        current = trackId
        job?.cancel()
        job = scope.launch {
            val next = playerFor(track, startMs).await()
            // It may have been left somewhere else in the song.
            if (next != null && kotlin.math.abs(next.currentPosition - startMs) > 50) next.seekTo(startMs)
            next?.play()
            Log.d("SamplePlayers", "sample playing: ${track.name} (ready=${next?.playbackState == Player.STATE_READY})")
            val others = players.filterKeys { it != trackId }.values
                .mapNotNull { if (it.isCompleted && !it.isCancelled) it.await() else null }
                .filter { it.isPlaying }
            repeat(FADE_STEPS) { i ->
                val up = (i + 1f) / FADE_STEPS
                next?.volume = maxOf(next.volume, up)
                others.forEach { it.volume = minOf(it.volume, 1f - up) }
                delay(FADE_STEP)
            }
            others.forEach { it.pause() }
        }
    }

    suspend fun sounds(): Boolean = withContext(Dispatchers.Main) {
        val trackId = current ?: return@withContext false
        val player = players[trackId]?.await() ?: return@withContext false
        withTimeoutOrNull(READY_MS) {
            while (!player.isPlaying) {
                if (player.playerError != null || current != trackId) return@withTimeoutOrNull false
                delay(50.milliseconds)
            }
            true
        } ?: false
    }

    suspend fun clip(track: FullTrack, startMs: Long, lengthMs: Long): Boolean = withContext(Dispatchers.Main) {
        val trackId = track.id ?: return@withContext false
        if (current == null) {
            resumeAfter = host.isPlaying
            if (resumeAfter) host.pause()
        }
        current = trackId
        job?.cancel()
        val player = playerFor(track, startMs).await() ?: return@withContext false
        player.volume = 1f
        player.seekTo(startMs)
        player.play()
        try {
            withTimeoutOrNull(lengthMs + 15_000) {
                while (player.currentPosition < startMs + lengthMs) delay(20.milliseconds)
            } != null
        } finally {
            if (current == trackId) player.pause()
        }
    }

    fun end() {
        job?.cancel()
        ahead?.cancel()
        players.values.forEach { made ->
            made.cancel()
            if (made.isCompleted && !made.isCancelled) scope.launch { made.await()?.release() }
        }
        players.clear()
        current = null
        if (resumeAfter) {
            resumeAfter = false
            host.play()
        }
    }

    private val READY_MS = 8_000L
    private val FADE_STEPS = 12
    private val FADE_STEP = 40.milliseconds
}
