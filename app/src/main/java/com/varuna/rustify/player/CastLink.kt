package com.varuna.rustify.player

import android.content.Context
import com.varuna.rustify.audio.StreamRouting
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LocalStreamServer
import com.varuna.rustify.bridge.SmartDownloads
import com.varuna.rustify.bridge.largest
import com.varuna.rustify.cast.CastDiscovery
import com.varuna.rustify.cast.CastSession
import com.varuna.rustify.cast.DlnaController
import com.varuna.rustify.platform.SharedPreferencesStore
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

/**
 * A device on the network making the sound while the phone keeps the queue (E16, `docs/16-casting.md`). As [WebEngine], except
 * for who holds the bytes: the phone serves them, off the local server, so a song can only be cast when that server has it. One
 * playing straight from a provider has nothing to send, and that is said instead of opening a port for it.
 *
 * It does not reconnect: a device that stops answering ends the session and says so.
 */
internal class CastLink(
    private val context: Context,
    private val scope: CoroutineScope,
    private val platform: AppPlatform,
    private val host: ElsewhereHost,
) {
    /** Mirrors the device's clock into the state while a session is open. */
    private var pollJob: Job? = null

    /** Set once the device has been seen actually playing the track it was handed. */
    @Volatile private var confirmed = false

    /** Last track whose end was already acted on, so the 1s poll advances the queue only once. */
    @Volatile private var lastEnded: String? = null

    /**
     * Whether the error sitting in the state came from casting rather than from a track that would
     * not load. The two need opposite responses when the network comes back — see
     * `maybeRetryOnReconnect`.
     */
    @Volatile var failed = false

    /** Unanswered polls before the session is treated as over. Wifi drops packets; three is not a blip. */
    private val missesBeforeGivingUp = 3

    /** The device being cast to, or null. [CastSession] owns this; here it is only read. */
    val castingTo: CastDiscovery.Device?
        get() = CastSession.device

    /** True while a device on the network — not ExoPlayer, not the page — is producing the audio. */
    val active: Boolean get() = castingTo != null

    /**
     * The local server's handle for [trackId], or null when the server cannot serve it.
     *
     * Two questions in order, because they have different answers at different moments: first the
     * URL the player was already given, which is what makes handing over **mid-track** possible, and
     * failing that, whether the bytes are on disk now. Neither fetches anything and neither starts a
     * download — a null here means "there is nothing to send", not "wait".
     */
    private suspend fun handleFor(trackId: String?): String? {
        if (trackId.isNullOrBlank()) return null
        val url = host.addressOf(trackId)?.takeIf { it.startsWith(AudioPlayerService.LOOPBACK_PREFIX) }
            ?: StreamRouting.cachedUrlFor(context, trackId)
            ?: return null
        return url.substringAfterLast("/stream/", "").substringBefore('?').takeIf { it.isNotBlank() }
    }

    /**
     * Hands [track] to [device], resuming at [positionMs] when it is not the start.
     *
     * @return null when the device took it, or a sentence saying why not. User-facing on purpose:
     *   every way this fails is something the user can act on — a track that is not on the phone, a
     *   device on another network, a switch that is off.
     */
    private suspend fun send(
        device: CastDiscovery.Device,
        track: FullTrack,
        positionMs: Long
    ): String? {
        val handle = SmartDownloads.fileFor(platform, track)?.let { LocalStreamServer.registerFile(it.path) }
            ?: handleFor(track.id)
            ?: return "\"${track.name}\" is not on this phone yet, so there is nothing to send"

        val store = SharedPreferencesStore(context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE))
        val failure = CastSession.start(
            store = store,
            target = device,
            handle = handle,
            title = track.name,
            artist = track.artists.joinToString(", ") { it.name },
            durationMs = track.durationMs.toLong(),
            cover = track.album?.images?.largest()?.url.orEmpty()
        )
        if (failure != null) return failure

        confirmed = false
        lastEnded = null
        failed = false
        // Best effort, and after Play rather than before it: a device that will not seek still plays
        // the track from the beginning, which is a worse handover but not a failed one.
        if (positionMs > 1_000L) runCatching { CastSession.seekTo(positionMs) }

        host.state = host.state.copy(
            currentTrack = track,
            isPlaying = true,
            isBuffering = false,
            isError = false,
            errorMessage = "",
            positionMs = positionMs,
            durationMs = track.durationMs.toLong()
        )
        host.publish(track)
        return null
    }

    /**
     * Starts casting whatever is playing right now to [device], and keeps the queue here.
     *
     * @return null on success, or the reason it did not start.
     */
    suspend fun start(device: CastDiscovery.Device): String? {
        val track = host.state.currentTrack ?: return "nothing is playing"
        val wasPlaying = host.state.isPlaying
        val at = withContext(Dispatchers.Main) {
            // Silence the phone *first*. The same song coming out of two things a second apart is
            // the failure people notice, and pausing after the device starts would still allow it.
            host.position().also { host.hush() }
        }

        val failure = send(device, track, at)
        if (failure != null) {
            if (wasPlaying) withContext(Dispatchers.Main) { host.resume() }
            return failure
        }
        follow()
        return null
    }

    /**
     * Mirrors the device's state into the state once a second, and advances the queue when a track
     * finishes over there.
     *
     * The device owns the clock once it is playing — a progress bar driven by the phone's idea of
     * the position drifts within a minute — and it also owns the answer to "did that finish", which
     * is why the transport state is asked for separately from the position.
     */
    private fun follow() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var unanswered = 0
            while (active) {
                val device = castingTo ?: break
                val transport =
                    DlnaController.transportState(device.controlUrl)

                if (transport == null) {
                    // A device that will not answer is not a device that is playing. A couple of
                    // misses are tolerated; past that the session is over, because the alternative
                    // is a UI that goes on claiming a session that ended.
                    if (++unanswered >= missesBeforeGivingUp) {
                        end("${device.friendlyName} stopped answering")
                        return@launch
                    }
                    delay(1000.milliseconds)
                    continue
                }
                unanswered = 0
                if (transport == "PLAYING") confirmed = true

                CastSession.positionMs()?.let { position ->
                    host.state = host.state.copy(
                        isPlaying = transport == "PLAYING",
                        isBuffering = transport == "TRANSITIONING",
                        positionMs = position
                    )
                }

                // End of track. The device was handed one song and not a queue, so nothing over
                // there advances — the same role STATE_ENDED plays in normal mode. Guarded by id so
                // the one-second poll fires it once per track, and by [confirmed] so the
                // STOPPED a device reports *before* it has begun is not read as an ending.
                val finished = confirmed &&
                    (transport == "STOPPED" || transport == "NO_MEDIA_PRESENT")
                val playingId = host.state.currentTrack?.id
                if (finished && playingId != null && playingId != lastEnded) {
                    lastEnded = playingId
                    host.next()
                }
                delay(1000.milliseconds)
            }
        }
    }

    /** Sends [track] to the device already being cast to. The queue-navigation half of the mode. */
    fun play(track: FullTrack) {
        val device = castingTo ?: return
        // Synchronously, before the coroutine that actually sends it: the poll's end-of-track guard
        // reads this flag, and leaving it true for even one poll after the queue has moved on lets
        // the *previous* track's STOPPED be read as the new one's ending — which skips a song. It is
        // cleared again inside [send]; this is here so the guard never depends on which
        // of the two runs first.
        confirmed = false
        scope.launch {
            val failure = send(device, track, 0L)
            if (failure != null) end(failure)
        }
    }

    /**
     * Ends the session and says why — in the state, not only in the log.
     *
     * Playback does **not** carry on out of the handset. A track that suddenly comes out of the
     * phone because the television stopped answering is worse than silence, and the message is what
     * tells the user which of the two just happened.
     */
    fun end(reason: String) {
        clear()
        failed = true
        scope.launch {
            CastSession.stop()
            host.forgetLoaded()
            host.state = host.state.copy(
                isPlaying = false,
                isBuffering = false,
                isError = true,
                errorMessage = reason
            )
        }
        android.util.Log.i("CastLink", "cast session ended: $reason")
    }

    /** Ends the session because the user said so. Not an error, so nothing is reported as one. */
    fun stop() {
        if (!active) return
        clear()
        scope.launch {
            CastSession.stop()
            host.forgetLoaded()
            host.state = host.state.copy(isPlaying = false, isBuffering = false)
        }
    }

    /** Drops what this side remembers. The port is closed by [CastSession]. */
    private fun clear() {
        pollJob?.cancel()
        pollJob = null
        confirmed = false
        lastEnded = null
    }

    /** The app is closing: the port with it, without waiting for a coroutine. */
    fun abandon() {
        clear()
        CastSession.abandon()
    }
}
