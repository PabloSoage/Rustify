package com.varuna.rustify.player

import android.content.Context
import androidx.core.content.edit
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.webplayer.AdblockFilters
import com.varuna.rustify.webplayer.WebPlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/** What a player that is not this phone's ([WebEngine], [CastLink]) needs of the one that keeps the queue. */
internal interface ElsewhereHost {
    var state: AudioPlayerState

    /** Shows [track] in the notification and the lock screen, without loading it. */
    fun publish(track: FullTrack)

    /** The song ended over there. */
    fun next()

    /** `playTrack` will not run for this one, so its entry among the songs queued by hand is used up here. */
    fun startedElsewhere(trackId: String)

    /** It is sounding over there, and this app has to be the one that shows it and stays alive for it. */
    fun sounding() {}

    /** Keeps the phone awake while a song is being started: nothing sounds yet, and nothing else holds it. */
    fun awake(on: Boolean) {}
    fun position(): Long
    fun hush()
    fun resume()
    fun forgetLoaded()

    /** The address the song is being played from here, or null. */
    fun addressOf(trackId: String): String?
}

/**
 * Spotify's own page making the sound while Rustify keeps the queue, the notification and the controls. Main thread.
 *
 * It is a preferred engine and not a mode: every song is offered to the page first, and what it cannot serve goes to the other
 * sources. Hence two flags: [preferred] is the setting, [serving] whether the page is what sounds now. The queue stays with
 * Rustify, because opening a song leaves the page with that song and nothing after it. Nothing is captured.
 */
internal class WebEngine(private val context: Context, private val scope: CoroutineScope, private val host: ElsewhereHost) {
    @Volatile
    var preferred = false
        private set

    /**
     * True while the page — not ExoPlayer — is producing the audio for the track playing right now.
     *
     * The two flags are separate because the web player is a *preferred* engine, not an exclusive
     * one: a local file, a YouTube Music track, or a Spotify track the page refuses to start all
     * fall through to ExoPlayer while the preference stays on. Transport, state mirroring and the
     * MediaSession facade have to follow whichever engine actually holds the track, otherwise
     * pressing pause on a local file would go to the (idle) web page and leave ExoPlayer playing.
     */
    @Volatile private var holding = false

    /** Set once the page has actually been observed playing the track it was asked to open. */
    @Volatile private var confirmed = false

    /** Last track whose end was already acted on, so the 1s poll advances the queue only once. */
    @Volatile private var lastEnded: String? = null

    val serving: Boolean get() = preferred && holding

    /** How long the page gets to start a track before it is handed to the normal engine. */
    private val startTimeoutMs = 12_000L

    /**
     * Consecutive tracks the page failed to start. Falling back costs [startTimeoutMs] of silence,
     * which is fine once but intolerable before *every* song when the web player simply doesn't work
     * on this device — not signed in, DRM unavailable, Spotify changed its markup. After a couple of
     * failures it stops being offered for the rest of the session; toggling the setting off and on
     * (or a track that does start) re-arms it.
     */
    @Volatile private var failuresInARow = 0

    private val failuresBeforeDisarm = 2

    enum class Trouble { NONE, FAILS, REFUSED }

    /** Why the page is not being offered songs any more. Settings says so. */
    val trouble: StateFlow<Trouble> get() = _trouble
    private val _trouble = MutableStateFlow(Trouble.NONE)

    private val prefs = context.getSharedPreferences("rustify_settings", Context.MODE_PRIVATE)

    /** What this device's WebView is. A refused licence is remembered with it: it is the same every time, until that changes. */
    private val webView: String by lazy {
        runCatching { androidx.webkit.WebViewCompat.getCurrentWebViewPackage(context)?.versionName }.getOrNull() ?: "?"
    }

    private fun failures(now: Int) {
        failuresInARow = now
        _trouble.value = when {
            !preferred -> Trouble.NONE
            prefs.getString(REFUSED, null) == webView -> Trouble.REFUSED
            now >= failuresBeforeDisarm -> Trouble.FAILS
            else -> Trouble.NONE
        }
    }

    private fun refused() {
        android.util.Log.w("WebEngine", "Spotify refuses this device a licence; its page is not asked again")
        prefs.edit { putString(REFUSED, webView) }
        failures(failuresInARow)
    }

    private var startJob: Job? = null

    /** Gives the song the page holds to the normal engine, from a place in it. */
    private var handOver: ((Long) -> Unit)? = null

    init {
        WebPlayerController.onGone = { if (holding && confirmed) lost() }
    }

    /** The page cannot go on with the song in it. One that was starting is seen by its watchdog, and that is the one that counts it. */
    private fun lost() {
        val (sounded, at) = host.state.let { it.isPlaying to it.positionMs }
        holding = false
        confirmed = false
        // Paused, it stays paused: nothing loaded is what makes the next play prepare this song here.
        if (sounded) handOver?.invoke(at) else host.forgetLoaded()
    }

    /**
     * Enters or leaves web-player mode. Entering stops ExoPlayer so the two never overlap; leaving
     * stops the page for the same reason.
     */
    fun prefer(enabled: Boolean) {
        if (preferred == enabled) return
        preferred = enabled
        // Turned off by hand: turning it on again is asking again, licence and all.
        if (!enabled) prefs.edit { remove(REFUSED) }
        if (enabled) {
            // Turning the preference on is the user saying "try again", so forget past failures.
            failures(0)
            if (trouble.value == Trouble.REFUSED) return
            host.hush()
            // Build the WebView and compile the filter lists now, so the first track does not spend
            // its whole watchdog window waiting for a cold start.
            scope.launch {
                runCatching {
                    WebPlayerController.getOrCreate(context)
                    WebPlayerController.warmUp()
                }
                runCatching { AdblockFilters.ensureLoaded(context) }
            }
            follow()
        } else {
            startJob?.cancel()
            startJob = null
            holding = false
            confirmed = false
            failures(0)
            pollJob?.cancel()
            pollJob = null
            WebPlayerController.pause()
        }
        // Toggling the mode changes what the session should advertise, and no poll has run yet.
        WebPlayerController.onStateChanged?.invoke()
    }

    private var pollJob: Job? = null

    /** Mirrors the page's playback state into the state once a second while web mode is on. */
    private fun follow() {
        pollJob?.cancel()
        pollJob = scope.launch {
            val controller = WebPlayerController
            var starved = 0
            while (preferred) {
                // Only mirror the page while it is the engine holding the current track, and only
                // once it has confirmed playing. Otherwise two things stomp the state: after a
                // fallback ExoPlayer owns playback and the page's stale "paused" would overwrite it,
                // and during a track change the outgoing page state briefly still describes the
                // previous song.
                if (!holding || !confirmed) {
                    delay(1000.milliseconds)
                    continue
                }
                controller.refreshState()
                val web = controller.state.value
                starved = if (web.starved) starved + 1 else 0
                if (web.refused || starved >= STARVED_S) {
                    if (web.refused) refused() else failures(failuresInARow + 1)
                    starved = 0
                    lost()
                    controller.leave()
                    continue
                }
                if (web.available) {
                    // Only the clock is mirrored, never the identity of the track. Rustify decides
                    // what plays and published its metadata when it opened the page; replacing
                    // currentTrack with one synthesised from the page's title would hand the queue a
                    // track whose id isn't in it — and a current track that can't be located in the
                    // queue is exactly what made playback loop before v2.11.9.
                    host.state = host.state.copy(
                        isPlaying = web.isPlaying,
                        isBuffering = false,
                        positionMs = web.positionMs,
                        durationMs = if (web.durationMs > 0) web.durationMs else host.state.durationMs
                    )
                }
                // End of track. Opening a track URL leaves Spotify's context holding that one song,
                // so the page just stops — nothing there advances. Rustify's queue does, which is
                // the same role ExoPlayer's STATE_ENDED plays in normal mode. Guarded by id so the
                // one-second poll can only fire it once per track.
                val ended = web.available && !web.isPlaying &&
                    web.durationMs > 0 && web.positionMs >= web.durationMs - 1_500
                val playingId = host.state.currentTrack?.id
                if (ended && playingId != null && playingId != lastEnded) {
                    lastEnded = playingId
                    host.next()
                }
                delay(1000.milliseconds)
            }
        }
    }

    /**
     * In web-player mode a track picked anywhere in Rustify is opened in the page instead of being
     * resolved to a stream — the app stays the UI, Spotify's own player produces the audio.
     *
     * The web player is the *preferred* engine, not the only one, so this can decline in two ways:
     *
     *  - **Immediately** (returns false) when the track cannot be addressed there at all — a local
     *    file, a YouTube Music track, or no WebView yet. The caller plays it normally.
     *  - **Later**, when the page was asked but never actually started: not signed in, DRM refused,
     *    Spotify changed its markup, no network. A watchdog then hands *that track* to [fallback],
     *    leaving the preference on so the next track tries the page again.
     *
     * That second case is the whole reason this isn't a plain on/off switch: without it a single
     * unplayable track leaves the user staring at a silent player.
     */
    fun play(track: FullTrack, fallback: (startMs: Long) -> Unit): Boolean {
        if (!preferred) return false
        // Declined, the page no longer holds the one before either. It went on holding it when the next was a file, and
        // pause then went to the page and not to the file (6.0).
        return take(track, fallback).also { if (!it) letGo() }
    }

    private fun take(track: FullTrack, fallback: (Long) -> Unit): Boolean {
        val id = track.id ?: return false
        if (TrackRef.isLocal(id) || TrackRef.isYtm(id) || TrackRef.isStream(id)) return false
        if (trouble.value != Trouble.NONE) return false
        val controller = WebPlayerController
        // Creating a WebView is a main-thread operation; from anywhere else, decline rather than
        // crash — the normal engine covers the track.
        if (!controller.isReady) {
            if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return false
            runCatching { controller.getOrCreate(context) }
            if (!controller.isReady) return false
        }

        // The page is taking the track, so `playTrack` will not run for it. Consume the manual queue
        // entry here instead — this is the other half of the fork, and for a long time it was missing.
        host.startedElsewhere(id)

        startJob?.cancel()
        holding = true
        confirmed = false
        lastEnded = null
        handOver = fallback
        host.awake(true)
        controller.playSpotifyUrl("https://open.spotify.com/track/$id")
        host.publish(track)
        // Buffering, not playing: the page needs a moment, and the 1s poll flips this to playing as
        // soon as it really is. Claiming isPlaying here made the UI lie for the first second.
        host.state = host.state.copy(
            currentTrack = track,
            isPlaying = false,
            isBuffering = true,
            positionMs = 0L,
            durationMs = track.durationMs.toLong()
        )

        startJob = scope.launch {
            if (controller.awaitPlaybackStart(startTimeoutMs)) {
                confirmed = true
                failures(0)
                host.sounding()
                host.awake(false)
                controller.onStateChanged?.invoke()
                return@launch
            }
            // The page never produced audio for this track — give it to the normal engine.
            if (controller.state.value.refused) refused() else failures(failuresInARow + 1)
            android.util.Log.w(
                "WebEngine",
                "Web player did not start $id; falling back (failure $failuresInARow)"
            )
            holding = false
            host.awake(false)
            runCatching { controller.leave() }
            controller.onStateChanged?.invoke()
            fallback(0L)
        }
        return true
    }

    private companion object {
        const val REFUSED = "web_player_refused_by"

        /** Seconds without anything to play before the song goes on from here. */
        const val STARVED_S = 8
    }

    fun pause() = WebPlayerController.pause()
    fun resume() = WebPlayerController.play()

    /** The page stops being what sounds, if it was. */
    fun letGo() {
        startJob?.cancel()
        val (held, sounding) = holding to confirmed
        holding = false
        confirmed = false
        if (held && !sounding) host.awake(false)
        if (held) runCatching { if (sounding) WebPlayerController.pause() else WebPlayerController.leave() }
    }
}
