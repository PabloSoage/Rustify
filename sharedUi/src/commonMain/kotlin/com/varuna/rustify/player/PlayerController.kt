// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/PlayerController.kt
package com.varuna.rustify.player

import androidx.compose.runtime.staticCompositionLocalOf
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.LyricsResult
import kotlinx.coroutines.flow.StateFlow

/**
 * The player as the screens see it (docs serie-4.x/26): what they read and what they ask for, and
 * nothing of how it plays. Android's `AudioPlayerService` (Media3) implements it as it was; the desktop
 * implements it over the core's engine. The signatures are the service's own, so moving a screen to
 * the shared interface changes its imports and nothing else.
 *
 * Something a platform cannot do is answered by [can] rather than left out: a screen asks before it
 * shows the control, so the feature is explained where it is missing instead of vanishing.
 */
interface PlayerController {
    val state: StateFlow<AudioPlayerState>

    /** The current track's lyrics, fetched ahead so the player opens with them. */
    val preloadedLyrics: StateFlow<LyricsResult?>
    val preloadedLyricsTrackId: String?

    /** The track and position playback resumed at after a restart, until dismissed. */
    val resumedAt: StateFlow<Pair<String, Long>?>
    val abRepeat: StateFlow<AbRepeat>
    val savedQueues: StateFlow<List<SavedQueues.SavedQueue>>
    val activeSavedQueue: StateFlow<String?>
    val sleepTracks: StateFlow<Int>

    /** Rustify's own volume, from 0 to 1; null on phones, whose buttons are the volume. */
    val volume: StateFlow<Float>? get() = null
    fun setVolume(level: Float) {}
    val sleepTimer: StateFlow<Long?>
    val isWebPlayerMode: Boolean

    /** The album, playlist or radio the queue came from; null for a queue of the user's own. */
    val queueContext: PlaybackContext? get() = null

    fun can(feature: PlayerFeature): Boolean

    fun loadPlaylist(
        tracks: List<FullTrack>,
        initialIndex: Int = 0,
        keepShuffle: Boolean = false,
        context: PlaybackContext? = null,
        startPositionMs: Long = 0L,
    )
    fun loadAndPlay(track: FullTrack)
    fun shufflePlay(tracks: List<FullTrack>, context: PlaybackContext? = null)
    fun playPreview(track: FullTrack, youtubeVideoId: String)

    /**
     * A short sample of [track] from [startMs], behind the recap's cards (docs `31` §13.3). What was
     * playing pauses and [endSample] resumes it; the queue, the history, "pick up where you left off"
     * and the miniplayer do not move, and nothing is cached or persisted for the track.
     */
    fun playSample(track: FullTrack, startMs: Long)

    /** Waits until the last [playSample] is heard; false when it could not be. */
    suspend fun sampleSounds(): Boolean = true

    /**
     * Gets the samples ready, each a track and where it starts: returns when the first can sound at
     * once and goes on with the others, in order. Finding a song's audio takes seconds, and without
     * this they were a silence behind each card. What is playing goes on until [playSample].
     */
    suspend fun prepareSamples(samples: List<Pair<FullTrack, Long>>) {}

    /** Where what is heard is now, closer than [state]'s position, which is some tenths old. */
    fun positionNow(): Long = state.value.positionMs

    /** Where [track]'s sound is, whether it plays or not; null when nobody has it. */
    suspend fun urlOf(track: FullTrack): String? = null

    /** The [lengthMs] of [track] from [startMs], as a sample; returns when they have sounded, false if they could not. */
    suspend fun playClip(track: FullTrack, startMs: Long, lengthMs: Long): Boolean = false
    fun endSample()
    fun playSpecificTrackInQueue(trackId: String, youtubeId: String? = null, queueIndex: Int? = null)
    fun retryCurrentTrack(youtubeId: String? = null, fallbackTrackId: String? = null, isAutoRetry: Boolean = false)

    fun play()
    fun pause(immediate: Boolean = false)
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    /**
     * Asked before the listener's own next, previous and choice of a row ("next", "previous", "jumpTo" with its
     * index); true when a Jam's host is the one to do it.
     */
    var askRoom: ((String, Int?) -> Boolean)?
        get() = null
        set(_) {}

    fun skipToNext()
    fun skipToPrevious()
    fun cyclePlaybackMode()
    fun applyPlaybackSpeed()
    /** Twice as fast for as long as it is held. */
    fun holdSpeed(on: Boolean) {
        com.varuna.rustify.engine.HeldSpeed.now = if (on) com.varuna.rustify.engine.HeldSpeed.FAST else null
        applyPlaybackSpeed()
    }
    fun currentQueuePosition(st: AudioPlayerState): Int

    fun enqueue(track: FullTrack)
    fun enqueueAll(tracks: List<FullTrack>)
    fun moveQueueItem(fromIndex: Int, toIndex: Int)
    fun removeFromQueue(index: Int)

    /** Nothing after the song playing. [replaceAutoQueueAfterCurrent] with what was there brings it back. */
    fun clearUpcoming()

    /** The last song taken out of the queue, back where it was; nothing when the queue is another one by now. */
    fun undoRemoval()
    fun removeCachedStreamUrl(trackId: String)

    /** How one song goes into the next was changed by hand ([GivenMixes]). */
    fun transitionsChanged() {}

    /**
     * Swaps the queue for [tracks] without interrupting the song playing, which must be
     * [keepPlayingId] and be in [tracks]; otherwise nothing changes (the user moved on while the list
     * was being fetched). How "continue listening" starts at once and fills the queue in after.
     *
     * [playOrder], when given, is [tracks] in the order to play — a resumed shuffle — and turns
     * shuffle on, with [tracks] as the order switching it off goes back to.
     */
    fun replaceQueuePreservingCurrent(
        tracks: List<FullTrack>,
        keepPlayingId: String?,
        playOrder: List<FullTrack>? = null,
    )

    /**
     * Replaces everything after the song playing with [tracks], leaving that song alone: the
     * autonomous DJ's next block takes the place of the one it had queued, not a place after it.
     */
    fun replaceAutoQueueAfterCurrent(tracks: List<FullTrack>)

    /**
     * The user said [youtubeId] is the right recording of [trackId]: remembered as their choice (it
     * beats the local match), and everything keyed by the track forgets the old one — the stream
     * URL, the last good source, the stored audio and the lyrics — or the choice would look like it
     * did nothing. Playing it is the caller's.
     */
    fun chooseRecording(trackId: String, youtubeId: String)

    /** The user's choice for [trackId] is gone: back to the automatic match, nothing stale kept. */
    fun clearRecording(trackId: String)

    fun startOver()
    fun dismissResumed()
    fun pressAbRepeat()

    /** The song playing goes round from [a] to [b] of it; null for the loop to end. */
    fun setAbRepeat(a: Long?, b: Long?)

    fun refreshSavedQueues()
    fun saveQueueAs(name: String, defaultPrefix: String)
    fun switchToSavedQueue(name: String)
    fun deleteSavedQueue(name: String)

    fun setSleepTimer(minutes: Int)
    fun setSleepAfterTracks(songs: Int)

    fun switchToVideoStream(videoUrl: String, audioUrl: String? = null)
    fun switchToAudioStream()
    fun setWebPlayerMode(enabled: Boolean)

    /** Starts casting the current track to [device]. Returns null on success or failure reason. */
    suspend fun startCastingTo(device: com.varuna.rustify.cast.CastDiscovery.Device): String? = "not supported on this platform"

    /** Stops active cast session. */
    fun stopCasting() {}

    /** True if currently casting to a remote device. */
    val isCasting: Boolean get() = false

    /** Writes the session to disk now (the app is going to the background). */
    fun saveNow()

    companion object {
        /** [setSleepTimer] argument: stop when the current track ends. */
        const val SLEEP_MINUTES_TRACK_END = -1
    }
}

/** What not every platform's player can do; see [PlayerController.can]. */
enum class PlayerFeature {
    /** The music video in the player (Media3's video surface). */
    VIDEO,
    /** Spotify's own web player as the audio source. */
    WEB_PLAYER,
    /** Speed and pitch. */
    SPEED,
    /** The system equaliser, AutoEq, bit-perfect and the other Android audio effects. */
    AUDIO_EFFECTS,
    /** Casting to a DLNA / UPnP renderer on the local network. */
    CAST,
}

/** The player of the running app, provided at the root of the interface. */
val LocalPlayer = staticCompositionLocalOf<PlayerController> { error("no PlayerController provided") }
