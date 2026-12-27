package com.varuna.rustify.player

import com.varuna.rustify.platform.currentTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * "Stop in half an hour", or when so many songs have ended. A pause, not a stop: the queue and the position stay, so picking up
 * the next morning is one tap. One for every player; until 6.0 the phone and the engine had each their own.
 *
 * [fade] is given how loud to be, 1 to 0, over the last ten seconds, and 1 again when that is over.
 */
class SleepTimer(
    private val scope: CoroutineScope,
    private val pause: () -> Unit,
    private val fade: (Float) -> Unit = {},
    private val onTracks: (Int) -> Unit = {},
    private val now: () -> Long = ::currentTimeMillis,
    private val fadeMs: Long = 10_000L,
) {
    private val _until = MutableStateFlow<Long?>(null)

    /** When it stops: epoch ms, [AT_TRACK_END] when songs are counted, or null when it is not set. The screen counts down from it. */
    val until: StateFlow<Long?> = _until

    private val _tracks = MutableStateFlow(0)

    /** Songs still to finish, the current one included; 0 when songs are not counted. */
    val tracks: StateFlow<Int> = _tracks

    private var job: Job? = null

    /** Whether the volume is being lowered now, which is nobody else's to touch. */
    val counting: Boolean get() = job?.isActive == true

    /** `0` cancels; [PlayerController.SLEEP_MINUTES_TRACK_END] is the end of this song. */
    fun setMinutes(minutes: Int) {
        if (minutes == PlayerController.SLEEP_MINUTES_TRACK_END) return setTracks(1)
        reset()
        if (minutes <= 0) return
        val endsAt = now() + minutes * 60_000L
        _until.value = endsAt
        job = scope.launch {
            delay((endsAt - now() - fadeMs).coerceAtLeast(0))
            for (i in STEPS downTo 1) {
                fade(i / STEPS.toFloat())
                delay(fadeMs / STEPS)
            }
            pause()
            fade(1f)
            _until.value = null
        }
    }

    /** Counted where a song ends by itself ([trackEnded]), so skipping through the queue does not use it up. */
    fun setTracks(songs: Int) {
        reset()
        count(songs.coerceAtLeast(0))
        if (songs > 0) _until.value = AT_TRACK_END
    }

    /** A song ended by itself; true when it was the last one. */
    fun trackEnded(): Boolean {
        if (_tracks.value == 0) return false
        count(_tracks.value - 1)
        if (_tracks.value > 0) return false
        _until.value = null
        return true
    }

    private fun reset() {
        val fading = job?.isActive == true
        job?.cancel()
        job = null
        // The next play must not start where the fade had left the volume.
        if (fading) fade(1f)
        count(0)
        _until.value = null
    }

    private fun count(songs: Int) {
        _tracks.value = songs
        onTracks(songs)
    }

    companion object {
        const val AT_TRACK_END = -1L
        private const val STEPS = 20
    }
}
